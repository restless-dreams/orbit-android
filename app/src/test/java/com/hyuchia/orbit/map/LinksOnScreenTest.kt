package com.hyuchia.orbit.map

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.LinkResult
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.data.MapLinkEditor
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.media.SoundPlayback
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.CheckedMap
import com.hyuchia.orbit.page.FoundFragment
import com.hyuchia.orbit.page.FoundIdea
import com.hyuchia.orbit.page.KeepLinks
import com.hyuchia.orbit.page.KeptText
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.LinkedIdea
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.Renamed
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.study.AnswersUnsaved
import com.hyuchia.orbit.study.StudyWrites
import com.hyuchia.orbit.ui.TimeWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.DeserializationStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Executors

private const val WAIT_MILLISECONDS = 10_000L

/** The map as these tests draw it: a center and an idea, as the page reads them. */
private val TRIP = MapState(
    title = "Trip",
    nodes = listOf(
        MapNode(id = "trip", text = "Trip", childCount = 1),
        MapNode(id = "flights", text = "Flights", parentId = "trip", depth = 1, index = 0, icon = "✈️"),
    ),
)

/** The spare page, which the map on screen is never linked to through. */
private val NO_SPARE_PAGE = object : MapLinkEditor {
    override suspend fun link(markdown: String, edit: LinkEdit) = error("The map on screen is never linked to on the spare page")

    override suspend fun keep(markdown: String, from: List<String>) = error("The map on screen keeps its anchors itself")
}

/** The map with a second idea, Hotels. */
private val TRIP_AND_HOTELS = TRIP.copy(nodes = TRIP.nodes + MapNode(id = "hotels", text = "Hotels", parentId = "trip", depth = 1, index = 1))

/**
 * What the page answers to `command` on the map with `text`, and the text it
 * saves: the id it keeps or gives (over none, or the one the app read it
 * with), and the anchor on the idea's line.
 */
private fun answering(command: MapCommand.Link, text: String): Pair<LinkedIdea, String?> {
    val current = MapOrbitId.read(text)
    val orbitId = if (command.orbitId != null && (current == null || current == command.replacing)) command.orbitId else current
    var saved = orbitId?.takeIf { it != current }?.let { MapOrbitId.write(text, it) } ?: text
    val name = command.name?.substringAfter(' ')?.takeIf { command.name.contains(' ') } ?: command.name
    val line = saved.lines().firstOrNull { it == "## $name" || it == "## ${command.name}" }

    if (line != null && command.anchor != null) {
        saved = saved.replace(line, "$line <!-- orbit anchor: ${command.anchor} -->")
    }

    return LinkedIdea(anchor = command.anchor, orbitId = orbitId) to saved.takeIf { it != text }
}

/**
 * Links between maps on the map's screen: a link to the map on screen is
 * written through its page, and isn't a step to undo; undo, a version
 * restored and a change caught up with keep the map's link id and its
 * ideas' anchors; the map opens at a link's idea, and finds one on itself.
 */
class LinksOnScreenTest {
    private val root: File = Files.createTempDirectory("orbit-links-on-screen").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val app = LinksApp(words, maps)
    private val models = mutableListOf<MapViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @After
    fun cleanUp() {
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

    private class Opened(val model: MapViewModel, val page: LinksPage, val load: MapCommand.Load, val store: ViewModelStore)

    /** Closes the map's screen, as Back does. */
    private suspend fun close(opened: Opened) {
        withContext(Dispatchers.Main) { opened.store.clear() }
    }

    /** Opens map `id` as its screen does, at a link's `fragment` if given, and waits for its page to be sent the map. */
    private suspend fun open(id: String, fragment: String? = null, ready: MapMessage.Ready? = MapMessage.Ready(TRIP)): Opened {
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app, fragment) } }
        val store = ViewModelStore()
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(store, factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()

        withContext(Dispatchers.Main) {
            model.setInsets(MapInsets(top = 64f, bottom = 96f))
            model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400))
        }

        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }

        if (ready != null) {
            withContext(Dispatchers.Main) { page.say(ready) }
        }

        return Opened(model, page, load, store)
    }

    /** The page's save of `markdown`, of `kind`, made on the map as the screen last drew it. */
    private fun saved(opened: Opened, kind: String, markdown: String, kept: Int? = null): MapMessage.Saved =
        MapMessage.Saved(kind = kind, markdown = markdown, state = TRIP, revision = opened.load.revision, kept = kept)

    private suspend fun until(done: suspend () -> Boolean) {
        withTimeout(WAIT_MILLISECONDS) {
            while (!done()) {
                delay(20)
            }
        }
    }

    private suspend fun ui(opened: Opened): MapUi = withContext(Dispatchers.Main) { opened.model.ui.value }

    private suspend fun nextRestore(opened: Opened): MapCommand.Restore =
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }

    @Test
    fun `a link written on the map on screen isn't a step to undo, and undoing past its making keeps its id and anchor`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val renamed = "# Trip\n\n## Flights there\n"
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights there <!-- orbit anchor: x3f9k2 -->\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, "update", renamed))
            opened.page.say(saved(opened, KIND_LINK, linked))
        }

        until { maps.read(id) == linked }
        // One step to undo: the rename. The link's id and anchor are no step of their own.
        withContext(Dispatchers.Main) { opened.model.undo() }
        val restore = nextRestore(opened)

        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n", restore.markdown)
        assertEquals(KeepLinks(listOf(linked), 1), restore.keep)
        assertFalse(ui(opened).canUndo)

        // The page puts the anchor back on the idea still there, a save that's the map's and no step of its own; one for
        // an earlier restore is passed by.
        val kept = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, KIND_KEPT, "# Stale\n", kept = 0))
            opened.page.say(saved(opened, KIND_KEPT, kept, kept = 1))
        }

        until { maps.read(id) == kept }
        assertFalse(ui(opened).canUndo)
        assertTrue(ui(opened).canRedo)

        // Redo brings the rename back, with the anchor too: the page has nothing to put back.
        withContext(Dispatchers.Main) { opened.model.redo() }
        assertEquals(linked, nextRestore(opened).markdown)
    }

    @Test
    fun `a redo right after an undo, before the page's answer to it, is the map, the answer coming too late`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights there <!-- orbit anchor: x3f9k2 -->\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, "update", "# Trip\n\n## Flights there\n"))
            opened.page.say(saved(opened, KIND_LINK, linked))
        }

        until { maps.read(id) == linked }

        // Undo asks the page to keep the anchor; redo comes before the answer, and keeps nothing.
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(1, nextRestore(opened).keep?.step)
        withContext(Dispatchers.Main) { opened.model.redo() }
        assertNull(nextRestore(opened).keep)

        // The answer to the undo comes now: the map is the redone one, and stays it.
        withContext(Dispatchers.Main) { opened.page.say(saved(opened, KIND_KEPT, "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n", kept = 1)) }
        until { maps.read(id) == linked }
        delay(300)
        assertEquals(linked, maps.read(id))
        assertTrue(ui(opened).canUndo)
        assertFalse(ui(opened).canRedo)
    }

    @Test
    fun `two quick undos keep from every text since the last answer that adds anchors, the latest first`() = runBlocking {
        maps.load()
        val id = maps.add("# Map\n\n## X\n\n## Y\n")
        val opened = open(id)
        // Y linked to, then removed, then X linked to: the text between has Y's anchor, the map now X's.
        val withY = "---\norbitId: k7q2m9x4fd\n---\n\n# Map\n\n## X\n\n## Y <!-- orbit anchor: y1y1y1 -->\n\n## Z\n"
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Map\n\n## X <!-- orbit anchor: x1x1x1 -->\n\n## Z\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, "update", "# Map\n\n## X\n\n## Y\n\n## Z\n"))
            opened.page.say(saved(opened, KIND_LINK, withY))
            opened.page.say(saved(opened, "update", "---\norbitId: k7q2m9x4fd\n---\n\n# Map\n\n## X\n\n## Z\n"))
            opened.page.say(saved(opened, KIND_LINK, linked))
        }

        until { maps.read(id) == linked }
        withContext(Dispatchers.Main) { opened.model.undo() }
        val first = nextRestore(opened)
        withContext(Dispatchers.Main) { opened.model.undo() }
        val second = nextRestore(opened)

        assertEquals(KeepLinks(listOf(linked), 1), first.keep)
        // The second keeps from the first's text, which has Y's anchor, as well as from the map before it.
        assertEquals(KeepLinks(listOf(withY, linked), 2), second.keep)
    }

    @Test
    fun `a link made while Edit as text has lost the id line keeps the map's id`() = runBlocking {
        maps.load()
        val id = maps.add("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n")
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        val opened = open(id)
        val typed = "# Trip\n\n## Flights\n\n## Hotels\n"
        opened.page.linking = { command -> answering(command, typed) }

        // The id line typed away: the file keeps the id, the screen's text doesn't have it.
        withContext(Dispatchers.Main) {
            opened.model.openSource()
            opened.model.editSource(typed)
        }

        until { maps.read(id).contains("Hotels") }
        val linked = withContext(Dispatchers.Main) { opened.model.linkHere("flights") } as LinkResult.Linked

        assertEquals("k7q2m9x4fd", linked.link.orbitId)
        assertEquals("k7q2m9x4fd", opened.page.links.single().orbitId)
    }

    @Test
    fun `undo carries an anchor along the renames it takes back`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights there <!-- orbit anchor: x3f9k2 -->\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, "update", "# Trip\n\n## Flights there\n").copy(renamed = Renamed("flights", "flights-there")))
            opened.page.say(saved(opened, KIND_LINK, linked))
        }

        until { maps.read(id) == linked }
        withContext(Dispatchers.Main) { opened.model.undo() }

        assertEquals(mapOf("flights-there" to "flights"), nextRestore(opened).keep?.renames)
    }

    @Test
    fun `a version from before a link keeps the map's id and asks to keep its anchors`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n"

        // The first save of the visit keeps the map as it was opened, from before the link.
        withContext(Dispatchers.Main) { opened.page.say(saved(opened, KIND_LINK, linked)) }
        until { maps.read(id) == linked && maps.versions(id).isNotEmpty() }
        val before = maps.versions(id).first().time
        withContext(Dispatchers.Main) { opened.model.restoreVersion(before) }
        val restore = nextRestore(opened)

        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n", restore.markdown)
        assertEquals(listOf(linked), restore.keep?.from)
    }

    @Test
    fun `a change from elsewhere without the map's id gets it back, saved, and asks to keep its anchors`() = runBlocking {
        maps.load()
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n"
        val id = maps.add(linked)
        val opened = open(id)
        // Another app wrote the map's file without them, as no write of Orbit's would.
        File(maps.folder(id), "map.md").writeText("# Trip\n\n## Flights\n\n## Hotels\n")

        // The screen's next save finds the map changed, and catches up with it.
        withContext(Dispatchers.Main) { opened.page.say(saved(opened, "update", "$linked\n## Car\n")) }
        val restore = nextRestore(opened)

        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n\n## Hotels\n", restore.markdown)
        assertNotNull(restore.keep)
        until { maps.read(id) == restore.markdown }
    }

    @Test
    fun `a page drawn anew asks again for anchors it never put back`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights there <!-- orbit anchor: x3f9k2 -->\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(opened, "update", "# Trip\n\n## Flights there\n"))
            opened.page.say(saved(opened, KIND_LINK, linked))
        }

        until { maps.read(id) == linked }
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertNotNull(nextRestore(opened).keep)

        // The page's process stops before it answers: the new page draws the map, and is asked again.
        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        val again = withTimeout(WAIT_MILLISECONDS) { app.pages.last().commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        assertEquals(listOf(linked), again.keep?.from)
    }

    @Test
    fun `closing Edit as text, by Done or as the map closes, keeps the anchors typed away`() = runBlocking {
        maps.load()
        val linked = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n"
        val id = maps.add(linked)
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.model.openSource() }

        withContext(Dispatchers.Main) {
            opened.model.editSource("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n")
            opened.model.closeSource()
        }

        val restore = nextRestore(opened)
        assertEquals(listOf(linked), restore.keep?.from)
        // The page puts it back, as it does.
        withContext(Dispatchers.Main) { opened.page.say(saved(opened, KIND_KEPT, linked, kept = restore.keep!!.step)) }
        until { maps.read(id) == linked }

        // Closed with the editor open, its page puts them back before the last save.
        withContext(Dispatchers.Main) { opened.model.openSource() }
        opened.page.keeping = { command -> command.markdown.replace("## Flights\n", "## Flights <!-- orbit anchor: x3f9k2 -->\n") }
        withContext(Dispatchers.Main) { opened.model.editSource("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n\n## Hotels\n") }
        close(opened)

        until { maps.read(id) == "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## Hotels\n" }
    }

    @Test
    fun `a version from before a link keeps the map's id, and text with nothing lost asks the page nothing`() = runBlocking {
        maps.load()
        val id = maps.add("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n")
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.page.say(saved(opened, "update", "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n\n## Hotels\n")) }
        until { maps.read(id).contains("Hotels") }
        withContext(Dispatchers.Main) { opened.model.undo() }
        val restore = nextRestore(opened)

        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n", restore.markdown)
        assertNull(restore.keep)
    }

    @Test
    fun `a link to the map on screen, or to one of its ideas, is written through its page`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        val opened = open(id)
        opened.page.linking = { command -> answering(command, "# Trip\n\n## Flights\n\n## Hotels\n") }

        val linked = withContext(Dispatchers.Main) { opened.model.linkHere("flights") } as LinkResult.Linked
        val command = opened.page.links.single()

        assertEquals(listOf(0), command.path)
        assertEquals("flights", command.id)
        assertEquals("✈️ Flights", command.name)
        assertEquals(MapLink(command.orbitId!!, command.anchor), linked.link)
        assertEquals(LinkResult.IdeaChanged, withContext(Dispatchers.Main) { opened.model.linkHere("gone") })
    }

    @Test
    fun `two links made one right after the other to the map on screen give it one id`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n\n## Hotels\n")
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        val opened = open(id, ready = MapMessage.Ready(TRIP_AND_HOTELS))
        var text = "# Trip\n\n## Flights\n\n## Hotels\n"
        opened.page.state = TRIP_AND_HOTELS
        opened.page.linking = { command -> answering(command, text).also { (_, saved) -> saved?.let { text = it } } }

        // The first link's save is on its way to the file as the second is made: the second keeps the id the first gave.
        val first = withContext(Dispatchers.Main) { opened.model.linkHere("flights") } as LinkResult.Linked
        val second = withContext(Dispatchers.Main) { opened.model.linkHere("hotels") } as LinkResult.Linked

        assertEquals(first.link.orbitId, second.link.orbitId)
        assertEquals(first.link.orbitId, opened.page.links[1].replacing)
        assertEquals(first.link.orbitId, MapOrbitId.read(text))
    }

    @Test
    fun `a link whose save crossed a change from elsewhere isn't made`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        val opened = open(id)
        // The page saves on the text it drew before the change came: the screen sets that save aside.
        opened.page.linking = { command -> answering(command, "# Trip\n\n## Flights\n").also { opened.page.revision -= 1 } }

        assertEquals(LinkResult.NotLinked(MapEditResult.KeptChanging), withContext(Dispatchers.Main) { opened.model.linkHere("flights") })
    }

    @Test
    fun `a map that can only be looked at refuses a link, saying why`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n")
        app.links = MapLinks(maps, app.privateLock.view, NO_SPARE_PAGE, words)
        val opened = open(id, ready = MapMessage.Ready(TRIP.copy(readOnly = "newer")))

        val result = withContext(Dispatchers.Main) { opened.model.linkHere() }

        assertEquals(LinkResult.NotLinked(MapEditResult.Newer), result)
        assertTrue(opened.page.links.isEmpty())
        assertNull(MapOrbitId.read(maps.read(id)))
    }

    @Test
    fun `the map opens at a link's idea, says which the page found, and finds one on itself`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n")
        val opened = open(id, fragment = "x3f9k2", ready = MapMessage.Ready(TRIP, FoundFragment("x3f9k2", "flights")))

        assertEquals("x3f9k2", opened.load.fragment)
        assertEquals(FoundFragment("x3f9k2", "flights"), ui(opened).fragment)

        opened.page.found = "flights"
        assertEquals("flights", withContext(Dispatchers.Main) { opened.model.findFragment("x3f9k2") })
        assertEquals("x3f9k2", opened.page.finds.single())
    }
}

/** A page that answers the links' jobs as the real one does: a link's save first, then its answer. */
private class LinksPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** The links the screen wrote through the page. */
    val links = mutableListOf<MapCommand.Link>()

    /** The fragments the screen asked the page to find. */
    val finds = mutableListOf<String>()

    /** The revision of the text the page last drew whole, which its saves say, as the real page's do. */
    var revision = 0

    /** The map as the page has it, which its saves say. */
    var state = TRIP

    /**
     * How the page answers a link: its answer, and the map's text it saves
     * first, if it changed anything. As the real page does, it keeps an id
     * the map has unless the app read it with that one (see web/map-links.ts).
     */
    var linking: (MapCommand.Link) -> Pair<LinkedIdea, String?> = { LinkedIdea(anchor = it.anchor, orbitId = it.orbitId) to null }

    /** The idea the page finds for a fragment. */
    var found: String? = null

    /** What the page puts back as a map closes with Edit as text open ([MapCommand.KeepLinksOf]). */
    var keeping: (MapCommand.KeepLinksOf) -> String? = { null }

    private var jobs = 0

    override fun send(command: MapCommand) {
        commands.trySend(command)

        if (command is MapCommand.Load) {
            revision = command.revision
        }
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        val value = when (val sent = command(++jobs)) {
            is MapCommand.Check -> protocolJson.encodeToJsonElement(CheckedMap.serializer(), CheckedMap("", 0, emptyList(), sent.text))
            is MapCommand.Link -> {
                links += sent
                val (answer, saved) = linking(sent)
                saved?.let { text -> say(MapMessage.Saved(kind = KIND_LINK, markdown = text, state = state, revision = revision)) }
                protocolJson.encodeToJsonElement(LinkedIdea.serializer(), answer)
            }
            is MapCommand.Find -> protocolJson.encodeToJsonElement(FoundIdea.serializer(), FoundIdea(found).also { finds += sent.fragment })
            is MapCommand.KeepLinksOf -> protocolJson.encodeToJsonElement(KeptText.serializer(), KeptText(keeping(sent)))
            else -> throw PageException("This test's page answers no ${sent::class.simpleName} jobs")
        }

        return protocolJson.decodeFromJsonElement(answer, value)
    }

    override suspend fun drawn() = Unit

    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

private class LinksApp(override val words: Words, maps: MapRepository) : MapApp {
    val pages = mutableListOf<LinksPage>()

    override var links: MapLinks? = null

    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, maps::changeStudy) { if (maps.writable.value) AnswersUnsaved.Storage else AnswersUnsaved.Newer }
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override fun takePage(): MapPage = LinksPage().also { pages += it }

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override val clipboard: IdeasClipboard get() = error("Nothing is copied in these tests")
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
