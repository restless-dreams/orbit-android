package com.hyuchia.orbit.privacy

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.hyuchia.orbit.R
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How asking for the screen lock went. */
sealed interface Unlocked {
    /** It was the phone's owner: private maps are open. */
    data object Yes : Unlocked

    /** They closed the prompt, or Orbit left the screen meanwhile: nothing changed. */
    data object Cancelled : Unlocked

    /** The phone couldn't ask, and says why in its own words: too many tries, say. */
    data class Failed(val reason: String) : Unlocked
}

/**
 * Asks for the phone's own fingerprint, face or screen lock, with Android's
 * own prompt: Orbit never sees any of them, only whether it was the phone's
 * owner. The platform's prompt works in every activity and on every Android
 * Orbit runs on (10 and later), with no library and no Google services.
 *
 * Face unlock counts, and a PIN, pattern or password always works when the
 * fingerprint or face doesn't. Without a screen lock, there's nothing to
 * ask: private maps aren't locked then (see [PrivateMaps]).
 */
@Stable
class Unlocking internal constructor(private val activity: Activity?, private val maps: PrivateMaps) {
    private var cancel: CancellationSignal? = null

    /** Whether the prompt is up now. */
    var asking by mutableStateOf(false)
        private set

    /**
     * Opens private maps: at once when they're open already, or there's nothing to open them with; otherwise after the
     * prompt. Says whether `then` hears how it went: not while the prompt is up already, nor on a screen that has none.
     */
    fun ask(then: (Unlocked) -> Unit = {}): Boolean {
        if (!maps.view.value.locked) {
            then(Unlocked.Yes)
            return true
        }

        if (activity == null || asking) {
            return false
        }

        val signal = CancellationSignal()
        cancel = signal
        asking = true
        maps.lock.asking = true

        fun finish(result: Unlocked) {
            asking = false
            maps.lock.asking = false
            cancel = null

            if (result == Unlocked.Yes) {
                maps.lock.unlock()
            } else if (result is Unlocked.Failed) {
                // A screen lock removed meanwhile leaves nothing to unlock with: the maps then show as any other.
                maps.refreshScreenLock()
            }

            then(result)
        }

        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finish(Unlocked.Yes)

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED

                finish(if (cancelled) Unlocked.Cancelled else Unlocked.Failed(errString.toString()))
            }
        }

        val builder = BiometricPrompt.Builder(activity)
            .setTitle(activity.getString(R.string.private_unlock_private_maps))
            // Face unlock opens them without a tap more, as the phone's own lock screen does.
            .setConfirmationRequired(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }

        try {
            builder.build().authenticate(signal, activity.mainExecutor, callback)
        } catch (failed: RuntimeException) {
            // A phone whose prompt refuses to start (a screen lock removed a moment ago, say) is asked nothing.
            finish(Unlocked.Failed(failed.message.orEmpty()))
        }

        return true
    }

    /** Takes the prompt away, as the screen asking for it goes. */
    internal fun stop() {
        cancel?.cancel()
    }
}

/** A way to ask for the screen lock from this screen; the prompt goes with the screen. */
@Composable
fun rememberUnlocking(): Unlocking {
    val context = LocalContext.current
    val unlocking = remember(context) { Unlocking(context.activity(), context.container.privateMaps) }
    DisposableEffect(unlocking) { onDispose { unlocking.stop() } }
    return unlocking
}

/**
 * For what takes every map out of Orbit, private ones included, such as Export all or a folder to keep maps in: runs
 * it at once while no private map is locked, and otherwise once the phone's screen lock says it's the owner, which
 * opens private maps as their own lock does (see [asksBeforeEveryMap]). A locked private map goes nowhere unasked.
 *
 * It's asked right before the maps would go, as the lock is then, never from what was said before: the file or folder
 * they go to is chosen first, in another app, and private maps can lock meanwhile, or Android can stop Orbit and give
 * the choice to a new run of it, which starts locked. So it waits until the maps and the settings are read, which say
 * whether any is private and whether they hide ([asksBeforeEveryMapNow]), and decides only then.
 */
@Stable
class UnlockedForEveryMap internal constructor(
    private val scope: CoroutineScope,
    private val asks: suspend () -> Boolean,
    private val unlock: (then: (Unlocked) -> Unit) -> Boolean,
    private val failed: (String) -> Unit,
) {
    /**
     * Runs `action` once the maps may go, at most once; `otherwise` runs instead when they may not: the owner
     * cancelled, the phone couldn't ask, or the prompt was up already. `left` runs when the screen went before it was
     * decided, as when it's made again, or the prompt went with it: nothing goes then either, and what asked may ask
     * again from the screen made again (saved state keeps what for).
     */
    fun run(otherwise: () -> Unit = {}, left: () -> Unit = otherwise, action: () -> Unit) {
        var settled = false

        fun settle(outcome: () -> Unit) {
            if (settled) {
                return
            }

            settled = true
            outcome()
        }

        scope.launch {
            try {
                if (!asks()) {
                    settle(action)
                    return@launch
                }

                val heard = unlock { result ->
                    when {
                        // Heard after the screen went, its prompt taken away with it.
                        !scope.isActive -> settle(left)
                        result == Unlocked.Yes -> settle(action)
                        else -> {
                            if (result is Unlocked.Failed && result.reason.isNotBlank()) {
                                failed(result.reason)
                            }

                            settle(otherwise)
                        }
                    }
                }

                if (!heard) {
                    settle(otherwise)
                }
            } finally {
                // The screen went while the maps were still being read: nothing goes.
                if (!isActive) {
                    settle(left)
                }
            }
        }
    }
}

/**
 * Whether what takes every map out has to ask first, as the lock is now: once the maps are read (`maps`, null until
 * then, when none would wrongly count as no private map) and the settings (`settings`, whether they hide).
 */
internal suspend fun asksBeforeEveryMapNow(view: StateFlow<PrivateView>, maps: StateFlow<List<MapSummary>?>, settings: Flow<AppSettings>): Boolean {
    val listed = maps.filterNotNull().first()
    val hiding = settings.first().hideLockedPrivateMaps
    return view.value.asksBeforeEveryMap(listed, hiding)
}

/** What runs what takes every map out of Orbit ([UnlockedForEveryMap]); `onFailed` hears why the phone couldn't ask, in its own words. */
@Composable
fun rememberUnlockedForEveryMap(onFailed: (String) -> Unit): UnlockedForEveryMap {
    val container = LocalContext.current.container
    val unlocking = rememberUnlocking()
    val scope = rememberCoroutineScope()
    val failed by rememberUpdatedState(onFailed)

    return remember(container, unlocking, scope) {
        UnlockedForEveryMap(
            scope,
            asks = { asksBeforeEveryMapNow(container.privateMaps.view, container.maps.maps, container.settings.settings) },
            unlock = unlocking::ask,
            failed = { failed(it) },
        )
    }
}

/** The phone's settings for its screen lock: to set one, so maps can be made private. */
fun screenLockSettings(): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_BIOMETRIC_ENROLL).putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
    } else {
        Intent(Settings.ACTION_SECURITY_SETTINGS)
    }

/** Opens the phone's settings for its screen lock, or its security settings where that screen isn't there. */
fun openScreenLockSettings(context: Context) {
    val intent = screenLockSettings().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    try {
        context.startActivity(if (intent.resolveActivity(context.packageManager) != null) intent else fallback)
    } catch (missing: ActivityNotFoundException) {
        runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
