package com.hyuchia.orbit.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** How long a test waits for work Orbit does off the main thread, such as deleting a map: CI runs beside other builds. */
private const val SLOW_WORK = 30_000L

/** While Home's + menu is open, screen readers and taps have only it: nothing behind it can be found or pressed. */
@RunWith(AndroidJUnit4::class)
// A phone's size (Pixel 8's), so the maps' cards are on screen.
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class HomeMenuTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun home(settings: AppSettings = AppSettings()) {
        runBlocking { app.container.maps.load() }

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides settings.copy(dynamicColor = false, storageNoteDismissed = true)) {
                OrbitTheme(dark = false) {
                    HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {})
                }
            }
        }

        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Welcome to Orbit") }
    }

    /** Opens the + menu, or closes it, with the + itself. */
    private fun plus() {
        compose.onNodeWithContentDescription("New map").performClick()
        compose.waitForIdle()
    }

    @Test
    fun `a message's Undo is no button while the + menu is open, and is again once it closes`() {
        home()
        compose.onAllNodesWithContentDescription("More options", substring = true)[0].performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Undo") }

        plus()

        compose.onNodeWithText("Blank map").assertIsDisplayed()
        assertFalse(shows("Undo"))
        assertFalse(shows("Deleted"))

        plus()

        compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("Welcome to Orbit") }
    }

    @Test
    fun `a hardware keyboard typing into the search stops as the + menu is tapped open over it`() {
        home()
        val search = compose.onNode(hasSetTextAction())
        search.performClick()
        search.performTextInput("Lis")
        compose.onRoot().performKeyInput { pressKey(Key.B) }
        compose.waitForIdle()
        search.assertIsFocused().assert(hasText("Lisb"))

        // A tap on the +, as the keyboard goes on typing: nothing goes into the search behind the dimmed screen.
        plus()
        compose.onRoot().performKeyInput { pressKey(Key.O) }
        compose.waitForIdle()

        plus()
        search.assertIsNotFocused().assert(hasText("Lisb"))
    }

    @Test
    fun `the + menu clicked open while the search has the focus takes it, its first item focused for the keyboard`() {
        home()
        val search = compose.onNode(hasSetTextAction())
        search.requestFocus()
        compose.onRoot().performKeyInput { pressKey(Key.L) }
        compose.waitForIdle()
        search.assertIsFocused().assert(hasText("l"))

        // With a mouse, not a finger: Android isn't in touch mode, so the menu's items can have the focus.
        compose.onNodeWithContentDescription("New map").performMouseInput { click() }
        compose.waitForIdle()

        compose.onNodeWithText("Open a file").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.O) }
        compose.waitForIdle()

        plus()
        search.assertIsNotFocused().assert(hasText("l"))
    }

    @Test
    fun `the + opened with the keyboard keeps the focus, so the keyboard closes it again`() {
        home()
        val plusButton = compose.onNodeWithContentDescription("New map")
        plusButton.requestFocus()
        plusButton.assertIsFocused()

        plusButton.performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.onNodeWithText("Blank map").assertIsDisplayed()
        plusButton.assertIsFocused()

        plusButton.performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        assertFalse(shows("Blank map"))
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    fun `the assistant beside the maps on a phone on its side is out of reach, and of taps, while the + menu is open`() {
        val connection = Connection("2f9c4a5e-0000-4000-8000-00000000000b", Makers.anthropic.id, "a-model", Makers.anthropic.baseUrls.first())

        runBlocking { app.container.settings.update { it.copy(assistantConnections = listOf(connection), defaultConnection = connection.id) } }
        app.container.homeAssistantOpen.value = true

        try {
            home(AppSettings(assistantConnections = listOf(connection), defaultConnection = connection.id))
            compose.waitUntil(timeoutMillis = SLOW_WORK) { shows("can find") }

            val panel = compose.onAllNodesWithText("can find", substring = true)[0].fetchSemanticsNode().boundsInRoot.center

            plus()

            compose.onNodeWithText("Blank map").assertIsDisplayed()
            assertFalse(shows("can find"))

            plus()

            assertTrue(shows("can find"))

            // A tap on the panel while the menu is open is a tap on what dims: it closes the menu, and reaches nothing in the panel.
            plus()
            compose.onRoot().performTouchInput { click(panel) }
            compose.waitForIdle()

            assertFalse(shows("Blank map"))
            assertTrue(app.container.homeAssistantOpen.value)
        } finally {
            app.container.homeAssistantOpen.value = false
        }
    }
}
