package com.hyuchia.orbit.capture

import android.app.KeyguardManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * A quick capture draft for a private map stays its map's, under its lock while private maps are locked, whatever
 * happens to that map meanwhile, and what went wrong adding to a private map never shows once another is chosen or
 * it locks.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class CapturePrivateDraftTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a locked private map deleted under its draft leaves the draft under its lock, and a public map chosen can't take it`() {
        val (journal, _) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use { sheet ->
            typeDraft()

            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitUntil(timeoutMillis = 5_000) { shows(KEPT) }

            // Gone from another device's sync, say, while it's locked: the draft stays under its lock.
            runBlocking { app.container.maps.delete(journal) }
            compose.waitForIdle()
            assertFalse(shows(DRAFT))
            assertTrue(shows(KEPT))

            compose.onNodeWithText("Map").performClick()
            compose.onNodeWithText("Groceries").performClick()
            compose.waitForIdle()
            assertFalse(shows(DRAFT))
            compose.onNodeWithText("Add").assertIsNotEnabled()

            // Made again from its saved state, as after Android stopped Orbit: still under its lock, the map it's for
            // kept with the draft.
            sheet.recreate()
            compose.waitUntil(timeoutMillis = 20_000) { shows(KEPT) }
            assertFalse(shows(DRAFT))
            compose.onNodeWithText("Add").assertIsNotEnabled()

            // Unlocked, it's back, with no map chosen for it: its own is gone, and Groceries was chosen while it was locked.
            compose.runOnUiThread { app.container.privateMaps.lock.unlock() }
            compose.waitUntil(timeoutMillis = 5_000) { shows(DRAFT) }
            assertFalse(shows("Groceries"))
            compose.onNodeWithText("Add").assertIsNotEnabled()
        }
    }

    @Test
    fun `a public map chosen over a locked private map's draft isn't the one it's aimed at once they're unlocked`() {
        val (journal, _) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use {
            typeDraft()
            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitUntil(timeoutMillis = 5_000) { shows(KEPT) }

            // Whoever holds the phone chooses Groceries over it.
            compose.onNodeWithText("Map").performClick()
            compose.onNodeWithText("Groceries").performClick()
            compose.waitUntil(timeoutMillis = 5_000) { shows("Groceries") }

            // The owner unlocks: the draft is aimed at its own map again.
            compose.runOnUiThread { app.container.privateMaps.lock.unlock() }
            compose.waitUntil(timeoutMillis = 5_000) { shows(DRAFT) && shows("Secret journal") }
            assertFalse(shows("Groceries"))
        }
    }

    @Test
    fun `a widget's + aiming a private map's draft at another map while unlocked keeps its aim as the phone turns`() {
        val (journal, groceries) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use { sheet ->
            typeDraft()

            // Groceries' widget +, while private maps are unlocked: Groceries is chosen, named above the draft.
            sheet.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, captureIntent(app, groceries)) }
            compose.waitUntil(timeoutMillis = 5_000) { shows("Groceries") }
            assertFalse(shows("Secret journal"))

            // The phone turns: still Groceries, with the draft.
            sheet.recreate()
            compose.waitUntil(timeoutMillis = 20_000) { shows(DRAFT) }
            assertTrue(shows("Groceries"))
            assertFalse(shows("Secret journal"))
        }
    }

    @Test
    fun `a private map deleted under its draft while unlocked chooses no other map, and the draft locks with private maps`() {
        val (journal, _) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use {
            typeDraft()

            runBlocking { app.container.maps.delete(journal) }
            compose.waitForIdle()
            assertTrue(shows(DRAFT))
            assertFalse(shows("Groceries"))
            compose.onNodeWithText("Add").assertIsNotEnabled()

            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitUntil(timeoutMillis = 5_000) { shows(KEPT) }
            assertFalse(shows(DRAFT))
        }
    }

    @Test
    fun `what went wrong adding to a private map goes as another map is chosen, and stays gone as it locks`() {
        val (journal, _) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use {
            typeDraft()
            assertTrue(File(app.container.maps.folder(journal), "map.md").delete())
            compose.onNodeWithText("Add").performClick()
            compose.waitUntil(timeoutMillis = 20_000) { shows(FAILED_JOURNAL) }

            compose.onNodeWithText("Map").performClick()
            compose.onNodeWithText("Groceries").performClick()
            compose.waitForIdle()
            assertFalse(shows(FAILED_JOURNAL))

            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitForIdle()
            assertFalse(shows(FAILED_JOURNAL))
        }
    }

    @Test
    fun `what went wrong adding to a private map goes as it locks, and what went wrong with a public one stays`() {
        val (journal, groceries) = journalAndGroceries()
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, journal)).use {
            typeDraft()
            assertTrue(File(app.container.maps.folder(journal), "map.md").delete())
            compose.onNodeWithText("Add").performClick()
            compose.waitUntil(timeoutMillis = 20_000) { shows(FAILED_JOURNAL) }

            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitForIdle()
            assertFalse(shows(FAILED_JOURNAL))
        }

        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        ActivityScenario.launch<CaptureActivity>(captureIntent(app, groceries)).use {
            typeDraft()
            assertTrue(File(app.container.maps.folder(groceries), "map.md").delete())
            compose.onNodeWithText("Add").performClick()
            compose.waitUntil(timeoutMillis = 20_000) { shows(FAILED_GROCERIES) }

            compose.runOnUiThread { app.container.privateMaps.lock.lock() }
            compose.waitForIdle()
            assertTrue(shows(FAILED_GROCERIES))
        }
    }

    @Test
    fun `the private map a draft is for stays the one while private maps are locked, and only its unlocked owner moves it`() {
        val locked = PrivateView(locked = true)
        val unlocked = PrivateView(locked = false)

        // Typed for it: it's the one.
        assertEquals("journal", privateDraftFor(null, DRAFT, "journal", targetIsPrivate = true, privacy = unlocked))

        // Locked, another map chosen, or the map gone: still the one.
        assertEquals("journal", privateDraftFor("journal", DRAFT, "groceries", targetIsPrivate = false, privacy = locked))
        assertEquals("journal", privateDraftFor("journal", DRAFT, null, targetIsPrivate = false, privacy = locked))
        assertEquals("journal", privateDraftFor("journal", DRAFT, "journal", targetIsPrivate = false, privacy = unlocked))

        // Unlocked, it stays the one while a map that isn't private is chosen: only the owner's choosing one makes the
        // draft that map's (the sheet forgets it then). Emptied, it's no map's.
        assertEquals("journal", privateDraftFor("journal", DRAFT, "groceries", targetIsPrivate = false, privacy = unlocked))
        assertNull(privateDraftFor("journal", " ", "journal", targetIsPrivate = true, privacy = locked))

        // One made private while the others were locked stays open, so a draft for it can move, until they lock again.
        val keptOpen = PrivateView(locked = true, keptOpen = setOf("notes"))
        assertEquals("journal", privateDraftFor("notes", DRAFT, "journal", targetIsPrivate = true, privacy = keptOpen))
    }

    /** Types the draft into the sheet, once it's up. */
    private fun typeDraft() {
        compose.waitUntil(timeoutMillis = 20_000) { shows("Your idea") }
        compose.onNodeWithText("Your idea").performTextInput(DRAFT)
        compose.waitUntil(timeoutMillis = 5_000) { shows(DRAFT) }
    }

    /** A private map, "Secret journal", and "Groceries", on a phone with a screen lock: their ids. */
    private fun journalAndGroceries(): Pair<String, String> {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.container.privateMaps.refreshScreenLock()

        return runBlocking {
            app.container.maps.load()
            val journal = app.container.maps.create("Secret journal")
            app.container.maps.setPrivate(journal, true)
            journal to app.container.maps.create("Groceries")
        }
    }

    private companion object {
        const val DRAFT = "A private draft that must stay locked"
        const val KEPT = "Your ideas for it are kept here"
        const val FAILED_JOURNAL = "Orbit couldn't add to Secret journal"
        const val FAILED_GROCERIES = "Orbit couldn't add to Groceries"
    }
}
