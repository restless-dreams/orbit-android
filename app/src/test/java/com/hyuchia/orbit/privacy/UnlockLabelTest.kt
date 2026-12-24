package com.hyuchia.orbit.privacy

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.R
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A private map's Unlock, in the narrowest window Android gives Orbit (a third of a phone) with the text twice its
 * size, in each language: none of its word is lost, in a tall window or a short one.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = OrbitApplication::class)
class UnlockLabelTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertUnlockWhole() {
        val unlock = ApplicationProvider.getApplicationContext<OrbitApplication>().getString(R.string.private_unlock)

        compose.setContent {
            val density = LocalDensity.current

            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                OrbitTheme(dark = false) { PrivateMapCover(onBack = {}, ask = false) }
            }
        }

        compose.waitForIdle()
        val label = compose.onNodeWithText(unlock, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val layout = layouts.single()

        assertFalse("$unlock runs past its height", layout.didOverflowHeight)

        // Each line within the room the button gives its words (centered, a line can sit past the words' own width).
        val room = layout.layoutInput.constraints.maxWidth

        for (line in 0 until layout.lineCount) {
            assertTrue("$unlock's line $line runs past its room, $room", layout.getLineRight(line) - layout.getLineLeft(line) <= room + 0.5f)
        }

        val button = compose.onNodeWithText(unlock).fetchSemanticsNode().boundsInRoot
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val words = label.boundsInRoot

        assertTrue("$unlock at $words is outside its button at $button", words.left >= button.left && words.right <= button.right && words.top >= button.top && words.bottom <= button.bottom)
        assertTrue("The button at $button is outside the window at $window", button.left >= window.left && button.right <= window.right)
    }

    @Test
    @Config(qualifiers = "en-w220dp-h640dp-mdpi")
    fun `in English`() = assertUnlockWhole()

    @Test
    @Config(qualifiers = "es-w220dp-h640dp-mdpi")
    fun `in Spanish`() = assertUnlockWhole()

    @Test
    @Config(qualifiers = "pt-rBR-w220dp-h640dp-mdpi")
    fun `in Brazilian Portuguese`() = assertUnlockWhole()

    @Test
    @Config(qualifiers = "pt-rBR-w220dp-h400dp-mdpi")
    fun `in Brazilian Portuguese, in a short window`() = assertUnlockWhole()
}
