package com.hyuchia.orbit.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A deep map's outline: each level indents its rows a step only as far as
 * leaves their names a column to read in, on a phone's narrowest sheet and
 * beside the map, and deeper rows say their level instead.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS")
// Text measured as it is drawn, so a name's width is its column's.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutlineDepthTest {
    @get:Rule
    val compose = createComposeRule()

    /** A chain of ideas forty levels deep, each with a name long enough to fill its row's two lines. */
    private val ui = MapUi(
        map = MapState(
            "Down",
            listOf(MapNode("level-0", "Down", childCount = 1)) +
                (1..DEEPEST).map { depth ->
                    MapNode("level-$depth", name(depth), parentId = "level-${depth - 1}", depth = depth, childCount = if (depth < DEEPEST) 1 else 0)
                },
        ),
    )

    private val actions = OutlineActions(onDismiss = {}, onFocus = {}, onEdit = {}, onCheck = { _, _ -> }, onDragOut = { _, _ -> false })

    private fun name(depth: Int): String = "Level $depth idea, with a name long enough to wrap"

    /** The width of the name of the idea `depth` levels deep, once it's scrolled into view, and of the window it's in. */
    private fun nameWidth(depth: Int): Pair<Float, Float> {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(depth)
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(hasText(name(depth)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        val name = compose.onNode(hasText(name(depth)), useUnmergedTree = true).getBoundsInRoot()
        val window = compose.onNode(hasScrollToIndexAction()).getBoundsInRoot()
        assertTrue("The name of level $depth starts in the list ($name in $window)", name.left >= window.left)
        assertTrue("The name of level $depth ends in the list ($name in $window)", name.right <= window.right)
        return (name.right - name.left).value to (window.right - window.left).value
    }

    private fun assertReadable(depth: Int, least: Float = 120f) {
        val (width, _) = nameWidth(depth)
        assertTrue("The name of level $depth has a column to read in: $width dp", width >= least)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `deep rows keep their names readable on a phone's narrowest sheet`() {
        compose.setContent { OrbitTheme(dark = false) { Box { OutlinePanel(ui, sheet = true, MapOutline(), actions) } } }
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(hasText(name(1)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        listOf(1, 2, 20, 30, DEEPEST).forEach(::assertReadable)
        // Indented as far as it goes, a deeper row says its level.
        compose.onNodeWithContentDescription("Level $DEEPEST", useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "w900dp-h640dp")
    fun `deep rows keep their names readable beside the map`() {
        compose.setContent { OrbitTheme(dark = false) { Row { Box(Modifier.width(SidePanelWidth)) { OutlinePanel(ui, sheet = false, MapOutline(), actions) } } } }
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(hasText(name(1)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        listOf(1, 6, 20, 30, DEEPEST).forEach(::assertReadable)
        compose.onNodeWithContentDescription("Level $DEEPEST", useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "w900dp-h640dp")
    fun `deep rows keep a wider column for twice as large text`() {
        compose.setContent {
            val density = LocalDensity.current

            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                OrbitTheme(dark = false) { Row { Box(Modifier.width(SidePanelWidth)) { OutlinePanel(ui, sheet = false, MapOutline(), actions) } } }
            }
        }

        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(hasText(name(1)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        listOf(1, 20, DEEPEST).forEach { assertReadable(it, least = 180f) }
    }

    @Test
    fun `the outline indents as many levels as leave a name its column`() {
        assertEquals(2, outlineLevels(320.dp))
        assertEquals(6, outlineLevels(SidePanelWidth))
        // However narrow, its first levels still show.
        assertEquals(2, outlineLevels(200.dp))
        // Larger text keeps a wider column for names: a tablet's 600 dp sheet indents 18 levels, 15 at 1.5 times the text.
        assertEquals(18, outlineLevels(600.dp))
        assertEquals(15, outlineLevels(600.dp, fontScale = 1.5f))
        assertEquals(2, outlineLevels(SidePanelWidth, fontScale = 2f))
    }

    private companion object {
        const val DEEPEST = 40
    }
}
