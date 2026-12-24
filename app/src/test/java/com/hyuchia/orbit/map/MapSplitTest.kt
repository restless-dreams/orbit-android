package com.hyuchia.orbit.map

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.assistant.MapToolCatalog
import com.hyuchia.orbit.assistant.MapTools
import com.hyuchia.orbit.assistant.MapToolsOnText
import com.hyuchia.orbit.assistant.ScreenIdea
import com.hyuchia.orbit.assistant.ScreenSplit
import com.hyuchia.orbit.data.AnchoredIdea
import com.hyuchia.orbit.data.Backlink
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.MEDIA_DIRECTORY
import com.hyuchia.orbit.data.MapLinkEditor
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.media.SoundPlayback
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.CheckedMap
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PlannedSplit
import com.hyuchia.orbit.page.SplitMade
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.study.AnswersUnsaved
import com.hyuchia.orbit.study.StudyWrites
import com.hyuchia.orbit.ui.TimeWords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private const val WAIT_MILLISECONDS = 10_000L

/** The map these tests split: Flights, with Outbound under it, and Hotels. */
private const val TRIP_TEXT = "# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n![Gate](media/gate.jpg)\n\n### Outbound <!-- orbit anchor: b5n2k8 -->\n\n## Hotels\n"

/** Another device's version of the trip, as it arrives while the page makes a split. */
private const val LAPTOP_TEXT = TRIP_TEXT + "\n## From the laptop\n"

/** Where the page puts a file on Hotels, as these tests save it: what matters is that the map's text names it. */
private const val FILE_LINE = "files:\n  - media/file-plan.pdf\n"

/** The map once Flights' branch is a map of its own, as the page saves it: the stub keeps its anchor, and leads to the new map. */
private fun splitText(orbitId: String) = "# Trip\n\n## [Flights](orbit:$orbitId) <!-- orbit anchor: x3f9k2 -->\n\n## Hotels\n"

/** The new map, as the page works it out: Flights at its center, with its picture, and Outbound with its anchor. */
private fun branchText(orbitId: String) = "---\norbitId: $orbitId\n---\n\n# Flights\n![Gate](media/gate.jpg)\n\n## Outbound <!-- orbit anchor: b5n2k8 -->\n"

private val TRIP = MapState(
    title = "Trip",
    nodes = listOf(
        MapNode(id = "trip", text = "Trip", childCount = 2),
        MapNode(id = "flights", text = "Flights", parentId = "trip", depth = 1, index = 0, childCount = 1),
        MapNode(id = "outbound", text = "Outbound", parentId = "flights", depth = 2, index = 0),
        MapNode(id = "hotels", text = "Hotels", parentId = "trip", depth = 1, index = 1),
    ),
    path = listOf("trip"),
)

/** The map once split, as the page has it. */
private val SPLIT = TRIP.copy(nodes = listOf(TRIP.nodes[0], TRIP.nodes[1].copy(childCount = 0, link = "orbit:"), TRIP.nodes[3]))

/** The spare page: these tests never link to a map no screen shows. */
private val NO_SPARE_PAGE = object : MapLinkEditor {
    override suspend fun link(markdown: String, edit: LinkEdit) = error("Nothing is linked on the spare page here")

    override suspend fun keep(markdown: String, from: List<String>): String? = null
}

/**
 * Making an idea's branch a map of its own on the map's screen: the new map
 * first, with its files and the map's privacy, then the change here, one step
 * to undo; the new map to the trash when that change doesn't land, and with
 * Undo, as long as neither map changed since. And "Linked from": what links
 * to a map, and following one of those links back to its idea. The maps are
 * real, in a folder of the test's own; the page's part is the test's.
 */
class MapSplitTest {
    private val root: File = Files.createTempDirectory("orbit-split").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    /** Room on the device for new files, as the system says it; `roomAsked` hears each time it's asked. */
    private var room = Long.MAX_VALUE

    private var roomAsked: () -> Unit = {}

    /** The screen's thread, which the view models' coroutines run on. */
    @Volatile
    private lateinit var mainThread: Thread

    /** The map whose reads of its text on the screen's thread are held ([holdReads]), and how many more of them. */
    @Volatile
    private var holding: String? = null

    private val readsToHold = AtomicInteger()

    /** The reads held, in the order they began: each goes on once the test lets it. */
    private val heldReads = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)

    /** Every read held, let go after each test whatever happened, so the screen's writes end. */
    private val gates = CopyOnWriteArrayList<CompletableDeferred<Unit>>()

    private val maps = MapRepository(
        File(root, "maps"),
        File(root, "trash"),
        starters,
        words,
        room = {
            roomAsked()
            room
        },
        reading = ::held,
    )
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val main = Executors.newSingleThreadExecutor { runnable -> Thread(runnable).also { mainThread = it } }.asCoroutineDispatcher()
    private val app = SplitApp(words, maps)
    private val models = mutableListOf<MapViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        app.privateLock.unlock()
    }

    @After
    fun cleanUp() {
        holding = null
        gates.forEach { it.complete(Unit) }

        runBlocking {
            for (model in models) {
                model.viewModelScope.coroutineContext.job.cancelAndJoin()
            }

            app.applicationScope.coroutineContext.job.cancelAndJoin()
        }

        Dispatchers.resetMain()
        main.close()
        root.deleteRecursively()
    }

    private class Opened(val model: MapViewModel, val page: SplitPage, val load: MapCommand.Load, val events: Channel<MapEvent>, val store: ViewModelStore)

    /** Opens map `id` as its screen does, and hears what it says. */
    private suspend fun open(id: String, state: MapState = TRIP, place: IdeaPlace? = null): Opened {
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app, place = place) } }
        val store = ViewModelStore()
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(store, factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()
        val events = Channel<MapEvent>(Channel.UNLIMITED)
        model.viewModelScope.launch { model.effects.collect { events.send(it) } }

        withContext(Dispatchers.Main) {
            model.setInsets(MapInsets(top = 64f, bottom = 96f))
            model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400))
        }

        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        page.state = state
        withContext(Dispatchers.Main) { page.say(MapMessage.Ready(state)) }
        return Opened(model, page, load, events, store)
    }

    /** A map with Flights' picture in its folder, private when `private`. */
    private suspend fun trip(private: Boolean = false, text: String = TRIP_TEXT): String {
        maps.load()
        val id = maps.add(text, isPrivate = private)
        File(maps.folder(id), "$MEDIA_DIRECTORY/gate.jpg").apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3))
        return id
    }

    private suspend fun until(done: suspend () -> Boolean) {
        withTimeout(WAIT_MILLISECONDS) {
            while (!done()) {
                delay(20)
            }
        }
    }

    /** The next message the screen shows. */
    private suspend fun message(opened: Opened): MapEvent.Snackbar = withTimeout(WAIT_MILLISECONDS) { opened.events.receiveAsFlow().filterIsInstance<MapEvent.Snackbar>().first() }

    /** The maps besides `id`. */
    private fun others(id: String): List<String> = maps.maps.value.orEmpty().map { it.id }.filter { it != id }

    private suspend fun split(opened: Opened) = withContext(Dispatchers.Main) { opened.model.makeMapOfItsOwn("flights") }

    /** Holds the next `count` reads of map `id`'s text the screen makes, each until the test lets it go ([heldReads]). */
    private fun holdReads(id: String, count: Int) {
        readsToHold.set(count)
        holding = id
    }

    /** Holds a read of map `mapId`'s text, as [holdReads] asks, when it's the screen's. */
    private suspend fun held(mapId: String) {
        if (mapId != holding || Thread.currentThread() !== mainThread || readsToHold.getAndUpdate { (it - 1).coerceAtLeast(0) } == 0) {
            return
        }

        val gate = CompletableDeferred<Unit>().also(gates::add)
        heldReads.send(gate)
        gate.await()
    }

    /** The page makes the split just as another device's version of map `id` arrives ([LAPTOP_TEXT]): the split's save crosses it. */
    private fun crossing(opened: Opened, id: String) {
        opened.page.making = {
            maps.change(id, LAPTOP_TEXT, base = TRIP_TEXT)
            opened.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(opened.page.plans.last().orbitId), state = SPLIT, revision = opened.page.revision))
            SplitMade()
        }
    }

    /** The next map the screen has the page draw: its own undone, or one from elsewhere it caught up with. */
    private suspend fun restored(opened: Opened): MapCommand.Restore =
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }

    /** What the split says of how it went: the next message but the one any save that crossed a change from elsewhere brings. */
    private suspend fun splitSaid(opened: Opened): MapEvent.Snackbar =
        withTimeout(WAIT_MILLISECONDS) { opened.events.receiveAsFlow().filterIsInstance<MapEvent.Snackbar>().first { (it.message as? ShownText.Resource)?.id != R.string.map_changed_elsewhere } }

    /** The messages the screen has said and the test hasn't heard yet, once what the screen's thread is doing is done. */
    private suspend fun saidSoFar(opened: Opened): List<MapEvent.Snackbar> {
        withContext(Dispatchers.Main) {}
        return generateSequence { opened.events.tryReceive().getOrNull() }.filterIsInstance<MapEvent.Snackbar>().toList()
    }

    /** Whether map `id`'s history has `text` among its versions. */
    private suspend fun inHistory(id: String, text: String): Boolean = maps.versions(id).any { maps.readVersion(id, it.time) == text }

    @Test
    fun `the new map comes first, with the branch's picture and this map's privacy, then the change here, one step to undo`() = runBlocking {
        val id = trip(private = true)
        val opened = open(id)
        split(opened)
        val made = message(opened)
        val plan = opened.page.plans.single()
        val branch = others(id).single()

        assertEquals(ShownText.Plural(R.plurals.links_split_made, 1, listOf(1, "Flights")), made.message)
        assertTrue(made.undo)
        assertEquals(ShownText.Resource(R.string.common_open), made.other)
        assertTrue(made.private)
        assertEquals(branchText(plan.orbitId), maps.read(branch))
        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
        assertEquals(listOf<Byte>(1, 2, 3), File(maps.folder(branch), "$MEDIA_DIRECTORY/gate.jpg").readBytes().toList())
        until { maps.read(id) == splitText(plan.orbitId) }
        assertTrue(withContext(Dispatchers.Main) { opened.model.ui.value.canUndo })
        // The map as it was is kept in its history, saying why.
        assertEquals(VersionReason.Split("Flights", 1), maps.versions(id).first().reason)
        // Its files stay too, for Undo: the history still points at them.
        assertTrue(File(maps.folder(id), "$MEDIA_DIRECTORY/gate.jpg").isFile)
    }

    @Test
    fun `the assistant splits a branch on screen as the menu does, and hears the new map and how many ideas moved`() = runBlocking {
        val id = trip()
        app.mapTools = MapTools(lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())), maps, app.privateLock.view, MapToolsOnText(maps) { _, _, _, _ -> error("No map's text is run here") })
        val opened = open(id)
        val screen = app.mapTools!!.screenOf(id)!!

        assertEquals(ScreenIdea("flights", listOf(0), "Flights", 1), screen.idea("flights"))
        assertEquals(ScreenIdea("hotels", listOf(1), "Hotels", 0), screen.idea("HOTELS"))
        assertEquals(SPLIT_CENTER, (screen.split("trip", private = false) as ScreenSplit.NotMade).why)
        assertEquals(SPLIT_LEAF, (screen.split("hotels", private = false) as ScreenSplit.NotMade).why)

        val split = screen.split("flights", private = true) as ScreenSplit.Made
        // The screen says so as the menu's split does, with Undo.
        assertTrue(message(opened).undo)
        assertEquals(others(id).single(), split.mapId)
        assertEquals(1, split.moved)
        assertEquals(splitText(opened.page.plans.single().orbitId), split.after)
        // With the text it was made on, so the turn's Undo puts the branch back with the rest.
        assertEquals(TRIP_TEXT, split.base)
        // A private conversation's split is private, and the assistant's maps' ids end at random.
        assertTrue(maps.summary(split.mapId)!!.metadata.isPrivate)
        assertTrue(split.mapId, Regex("flights-[a-z0-9]{6}").matches(split.mapId))
    }

    @Test
    fun `the assistant links an idea on screen as the editor does, an edit of the map's`() = runBlocking {
        val id = trip()
        app.mapTools = MapTools(lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())), maps, app.privateLock.view, MapToolsOnText(maps) { _, _, _, _ -> error("No map's text is run here") })
        val opened = open(id)
        val screen = app.mapTools!!.screenOf(id)!!

        val linked = screen.link("hotels", "orbit:k7q2m9x4fd")
        assertTrue(linked.ok && linked.changed)
        assertEquals(listOf("hotels"), linked.nodes)
        assertEquals(JsonPrimitive("orbit:k7q2m9x4fd"), opened.page.updates.single().changes["link"])
        assertTrue(linked.markdown.orEmpty(), "## [Hotels](orbit:k7q2m9x4fd)" in linked.markdown.orEmpty())
        assertEquals(LINK_NO_IDEA, screen.link("nowhere", "orbit:k7q2m9x4fd").text)

        // Made on the map as the screen had it: the turn's Undo takes it back with the rest.
        assertEquals(TRIP_TEXT, linked.base)

        // A link whose save didn't come onto the map is never told as made, even when another idea links there already.
        opened.page.savesUpdates = false
        val unsaved = screen.link("flights", "orbit:k7q2m9x4fd")
        assertFalse(unsaved.ok)
        assertEquals(LINK_NOT_SAVED, unsaved.text)
    }

    @Test
    fun `the assistant's file on an idea on screen is one of its turn's changes, with no Undo of its own`() = runBlocking {
        val id = trip()
        app.mapTools = MapTools(lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())), maps, app.privateLock.view, MapToolsOnText(maps) { _, _, _, _ -> error("No map's text is run here") })
        val opened = open(id)
        val screen = app.mapTools!!.screenOf(id)!!
        val plan = MapFile("media/file-plan.pdf", "plan.pdf", "application/pdf", 4)

        val attached = screen.attach("hotels", plan)
        assertTrue(attached.text, attached.ok && attached.changed)
        assertEquals(listOf("hotels"), attached.nodes)
        assertEquals(listOf(plan), opened.page.filesAdded.single().files)
        assertEquals(TRIP_TEXT + FILE_LINE, attached.markdown)
        // Made on the map as the screen had it, so the turn's Undo takes the file back with the rest.
        assertEquals(TRIP_TEXT, attached.base)

        // The turn's Undo is the file's: the screen says nothing of it, so the first message is the next one's.
        withContext(Dispatchers.Main) { opened.model.removeFile("hotels", plan) }
        assertEquals(R.string.files_removed, (message(opened).message as ShownText.Resource).id)
    }

    @Test
    fun `a file whose save came with another the screen took meanwhile says no text it was made on`() = runBlocking {
        val id = trip()
        app.mapTools = MapTools(lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())), maps, app.privateLock.view, MapToolsOnText(maps) { _, _, _, _ -> error("No map's text is run here") })
        val opened = open(id)
        val screen = app.mapTools!!.screenOf(id)!!

        // An edit of the person's lands as the file goes on: the turn's Undo would take it back too, so it isn't offered.
        opened.page.crossing = MapMessage.Saved(kind = "edit", markdown = TRIP_TEXT.replace("## Hotels\n", "## Hotels in Oaxaca\n"), state = TRIP, revision = opened.page.revision)
        val attached = screen.attach("hotels", MapFile("media/file-plan.pdf", "plan.pdf", "application/pdf", 4))

        assertTrue(attached.text, attached.ok)
        assertNull(attached.base)
    }

    @Test
    fun `links from the new map back here name this map's own id, and the stub's link leads to the new map`() = runBlocking {
        val id = trip(text = "---\norbitId: k7q2m9x4fd\n---\n\n" + TRIP_TEXT)
        val opened = open(id)
        split(opened)
        message(opened)
        val plan = opened.page.plans.single()

        assertEquals("k7q2m9x4fd", plan.sourceId)
        assertEquals("k7q2m9x4fd", plan.replacing)
        assertEquals(LinkTarget.Found(others(id).single(), "Flights"), app.links!!.resolve("orbit:${plan.orbitId}"))
    }

    @Test
    fun `Undo puts the branch back and sends the new map to the trash, and Redo brings it back`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        val made = message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }

        withContext(Dispatchers.Main) { made.onUndo!!.invoke() }
        val restore = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }

        assertEquals(TRIP_TEXT, restore.markdown)
        // The trash lists a map a moment after the maps stop listing it (it reads the folder there first), so each is waited for.
        until { maps.summary(branch) == null }
        until { maps.trash.value.map { it.id } == listOf(branch) }
        until { maps.read(id) == TRIP_TEXT }

        withContext(Dispatchers.Main) { opened.model.redo() }
        until { maps.summary(branch) != null }
        until { maps.trash.value.isEmpty() }
    }

    @Test
    fun `Undo leaves both maps as they are once the new map changed, and says why`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        val made = message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }
        maps.write(branch, maps.read(branch) + "\n## Return\n", base = maps.read(branch))

        withContext(Dispatchers.Main) { made.onUndo!!.invoke() }

        assertEquals(ShownText.Resource(R.string.links_split_undo_changed_there, listOf("Flights")), message(opened).message)
        assertNotNull(maps.summary(branch))
        assertTrue(withContext(Dispatchers.Main) { opened.model.ui.value.canUndo })
    }

    @Test
    fun `Undo leaves both maps as they are once this map changed since, and says why`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        val made = message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }
        val split = maps.read(id)

        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Saved(kind = "update", markdown = "$split\n## Food\n", state = SPLIT, revision = opened.load.revision)) }
        withContext(Dispatchers.Main) { made.onUndo!!.invoke() }

        assertEquals(ShownText.Resource(R.string.links_split_undo_changed_here, listOf("Flights")), message(opened).message)
        assertNotNull(maps.summary(branch))
    }

    @Test
    fun `a map that changed after the split was worked out takes no change, and the new map goes to the trash`() = runBlocking {
        val id = trip()
        val opened = open(id)
        opened.page.making = { SplitMade(refused = "changed") }
        split(opened)

        assertEquals(splitUndone(ShownText.Resource(R.string.links_split_changed, listOf("Flights")), trashed = true), message(opened).message)
        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertEquals(1, maps.trash.value.size)
        assertFalse(withContext(Dispatchers.Main) { opened.model.ui.value.canUndo })
    }

    @Test
    fun `a change here that crosses a change from elsewhere goes into the history, and so the new map goes to the trash`() = runBlocking {
        val id = trip()
        val opened = open(id)
        val elsewhere = TRIP_TEXT + "\n## From the laptop\n"

        opened.page.making = {
            // Another device's version arrives just as the page makes the change.
            maps.change(id, elsewhere, base = TRIP_TEXT)
            opened.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(opened.page.plans.last().orbitId), state = SPLIT, revision = opened.page.revision))
            SplitMade()
        }

        split(opened)

        // After the screen says the map changed elsewhere, as it does for any save that crosses such a change.
        val said = withTimeout(WAIT_MILLISECONDS) { opened.events.receiveAsFlow().filterIsInstance<MapEvent.Snackbar>().first { (it.message as? ShownText.Resource)?.id != R.string.map_changed_elsewhere } }

        assertEquals(splitUndone(ShownText.Resource(R.string.links_split_changed_elsewhere, listOf("Flights")), trashed = true), said.message)
        assertEquals(emptyList<String>(), others(id))
        assertEquals(1, maps.trash.value.size)
        until { maps.read(id) == elsewhere }

        // Undo goes back to the map as it was before the split, never to a stub of it, whose map is in the trash.
        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.read(id) == TRIP_TEXT }
    }

    @Test
    fun `a split that crossed a change from elsewhere the screen caught up with as it heard of it is undone to the map before it, even as its save's read comes back after`() = runBlocking {
        val id = trip()
        val opened = open(id)
        crossing(opened, id)
        holdReads(id, 2)
        split(opened)

        // The screen reads the map as it hears of the change from elsewhere, and again as the split's save comes back crossed.
        val heardOfIt = heldReads.receive()
        val crossed = heldReads.receive()

        // The first read comes back first: the screen shows the change, and the split says its own didn't land.
        heardOfIt.complete(Unit)
        assertEquals(LAPTOP_TEXT, restored(opened).markdown)
        assertEquals(splitUndone(ShownText.Resource(R.string.links_split_changed_elsewhere, listOf("Flights")), trashed = true), splitSaid(opened).message)

        // Undone before the second read comes back, the map goes back to what it was before the split, and stays so: the
        // screen has the map that read finds already, and doesn't take it for another change from elsewhere.
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(TRIP_TEXT, restored(opened).markdown)
        crossed.complete(Unit)
        until { maps.read(id) == TRIP_TEXT }

        assertEquals(TRIP_TEXT, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })

        // Nothing is lost: the split's change is in the history.
        assertTrue(inHistory(id, splitText(opened.page.plans.single().orbitId)))
    }

    @Test
    fun `a split whose save crossed a change from elsewhere hears so only as the screen shows that change, and is undone to the map before it`() = runBlocking {
        val id = trip()
        val opened = open(id)
        crossing(opened, id)
        holdReads(id, 2)
        split(opened)
        val heardOfIt = heldReads.receive()
        val crossed = heldReads.receive()

        // While the screen doesn't show the change yet, nothing says the save crossed it, and the split hasn't heard so either: over
        // before the screen caught up, it would leave its stub, whose map goes to the trash, for the screen to keep for Undo.
        assertEquals(emptyList<MapEvent.Snackbar>(), saidSoFar(opened))

        // The read for the split's save comes back first: the screen shows the change, then the split says its own didn't land.
        crossed.complete(Unit)
        assertEquals(LAPTOP_TEXT, restored(opened).markdown)
        assertEquals(splitUndone(ShownText.Resource(R.string.links_split_changed_elsewhere, listOf("Flights")), trashed = true), splitSaid(opened).message)
        heardOfIt.complete(Unit)

        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(TRIP_TEXT, restored(opened).markdown)
        until { maps.read(id) == TRIP_TEXT }

        // The screen stays on it too.
        assertEquals(TRIP_TEXT, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
        assertTrue(inHistory(id, splitText(opened.page.plans.single().orbitId)))
    }

    @Test
    fun `Undo writes the branch back here before the new map goes to the trash`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }

        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.summary(branch) == null }

        assertEquals(TRIP_TEXT, maps.read(id))
    }

    @Test
    fun `Undo keeps the new map, and says why, when the branch can't be written back here`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }
        val split = maps.read(id)

        withContext(Dispatchers.Main) {
            opened.model.undo()
            // Another device's version lands before the Undo's text is written: that text goes into the history.
            runBlocking(Dispatchers.IO) { maps.write(id, "$split\n## From the laptop\n", base = split) }
        }

        val said = withTimeout(WAIT_MILLISECONDS) { opened.events.receiveAsFlow().filterIsInstance<MapEvent.Snackbar>().first { (it.message as? ShownText.Resource)?.id == R.string.links_split_map_kept_unsaved } }

        assertEquals(ShownText.Resource(R.string.links_split_map_kept_unsaved, listOf("Flights")), said.message)
        assertNotNull(maps.summary(branch))
        assertEquals(emptyList<TrashedMap>(), maps.trash.value)
    }

    @Test
    fun `without room on the device for its files, the branch stays where it is, and nothing of a new map is left`() = runBlocking {
        val id = trip()
        val opened = open(id)
        room = 0
        split(opened)

        assertEquals(ShownText.Plain(words.string(R.string.data_no_room_for_branch_media)), message(opened).message)
        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertEquals(emptyList<String>(), File(root, "maps").list().orEmpty().filter { it.startsWith(".new-") })
    }

    @Test
    fun `a map Orbit can only show, or an idea with nothing under it, is never split`() = runBlocking {
        val id = trip()
        val opened = open(id, TRIP.copy(readOnly = "newer"))
        split(opened)
        withContext(Dispatchers.Main) { opened.model.makeMapOfItsOwn("hotels") }
        delay(200)

        assertEquals(emptyList<MapCommand.PlanSplit>(), opened.page.plans)
        assertEquals(emptyList<String>(), others(id))
    }

    @Test
    fun `a private map that locks as its new map is written takes no change, says nothing, and the new map goes to the trash`() = runBlocking {
        val id = trip(private = true)
        val opened = open(id)

        opened.page.planning = { command ->
            app.privateLock.lock()
            PlannedSplit(branchText(command.orbitId), 1)
        }

        split(opened)
        until { maps.trash.value.isNotEmpty() }

        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertNull(withTimeoutOrNullOf { message(opened) })
    }

    @Test
    fun `Undo, Redo and Undo again follow the split's step, though the map's text was written anew between them`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)
        val branch = others(id).single()
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n$TRIP_TEXT"
        until { maps.read(id) != TRIP_TEXT }

        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.summary(branch) == null && maps.trash.value.isNotEmpty() }
        // A link to this map is made meanwhile: its id written through the page, a new text that's no step of its own.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Saved(kind = KIND_LINK, markdown = linked, state = TRIP, revision = opened.page.revision)) }
        until { maps.read(id) == linked }

        withContext(Dispatchers.Main) { opened.model.redo() }
        until { maps.trash.value.isEmpty() && maps.maps.value.orEmpty().size == 2 }
        val back = others(id).single()
        until { maps.read(id).contains("[Flights](orbit:") }

        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.summary(back) == null && maps.trash.value.size == 1 }
        until { maps.read(id) == linked }
    }

    @Test
    fun `a quick Undo then Redo ends with the split made, the new map back from the trash`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)

        val split = maps.read(id).takeIf { it != TRIP_TEXT } ?: run {
            until { maps.read(id) != TRIP_TEXT }
            maps.read(id)
        }

        withContext(Dispatchers.Main) {
            opened.model.undo()
            opened.model.redo()
        }

        until { maps.trash.value.isEmpty() && others(id).size == 1 && maps.read(id) == split }
        delay(300)
        assertEquals(emptyList<TrashedMap>(), maps.trash.value)
        assertEquals(split, maps.read(id))
    }

    @Test
    fun `Redo keeps the branch here, and says why, when the new map can't come back from the trash`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)
        until { maps.read(id) != TRIP_TEXT }

        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.trash.value.isNotEmpty() }
        until { maps.read(id) == TRIP_TEXT }
        maps.deleteForever(maps.trash.value.single())
        withContext(Dispatchers.Main) { opened.model.redo() }

        assertEquals(ShownText.Resource(R.string.links_split_not_back, listOf("Flights")), message(opened).message)
        assertEquals(TRIP_TEXT, maps.read(id))
        assertTrue(withContext(Dispatchers.Main) { opened.model.ui.value.canRedo })
    }

    @Test
    fun `an Undo before the split's change is written finds it, and the split then says nothing more`() = runBlocking {
        val id = trip()
        val opened = open(id)

        opened.page.making = {
            opened.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(opened.page.plans.last().orbitId), state = SPLIT, revision = opened.page.revision))
            withContext(Dispatchers.Main) { opened.model.undo() }
            SplitMade()
        }

        split(opened)
        until { maps.trash.value.isNotEmpty() }
        until { maps.read(id) == TRIP_TEXT }

        assertEquals(emptyList<String>(), others(id))
        assertNull(withTimeoutOrNullOf { message(opened) })
    }

    @Test
    fun `a page that doesn't answer is asked to forget the split, and the new map stays only if the page made it`() = runBlocking {
        val id = trip()
        val opened = open(id)

        opened.page.making = { command ->
            if (!command.forget) {
                throw PageException("The page didn't answer")
            }

            SplitMade(refused = "changed")
        }

        split(opened)
        message(opened)

        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertEquals(1, maps.trash.value.size)

        val made = open(trip(text = TRIP_TEXT.replace("Trip", "Journey")))

        made.page.making = { command ->
            if (!command.forget) {
                made.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(made.page.plans.last().orbitId), state = SPLIT, revision = made.page.revision))
                throw PageException("The page didn't answer")
            } else {
                SplitMade()
            }
        }

        split(made)

        assertEquals(ShownText.Plural(R.plurals.links_split_made, 1, listOf(1, "Flights")), message(made).message)
    }

    @Test
    fun `a map made private while its new map's files are copied makes the new map private, and hidden once locked`() = runBlocking {
        val id = trip()
        val opened = open(id)
        val copying = java.util.concurrent.CountDownLatch(1)
        val copy = java.util.concurrent.CountDownLatch(1)

        // The device's room is asked as the new map's files are about to be copied: the map becomes private right then.
        roomAsked = {
            copying.countDown()
            copy.await()
        }

        split(opened)
        withContext(Dispatchers.IO) { assertTrue(copying.await(WAIT_MILLISECONDS, java.util.concurrent.TimeUnit.MILLISECONDS)) }
        maps.setPrivate(id, true)
        copy.countDown()
        val made = message(opened)
        val branch = others(id).single()

        assertEquals(ShownText.Plural(R.plurals.links_split_made, 1, listOf(1, "Flights")), made.message)
        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
        assertTrue(made.private)

        until { maps.read(id) == splitText(opened.page.plans.single().orbitId) }
        withContext(Dispatchers.Main) { app.privateLock.lock() }

        assertTrue(app.privateLock.view.value.hides(maps.summary(id)!!))
        assertTrue(app.privateLock.view.value.hides(maps.summary(branch)!!))
    }

    @Test
    fun `a map made private and locked as its split is made sends its new map to the trash private`() = runBlocking {
        val id = trip()
        val opened = open(id)

        // The new map is there, public as this one was: then this map becomes private, and locks, before the page makes the split.
        opened.page.making = {
            assertFalse(maps.summary(others(id).single())!!.metadata.isPrivate)
            maps.setPrivate(id, true)
            withContext(Dispatchers.Main) { app.privateLock.lock() }
            SplitMade(refused = "changed")
        }

        split(opened)
        until { maps.trash.value.isNotEmpty() }

        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertTrue(maps.trash.value.single().isPrivate)
    }

    @Test
    fun `a map made private as its split is made makes the new map private before it's said to be made`() = runBlocking {
        val id = trip()
        val opened = open(id)
        val making = opened.page.making

        opened.page.making = { command ->
            maps.setPrivate(id, true)
            making(command)
        }

        split(opened)
        val made = message(opened)

        assertEquals(ShownText.Plural(R.plurals.links_split_made, 1, listOf(1, "Flights")), made.message)
        assertTrue(made.private)
        assertTrue(maps.summary(others(id).single())!!.metadata.isPrivate)
    }

    @Test
    fun `a map made private and locked as the page makes its split makes the new map private at once, hidden everywhere`() = runBlocking {
        val id = trip()
        val opened = open(id)
        val making = opened.page.making

        opened.page.making = { command ->
            val branch = others(id).single()
            maps.setPrivate(id, true)

            // Private the moment this map is, with nothing between: not once the split is over.
            assertTrue(maps.summary(branch)!!.metadata.isPrivate)
            assertTrue(privateInBackup(branch))

            withContext(Dispatchers.Main) { app.privateLock.lock() }

            assertTrue(app.privateLock.view.value.hides(maps.summary(branch)!!))
            assertNull(app.links!!.ideas(branch))
            making(command)
        }

        split(opened)
        until { opened.page.splits.isNotEmpty() }
        until { maps.read(id) == splitText(opened.page.plans.single().orbitId) }
        val branch = others(id).single()

        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
        assertTrue(app.privateLock.view.value.hides(maps.summary(branch)!!))
    }

    @Test
    fun `a map made private while its split's save is waited for makes the new map private at once, in a backup too`() = runBlocking {
        val id = trip()
        val opened = open(id)

        // The page makes the split, and its save comes only later.
        opened.page.making = { SplitMade() }
        split(opened)
        until { opened.page.splits.isNotEmpty() }
        val branch = others(id).single()
        maps.setPrivate(id, true)

        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
        assertTrue(privateInBackup(branch))

        opened.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(opened.page.plans.last().orbitId), state = SPLIT, revision = opened.page.revision))
        val made = message(opened)
        withContext(Dispatchers.Main) { app.privateLock.lock() }

        assertEquals(ShownText.Plural(R.plurals.links_split_made, 1, listOf(1, "Flights")), made.message)
        assertTrue(made.private)
        assertTrue(app.privateLock.view.value.hides(maps.summary(branch)!!))
    }

    @Test
    fun `a map whose new map's details can't be read as it's made private stays as it was, never private beside a public branch`() = runBlocking {
        val id = trip()
        val opened = open(id)

        // The page makes the split, and its save comes only later.
        opened.page.making = { SplitMade() }
        split(opened)
        until { opened.page.splits.isNotEmpty() }
        val branch = others(id).single()
        val details = File(maps.folder(branch), "meta.json")
        details.setReadable(false)
        org.junit.Assume.assumeFalse("Files can't be made unreadable here", details.canRead())

        try {
            assertThrows(java.io.IOException::class.java) { runBlocking { maps.setPrivate(id, true) } }

            assertFalse(maps.summary(id)!!.metadata.isPrivate)
        } finally {
            details.setReadable(true)
        }

        assertFalse(maps.summary(branch)!!.metadata.isPrivate)

        // Readable again, the change goes through, the new map first.
        maps.setPrivate(id, true)

        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
        assertTrue(maps.summary(id)!!.metadata.isPrivate)
        opened.page.save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(opened.page.plans.last().orbitId), state = SPLIT, revision = opened.page.revision))

        assertTrue(message(opened).private)
    }

    @Test
    fun `a map made private once its split is over leaves the new map as it is`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        message(opened)
        val branch = others(id).single()
        maps.setPrivate(id, true)

        assertFalse(maps.summary(branch)!!.metadata.isPrivate)
    }

    @Test
    fun `a split undone once this map is private sends its new map to the trash private, and Redo brings it back so`() = runBlocking {
        val id = trip()
        val opened = open(id)
        split(opened)
        val made = message(opened)
        val branch = others(id).single()
        until { maps.read(id) != TRIP_TEXT }
        maps.setPrivate(id, true)

        withContext(Dispatchers.Main) { made.onUndo!!.invoke() }
        until { maps.trash.value.map { it.id } == listOf(branch) }

        assertTrue(maps.trash.value.single().isPrivate)

        until { maps.read(id) == TRIP_TEXT }
        withContext(Dispatchers.Main) { opened.model.redo() }
        until { maps.summary(branch) != null }

        assertTrue(maps.summary(branch)!!.metadata.isPrivate)
    }

    /** Whether the backup of every map, taken now, has map `id` private. */
    private suspend fun privateInBackup(id: String): Boolean {
        val zip = java.io.ByteArrayOutputStream().also { maps.exportAll(it) }.toByteArray()

        java.util.zip.ZipInputStream(zip.inputStream()).use { entries ->
            while (true) {
                val entry = entries.nextEntry ?: return false

                if (entry.name == "$id/meta.json") {
                    val details = kotlinx.serialization.json.Json.parseToJsonElement(entries.readBytes().decodeToString()).jsonObject
                    return details["private"]?.jsonPrimitive?.boolean == true
                }
            }
        }
    }

    @Test
    fun `leaving the map as its new map is made sends that map to the trash, and changes nothing here`() = runBlocking {
        val id = trip()
        val opened = open(id)
        val copying = java.util.concurrent.CountDownLatch(1)
        val leave = java.util.concurrent.CountDownLatch(1)
        room = Long.MAX_VALUE

        // The device's room is asked as the new map's files are about to be copied: the screen goes right then.
        roomAsked = {
            copying.countDown()
            leave.await()
        }

        split(opened)
        withContext(Dispatchers.IO) { copying.await() }
        withContext(Dispatchers.Main) { opened.store.clear() }
        leave.countDown()
        until { maps.trash.value.isNotEmpty() }

        assertEquals(TRIP_TEXT, maps.read(id))
        assertEquals(emptyList<String>(), others(id))
        assertTrue(opened.page.plans.isNotEmpty())
        assertEquals(emptyList<MapCommand.Split>(), opened.page.splits)
    }

    @Test
    fun `a new map's files being copied stay as the maps are read again, and only old ones are tidied away`() = runBlocking {
        maps.load()
        val copying = File(root, "maps/.branch-test").apply { mkdirs() }
        File(copying, "gate.jpg").writeBytes(byteArrayOf(1))
        maps.load()

        assertTrue(File(copying, "gate.jpg").isFile)

        copying.setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
        maps.load()

        assertFalse(copying.exists())
    }

    @Test
    fun `links into the branch from other maps still land, through the stub, and links back from it land here`() = runBlocking {
        maps.load()
        val source = maps.add("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## [Flights](orbit:n4w8m2q7cz) <!-- orbit anchor: x3f9k2 -->\n\n## Hotels <!-- orbit anchor: h1h1h1 -->\n")
        val branch = maps.add("---\norbitId: n4w8m2q7cz\n---\n\n# Flights\nSee [the hotels](orbit:k7q2m9x4fd#h1h1h1).\n\n## Outbound <!-- orbit anchor: b5n2k8 -->\n")
        maps.add("# Notes\n\n## [Outbound](orbit:k7q2m9x4fd#b5n2k8)\n\n## [Flights](orbit:k7q2m9x4fd#x3f9k2)\n")
        val links = app.links!!

        assertEquals(LinkTarget.Found(branch, "Flights", AnchoredIdea("b5n2k8", listOf(0), "Outbound"), "b5n2k8", throughStub = true), links.resolve("orbit:k7q2m9x4fd#b5n2k8"))
        assertEquals(LinkTarget.Found(source, "Trip", AnchoredIdea("x3f9k2", listOf(0), "Flights"), "x3f9k2"), links.resolve("orbit:k7q2m9x4fd#x3f9k2"))
        assertEquals(LinkTarget.Found(source, "Trip", AnchoredIdea("h1h1h1", listOf(1), "Hotels"), "h1h1h1"), links.resolve("orbit:k7q2m9x4fd#h1h1h1", from = branch))
        // What links to the new map: the stub, and the note's link into the branch, through it.
        assertEquals(setOf("Flights", "Outbound"), links.backlinks(branch).first().mapNotNull { it.ideaName }.toSet())
    }

    @Test
    fun `of ideas that share an anchor, Linked from names the one a link to it lands on, the first`() = runBlocking {
        maps.load()
        val source = maps.add("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n\n### Outbound <!-- orbit anchor: same1 -->\n\n## Hotels <!-- orbit anchor: same1 -->\n")
        val anchored = MapNode(id = "outbound", text = "Outbound", parentId = "flights", depth = 2, attrs = JsonObject(mapOf("anchor" to JsonPrimitive("same1"))))
        val nodes = listOf(TRIP.nodes[0], TRIP.nodes[1], anchored, TRIP.nodes[3].copy(attrs = anchored.attrs))
        val landed = app.links!!.resolve("orbit:k7q2m9x4fd#same1") as LinkTarget.Found

        assertEquals(AnchoredIdea("same1", listOf(0, 0), "Outbound"), landed.idea)
        assertEquals(source, landed.mapId)
        assertEquals("outbound", anchoredIdeas(nodes).getValue("same1").id)
    }

    @Test
    fun `Linked from lists what links here, and opens the map it's on at its idea, coming back here`() = runBlocking {
        val id = trip()
        val notes = maps.add("# Notes\n\n## Call\n\n## [See the trip](orbit:k7q2m9x4fd)\n")
        maps.write(id, "---\norbitId: k7q2m9x4fd\n---\n\n$TRIP_TEXT", base = TRIP_TEXT)
        val opened = open(id)
        val linked = withTimeout(WAIT_MILLISECONDS) { opened.model.backlinks.filterNotNull().first { it.isNotEmpty() } }

        assertEquals(listOf(Backlink(notes, "Notes", path = listOf(1), ideaName = "See the trip")), linked)

        withContext(Dispatchers.Main) { opened.model.openBacklink(linked.single()) }
        val follow = withTimeout(WAIT_MILLISECONDS) { opened.events.receiveAsFlow().filterIsInstance<MapEvent.Follow>().first() }

        assertEquals(MapEvent.Follow(notes, fragment = null, idea = "trip", at = IdeaPlace(listOf(1), "See the trip")), follow)
    }

    @Test
    fun `a map opened at an idea by its place asks the page for it, and lands where the page found it`() = runBlocking {
        val id = trip()
        val opened = open(id, place = IdeaPlace(listOf(1), "Hotels"))

        assertEquals(IdeaPlace(listOf(1), "Hotels"), opened.load.place)
        assertNull(opened.load.fragment)

        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Ready(TRIP, place = com.hyuchia.orbit.page.FoundIdea("hotels"))) }
        assertEquals("hotels", landing(withContext(Dispatchers.Main) { opened.model.ui.value }, fragment = null, place = IdeaPlace(listOf(1), "Hotels")))
    }

    /** What `block` gives within a moment, or null. */
    private suspend fun <T> withTimeoutOrNullOf(block: suspend () -> T): T? = kotlinx.coroutines.withTimeoutOrNull(500) { block() }
}

/** The map's page as these tests have it answer: splits worked out, then made, as the real page does them. */
private class SplitPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** The splits the screen asked the page to work out, and to make. */
    val plans = mutableListOf<MapCommand.PlanSplit>()

    val splits = mutableListOf<MapCommand.Split>()

    /** The ideas' changes the screen asked for, as a link the assistant made. */
    val updates = mutableListOf<MapCommand.Update>()

    /** Whether the page saves the ideas' changes it's asked for before it answers. */
    var savesUpdates = true

    /** The files the screen asked the page to put on ideas, as the assistant attached them. */
    val filesAdded = mutableListOf<MapCommand.AddFiles>()

    /** A save of the person's that lands before the next files' own, as an edit made meanwhile. */
    var crossing: MapMessage.Saved? = null

    var revision = 0
    var state = TRIP

    /** How the page works a split out: the new map's text. */
    var planning: suspend (MapCommand.PlanSplit) -> PlannedSplit = { PlannedSplit(branchText(it.orbitId), 1) }

    /** How the page makes the split: by default, it saves the map split, then answers. */
    var making: suspend (MapCommand.Split) -> SplitMade = {
        save(MapMessage.Saved(kind = KIND_SPLIT, markdown = splitText(plans.last().orbitId), state = SPLIT, revision = revision))
        SplitMade()
    }

    private var jobs = 0

    override fun send(command: MapCommand) {
        commands.trySend(command)

        if (command is MapCommand.Load || command is MapCommand.Restore) {
            revision = (command as? MapCommand.Load)?.revision ?: (command as MapCommand.Restore).revision
        }
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        val value = when (val sent = command(++jobs)) {
            is MapCommand.Check -> protocolJson.encodeToJsonElement(CheckedMap.serializer(), CheckedMap("", 0, emptyList(), sent.text))
            is MapCommand.PlanSplit -> protocolJson.encodeToJsonElement(PlannedSplit.serializer(), planning(sent.also { plans += it }))
            is MapCommand.Split -> protocolJson.encodeToJsonElement(SplitMade.serializer(), making(sent.also { splits += it }))
            is MapCommand.Update -> {
                updates += sent

                // Saved before it answers, as the page does; unless the save is set aside, as one crossing a change from elsewhere is.
                if (savesUpdates) {
                    val link = (sent.changes["link"] as? JsonPrimitive)?.content.orEmpty()
                    save(MapMessage.Saved(kind = "edit", markdown = TRIP_TEXT.replace("## Hotels\n", "## [Hotels]($link)\n"), state = state, revision = revision))
                }

                JsonPrimitive(true)
            }
            is MapCommand.AddFiles -> {
                filesAdded += sent
                crossing?.let { save(it) }
                crossing = null
                save(MapMessage.Saved(kind = "update", markdown = TRIP_TEXT + FILE_LINE, state = state, revision = revision))
                JsonPrimitive(true)
            }
            else -> throw PageException("This test's page answers no ${sent::class.simpleName} jobs")
        }

        return protocolJson.decodeFromJsonElement(answer, value)
    }

    override suspend fun drawn() = Unit

    /** Posts a save as the page does, on the screen's thread, before its answer. */
    suspend fun save(message: MapMessage.Saved) {
        withContext(Dispatchers.Main) { say(message) }
    }

    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

private class SplitApp(override val words: Words, maps: MapRepository) : MapApp {
    val pages = mutableListOf<SplitPage>()

    override var links: MapLinks? = null

    override var mapTools: MapTools? = null

    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, maps::changeStudy) { if (maps.writable.value) AnswersUnsaved.Storage else AnswersUnsaved.Newer }
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override fun takePage(): MapPage = SplitPage().also { pages += it }

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override val clipboard: IdeasClipboard get() = error("Nothing is copied in these tests")
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
