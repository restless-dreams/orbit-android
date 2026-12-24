package com.hyuchia.orbit.map

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.assistant.Allowances
import com.hyuchia.orbit.assistant.BeforeChange
import com.hyuchia.orbit.assistant.MapChange
import com.hyuchia.orbit.assistant.MapToolCatalog
import com.hyuchia.orbit.assistant.MapToolRunner
import com.hyuchia.orbit.assistant.MapTools
import com.hyuchia.orbit.assistant.MapToolsOnText
import com.hyuchia.orbit.assistant.ToolCallContext
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.TurnVersions
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.media.SoundPlayback
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.privacy.PrivateView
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        MapNode(id = "flights", text = "Flights", parentId = "trip", depth = 1, index = 0),
    ),
)

/**
 * The assistant's map tools on the map's screen: a call for the map it
 * shows goes through its page, with the map's id, the screen's reasons to
 * keep changes out, and the text the screen saves after it; and once the
 * screen closes, calls for its map run on its text.
 */
class MapToolsOnScreenTest {
    private val root: File = Files.createTempDirectory("orbit-map-tools-on-screen").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    /** The calls the spare page ran, by tool. */
    private val onText = mutableListOf<String>()

    private val tools = MapTools(
        lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())),
        maps,
        MutableStateFlow(PrivateView(locked = false)),
        MapToolsOnText(
            maps,
            MapToolRunner { markdown, name, _, _ ->
                onText += name
                if (name == "add_nodes") MapToolAnswer(ok = true, text = "Added it.", changed = true, markdown = "$markdown\n## Hotels\n") else MapToolAnswer(ok = true, text = "Read it.")
            },
        ),
    )

    private val app = ToolsApp(words, maps, tools)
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

    /** A turn on map `mapId`, as the engine gives one. */
    private inner class Turn(mapId: String) : ToolCallContext {
        override val place = TurnPlace(mapId, null, null)
        override val allowances = Allowances(readOtherMaps = true, changeOtherMaps = true, web = false, privateMaps = false)
        val versions = TurnVersions(tools::keepVersion)

        override suspend fun beforeChanging(mapId: String): BeforeChange = versions.beforeChanging(mapId)

        override fun touched(mapId: String, changed: Boolean, private: Boolean) = Unit

        override fun seen(address: String): Boolean = false

        suspend fun run(name: String, input: JsonObject) = tools.tools(place, allowances).first { it.definition.name == name }.run(input, this)
    }

    private class Opened(val model: MapViewModel, val page: ToolsPage, val store: ViewModelStore)

    /** Opens map `id` as its screen does, and waits for its page to be sent the map, which the page says it drew when `drawn`. */
    private suspend fun open(id: String, drawn: Boolean = true): Opened {
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app) } }
        val store = ViewModelStore()
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(store, factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()

        withContext(Dispatchers.Main) {
            model.setInsets(MapInsets(top = 64f, bottom = 96f))
            model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400))
        }

        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        page.loaded = load

        if (drawn) {
            withContext(Dispatchers.Main) { page.say(MapMessage.Ready(TRIP)) }
        }

        return Opened(model, page, store)
    }

    private suspend fun until(done: suspend () -> Boolean) {
        withTimeout(WAIT_MILLISECONDS) {
            while (!done()) {
                delay(20)
            }
        }
    }

    @Test
    fun `a call for the map on screen goes through its page with the map's id, and its change is the text the screen saves`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val turn = Turn(id)

        val outcome = turn.run("add_nodes", JsonObject(mapOf("parent_id" to JsonPrimitive("trip"), "outline" to JsonPrimitive("- Hotels"))))
        val saved = "# Trip\n\n## Flights\n\n## Hotels\n"

        // Tried first, then sent.
        val sent = JsonObject(mapOf("parent_id" to JsonPrimitive("trip"), "outline" to JsonPrimitive("- Hotels")))
        assertEquals(listOf(MapCommand.Tool(1, id, "add_nodes", sent, trial = true), MapCommand.Tool(2, id, "add_nodes", sent)), opened.page.tools)
        // Made on the map as the screen had it: the turn's Undo checks nothing came between its changes.
        assertEquals(listOf(MapChange(id, revisionOf(saved), revisionOf("# Trip\n\n## Flights\n"))), outcome.changes)
        until { maps.read(id) == saved }

        // The version before the assistant's changes is the map as the screen had it.
        val version = maps.versions(id).single { it.reason == VersionReason.Assistant }
        assertEquals("# Trip\n\n## Flights\n", maps.readVersion(id, version.time))
        assertEquals(emptyList<String>(), onText)
    }

    @Test
    fun `a call before the screen has drawn its map runs on the map's text, keeping the map as its file has it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id, drawn = false)
        val turn = Turn(id)

        val outcome = turn.run("add_nodes", JsonObject(mapOf("parent_id" to JsonPrimitive("trip"), "outline" to JsonPrimitive("- Hotels"))))

        assertEquals(true, outcome.ok)
        assertEquals(emptyList<MapCommand.Tool>(), opened.page.tools)
        assertEquals(listOf("add_nodes"), onText)
        val version = maps.versions(id).single { it.reason == VersionReason.Assistant }
        assertEquals("# Trip\n\n## Flights\n", maps.readVersion(id, version.time))
    }

    @Test
    fun `a change whose save the screen sets aside, as it crossed another change, isn't told as made`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        opened.page.stale = true
        val turn = Turn(id)

        val outcome = turn.run("add_nodes", JsonObject(mapOf("parent_id" to JsonPrimitive("trip"), "outline" to JsonPrimitive("- Hotels"))))

        assertEquals(false, outcome.ok)
        assertEquals(false, outcome.changed)
        assertEquals(emptyList<MapChange>(), outcome.changes)
        assertEquals(true, outcome.text.startsWith("The map changed meanwhile"))

        // One the screen never saved isn't said to be in the history.
        opened.page.stale = false
        opened.page.unsaved = true
        val unsaved = turn.run("add_nodes", JsonObject(mapOf("parent_id" to JsonPrimitive("trip"), "outline" to JsonPrimitive("- Hotels"))))

        assertEquals(false, unsaved.changed)
        assertEquals("The map can't be changed right now, so this change wasn't saved. Read the map again before you change it.", unsaved.text)
    }

    @Test
    fun `the screen keeps changes out while the path is made, saying why, and its map runs on its text once it closes`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n\n## Flights\n")
        val opened = open(id)
        val turn = Turn(id)

        withContext(Dispatchers.Main) { opened.model.startPath() }
        turn.run("update_node", JsonObject(mapOf("node_id" to JsonPrimitive("flights"), "status" to JsonPrimitive("done"))))

        assertEquals("the person is choosing the ideas to present it by", opened.page.tools.single().unchangeable)
        assertNull(MapUi().keptFromChanges)

        withContext(Dispatchers.Main) { opened.store.clear() }
        turn.run("read_map", JsonObject(emptyMap()))

        assertEquals(1, opened.page.tools.size)
        assertEquals(listOf("read_map"), onText)
    }
}

/** The map's page as these tests need it: a tool call saves its change first, as the real page does, then answers. */
private class ToolsPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** The tool calls the screen sent. */
    val tools = mutableListOf<MapCommand.Tool>()

    /** The map the page drew. */
    var loaded: MapCommand.Load? = null

    /** Whether the page's saves are of a revision before the screen's latest, as one that crossed a change from elsewhere. */
    var stale = false

    /** Whether the page answers a change without saving it, as one that can't be saved any more. */
    var unsaved = false

    override fun send(command: MapCommand) {
        commands.trySend(command)
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        val sent = command(tools.size + 1) as? MapCommand.Tool ?: throw PageException("This test's page answers only tool calls")
        tools += sent
        val load = loaded!!

        val value = if (sent.unchangeable == null && sent.name == "add_nodes") {
            if (!sent.trial && !unsaved) {
                listener?.invoke(MapMessage.Saved(kind = "assistant", markdown = "${load.markdown}\n## Hotels\n", state = TRIP, revision = if (stale) load.revision - 1 else load.revision))
            }

            MapToolAnswer(ok = true, text = if (sent.trial) "" else "Added 1 node.", changed = true, nodes = if (sent.trial) emptyList() else listOf("hotels"))
        } else {
            MapToolAnswer(ok = sent.unchangeable == null, text = sent.unchangeable ?: "Read it.")
        }

        return protocolJson.decodeFromJsonElement(answer, protocolJson.encodeToJsonElement(MapToolAnswer.serializer(), value))
    }

    override suspend fun drawn() = Unit

    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

private class ToolsApp(override val words: Words, maps: MapRepository, override val mapTools: MapTools) : MapApp {
    val pages = mutableListOf<ToolsPage>()

    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, maps::changeStudy) { if (maps.writable.value) AnswersUnsaved.Storage else AnswersUnsaved.Newer }
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override fun takePage(): MapPage = ToolsPage().also { pages += it }

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override val clipboard: IdeasClipboard get() = error("Nothing is copied in these tests")
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
