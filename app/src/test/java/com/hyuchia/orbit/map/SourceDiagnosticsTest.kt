package com.hyuchia.orbit.map

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.page.Diagnostic
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What Orbit noticed in a map's text, above the source: the row that shows it and each of its lines are easy to tap,
 * and screen readers hear whether they're shown, and can show and hide them.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class SourceDiagnosticsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun said(state: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    private fun can(action: SemanticsPropertyKey<*>) = SemanticsMatcher.keyIsDefined(action)

    private fun cannot(action: SemanticsPropertyKey<*>) = SemanticsMatcher.keyNotDefined(action)

    @Test
    fun `the notes' row and each note are 48 dp tall, and screen readers hear and change whether they're shown`() {
        val lines = mutableListOf<Int>()

        compose.setContent {
            OrbitTheme(dark = false) {
                Diagnostics(listOf(Diagnostic("A list item without a dash", line = 3), Diagnostic("A heading deeper than six", line = 9)), onLine = { lines += it })
            }
        }

        val row = compose.onNode(hasText("2 notes from Orbit") and hasClickAction())
        row.assertHeightIsAtLeast(48.dp)
        row.assert(said("Closed")).assert(can(SemanticsActions.Expand)).assert(cannot(SemanticsActions.Collapse))
        assertFalse(shows("A list item without a dash"))

        // Shown as a screen reader asks.
        row.performSemanticsAction(SemanticsActions.Expand)
        compose.waitForIdle()
        row.assert(said("Open")).assert(can(SemanticsActions.Collapse)).assert(cannot(SemanticsActions.Expand))
        assertTrue(shows("Hide"))

        // Each note is a 48 dp target that goes to its line.
        val note = compose.onNode(hasText("A list item without a dash", substring = true) and hasClickAction())
        note.assertHeightIsAtLeast(48.dp)
        compose.onNode(hasText("A heading deeper than six", substring = true) and hasClickAction()).assertHeightIsAtLeast(48.dp)
        note.performClick()
        assertEquals(listOf(3), lines)

        // Hidden again, with a tap on the row.
        row.performClick()
        compose.waitForIdle()
        row.assert(said("Closed")).assert(can(SemanticsActions.Expand))
        assertFalse(shows("A list item without a dash"))
    }

    @Test
    fun `with nothing to show, the row says so, still 48 dp tall, and is neither shown nor hidden`() {
        compose.setContent {
            OrbitTheme(dark = false) {
                Diagnostics(emptyList(), onLine = {})
            }
        }

        compose.onNodeWithText("Orbit reads it all")
            .assertHeightIsAtLeast(48.dp)
            .assert(cannot(SemanticsProperties.StateDescription))
            .assert(cannot(SemanticsActions.Expand))
            .assert(cannot(SemanticsActions.Collapse))
    }
}
