package com.hyuchia.orbit.home

import android.app.KeyguardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** How long a test waits for work Orbit does off the main thread: CI runs beside other builds. */
private const val SLOW_WORK = 30_000L

/**
 * Home keeps Orbit's picture out of Recents from the moment a private map's
 * card or search result shows what's in it, as the lock says, not once Home's
 * own state follows, which is made off the main thread and can come late.
 */
@RunWith(AndroidJUnit4::class)
// A phone's size (Pixel 8's), so the maps' cards are on screen.
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class HomeRecentsTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()
    private val privateMaps get() = app.container.privateMaps

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Whether screen readers hear `text`: how many maps a search found is said as it's heard, rather than as it shows. */
    private fun says(text: String): Boolean = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()

    /** Home with a private map called `title`, locked, on a phone with a screen lock. */
    private fun lockedHome(title: String) {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        privateMaps.refreshScreenLock()

        runBlocking {
            app.container.maps.load()
            app.container.maps.add("# $title\n", isPrivate = true)
        }

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false, storageNoteDismissed = true)) {
                OrbitTheme(dark = false) {
                    HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {})
                }
            }
        }

        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Private map") }
        assertFalse(privateMaps.showingNow)
    }

    /** Does `then` while every thread that makes Home's state is busy, so Home's state stays as it was meanwhile. */
    private fun whileHomeStateWaits(then: () -> Unit) {
        val workers = Runtime.getRuntime().availableProcessors()
        val started = CountDownLatch(workers)
        val release = CountDownLatch(1)
        val busy = CoroutineScope(SupervisorJob())

        val blocking = List(workers) {
            busy.launch(Dispatchers.Default) {
                started.countDown()
                release.await()
            }
        }

        assertTrue(started.await(10, TimeUnit.SECONDS))

        try {
            then()
        } finally {
            release.countDown()
            runBlocking { blocking.joinAll() }
            busy.cancel()
        }
    }

    @Test
    fun `a private map's card unlocked keeps Orbit out of Recents as it shows, before Home's state follows`() {
        val title = "Secret journal"
        lockedHome(title)

        whileHomeStateWaits {
            compose.runOnUiThread { privateMaps.lock.unlock() }
            compose.waitUntil(timeoutMillis = SLOW_WORK) { shows(title) }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()

            assertTrue(shows(title))
            assertTrue(privateMaps.showingNow)
        }
    }

    @Test
    fun `a private map found by a search keeps Orbit out of Recents, and locked, it goes with the result`() {
        val title = "Secret journal"
        lockedHome(title)
        compose.runOnUiThread { privateMaps.lock.unlock() }
        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows(title) }

        compose.onNodeWithText("Search your maps").performTextInput("journal")
        compose.waitUntil(timeoutMillis = SLOW_WORK) { says("1 map matches") }
        assertTrue(privateMaps.showingNow)

        whileHomeStateWaits {
            compose.runOnUiThread { privateMaps.lock.lock() }
            compose.waitForIdle()

            assertFalse(shows(title))
            assertFalse(privateMaps.showingNow)
        }
    }
}
