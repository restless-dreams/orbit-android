package com.hyuchia.orbit.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.listAndMapDirective
import com.hyuchia.orbit.rememberListDetailScenes
import com.hyuchia.orbit.roomForTwoPanes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The test tag of Home's list, beside the map. */
private const val LIST = "list"

/** The test tag of the panel beside the map. */
private const val PANEL = "panel"

/** Home's list, in the test's scenes. */
private data object Home

/** A map's screen, in the test's scenes. */
private data object MapOnScreen

/**
 * Orbit's own row, slider and snackbar in the panes of a tablet on its side,
 * shown as the app shows Home's list and a map: in its scenes of a list and a
 * map (`rememberListDetailScenes`), with the room it gives each
 * (`listAndMapDirective`). The list beside the map steps aside while a panel
 * opens beside the map, and comes back as it closes, as each case checks.
 * Orbit's controls are measured frame by frame as the panes move, both ways,
 * lookahead passes included: in the list leaving and coming back, in the
 * panel opening beside the map and going, and over the map.
 *
 * On tablets, Material's ListItem, Slider and Snackbar asked their text or
 * track for alignment lines as they measured in those lookahead passes, which
 * threw and closed the app. Here they pass too, on the Compose these tests
 * run, so the tests show only that Orbit's controls get through the passes:
 * they don't catch Material's coming back. `AppComponentsRule`, which
 * `./gradlew ktlintCheck` runs, is what keeps those out of the panes.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1280dp-h800dp-land-mdpi")
class PaneLookaheadControlsTest {
    @get:Rule
    val compose = createComposeRule()

    /** Whether a panel is open beside the map: the list steps aside for it. */
    private var panelOpen by mutableStateOf(false)

    /** How many times what's measured where (`list`, `panel`, `snackbar`) was measured in a lookahead pass while the panes moved. */
    private val lookaheads = mutableMapOf<String, Int>()

    /** Counts the lookahead passes that measure this as `where`. */
    private fun Modifier.measuredIn(where: String): Modifier = layout { measurable, constraints ->
        if (isLookingAhead) {
            lookaheads[where] = (lookaheads[where] ?: 0) + 1
        }

        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    /**
     * Home's list (`list`) beside the map, and the map's pane, with `panel`
     * beside the map while [panelOpen], and `snackbar` over the map. The map's
     * screen stays in place as the scene changes around it, as the app has it.
     */
    private fun panes(list: @Composable () -> Unit, panel: @Composable () -> Unit, snackbar: String? = null) {
        compose.setContent {
            MaterialTheme {
                val window = LocalWindowInfo.current.containerDpSize
                val directive = listAndMapDirective(currentWindowAdaptiveInfo(), window, mapWantsRoom = panelOpen)

                NavDisplay(
                    backStack = listOf<Any>(Home, MapOnScreen),
                    onBack = {},
                    sceneStrategies = listOf(rememberListDetailScenes(homeOnTop = false, roomForTwo = roomForTwoPanes(window), listFits = true, directive = directive)),
                    transitionSpec = { ContentTransform(EnterTransition.None, ExitTransition.None) },
                    entryProvider = entryProvider {
                        entry<Home>(metadata = ListDetailSceneStrategy.listPane()) {
                            Column(Modifier.measuredIn("list").testTag(LIST)) { list() }
                        }

                        entry<MapOnScreen>(metadata = ListDetailSceneStrategy.detailPane()) {
                            Map(panel, snackbar)
                        }
                    },
                )
            }
        }

        compose.waitForIdle()
    }

    /** The map's pane: the map, the panel beside it while one is open, and the map's snackbars over it, `snackbar` showing. */
    @Composable
    private fun Map(panel: @Composable () -> Unit, snackbar: String?) {
        val snackbars = remember { SnackbarHostState() }

        if (snackbar != null) {
            LaunchedEffect(snackbar) {
                snackbars.showSnackbar(snackbar, actionLabel = "Undo", withDismissAction = true, duration = SnackbarDuration.Indefinite)
            }
        }

        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight())

                if (panelOpen) {
                    Column(Modifier.width(380.dp).fillMaxHeight().measuredIn("panel").testTag(PANEL)) { panel() }
                }
            }

            OrbitSnackbarHost(snackbars, Modifier.measuredIn("snackbar"))
        }
    }

    /** Whether Home's list is on screen beside the map, with room of its own. */
    private fun listShows(): Boolean = compose.onAllNodesWithTag(LIST).fetchSemanticsNodes().any { list -> list.boundsInRoot.width > 0f && list.boundsInRoot.height > 0f }

    /**
     * Opens the panel beside the map and closes it, twice, measuring each
     * frame as the panes move and after, and checking the list steps aside
     * for the panel and comes back after it. Says how many lookahead passes
     * measured each place meanwhile.
     */
    private fun openAndClosePanel(): Map<String, Int> {
        lookaheads.clear()
        compose.mainClock.autoAdvance = false

        for (open in listOf(true, false, true, false)) {
            // On the main thread, and heard at once: the frames below recompose with it.
            compose.runOnUiThread {
                panelOpen = open
                Snapshot.sendApplyNotifications()
            }

            // The panes take well under a second to move: frame by frame through it, and past its end.
            repeat(90) {
                compose.mainClock.advanceTimeByFrame()
            }

            compose.waitForIdle()
            assertEquals("Home's list beside the map, the panel ${if (open) "open" else "closed"}", !open, listShows())
            assertEquals("The panel beside the map", open, compose.onAllNodesWithTag(PANEL).fetchSemanticsNodes().isNotEmpty())
        }

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return lookaheads.toMap()
    }

    @Test
    fun `rows with supporting text, in the list leaving and coming back, and in the panel opening and closing`() {
        val rows = @Composable {
            repeat(4) { index ->
                ListRow(
                    headline = { Text("Trip $index") },
                    overline = { Text("Pinned") },
                    supporting = { Text("12 ideas, a picture, edited today\nand a second line") },
                    leading = { Text("🗺️") },
                    trailing = { Text("›") },
                )
            }
        }

        panes(list = rows, panel = rows)

        val measured = openAndClosePanel()

        assertTrue("Lookahead passes measured the rows in the list and in the panel: $measured", (measured["list"] ?: 0) > 0 && (measured["panel"] ?: 0) > 0)
        // The list is back beside the map, and nothing on the way threw.
        compose.onNodeWithText("Trip 0").assertExists()
    }

    @Test
    fun `sliders, in the list leaving and coming back, and in the panel opening and closing`() {
        var drift by mutableFloatStateOf(0.4f)

        val sliders = @Composable {
            Text("Style")
            OrbitSlider(value = drift, onValueChange = { drift = it }, label = "Drift", valueDescription = "One turn every 47 seconds")
            OrbitSlider(value = 0.7f, onValueChange = {}, look = SliderLook.Gradient(listOf(Color.Red, Color.Green, Color.Blue), Color.Green), label = "Hue")
            OrbitSlider(value = 0f, onValueChange = {}, enabled = false, label = "Where the sound is")
        }

        panes(list = sliders, panel = sliders)

        val measured = openAndClosePanel()

        assertTrue("Lookahead passes measured the sliders in the list and in the panel: $measured", (measured["list"] ?: 0) > 0 && (measured["panel"] ?: 0) > 0)
        compose.onNodeWithText("Style").assertExists()
    }

    @Test
    fun `a snackbar with Undo, over the map as a panel opens beside it and closes`() {
        // As removing an idea with ideas under it leaves one, then the outline opens beside the map.
        panes(list = { Text("Trip") }, panel = { Text("Outline") }, snackbar = "Removed Food and the 3 ideas under it")
        compose.onNodeWithText("Undo").assertExists()

        val measured = openAndClosePanel()

        assertTrue("Lookahead passes measured the snackbar: $measured", (measured["snackbar"] ?: 0) > 0)
        compose.onNodeWithText("Undo").assertExists()
    }
}
