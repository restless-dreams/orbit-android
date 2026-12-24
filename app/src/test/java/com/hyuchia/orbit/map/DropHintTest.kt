package com.hyuchia.orbit.map

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.DeserializationStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** An idea's name long enough that the pill is as wide as it gets. */
private const val LONG_NAME = "Everything to pack for the long weekend in Lisbon and Porto"

/**
 * What the pill over the map says while something is dragged onto it, and where it stands: only an idea of this map,
 * dragged out and back, promises Move, as only it moves once it's let go; and the pill keeps clear of the toolbar, the
 * rail and the small player, on phones and tablets both ways up, wherever the finger is.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class)
class DropHintTest {
    @get:Rule
    val compose = createComposeRule()

    private val root: File = Files.createTempDirectory("orbit-drop-hint").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val map = MapState("Trip", listOf(MapNode("trip", "Trip", childCount = 1), MapNode("target", LONG_NAME, parentId = "trip")), path = listOf("trip"))
    private val ui = MapUi(ready = true, map = map)

    /** Drops on map `mapId`, whose page says nothing back: the hint is all these tests look at. */
    private fun drops(mapId: String) = MapDrops(
        scope = scope,
        mapId = mapId,
        maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, FileWords(Locale.US)),
        importer = { error("No map is let go here") },
        words = FileWords(Locale.US),
        ui = MutableStateFlow(ui),
        locked = MutableStateFlow(false),
        page = { SilentPage },
        change = { _, _, _ -> true },
        tell = {},
    )

    private object SilentPage : MapPage {
        override var listener: ((MapMessage) -> Unit)? = null
        override var incognito = false

        override fun send(command: MapCommand) = Unit

        override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T = error("Nothing is let go here")

        override suspend fun drawn() = Unit
    }

    @After
    fun cleanUp() {
        scope.cancel()
        root.deleteRecursively()
    }

    /** What the hint offers as a drag described as `description`, with `localState`, comes over the map: null when it doesn't take it. */
    private fun offered(drops: MapDrops, description: ClipDescription, localState: Any? = null): DropOffer? {
        if (!drops.accepts(description, localState)) {
            return null
        }

        drops.entered()
        return drops.hint.value?.offer
    }

    private fun dragged(mapId: String): ClipData = ideaDragClip(mapId, map.nodes, "target", LONG_NAME)

    @Test
    fun `only an idea of this map promises Move, and only it moves as it's let go`() {
        // Dragged from this map's outline, whose sheet is a window of its own: no local state, only what the drag holds.
        val own = dragged("trip-map")
        assertEquals(DropOffer.Move, offered(drops("trip-map"), own.description))
        assertEquals(OutgoingIdea("trip-map", "target"), outgoingIdea(own))

        // From this map's page, with its local state: Move too.
        assertEquals(DropOffer.Move, offered(drops("trip-map"), own.description, OutgoingIdea("trip-map", "target")))

        // An idea of another map, in another window: it lands as its outline's text, so it says Add, not Move.
        val other = dragged("other-map")
        assertEquals(DropOffer.Ideas, offered(drops("trip-map"), other.description))
        assertEquals(DropOffer.Ideas, offered(drops("trip-map"), other.description, OutgoingIdea("other-map", "target")))
        assertNotNull(outgoingIdea(other))
        assertFalse(outgoingIdea(other)?.mapId == "trip-map")

        // Another app's drag that says it's one of Orbit's ideas, as any app can: text, which it is as it lands.
        val forged = ClipDescription("Target", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)).apply {
            extras = PersistableBundle().apply { putBoolean("com.hyuchia.orbit.idea", true) }
        }

        assertEquals(DropOffer.Ideas, offered(drops("trip-map"), forged))
        assertNull(outgoingIdea(ClipData(forged, ClipData.Item("- Target"))))

        // And one that copies what an idea of this map says of its map, from another run of Orbit: text.
        val copied = ClipDescription(own.description).apply {
            extras = PersistableBundle().apply {
                putBoolean("com.hyuchia.orbit.idea", true)
                putString("com.hyuchia.orbit.idea.map", "0".repeat(64))
            }
        }

        assertEquals(DropOffer.Ideas, offered(drops("trip-map"), copied))
        assertFalse(isIdeaOf(copied, "trip-map"))
    }

    /**
     * Shows the pill as MapScreen does, in a map with `room` taken at its sides by the toolbar, the rail or the small
     * player (`blocked`, in dp from the map's top left), with the finger low and then high: it never meets them.
     */
    private fun staysClear(left: Dp, top: Dp, right: Dp, bottom: Dp, blocked: List<Rect>) {
        val drops = drops("trip-map")

        compose.setContent {
            OrbitTheme(dark = false) {
                Box(Modifier.fillMaxSize()) {
                    DropFeedback(drops, ui, top = top, insets = MapInsets(left = left.value, right = right.value, bottom = bottom.value))
                }
            }
        }

        assertEquals(DropOffer.Ideas, offered(drops, ClipDescription("Trip", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))))
        drops.targeted("target")
        val height = compose.onRoot().fetchSemanticsNode().boundsInRoot.height / compose.density.density

        for (y in listOf(height * 0.9f, height * 0.1f)) {
            drops.moved(100f, y, height)
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()

            val pill = compose.onNodeWithText("Add to", substring = true).fetchSemanticsNode().boundsInRoot
            val pillDp = Rect(pill.left / compose.density.density, pill.top / compose.density.density, pill.right / compose.density.density, pill.bottom / compose.density.density)

            blocked.forEach { taken ->
                assertFalse("The pill at $pillDp meets $taken", pillDp.overlaps(taken))
            }

            assertTrue(pillDp.width > 0f)
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-mdpi")
    fun `on a phone held upright the pill stays above the toolbar`() {
        // The toolbar, 64 dp tall, 16 dp over the navigation bar's 24: the map's views keep 16 dp more clear of it.
        staysClear(0.dp, 16.dp, 0.dp, 120.dp, listOf(Rect(16f, 891f - 104f, 395f, 891f - 24f)))
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    fun `on a phone on its side the pill stays clear of the rail and the small player`() {
        // The rail at the right, 72 dp wide past the navigation bar's 48; the small player at the left, 320 dp wide.
        staysClear(336.dp, 0.dp, 152.dp, 0.dp, listOf(Rect(891f - 136f, 40f, 891f - 48f, 371f), Rect(0f, 200f, 336f, 395f)))
    }

    @Test
    @Config(qualifiers = "w600dp-h440dp-land-mdpi")
    fun `in a short, narrow window the pill shrinks beside the rail rather than going under it`() {
        staysClear(0.dp, 0.dp, 152.dp, 0.dp, listOf(Rect(600f - 136f, 40f, 600f - 48f, 400f)))
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun `on a tablet held upright the pill stays above the toolbar`() {
        staysClear(0.dp, 16.dp, 0.dp, 120.dp, listOf(Rect(200f, 1280f - 104f, 600f, 1280f - 24f)))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun `on a tablet on its side the pill stays above the toolbar and the small player`() {
        // The small player over the toolbar, 72 dp tall with its gap.
        staysClear(0.dp, 16.dp, 0.dp, 192.dp, listOf(Rect(400f, 800f - 104f, 880f, 800f - 24f), Rect(16f, 800f - 176f, 1264f, 800f - 112f)))
    }
}
