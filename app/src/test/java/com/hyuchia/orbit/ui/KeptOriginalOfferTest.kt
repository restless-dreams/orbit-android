package com.hyuchia.orbit.ui

import android.app.KeyguardManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.KeptOriginal
import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.privacy.PrivateView
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * What a document held before a save over it that couldn't put it back is
 * offered to save somewhere or let go, unless it holds a private map while
 * they're locked: never hidden for good from someone with no private maps.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class KeptOriginalOfferTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private fun summary(id: String, private: Boolean) = MapSummary(id, MapOutline(id, branches = 0, ideas = 0), 0, MapMetadata(isPrivate = private), "", "")

    private fun trashed(private: Boolean) = TrashedMap("old", "Old", deleted = 0, ideas = 0, isPrivate = private, folder = File("old"))

    private fun original(map: String?, private: Boolean) = KeptOriginal(File("kept"), "Map.md", "text/markdown", map, private)

    /** The phone has a screen lock, so private maps lock, as they start. */
    private fun screenLock() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.container.privateMaps.refreshScreenLock()
    }

    /** What a save over "Map.md" couldn't put back, kept as `map`'s, `private` or not. */
    private fun kept(map: String?, private: Boolean): KeptOriginal = runBlocking {
        val kept = app.container.keptCopies
        kept.originalsRead()
        val copy = File(app.cacheDir, "a-copy").apply { writeText("What Map.md held") }
        kept.keepOriginal(copy, "Map.md", "text/markdown", map, private)
    }

    private fun offer() {
        compose.setContent {
            OrbitTheme(dark = false) {
                KeptOriginalOffer()
            }
        }
    }

    private fun offered(): Boolean = compose.onAllNodesWithText("Orbit kept a file it couldn’t put back").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `one that holds a private map isn't offered while they're locked, unless no map is private now`() {
        val locked = PrivateView(locked = true)
        val unlocked = PrivateView(locked = false)
        val maps = listOf(summary("trip", private = false), summary("diary", private = true))

        // Every map's, private ones among them.
        assertFalse(offersKept(original(map = null, private = true), locked, maps, trash = emptyList()))
        assertTrue(offersKept(original(map = null, private = true), unlocked, maps, trash = emptyList()))
        assertTrue(offersKept(original(map = null, private = false), locked, maps, trash = emptyList()))

        // With a screen lock and no private map, private maps stay locked: it's offered all the same.
        assertTrue(offersKept(original(map = null, private = true), locked, listOf(summary("trip", private = false)), trash = emptyList()))

        // Unless a map in the trash is private, which an earlier backup may hold.
        assertFalse(offersKept(original(map = null, private = true), locked, listOf(summary("trip", private = false)), trash = listOf(trashed(private = true))))
        assertTrue(offersKept(original(map = null, private = true), locked, listOf(summary("trip", private = false)), trash = listOf(trashed(private = false))))

        // A map's, as it shows now: made private since, or not private any more.
        assertFalse(offersKept(original(map = "diary", private = false), locked, maps, trash = emptyList()))
        assertTrue(offersKept(original(map = "diary", private = false), PrivateView(locked = true, keptOpen = setOf("diary")), maps, trash = emptyList()))
        assertTrue(offersKept(original(map = "trip", private = true), locked, maps, trash = emptyList()))

        // Its map gone, by whether it was private; while the maps are being read, not yet.
        assertFalse(offersKept(original(map = "gone", private = true), locked, maps, trash = emptyList()))
        assertTrue(offersKept(original(map = "gone", private = false), locked, maps, trash = emptyList()))
        assertFalse(offersKept(original(map = "trip", private = false), locked, null, trash = emptyList()))
    }

    @Test
    fun `a private map's shows once they're unlocked, and Let it go deletes it`() {
        screenLock()

        runBlocking {
            app.container.maps.load()
            app.container.maps.setPrivate(app.container.maps.create("Diary"), true)
        }

        val original = kept(map = null, private = true)
        offer()
        compose.waitForIdle()
        assertFalse(offered())

        app.container.privateMaps.lock.unlock()
        compose.waitUntil(timeoutMillis = 10_000) { offered() }
        compose.onNodeWithText("Saving over “Map.md” didn’t work", substring = true).assertExists()

        compose.onNodeWithText("Let it go").performClick()
        compose.waitUntil(timeoutMillis = 10_000) { !offered() }
        assertEquals(emptyList<KeptOriginal>(), app.container.keptCopies.originalsKept.value)
        assertFalse(original.folder.exists())
    }

    @Test
    fun `a zip of every map shows while they're locked when none is private`() {
        screenLock()
        runBlocking { app.container.maps.load() }
        kept(map = null, private = true)

        offer()

        compose.waitUntil(timeoutMillis = 10_000) { offered() }
    }
}
