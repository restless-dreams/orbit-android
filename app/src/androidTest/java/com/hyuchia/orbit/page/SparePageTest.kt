package com.hyuchia.orbit.page

import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.CapturesFailures
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.OnDevice.context
import com.hyuchia.orbit.OnDevice.eventually
import com.hyuchia.orbit.OnDevice.onPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File

/**
 * The spare page on the phone's own WebView, after a map replaced another: the page the replaced map showed, hidden
 * once out of its window, is let go, and the spare left is one the page itself sees as showing. A page that was in a window is hidden once it's out
 * of it, and Chromium freezes a page hidden for five minutes, so the work no screen shows (Home's thumbnails, the
 * assistant's map tools) would wait on it until it was let go as stuck; a page never in one shows to itself, off
 * screen, for good.
 */
@RunWith(AndroidJUnit4::class)
class SparePageTest {
    @get:Rule
    val captures = CapturesFailures()

    /** A test that waits for something that never comes fails, rather than holding up the rest. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(300)

    /** What the page says about whether it shows, as Chromium has it: `"visible"` or `"hidden"`. */
    private fun visibility(page: OrbitPage): String = onPage(page.webView, "document.visibilityState")

    @Test
    fun aMapsPageGivenBackAsAnotherMapReplacesItIsLetGoAndTheSpareLeftShowsToItself() {
        val pool = PagePool(context, File(context.cacheDir, "spare-page-test"))
        lateinit var shown: OrbitPage
        lateinit var next: OrbitPage

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // A map's screen shows the page, behind Orbit's own screen here: in a window that shows.
            scenario.onActivity { activity ->
                shown = pool.take()
                shown.attach(activity)
                activity.findViewById<ViewGroup>(android.R.id.content).addView(shown.webView, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }

            eventually("the screen's page to show") { visibility(shown) == "\"visible\"" }

            // Out of its window, the page is hidden, on this WebView as on Chromium's own: what makes it no spare.
            scenario.onActivity { shown.detach() }
            eventually("the page out of its window to be hidden") { visibility(shown) == "\"hidden\"" }

            // Another map replaces it: the new one takes the spare, then this one gives its page back.
            scenario.onActivity {
                next = pool.take()
                pool.give(shown)
            }

            assertFalse(shown.isAlive)

            val spare = runBlocking { pool.work { it } }
            assertNotSame(shown, spare)
            assertNotSame(next, spare)
            assertFalse(spare.wasInWindow)
            eventually("the spare page to see itself showing") { visibility(spare) == "\"visible\"" }
            assertTrue(spare.isAlive)

            // The pool goes as Orbit does out of sight: its spare, and the next one it would make, with it.
            scenario.onActivity {
                next.destroy()
                pool.release()
            }

            assertFalse(spare.isAlive)
        }
    }
}
