package com.hyuchia.orbit.map

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The toolbar's menu (⋮), with the buttons there's no room for in the
 * toolbar: screen readers find it and each button in it by name, in the
 * toolbar's order, with their keys beside them once a keyboard is connected.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-port-mdpi")
class ToolbarMenuTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the buttons waiting in the menu are there by name, in the toolbar's order, and each does what its button does`() {
        var done = ""
        val buttons = listOf(
            WaitingButton(Icons.AutoMirrored.Outlined.FormatListBulleted, "Outline", MapKeys.Outline, { done = "outline" }),
            WaitingButton(Icons.Outlined.Hub, "Show the whole map", MapKeys.WholeMap, { done = "whole map" }),
            WaitingButton(Icons.Outlined.Edit, "Edit Teotihuacan", MapKeys.Edit, { done = "edit" }),
        )

        compose.setContent { OrbitTheme(dark = false) { ToolbarMenu(buttons) } }

        compose.onNodeWithContentDescription("More tools").performClick()
        val outline = compose.onNodeWithText("Outline").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val wholeMap = compose.onNodeWithText("Show the whole map").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val edit = compose.onNodeWithText("Edit Teotihuacan").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(outline.top < wholeMap.top && wholeMap.top < edit.top)

        // Without a keyboard, no keys.
        compose.onNodeWithText("Ctrl+2").assertDoesNotExist()

        compose.onNodeWithText("Show the whole map").performClick()
        assertEquals("whole map", done)
        compose.onNodeWithText("Outline").assertDoesNotExist()
    }

    // The menu opens in a popup, which takes the window's own configuration,
    // so the keyboard has to be the device's rather than one provided around it.
    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi-keysexposed-qwerty")
    fun `with a keyboard connected, each button in the menu shows the keys that do the same`() {
        compose.setContent {
            OrbitTheme(dark = false) {
                ToolbarMenu(listOf(WaitingButton(Icons.Outlined.Hub, "Show the whole map", MapKeys.WholeMap, {})))
            }
        }

        compose.onNodeWithContentDescription("More tools").performClick()
        compose.onNodeWithText("Ctrl+2").assertIsDisplayed()
    }

    @Test
    fun `a question of the assistant's waiting shows on the menu's button while its sparkle waits in the menu`() {
        var asked = false
        val assistant = WaitingButton(Icons.Outlined.AutoAwesome, "Ask the assistant: it has a question for you", MapKeys.Assistant, { asked = true }, dot = true)

        compose.setContent { OrbitTheme(dark = false) { ToolbarMenu(listOf(assistant), asking = true) } }

        compose.onNodeWithContentDescription("More tools: the assistant has a question for you").performClick()
        compose.onNodeWithText("Ask the assistant: it has a question for you").performClick()
        assertTrue(asked)
    }
}
