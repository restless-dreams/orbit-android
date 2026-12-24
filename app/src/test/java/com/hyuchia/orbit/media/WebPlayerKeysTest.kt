package com.hyuchia.orbit.media

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.waitRunningMainUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** What the player's page is told as it's played or paused. */
private const val TOGGLE = "window.orbitPlayer && window.orbitPlayer.toggle()"

/**
 * The web player's keys play, pause and seek its video whatever has the focus in it, but Space presses the player's own
 * button Tab went to, Close or Watch on, as it does anywhere else.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class WebPlayerKeysTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    /** Presses and lets go of `code`, with `meta` held, in the player's window, as a hardware keyboard does. */
    private fun press(code: Int, meta: Int = 0) {
        val window = ShadowDialog.getLatestDialog().window!!

        compose.runOnUiThread {
            window.callback.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
            window.callback.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
        }

        compose.waitForIdle()
    }

    /** What the player's page was last told to do. */
    private fun lastCommand(): String? {
        val window = ShadowDialog.getLatestDialog().window!!
        val player = findWebView(window.decorView)
        assertNotNull(player)
        return shadowOf(player).lastEvaluatedJavascript
    }

    private fun findWebView(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findWebView(view.getChildAt(it)) }
        else -> null
    }

    @Test
    fun `Space presses Watch on and Close once Tab goes to them, while the player's other keys still play and seek`() {
        var closed = false

        compose.setContent {
            WebVideoPlayer(VideoSource.YouTube("aqz-KE-bpKQ"), "A clip", onClosed = { closed = true })
        }

        compose.waitForIdle()

        // Opened from the keyboard, Close has the focus, but Tab hasn't gone there: Space plays and pauses.
        compose.onNodeWithContentDescription("Close").assertIsFocused()
        press(KeyEvent.KEYCODE_SPACE)
        assertEquals(TOGGLE, lastCommand())
        assertFalse(closed)

        // Tab goes to Watch on YouTube: Space opens the video there, and the video is left as it is, while L still seeks.
        press(KeyEvent.KEYCODE_TAB)
        compose.onNodeWithContentDescription("Watch on YouTube").assertIsFocused()
        press(KeyEvent.KEYCODE_L)
        assertEquals("window.orbitPlayer && window.orbitPlayer.seek(10)", lastCommand())
        shadowOf(app).clearNextStartedActivities()
        press(KeyEvent.KEYCODE_SPACE)
        assertEquals(Intent.ACTION_VIEW, shadowOf(app).nextStartedActivity?.action)
        assertEquals("window.orbitPlayer && window.orbitPlayer.seek(10)", lastCommand())

        // Shift+Tab goes back to Close: the arrows still seek, K still pauses, and Space closes the player.
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        compose.onNodeWithContentDescription("Close").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("window.orbitPlayer && window.orbitPlayer.seek(-5)", lastCommand())
        press(KeyEvent.KEYCODE_K)
        assertEquals(TOGGLE, lastCommand())
        assertFalse(closed)
        press(KeyEvent.KEYCODE_SPACE)
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { closed }
    }
}
