package com.hyuchia.orbit.home

import android.app.KeyguardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.MapTags
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** How long a test waits for work Orbit does off the main thread: CI runs beside other builds. */
private const val SLOW_WORK = 30_000L

/** A PNG's first bytes: a picture the map's text points at, so sharing it asks how. */
private val PICTURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

/**
 * Home made again by Android, as when it brings Orbit back after stopping
 * it, keeps the dialogs that were open over it, and what was typed in them:
 * a map's tags and how to share it, and taking a tag out of every map.
 * A private map's stay closed while private maps are locked.
 */
@RunWith(AndroidJUnit4::class)
// A phone's size (Pixel 8's), so the maps' cards are on screen.
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class HomeRestoreTest {
    @get:Rule
    val compose = createComposeRule()

    private val restoration = StateRestorationTester(compose)
    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()
    private val privateMaps get() = app.container.privateMaps

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun home(vararg maps: String, private: Boolean = false): List<String> {
        val ids = runBlocking {
            app.container.maps.load()
            maps.map { app.container.maps.add(it, isPrivate = private) }
        }

        restoration.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false, storageNoteDismissed = true)) {
                OrbitTheme(dark = false) {
                    HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {})
                }
            }
        }

        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Welcome to Orbit") }
        return ids
    }

    /** Does what `label` says in the menu of the card of the map called `title`, as screen readers do it. */
    private fun fromMenu(title: String, label: String) {
        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows(title) }
        val card = compose.onNodeWithText(title, substring = true).fetchSemanticsNode()
        val action = card.config[SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnUiThread { action.action() }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows(text) }
    }

    /** The phone has a screen lock, and private maps are unlocked. */
    private fun unlocked() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        privateMaps.refreshScreenLock()
        privateMaps.lock.unlock()
    }

    @Test
    fun `a map's tags sheet, with a tag half typed, is still there once Home is made again`() {
        home(MapTags.write("# Trip\n", listOf("Travel")))
        fromMenu("Trip", "Tags")
        waitFor("New tag")
        compose.onNodeWithText("New tag").performTextInput("Beac")

        restoration.emulateSavedInstanceStateRestore()

        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Beac") }
        assertTrue(shows("New tag"))
    }

    @Test
    fun `Edit tags, asking whether to take a tag out of every map, still asks once Home is made again`() {
        home(MapTags.write("# Trip\n", listOf("Travel")))
        waitFor("Edit tags")
        compose.onNodeWithText("Edit tags").performClick()
        compose.waitUntil(timeoutMillis = SLOW_WORK) { compose.onAllNodesWithContentDescription("Remove “Travel” from every map").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Remove “Travel” from every map").performClick()
        waitFor("Remove “Travel” from 1 map?")

        restoration.emulateSavedInstanceStateRestore()

        waitFor("Remove “Travel” from 1 map?")
        assertTrue(shows("Edit tags"))
    }

    @Test
    fun `a map's share sheet is still there once Home is made again`() {
        val (id) = home("# Trip\n\n- Beach ![](media/beach.png)\n")

        runBlocking {
            app.container.maps.addMediaFile(id, "beach.png") { out ->
                out.write(PICTURE)
                true
            }
        }

        fromMenu("Trip", "Share")
        waitFor("Share “Trip”")

        restoration.emulateSavedInstanceStateRestore()

        waitFor("Share “Trip”")
        assertTrue(shows("Just the text"))
    }

    @Test
    fun `a private map's tags stay closed when Home comes back with private maps locked since, and unlocking doesn't open them`() {
        unlocked()

        runBlocking {
            app.container.maps.load()
            app.container.maps.add(MapTags.write("# Secret journal\n", listOf("Diary")), isPrivate = true)
        }

        // Home, kept as Android keeps a screen it stopped: gone while `shown` is false, its state saved, and made again from it.
        var shown by mutableStateOf(true)

        compose.setContent {
            val saved = rememberSaveableStateHolder()

            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false, storageNoteDismissed = true)) {
                OrbitTheme(dark = false) {
                    if (shown) {
                        saved.SaveableStateProvider("home") {
                            HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {})
                        }
                    }
                }
            }
        }

        fromMenu("Secret journal", "Tags")
        waitFor("New tag")
        compose.onNodeWithText("New tag").performTextInput("Therap")

        // Android stops Orbit while they're unlocked, and they lock while it's away: Home comes back with them locked.
        compose.runOnUiThread { shown = false }
        compose.waitForIdle()
        compose.runOnUiThread { privateMaps.lock.lock() }
        compose.runOnUiThread { shown = true }
        waitFor("Private map")
        compose.waitForIdle()

        assertFalse(shows("New tag"))
        assertFalse(shows("Therap"))

        compose.runOnUiThread { privateMaps.lock.unlock() }
        waitFor("Secret journal")
        compose.waitForIdle()

        assertFalse(shows("New tag"))
        assertFalse(shows("Therap"))
    }
}
