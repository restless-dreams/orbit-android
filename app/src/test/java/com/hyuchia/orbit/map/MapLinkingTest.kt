package com.hyuchia.orbit.map

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.AnchoredIdea
import com.hyuchia.orbit.data.LinkResult
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.LockedCover
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.data.MapLinkEditor
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.EditedMap
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random

/**
 * What a map's screen does with links between maps: where following one
 * goes, or why it stays; making one, with Undo, or why not; and copying a
 * link to an idea. The maps are real, in a folder of the test's own, and
 * the app's index finds where links lead; the page's part is the test's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapLinkingTest {
    private val files: File = Files.createTempDirectory("orbit-linking").toFile()
    private val words = FileWords(Locale.US)
    private val view = MutableStateFlow(PrivateView(locked = false))

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    /**
     * The spare page's edit: these maps have their ids and anchors already, so it hands the text back, or refuses an
     * idea that isn't named as it was at its place, as the page does. Nothing here needs anchors kept.
     */
    private val editor = object : MapLinkEditor {
        override suspend fun link(markdown: String, edit: LinkEdit): EditedMap {
            val place = edit.path?.let { path -> MapText.places(markdown).firstOrNull { it.path == path } }

            if (edit.path != null && (place == null || place.name != edit.name)) {
                return EditedMap(refused = "idea")
            }

            // The id the map has after the edit: its own, unless it has none or the one it was read with is replaced.
            val here = MapOrbitId.read(markdown)
            val orbitId = if (here == null || here == edit.replacing) edit.orbitId ?: here else here
            return EditedMap(markdown = orbitId?.let { MapOrbitId.write(markdown, it) } ?: markdown, anchor = place?.anchor, orbitId = orbitId)
        }

        override suspend fun keep(markdown: String, from: List<String>): String? = null
    }

    /** The maps' clock: each map is made a moment after the one before, as copies are made after what they copy. */
    private var now = 1_000_000_000_000L

    /** What the screen was told, in order. */
    private val said = mutableListOf<MapEvent>()

    /** The ideas the screen flew to. */
    private val flown = mutableListOf<String>()

    /** The changes the screen made to its own ideas, and whether each one lands. */
    private val changed = mutableListOf<Pair<String, Map<String, JsonElement?>>>()

    private var lands = true

    /** What was copied, as label and text, and whether the clipboard takes it. */
    private val copied = mutableListOf<Pair<String, String>>()

    private var copies = true

    /** What the screen's page answers a link to this map, or to its idea, and how often private maps locked meanwhile. */
    private var here: LinkResult = LinkResult.Linked(MapLink("w0w0w0w0w0", "a1b2c3"))

    private var lockedMeanwhile = false

    /** The idea the screen's page finds for a fragment. */
    private var found: String? = "flights"

    private val ui = MutableStateFlow(
        MapUi(
            ready = true,
            map = MapState(
                "Welcome",
                listOf(MapNode("welcome", "Welcome", icon = "👋", childCount = 1), MapNode("plans", "Plans [and] goals", parentId = "welcome")),
                path = listOf("welcome"),
            ),
        ),
    )

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    private suspend fun maps(): MapRepository = MapRepository(File(files, "maps"), File(files, "trash"), starters, words, clock = { ++now }).also { it.load() }

    private fun TestScope.linking(repository: MapRepository?, mapId: String = "welcome") = MapLinking(
        mapId = mapId,
        links = repository?.let { MapLinks(it, view, editor, words, Random(5)) },
        ui = ui,
        scope = this,
        say = { said += it },
        untitled = { "Untitled" },
        change = { nodeId, changes ->
            changed += nodeId to changes
            lands
        },
        focus = { flown += it },
        findFragment = { found },
        linkHere = { here },
        copy = { label, text ->
            copied += label to text
            copies
        },
        lockedSince = { lockedMeanwhile },
        locks = { 0 },
        restore = { item -> repository?.restore(item) },
        trash = { repository?.trash?.value.orEmpty() },
        summary = { id -> repository?.summary(id) },
        hiding = { hiding },
    )

    /** Whether private maps are hidden now, as while they're locked with Settings hiding them. */
    private var hiding = false

    private val trip = """
        |---
        |orbitId: k7q2m9x4fd
        |---
        |# 🌮 Trip to Oaxaca
        |
        |## Flights <!-- orbit anchor: x3f9k2 -->
        |
        |## Hotels
        |""".trimMargin()

    @Test
    fun `a link to another map opens it in this one's place, at the idea it names`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)
        linking(repository).follow("orbit:k7q2m9x4fd#x3f9k2", "welcome", "Welcome")

        assertEquals(listOf(MapEvent.Follow(tripId, "x3f9k2", "welcome")), said)
    }

    @Test
    fun `a link to the whole map opens it at its center`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)
        linking(repository).follow("orbit:k7q2m9x4fd", "welcome", "Welcome")

        assertEquals(listOf(MapEvent.Follow(tripId, null, "welcome")), said)
    }

    @Test
    fun `a locked private map opens behind its lock, named by nothing`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)
        repository.setPrivate(tripId, true)
        view.value = PrivateView(locked = true)
        val linking = linking(repository)

        assertEquals(LinkTarget.Locked(tripId, null), linking.target("orbit:k7q2m9x4fd#x3f9k2"))
        linking.follow("orbit:k7q2m9x4fd#x3f9k2", "welcome", "Welcome")
        assertEquals(listOf(MapEvent.Follow(tripId, "x3f9k2", "welcome")), said)
    }

    @Test
    fun `a map that isn't here says so by the link's words`() = runTest(UnconfinedTestDispatcher()) {
        linking(maps()).follow("orbit:n0n0n0n0n0#q1q1q1", "welcome", "the budget")

        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_target_not_here, listOf("the budget")))), said)
    }

    @Test
    fun `a map in the trash says so, and Restore brings it back and follows the link`() = runTest {
        val repository = maps()
        val tripId = repository.add(trip)
        repository.delete(tripId)
        linking(repository).follow("orbit:k7q2m9x4fd#x3f9k2", "welcome", "Welcome")

        val offer = said.single() as MapEvent.Offer
        assertEquals(ShownText.Resource(R.string.links_target_in_trash, listOf("🌮 Trip to Oaxaca")), offer.message)
        assertEquals(ShownText.Resource(R.string.common_restore), offer.action)

        said.clear()
        offer.onAction()
        // The map comes back on the disk's own threads.
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (said.isEmpty()) delay(10) } }
        assertTrue(repository.exists(tripId))
        assertEquals(listOf(MapEvent.Follow(tripId, "x3f9k2", "welcome")), said)
    }

    @Test
    fun `a locked private map in the trash is named by its cover alone`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)
        repository.setPrivate(tripId, true)
        repository.setCover(tripId, LockedCover("📓", "Journal"))
        repository.delete(tripId)
        view.value = PrivateView(locked = true)
        linking(repository).follow("orbit:k7q2m9x4fd", "welcome", "Welcome")

        assertEquals(ShownText.Resource(R.string.links_target_in_trash, listOf("📓 Journal")), (said.single() as MapEvent.Offer).message)
    }

    @Test
    fun `while presenting, studying, making a path or showing a version, a link to another map stays, said once`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        repository.add(trip)
        val linking = linking(repository)
        ui.value = ui.value.copy(pathMaking = true)

        linking.follow("orbit:k7q2m9x4fd", "welcome", "Welcome")
        linking.follow("orbit:k7q2m9x4fd", "welcome", "Welcome")

        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_stay_making_path))), said)
    }

    @Test
    fun `a link to this same map flies to its idea, or to its center saying the idea is gone`() = runTest {
        val repository = maps()
        val tripId = repository.add(trip)
        val linking = linking(repository, mapId = tripId)

        linking.follow("orbit:k7q2m9x4fd#x3f9k2", null, "Flights")
        advanceUntilIdle()
        assertEquals(listOf("flights"), flown)
        assertTrue(said.isEmpty())

        found = null
        linking.follow("orbit:k7q2m9x4fd#gone", null, "Gone")
        advanceUntilIdle()
        assertEquals(listOf("flights", "welcome"), flown)
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_idea_gone))), said)
    }

    @Test
    fun `where a link goes is decided by the map, and whether this one can leave`() {
        val found = LinkTarget.Found("trip", "Trip", AnchoredIdea("x3f9k2", listOf(0), "Flights"), "x3f9k2")
        val url = "orbit:k7q2m9x4fd#x3f9k2"

        assertEquals(LinkStep.Opens("trip", "x3f9k2"), linkStep(url, found, "welcome", staying = null))
        assertEquals(LinkStep.InPlace("x3f9k2"), linkStep(url, found, "trip", staying = null))
        // Presenting, a link to the same map flies as an #id link does; studying, nothing flies over the card.
        assertEquals(LinkStep.InPlace("x3f9k2"), linkStep(url, found, "trip", staying = R.string.links_stay_presenting))
        assertEquals(LinkStep.Stays(R.string.links_stay_studying), linkStep(url, found, "trip", staying = R.string.links_stay_studying))
        assertEquals(LinkStep.Stays(R.string.links_stay_presenting), linkStep(url, found, "welcome", staying = R.string.links_stay_presenting))
        assertEquals(LinkStep.Opens("journal", "x3f9k2"), linkStep(url, LinkTarget.Locked("journal", null), "welcome", staying = null))
        assertEquals(LinkStep.InTrash("trip", 5, "Trip", null), linkStep(url, LinkTarget.Trashed("trip", 5, "Trip", null), "welcome", staying = null))
        // Busy, a map in the trash isn't offered back: it couldn't be opened once it was.
        assertEquals(LinkStep.Stays(R.string.links_stay_making_path), linkStep(url, LinkTarget.Trashed("trip", 5, "Trip", null), "welcome", R.string.links_stay_making_path))
        assertEquals(LinkStep.NotHere, linkStep(url, LinkTarget.NotHere, "welcome", staying = null))
        assertEquals(LinkStep.NotHere, linkStep("orbit:", LinkTarget.NotALink, "welcome", staying = null))
    }

    @Test
    fun `what keeps links from leaving is said by what the map is doing`() {
        val map = ui.value

        assertNull(stayingBecause(map))
        assertEquals(R.string.links_stay_presenting, stayingBecause(map.copy(presentation = Presentation(listOf("welcome"), 0, startedAt = 0L))))
        assertEquals(R.string.links_stay_making_path, stayingBecause(map.copy(pathMaking = true)))
        assertEquals(R.string.links_stay_showing_version, stayingBecause(map.copy(history = HistoryUi(showing = 1L))))
    }

    @Test
    fun `an idea linked to another map gets its link with Undo, which leaves the other map as it is`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)
        val made = linking(repository).linkTo("plans", tripId, "🌮 Trip to Oaxaca", listOf(0), "Flights")

        assertEquals(Linking.Made, made)
        assertEquals(listOf("plans" to mapOf<String, JsonElement?>("link" to JsonPrimitive("orbit:k7q2m9x4fd#x3f9k2"))), changed)
        val to = ShownText.Resource(R.string.links_map_and_idea, listOf("🌮 Trip to Oaxaca", "Flights"))
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_linked, listOf("Plans [and] goals", to)), undo = true)), said)
    }

    @Test
    fun `what names a private map that's unlocked says so, and a hidden one is a map that isn't here`() = runTest {
        val repository = maps()
        val tripId = repository.add(trip)
        repository.setPrivate(tripId, true)
        val linking = linking(repository)

        // Unlocked: the screen names it, so it keeps it out of Recents, and the message goes as private maps lock.
        val target = linking.target("orbit:k7q2m9x4fd#x3f9k2")
        assertTrue(linking.namesPrivate(target))
        assertEquals(Linking.Made, linking.linkTo("plans", tripId, "🌮 Trip to Oaxaca", listOf(0), "Flights"))
        assertTrue((said.single() as MapEvent.Snackbar).private)

        // Locked: only its cover, which names nothing.
        view.value = PrivateView(locked = true)
        assertEquals(false, linking.namesPrivate(linking.target("orbit:k7q2m9x4fd#x3f9k2")))

        // Locked and hidden: it isn't here, for the chip, the buttons and following alike.
        hiding = true
        assertEquals(LinkTarget.NotHere, linking.target("orbit:k7q2m9x4fd#x3f9k2"))
        said.clear()
        assertEquals(LinkStep.NotHere, linking.follow("orbit:k7q2m9x4fd#x3f9k2", "welcome", "Flights"))
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_target_not_here, listOf("Flights")))), said)
    }

    @Test
    fun `a private map in the trash, unlocked, is offered back by a message that goes as they lock`() = runTest {
        val repository = maps()
        val tripId = repository.add(trip)
        repository.setPrivate(tripId, true)
        repository.delete(tripId)
        linking(repository).follow("orbit:k7q2m9x4fd", "welcome", "Welcome")

        assertTrue((said.single() as MapEvent.Offer).private)
    }

    @Test
    fun `a link from a copy that shares the map's id gives the copy one of its own, so it leads to the map`() = runTest {
        val repository = maps()
        val original = repository.add(trip)
        val copy = repository.add(trip.replace("Trip to Oaxaca", "Trip to Oaxaca, kept both"))

        assertEquals(Linking.Made, linking(repository, mapId = copy).linkTo("plans", original, "🌮 Trip to Oaxaca", listOf(0), "Flights"))

        // The id leads to the map, made first: it keeps it, with other maps' links to it, and the copy gets one of its own.
        val url = (changed.single().second["link"] as JsonPrimitive).content
        assertEquals("k7q2m9x4fd", MapLink.parse(url)?.orbitId)
        assertNotEquals("k7q2m9x4fd", MapOrbitId.read(repository.read(copy)))
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (linking(repository, mapId = copy).target(url) !is LinkTarget.Found) delay(10) } }
        assertEquals(original, (linking(repository, mapId = copy).target(url) as LinkTarget.Found).mapId)
    }

    @Test
    fun `a map Orbit can't read is refused before anything is written`() = runTest {
        val repository = maps()
        val tripId = repository.add(trip)
        val unreadable = repository.summary(tripId)!!.copy(unreadable = true)
        val linking = MapLinking(
            "welcome", MapLinks(repository, view, editor, words, Random(5)), ui, this, { said += it }, { "Untitled" }, { _, _ -> error("Nothing is linked") }, {}, { null },
            { here }, { _, _ -> true }, { false }, { 0 }, { null }, { emptyList() }, { id -> if (id == tripId) unreadable else null }, { false },
        )

        assertEquals(Linking.NotMade(ShownText.Resource(R.string.links_not_linked_unreadable, listOf("Trip"))), linking.linkTo("plans", tripId, "Trip", null, null))
    }

    @Test
    fun `a link that wasn't made says why, and an idea that changed is picked again`() = runTest(UnconfinedTestDispatcher()) {
        val repository = maps()
        val tripId = repository.add(trip)

        assertEquals(
            Linking.NotMade(ShownText.Resource(R.string.links_not_linked_idea_changed), pickAgain = true),
            linking(repository).linkTo("plans", tripId, "Trip", listOf(0), "Hotels"),
        )

        lands = false
        assertEquals(Linking.NotMade(ShownText.Resource(R.string.links_not_linked_idea_gone)), linking(repository).linkTo("plans", tripId, "Trip", null, null))
        assertEquals(Linking.NotMade(ShownText.Resource(R.string.links_not_linked_idea_gone)), linking(repository).linkTo("gone", tripId, "Trip", null, null))
        assertTrue(said.isEmpty())
    }

    @Test
    fun `every reason a map refuses a link is said in words`() {
        assertNull(notLinkedMessage(LinkResult.Linked(MapLink("k7q2m9x4fd")), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_locked), notLinkedMessage(LinkResult.Locked, "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_newer, listOf("Trip")), notLinkedMessage(LinkResult.NotLinked(MapEditResult.Newer), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_unreadable, listOf("Trip")), notLinkedMessage(LinkResult.NotLinked(MapEditResult.Unreadable), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_refused, listOf("Trip")), notLinkedMessage(LinkResult.NotLinked(MapEditResult.Refused), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_storage), notLinkedMessage(LinkResult.NotLinked(MapEditResult.NotWritten), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_missing, listOf("Trip")), notLinkedMessage(LinkResult.NotLinked(MapEditResult.Missing), "Trip"))
        assertEquals(ShownText.Resource(R.string.links_not_linked_kept_changing, listOf("Trip")), notLinkedMessage(LinkResult.NotLinked(MapEditResult.KeptChanging), "Trip"))
        assertEquals(
            ShownText.Resource(R.string.links_not_linked_page, listOf("Trip", "The page stopped.")),
            notLinkedMessage(LinkResult.NotLinked(MapEditResult.PageFailed("The page stopped.")), "Trip"),
        )
    }

    @Test
    fun `a link to an idea is copied as markdown, its brackets kept as words`() = runTest(UnconfinedTestDispatcher()) {
        linking(null).copyLink("plans")

        assertEquals(listOf("Plans [and] goals" to """[Plans \[and\] goals](orbit:w0w0w0w0w0#a1b2c3)"""), copied)
    }

    @Test
    fun `the center's link is to the whole map, named as it is`() = runTest(UnconfinedTestDispatcher()) {
        var asked: String? = "not asked"
        here = LinkResult.Linked(MapLink("w0w0w0w0w0"))
        MapLinking(
            "welcome", null, ui, this, { said += it }, { "Untitled" }, { _, _ -> true }, {}, { null },
            { idea ->
                asked = idea
                here
            },
            { label, text -> copied.add(label to text) }, { false }, { 0 }, { null }, { emptyList() }, { null }, { false },
        ).copyLink("welcome")

        assertNull(asked)
        assertEquals(listOf("👋 Welcome" to "[👋 Welcome](orbit:w0w0w0w0w0)"), copied)
    }

    @Test
    fun `nothing is copied from a map that locked meanwhile, and a refusal says why`() = runTest(UnconfinedTestDispatcher()) {
        lockedMeanwhile = true
        linking(null).copyLink("plans")
        assertTrue(copied.isEmpty())
        assertTrue(said.isEmpty())

        lockedMeanwhile = false
        here = LinkResult.NotLinked(MapEditResult.Newer)
        linking(null).copyLink("plans")
        assertTrue(copied.isEmpty())
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_not_linked_newer, listOf("Welcome")))), said)
    }

    @Test
    fun `a clip too big for the clipboard says so`() = runTest(UnconfinedTestDispatcher()) {
        copies = false
        linking(null).copyLink("plans")
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.map_too_much_to_copy))), said)
    }

    @Test
    fun `a page that fails the link says why`() = runTest(UnconfinedTestDispatcher()) {
        val failing = MapLinking(
            "welcome", null, ui, this, { said += it }, { "Untitled" }, { _, _ -> true }, {}, { null },
            { throw PageException("The page stopped.") },
            { _, _ -> true }, { false }, { 0 }, { null }, { emptyList() }, { null }, { false },
        )
        failing.copyLink("plans")

        // Why is about this map, named as its top bar names it.
        assertEquals(listOf(MapEvent.Snackbar(ShownText.Resource(R.string.links_not_linked_page, listOf("Welcome", "The page stopped.")))), said)
    }

    @Test
    fun `a cover in words is its emoji and name, and none without either`() {
        assertEquals("📓 Journal", coverName(LockedCover("📓", "Journal")))
        assertEquals("📓", coverName(LockedCover("📓", " ")))
        assertNull(coverName(LockedCover()))
        assertNull(coverName(null))
    }
}
