package com.hyuchia.orbit

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.importable
import com.hyuchia.orbit.page.MapPrinter
import com.hyuchia.orbit.privacy.keepPrivateMapsOutOfRecents
import com.hyuchia.orbit.reminders.EXTRA_IDEA_ANCHOR
import com.hyuchia.orbit.reminders.EXTRA_IDEA_DUE
import com.hyuchia.orbit.reminders.EXTRA_IDEA_NAME
import com.hyuchia.orbit.reminders.EXTRA_IDEA_OCCURRENCE
import com.hyuchia.orbit.reminders.EXTRA_IDEA_PATH
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.theme.ThemedSystemBars
import com.hyuchia.orbit.theme.ThemedWindowBackground
import com.hyuchia.orbit.theme.appIsDark
import com.hyuchia.orbit.theme.startNextIn
import com.hyuchia.orbit.ui.KeyboardShortcutsDialog
import com.hyuchia.orbit.ui.LocalShortcuts
import com.hyuchia.orbit.ui.ShortcutRegistry
import com.hyuchia.orbit.ui.closeShareSheet
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The action of the "New map" shortcut. */
const val ACTION_NEW_MAP = "com.hyuchia.orbit.NEW_MAP"

/** The action of a map's own shortcut; the map's id is in [EXTRA_MAP_ID]. */
const val ACTION_OPEN_MAP = "com.hyuchia.orbit.OPEN_MAP"
const val EXTRA_MAP_ID = "map"

class MainActivity : ComponentActivity() {
    /** The keyboard shortcuts of the screens on display. */
    private val shortcuts = ShortcutRegistry()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = container
        val settings = app.settings.settings.stateIn(lifecycleScope, SharingStarted.Eagerly, null)
        // The splash stays until the maps and settings are read, so the first screen is the real one.
        splash.setKeepOnScreenCondition { app.maps.maps.value == null || settings.value == null }
        lifecycleScope.launch { app.maps.load() }

        // Made again with the intent it started with, as from Recents after Android stopped Orbit, it handled that one
        // then; one it hasn't is handled now, once.
        if (DeliveredIntents.isNew(intent, savedInstanceState)) {
            handle(intent)
        }

        keepPrivateMapsOutOfRecents()

        // As private maps lock, what Orbit opened over itself goes, so nothing of theirs is left offered there: the
        // share sheet while nothing was chosen in it, and the print dialog before it prints, which Android closes
        // with the window that opened it: this one is made again, as for a new language, even with the screen off
        // or Orbit away. A private map on it then shows its lock alone until it's unlocked (PrivateMapGate).
        lifecycleScope.launch {
            app.privateMaps.lock.newlyLocked.collect {
                closeShareSheet(this@MainActivity)

                if (MapPrinter.takeOpenDialog()) {
                    recreate()
                }
            }
        }

        // The next start's splash is light or dark as Appearance says, where Android lets Orbit choose it.
        lifecycleScope.launch {
            settings.filterNotNull().map { it.themeMode }.distinctUntilChanged().collect(::startNextIn)
        }

        // While Orbit is open, nearby devices can find it, by the name chosen, and offer it maps, as the settings allow.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    settings.filterNotNull().map { it.receiveFromNearby to it.nearbyName }.distinctUntilChanged().collect { (accepting, name) ->
                        // Named first, so the device's own name is never announced when another was chosen.
                        app.nearby.rename(name)
                        app.nearby.start(accepting = accepting)
                    }
                } finally {
                    app.nearby.stop()
                }
            }
        }

        setContent {
            val current by settings.collectAsStateWithLifecycle()

            CompositionLocalProvider(LocalAppSettings provides (current ?: AppSettings()), LocalShortcuts provides shortcuts) {
                val dark = appIsDark()
                ThemedSystemBars(dark)

                OrbitTheme(dark = dark) {
                    ThemedWindowBackground()
                    OrbitApp(app.intake.requested)

                    if (shortcuts.listOpen) {
                        KeyboardShortcutsDialog(shortcuts.groups, onDismiss = { shortcuts.listOpen = false })
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()

        // A page ready before a map opens, made once the screen is up. Orbit lets it go while
        // it's out of sight (OrbitApplication.onTrimMemory), so it's made again on every return.
        Looper.myQueue().addIdleHandler {
            container.pages.warm()
            false
        }
    }

    /**
     * Shortcuts whose keys no text field uses come first, wherever the focus
     * is; the others get the keys nothing on screen used. Keys the map's page
     * doesn't use come back through [OrbitPage]'s own route, and dialogs and
     * sheets, windows of their own, pass theirs on the same way
     * ([com.hyuchia.orbit.ui.EscapeCloses]).
     *
     * `Activity.dispatchKeyEvent` is the platform's own; AndroidX only marks
     * its override restricted, and the keys still go through it.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        shortcuts.dispatch(event, anywhere = true) || super.dispatchKeyEvent(event) || shortcuts.dispatch(event, anywhere = false)

    /** Keys nothing on screen used, such as those the map's page passed on. */
    fun dispatchUnusedKey(event: KeyEvent): Boolean = shortcuts.dispatch(event, anywhere = false)

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data += shortcuts.forSystem()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        DeliveredIntents.handled(intent, outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /**
     * Shortcuts, files opened with Orbit and text shared to it: each is
     * handled once, by the screen there is or the next one, even when it
     * comes before the screens are up, or as this one is made again.
     */
    private fun handle(intent: Intent?) {
        val request = appRequestOf(this, intent) ?: return
        container.intake.request(request)
    }
}

/**
 * What an intent asks of Orbit: a map its shortcut or widget opens (marked
 * as Orbit's own when it carries this install's [OpenMark]), a new map, a
 * file opened with Orbit, or a file or text shared to it. Null for anything
 * else, or one that's missing what it needs.
 */
internal fun appRequestOf(context: Context, intent: Intent?): AppRequest? = when {
    intent?.component?.className == ATTACH_FILES -> attachedFiles(intent)?.let(AppRequest::AttachFiles) ?: attachedText(intent)
    else -> requestOf(context, intent)
}

/** The alias files of any kind are shared to, to join an idea ([AppRequest.AttachFiles]), or text ([AppRequest.AttachText]). */
private const val ATTACH_FILES = "com.hyuchia.orbit.AttachFiles"

/**
 * Text shared to [ATTACH_FILES] with no file, as a browser shares a page:
 * Android offers the alias for any share, text alone included, which joins
 * the idea as ideas, as pasting text there would. Null when there's none.
 */
private fun attachedText(intent: Intent): AppRequest.AttachText? {
    // Text with styles comes as a CharSequence that isn't a String, as for a share to the main screen.
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() && intent.action == Intent.ACTION_SEND } ?: return null
    return AppRequest.AttachText(text, intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()?.takeIf { it.isNotBlank() })
}

/** The files a share to [ATTACH_FILES] hands over: its stream, or its streams for several; null for none. */
private fun attachedFiles(intent: Intent): List<Uri>? {
    val streams = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

    // Only other apps' files: never a path on the device, nor Orbit's own, which would have Orbit read its private files.
    return streams.filter { importable(it.scheme, it.authority, "${BuildConfig.APPLICATION_ID}.files") }.takeIf { it.isNotEmpty() }
}

private fun requestOf(context: Context, intent: Intent?): AppRequest? = when (intent?.action) {
    ACTION_NEW_MAP -> AppRequest.NewMap
    ACTION_OPEN_MAP -> intent.getStringExtra(EXTRA_MAP_ID)?.let { id ->
        val ownMark = intent.getStringExtra(EXTRA_OPEN_MARK) == OpenMark.of(context)

        // A reminder's idea, which only Orbit's own intents carry.
        val idea = intent.getStringExtra(EXTRA_IDEA_DUE)?.takeIf { ownMark }?.let { due ->
            val path = intent.getIntArrayExtra(EXTRA_IDEA_PATH)?.toList().orEmpty()
            IdeaToShow(id, intent.getStringExtra(EXTRA_IDEA_NAME).orEmpty(), due, path, occurrence = intent.getIntExtra(EXTRA_IDEA_OCCURRENCE, 0), anchor = intent.getStringExtra(EXTRA_IDEA_ANCHOR))
        }

        AppRequest.OpenMap(id, ownMark, idea)
    }
    Intent.ACTION_VIEW -> intent.data?.let(AppRequest::ImportFile)
    Intent.ACTION_SEND -> {
        val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        // Text with styles, as a notes app or a browser shares it, comes as a CharSequence that isn't a String: its words come all the same.
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

        when {
            stream != null -> AppRequest.ImportFile(stream)
            text != null -> AppRequest.ImportText(text, intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString())
            else -> null
        }
    }
    else -> null
}
