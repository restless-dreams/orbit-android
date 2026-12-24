package com.hyuchia.orbit.privacy

import android.view.View
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * How many windows of Orbit's can have an AI's key typed in them now
 * ([KeyOnScreen]): while any can, Orbit's own window is secure on every
 * version of Android, so screenshots, screen recordings, casting and
 * Recents' picture show nothing of it ([keepPrivateMapsOutOfRecents]).
 */
object KeysOnScreen {
    private val windows = MutableStateFlow(0)

    val showing: Flow<Boolean> = windows.map { it > 0 }.distinctUntilChanged()

    internal fun shown() {
        windows.update { it + 1 }
    }

    internal fun hidden() {
        windows.update { it - 1 }
    }
}

/**
 * Says that a key can be typed where this is called, a sheet's or a
 * dialog's own window, while it's in the composition: Orbit's window under
 * it turns secure ([KeysOnScreen]), and autofill keeps out of the window it's
 * in, so no password manager offers to save the key and send it to its
 * cloud. The window itself is made secure by its own properties
 * ([keySheetProperties]): the activity's flag doesn't reach another window.
 */
@Composable
fun KeyOnScreen() {
    val view = LocalView.current

    DisposableEffect(view) {
        // Compose's own view always says it's important for autofill: the view holding it, the window's, excludes it.
        val host = view.parent as? View ?: view
        val before = host.importantForAutofill
        host.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        KeysOnScreen.shown()

        onDispose {
            KeysOnScreen.hidden()
            host.importantForAutofill = before
        }
    }
}

/** A sheet's properties where a key can be typed: its window is secure from the moment it opens, whatever is under it. */
@OptIn(ExperimentalMaterial3Api::class)
fun keySheetProperties(): ModalBottomSheetProperties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)
