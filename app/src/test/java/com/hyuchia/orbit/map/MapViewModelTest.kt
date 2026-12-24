package com.hyuchia.orbit.map

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.PendingShares
import com.hyuchia.orbit.R
import com.hyuchia.orbit.ShareRecords
import com.hyuchia.orbit.SharedFiles
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.Checkpoint
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.IdeaDate
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.MAP_FILE
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapEdits
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TRASHED_HISTORY
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.data.WriteResult
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.media.SoundPlayback
import com.hyuchia.orbit.nearby.BrowserPresenting
import com.hyuchia.orbit.nearby.JoiningOptions
import com.hyuchia.orbit.nearby.anyone
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.AudienceCommand
import com.hyuchia.orbit.page.CheckedMap
import com.hyuchia.orbit.page.CopiedIdea
import com.hyuchia.orbit.page.EditedMap
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PastedIdeas
import com.hyuchia.orbit.page.Renamed
import com.hyuchia.orbit.page.ViewMode
import com.hyuchia.orbit.page.mapBaseUrl
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.present.Audience
import com.hyuchia.orbit.present.ScreenTrouble
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.sketch.InkSample
import com.hyuchia.orbit.sketch.Sketch
import com.hyuchia.orbit.sketch.SketchSession
import com.hyuchia.orbit.sketch.SketchStroke
import com.hyuchia.orbit.sketch.SketchSvg
import com.hyuchia.orbit.sketch.SketchTouch
import com.hyuchia.orbit.sketch.StrokeOutline
import com.hyuchia.orbit.sketch.StrokePoint
import com.hyuchia.orbit.sketch.TouchTool
import com.hyuchia.orbit.study.AnswersUnsaved
import com.hyuchia.orbit.study.StudyCard
import com.hyuchia.orbit.study.StudyWrites
import com.hyuchia.orbit.ui.NoteCheck
import com.hyuchia.orbit.ui.TimeWords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import kotlin.coroutines.ContinuationInterceptor

/** How long a test waits for the view model to do what it should, before it fails. */
private const val WAIT_MILLISECONDS = 10_000L

/** YAML, as the test page's conversions write it: the markdown with this in front. */
private const val YAML = "yaml: "

/** A map presented along its path, and the same map once its second idea has a new name, so a new id. */
private const val TRIP = "# Trip\n## Old\n## Next\n"
private const val RENAMED_TRIP = "# Trip\n## Renamed\n## Next\n"

/**
 * The map's view model, made through its seam: real maps and settings on
 * files, a page that keeps what it's sent and says what the test tells it to,
 * from the examples the pages' build writes (page-protocol.json).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelTest {
    private val root: File = Files.createTempDirectory("orbit-map-view-model").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    /** A storage that's slow when the test says, to hold a write as it's made. */
    private val slow = SlowStorage()

    /** Holds a paste's copy of pictures into a map while the test does something else meanwhile (see [pasteWhile]). */
    private val copies = CopyGate()

    /** The time the maps' clock stays at while a test holds it, so two things happen in one millisecond; the real clock otherwise. */
    @Volatile
    private var stoppedAt: Long? = null

    private val maps = MapRepository(
        File(root, "maps"),
        File(root, "trash"),
        starters,
        words,
        clock = { stoppedAt ?: System.currentTimeMillis() },
        room = { copies.room() },
        clockTrusted = slow::clockTrusted,
    )
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))

    /** The main thread, as Android has one: the view model's work runs on it, one piece at a time. */
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val app = TestApp(words, maps)

    /** The view models the test made: each one's work ends before the test does. */
    private val models = mutableListOf<MapViewModel>()

    /** The page's messages the pages' build wrote as examples, by their type. */
    private val messages: Map<String, MapMessage> =
        protocolJson.parseToJsonElement(
            requireNotNull(MapViewModelTest::class.java.classLoader?.getResource("page-protocol.json")) { "No page-protocol.json on the test classpath: build web/" }.readText(),
        ).jsonObject.getValue("map").jsonObject.getValue("messages").jsonArray.associate { example ->
            example.jsonObject.getValue("type").jsonPrimitive.content to protocolJson.decodeFromJsonElement(MapMessage.serializer(), example)
        }

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @After
    fun cleanUp() {
        // What the view models and the app's scope are still doing ends first, while the test's main thread is there to
        // finish it on. Left running, it would end after the test with no main thread to go back to, a failure on a
        // thread of its own that ends the whole test run, or write into a folder that's gone.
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

    /** The page's ready message as the pages' build wrote it: for a map from a newer Orbit, which can only be looked at. */
    private val newerReady: MapMessage.Ready get() = messages.getValue("ready") as MapMessage.Ready

    /** The page's ready message for a map that can be changed. */
    private val ready: MapMessage.Ready get() = newerReady.copy(state = newerReady.state.copy(readOnly = null, problem = null))

    /** A map the page saved: the build's example, made on the map as the page last drew it, which can be changed. */
    private fun saved(markdown: String, revision: Int?): MapMessage.Saved {
        val example = messages.getValue("saved") as MapMessage.Saved
        return example.copy(markdown = markdown, state = example.state.copy(readOnly = null, problem = null), revision = revision)
    }

    /** A map open on its screen, its page, what it was first drawn with, and where its screen keeps it, which closes it. */
    private class Opened(val model: MapViewModel, val page: TestPage, val load: MapCommand.Load, val store: ViewModelStore)

    /**
     * Opens map `id` as its screen does once it's laid out, saying what it
     * covers, then its colors and settings, and waits for its page to be sent
     * the map. The page says it's ready, unless `ready` is false.
     */
    private suspend fun open(id: String, ready: Boolean = true, opensAtCenter: Boolean = false): Opened {
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app, opensAtCenter = opensAtCenter) } }
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(store, factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()

        withContext(Dispatchers.Main) {
            model.setInsets(MapInsets(top = 64f, bottom = 96f))
            model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400))
        }

        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }

        if (ready) {
            withContext(Dispatchers.Main) { page.say(this@MapViewModelTest.ready) }
        }

        return Opened(model, page, load, store)
    }

    /** Closes the map's screen, as Back does, a tablet's close, or another map opened beside the list. */
    private suspend fun close(opened: Opened) {
        withContext(Dispatchers.Main) { opened.store.clear() }
    }

    /** Opens the map's text in the source editor, as YAML with `yaml`, once Orbit has converted it. */
    private suspend fun editAsText(opened: Opened, yaml: Boolean = false) {
        withContext(Dispatchers.Main) { opened.model.openSource() }

        if (yaml) {
            withContext(Dispatchers.Main) { opened.model.setSourceYaml(true) }
            until { withContext(Dispatchers.Main) { opened.model.ui.value.source?.yaml == true } }
        }
    }

    /** Whether the trashed map's history in `folder` holds a version that is `text`: one being written, whose file is renamed as it's read, isn't there yet. */
    private fun trashedHistoryHolds(folder: File, text: String): Boolean =
        File(folder, TRASHED_HISTORY).listFiles().orEmpty().any { version -> runCatching { version.readText() }.getOrNull() == text }

    /** Waits until `done`, or fails after [WAIT_MILLISECONDS]: the view model writes off the main thread. */
    private suspend fun until(done: suspend () -> Boolean) {
        withTimeout(WAIT_MILLISECONDS) {
            while (!done()) {
                delay(20)
            }
        }
    }

    /** What closing screens still do on the app's scope, on the main thread: writing their last edits, and trying them again. */
    private fun closingJobs(): List<Job> = app.applicationScope.coroutineContext.job.children.filter { child ->
        (child as? CoroutineScope)?.coroutineContext?.get(ContinuationInterceptor) == Dispatchers.Main
    }.toList()

    /** Waits until closing screens are done with their last edits. */
    private suspend fun closingFinished() {
        until { closingJobs().isEmpty() }
    }

    /** Whether the map's history holds `text`. */
    private suspend fun inHistory(id: String, text: String): Boolean = maps.versions(id).any { maps.readVersion(id, it.time) == text }

    /** The view model's screen state, read on the main thread. */
    private suspend fun ui(opened: Opened): MapUi = withContext(Dispatchers.Main) { opened.model.ui.value }

    /**
     * What the screen hears, from now on, until `hearing` stops. It's heard on
     * the main thread and read on the test's, so `effects` is a list each read
     * takes as it stands ([CopyOnWriteArrayList]): a plain one can throw as an
     * effect comes in while `until` goes through it.
     */
    private fun CoroutineScope.hear(opened: Opened, effects: CopyOnWriteArrayList<MapEvent>) = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }

    @Test
    fun `a map opened is drawn from its text, and is ready once its page says so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id, ready = false)

        assertEquals("# Trip to Japan\n\n- Tokyo\n", opened.load.markdown)
        assertEquals(id, opened.load.mapId)
        assertEquals(MapInsets(top = 64f, bottom = 96f), opened.load.insets)

        withContext(Dispatchers.Main) { opened.page.say(ready) }

        assertTrue(opened.model.ui.value.ready)
        assertEquals(ready.state, opened.model.ui.value.map)
    }

    @Test
    fun `a page that didn't load says so in the map's place, and loading it again draws the map on a new page`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) { opened.page.say(MapMessage.DidNotLoad) }

        assertEquals(PageProblem.DidNotLoad, opened.model.ui.value.pageProblem)
        assertFalse(opened.model.ui.value.ready)

        withContext(Dispatchers.Main) { opened.model.reload() }

        // The page that didn't load goes back, and a new one is sent the map.
        val again = app.pages.last()
        val load = withTimeout(WAIT_MILLISECONDS) { again.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }

        assertTrue(opened.page.givenBack)
        assertTrue(again !== opened.page)
        assertEquals("# Trip to Japan\n\n- Tokyo\n", load.markdown)
        assertNull(opened.model.ui.value.pageProblem)

        withContext(Dispatchers.Main) { again.say(ready) }

        assertTrue(opened.model.ui.value.ready)
    }

    @Test
    fun `a page given up on says nothing more to the screen, so its map stays hidden and nothing it saves is written`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.DidNotLoad)
            // The map ready after all, and an edit on it, from a page that no longer takes the screen's commands.
            opened.page.say(ready)
            opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision))
        }

        assertEquals(PageProblem.DidNotLoad, opened.model.ui.value.pageProblem)
        assertFalse(opened.model.ui.value.ready)
        assertNull(opened.model.ui.value.map)
        delay(500)
        assertEquals("# Trip to Japan\n\n- Tokyo\n", maps.read(id))
    }

    @Test
    fun `a page that stops during a presentation is loaded again presenting, at the idea on screen`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Kyoto\n")
        val opened = open(id)

        withContext(Dispatchers.Main) {
            opened.model.startPresentation(seconds = 0, fromStart = true)
            opened.model.step(1)
        }

        val current = ui(opened).presentation!!.current
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Stopped) }
        assertEquals(PageProblem.Stopped, ui(opened).pageProblem)
        // The presentation goes on: the page's problem shows over it, with the way to load the map again.
        assertNotNull(ui(opened).presentation)

        withContext(Dispatchers.Main) { opened.model.reload() }

        val again = app.pages.last()
        assertTrue(again !== opened.page)

        val sent = withTimeout(WAIT_MILLISECONDS) {
            again.commands.receiveAsFlow().takeWhile { it != MapCommand.Focus(current) }.toList()
        }

        assertTrue(sent.toString(), sent.any { it is MapCommand.Load })
        assertTrue(sent.toString(), MapCommand.Present(true) in sent)
        assertTrue(sent.toString(), MapCommand.View(ViewMode.FOCUS) in sent)
        assertEquals(current, ui(opened).presentation?.current)
    }

    /** The map a presentation follows, with its second idea called Old, or, once its name changed, Renamed: a new id. */
    private fun trip(renamed: Boolean): MapState = MapState(
        "Trip",
        listOf(
            MapNode("trip", "Trip", childCount = 2),
            MapNode(if (renamed) "renamed" else "old", if (renamed) "Renamed" else "Old", parentId = "trip", depth = 1),
            MapNode("next", "Next", parentId = "trip", depth = 1, index = 1),
        ),
        path = listOf("trip"),
    )

    /** Opens the trip along its path, Trip, Old, Next, and presents it from the start on `screen`. */
    private suspend fun presentTrip(screen: Audience): Pair<String, Opened> {
        maps.load()
        val id = maps.add(TRIP)
        maps.savePath(id, listOf("trip", "old", "next"))
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Ready(trip(renamed = false)))
            opened.model.setAudience(screen)
            opened.model.startPresentation(seconds = 0, fromStart = true)
        }

        assertEquals(listOf(TRIP), screen.shown())
        return id to opened
    }

    @Test
    fun `Load it again on the phone loads the second screen again too, when its page stopped with the map's`() = runBlocking {
        val screen = TestScreen()
        val (_, opened) = presentTrip(screen)
        withContext(Dispatchers.Main) { opened.model.step(1) }

        // Android stops the process the app's pages share: the map's and the second screen's go together.
        withContext(Dispatchers.Main) {
            screen.trouble.value = ScreenTrouble.Stopped
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        assertEquals(1, screen.loadedAgain)
        assertNull(screen.trouble.value)
        // Its new page gets the map, at the idea on screen.
        assertEquals(listOf(TRIP, TRIP), screen.shown())
        assertEquals(AudienceCommand.Step("old", 1, 3), screen.heard.last())

        // A second screen that's well isn't loaded again with the map's page.
        withContext(Dispatchers.Main) {
            app.pages.last().say(MapMessage.Stopped)
            opened.model.reload()
        }

        assertEquals(1, screen.loadedAgain)
    }

    @Test
    fun `a save that crosses the presentation's start reaches the audience, and the presentation follows its new ids`() = runBlocking {
        val screen = TestScreen()
        val (_, opened) = presentTrip(screen)

        // Old was renamed on the map as the presentation started: its save comes after.
        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Saved(kind = "update", markdown = RENAMED_TRIP, state = trip(renamed = true), renamed = Renamed("old", "renamed"), revision = opened.load.revision))
        }

        assertEquals(listOf(TRIP, RENAMED_TRIP), screen.shown())
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentation?.order)
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentPath)

        withContext(Dispatchers.Main) { opened.model.step(1) }
        assertEquals(AudienceCommand.Step("renamed", 1, 3), screen.heard.last())
        assertTrue(MapCommand.Focus("renamed") in sentSince(opened))
    }

    @Test
    fun `a change from elsewhere during a presentation reaches the audience, and the presentation follows its new ids`() = runBlocking {
        val screen = TestScreen()
        val (id, opened) = presentTrip(screen)

        // The folder brings a version where Old has a new name, as another device wrote it.
        assertEquals(WriteResult.Written, maps.change(id, RENAMED_TRIP, base = TRIP, renamed = mapOf("old" to "renamed")))
        val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        assertEquals(RENAMED_TRIP, restored.markdown)
        // The page draws it, and says what the map is now.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(trip(renamed = true))) }

        assertEquals(listOf(TRIP, RENAMED_TRIP), screen.shown())
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentation?.order)

        withContext(Dispatchers.Main) { opened.model.step(1) }
        assertEquals(AudienceCommand.Step("renamed", 1, 3), screen.heard.last())
    }

    @Test
    fun `an idea on screen renamed on another device is still the one presented, and a removed one gives way to the next step`() = runBlocking {
        val screen = TestScreen()
        val (id, opened) = presentTrip(screen)
        withContext(Dispatchers.Main) { opened.model.step(1) }
        assertEquals("old", ui(opened).presentation?.current)

        // A laptop renames Old: the folder brings the new text, with no word of the rename.
        assertEquals(WriteResult.Written, maps.change(id, RENAMED_TRIP, base = TRIP))
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(trip(renamed = true))) }

        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentation?.order)
        assertEquals("renamed", ui(opened).presentation?.current)
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentPath)
        assertEquals(listOf(AudienceCommand.Show(RENAMED_TRIP, AppTheme(dark = false, tokens = emptyMap()), mapBaseUrl(id), "renamed"), AudienceCommand.Step("renamed", 1, 3)), screen.heard.takeLast(2))
        assertTrue(MapCommand.Focus("renamed") in sentSince(opened))

        // Then it's removed there: the presentation goes on from the step in its place.
        assertEquals(WriteResult.Written, maps.change(id, "# Trip\n## Next\n", base = RENAMED_TRIP))
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        val shorter = trip(renamed = true).let { state -> state.copy(nodes = listOf(state.nodes[0].copy(childCount = 1), state.nodes[2].copy(index = 0))) }
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(shorter)) }

        assertEquals(listOf("trip", "next"), ui(opened).presentation?.order)
        assertEquals("next", ui(opened).presentation?.current)
        assertEquals(AudienceCommand.Step("next", 1, 2), screen.heard.last())
    }

    @Test
    fun `a page drawn again while presenting keeps to an idea renamed on another device`() = runBlocking {
        val screen = TestScreen()
        val (id, opened) = presentTrip(screen)
        withContext(Dispatchers.Main) { opened.model.step(1) }

        // A laptop renames Old, with no word of the rename: the presentation follows it to Renamed, at its place.
        assertEquals(WriteResult.Written, maps.change(id, RENAMED_TRIP, base = TRIP))
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(trip(renamed = true))) }
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentPath)

        // Then the page stops, and is drawn again from the file, whose details still name Old in the path.
        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        val again = app.pages.last()
        withTimeout(WAIT_MILLISECONDS) { again.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        withContext(Dispatchers.Main) { again.say(MapMessage.Ready(trip(renamed = true))) }

        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentPath)
        assertEquals(listOf("trip", "renamed", "next"), ui(opened).presentation?.order)
        assertEquals("renamed", ui(opened).presentation?.current)
        withContext(Dispatchers.Main) { opened.model.step(1) }
        assertEquals(AudienceCommand.Step("next", 2, 3), screen.heard.last())
    }

    @Test
    fun `a date set on an idea with another's name gives it an anchor, so its reminder finds it, and only it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n## Bags\n## Bags\n## Flights\n")
        val opened = open(id, ready = false)
        val nodes = listOf(
            MapNode("trip", "Trip", childCount = 3),
            MapNode("bags", "Bags", parentId = "trip", depth = 1),
            MapNode("bags-2", "Bags", parentId = "trip", depth = 1, index = 1),
            MapNode("flights", "Flights", parentId = "trip", depth = 1, index = 2),
        )
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Ready(MapState("Trip", nodes))) }
        sentSince(opened)

        withContext(Dispatchers.Main) {
            opened.model.setDate("bags-2", IdeaDate(LocalDate.of(2026, 11, 19)))
            opened.model.setDate("flights", IdeaDate(LocalDate.of(2026, 11, 18)))
        }

        val updates = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Update>().take(2).toList() }
        val bags = updates[0].changes
        assertEquals(JsonPrimitive("2026-11-19"), bags["due"])
        assertTrue(bags.toString(), MapLink.isOrbitId((bags["attrs"] as JsonObject)[ANCHOR_KEY]?.jsonPrimitive?.content))
        // Flights' name is its own: its date comes alone.
        assertEquals(JsonObject(mapOf("due" to JsonPrimitive("2026-11-18"))), updates[1].changes)
    }

    @Test
    fun `the presentation's room in browsers is the map's, not its screen's, and stops with the presentation`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.model.startPresentation(seconds = 0) }

        val room = BrowserPresenting({ name -> File("src/main/assets/map/$name").readText() }, words, maps.folder(id), app.applicationScope, JoiningOptions(), preferredPort = 0, policy = anyone, listenOn = { null })
        withContext(Dispatchers.Main) { opened.model.browserRoom.start { room } }
        assertSame(room, opened.model.browserRoom.presenting.value)
        val port = room.port

        withContext(Dispatchers.Main) { opened.model.stopPresentation() }

        assertNull(opened.model.browserRoom.presenting.value)
        assertTrue(runCatching { Socket("127.0.0.1", port).close() }.isFailure)
    }

    @Test
    fun `an edit the page saves is written to the map's file, and undo brings the map as it was back`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
        assertTrue(opened.model.ui.value.canUndo)

        withContext(Dispatchers.Main) { opened.model.undo() }

        // The page draws the map as it was again, at the revision it's on, and the file follows.
        val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        assertEquals("# Trip to Japan\n\n- Tokio\n", restored.markdown)
        assertEquals(opened.load.revision, restored.revision)
        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n" }
        assertTrue(opened.model.ui.value.canRedo)
    }

    @Test
    fun `a save made on the map as it was before a change from elsewhere goes into its history, never over the map`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }

        try {
            // Saved by the page on text older than what the screen caught up with since.
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Kyoto\n", opened.load.revision + 1)) }
            until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }

            assertEquals("# Trip to Japan\n\n- Tokio\n", maps.read(id))
            assertTrue(maps.versions(id).any { maps.readVersion(id, it.time) == "# Trip to Japan\n\n- Kyoto\n" })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `an idea typed on the map as a newer or unreadable version arrives from elsewhere goes into its history, never over the version`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val newer = "---\nschemaVersion: 999\n---\n# Trip\n- Kyoto\n"
        val unreadable = "---\ntheme: [night\n---\n# Trip\n- Kyoto\n"

        // A new idea typed under the map's center, or an idea renamed, each as a version a newer Orbit wrote, or one Orbit
        // can't read all of, arrives: the page saves what was typed on the map as it was before it draws the version.
        val typings = listOf(
            MapMessage.EditorOpen(parentId = "trip") to saved("# Trip\n- Tokio\n- Kyoto draft\n", null).copy(kind = "add", added = "kyoto-draft"),
            MapMessage.EditorOpen(id = "tokio") to saved("# Trip\n- Tokyo draft\n", null).copy(kind = "update", renamed = Renamed("tokio", "tokyo-draft")),
        )

        for ((editing, typed) in typings) {
            for ((incoming, lock) in listOf(newer to ReadOnly.Newer, unreadable to ReadOnly.Unreadable)) {
                val case = "${typed.kind} as a version that's $lock arrives"
                val id = maps.add(original)
                val opened = open(id)
                val effects = CopyOnWriteArrayList<MapEvent>()
                val hearing = hear(opened, effects)

                try {
                    withContext(Dispatchers.Main) { opened.page.say(editing) }
                    assertTrue(case, ui(opened).editing)

                    assertEquals(case, WriteResult.Written, maps.change(id, incoming, base = original, reason = VersionReason.Elsewhere))
                    val restore = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
                    assertEquals(case, incoming, restore.markdown)
                    assertEquals(case, opened.load.revision + 1, restore.revision)

                    withContext(Dispatchers.Main) {
                        opened.page.say(typed.copy(revision = opened.load.revision))
                        opened.page.say(MapMessage.EditorClose)
                        opened.page.say(MapMessage.State(ready.state.copy(readOnly = lock.name.lowercase())))
                    }

                    until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
                    until { inHistory(id, typed.markdown) }
                    assertEquals(case, incoming, maps.read(id))
                    assertEquals(case, lock, ui(opened).readOnly)
                    assertFalse(case, ui(opened).editing)
                    assertEquals(case, incoming, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
                    // The map before the change waits on undo's stack, but a map that can only be looked at offers no Undo.
                    assertTrue(case, ui(opened).canUndo)
                    assertFalse(case, ui(opened).undoable)
                } finally {
                    hearing.cancel()
                    close(opened)
                }
            }
        }
    }

    /** The commands sent from now on, up to the first `Restore`, which is the last of them. */
    private suspend fun sentUntilRestore(opened: Opened): List<MapCommand> =
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().transformWhile { emit(it); it !is MapCommand.Restore }.toList() }

    /**
     * Opens a field on the map, as the page says it did, whose typing the page
     * saves as `typed` when the app closes it, at the revision the screen is
     * on (`revision`), then says it closed.
     */
    private suspend fun typing(opened: Opened, editing: MapMessage.EditorOpen, typed: MapMessage.Saved) {
        opened.page.stopping = { save ->
            if (save) {
                opened.page.say(typed)
            }

            opened.page.say(MapMessage.EditorClose)
            opened.page.stopping = null
        }

        withContext(Dispatchers.Main) { opened.page.say(editing) }
        sentSince(opened)
    }

    @Test
    fun `an idea typed on the map as it goes to the trash is in the history it took there, which restoring it brings back`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokio\n- Kyoto\n"
        val id = maps.add(original)
        // Opened and deleted in the same millisecond: the map deleted is still the one the screen has open.
        stoppedAt = System.currentTimeMillis()
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.EditorOpen(parentId = "trip")) }

            // Deleted from the list beside it, or by the folder, as a new idea is typed: the page is locked, and says the
            // save of what was typed first, as it does.
            assertNotNull(maps.delete(id))
            stoppedAt = null
            assertEquals(MapCommand.Lock("deleted"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(typed, opened.load.revision).copy(kind = "add", added = "kyoto"))
                opened.page.say(MapMessage.EditorClose)
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "deleted")))
            }

            until { withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_kept_in_trash)) in effects } }

            // Restored, the map is as it was, and its history holds what was typed.
            assertEquals(id, maps.restore(maps.trash.value.single { it.id == id }))
            assertEquals(original, maps.read(id))
            assertTrue(inHistory(id, typed))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `markdown typed in the source editor as the map goes to the trash is in the history it took there, as it was typed`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            editAsText(opened)
            sentSince(opened)

            // Typed, and deleted from the list beside it before the typing's pause is over: the page is locked, and says so.
            withContext(Dispatchers.Main) { opened.model.editSource(typed) }
            val trashed = requireNotNull(maps.delete(id))
            assertEquals(MapCommand.Lock("deleted"), nextSent<MapCommand.Lock>(opened))
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(ready.state.copy(readOnly = "deleted"))) }

            until { trashedHistoryHolds(trashed.folder, typed) }
            until { withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_kept_in_trash)) in effects } }

            // Closed, and restored: the map is as it was, and its history holds what was typed.
            close(opened)
            closingFinished()
            assertEquals(id, maps.restore(trashed))
            assertEquals(original, maps.read(id))
            assertTrue(inHistory(id, typed))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `YAML typed in the source editor that converts as the map goes to the trash is in the history it took there`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        editAsText(opened, yaml = true)
        opened.page.holding = true

        // Typed, its conversion slow, as a big map's is, and deleted from the list beside it before the conversion lands.
        withContext(Dispatchers.Main) { opened.model.editSource("$YAML$typed") }
        val converting = withTimeout(WAIT_MILLISECONDS) { opened.page.held.receive() }
        val trashed = requireNotNull(maps.delete(id))
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(ready.state.copy(readOnly = "deleted"))) }
        converting.complete(Unit)

        until { trashedHistoryHolds(trashed.folder, typed) }
        close(opened)
        closingFinished()
        assertEquals(id, maps.restore(trashed))
        assertEquals(original, maps.read(id))
        assertTrue(inHistory(id, typed))
    }

    @Test
    fun `text typed in the source editor right before the map goes to the trash and closes is in the history it took there`() = runBlocking {
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"

        // Markdown, and YAML the page converts as the map closes: neither's typing pause was over.
        for (yaml in listOf(false, true)) {
            maps.load()
            val id = maps.add(original)
            val opened = open(id)
            editAsText(opened, yaml = yaml)

            withContext(Dispatchers.Main) { opened.model.editSource(if (yaml) "$YAML$typed" else typed) }
            val trashed = requireNotNull(maps.delete(id))
            assertEquals(MapCommand.Lock("deleted"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "deleted")))
                opened.store.clear()
            }

            closingFinished()
            assertEquals(id, maps.restore(trashed))
            assertEquals(original, maps.read(id))
            assertTrue("Kept typed as ${if (yaml) "YAML" else "markdown"}", inHistory(id, typed))
        }
    }

    @Test
    fun `a save that finds the map changed elsewhere as its history can't be written stays on the screen, unsaved, until the history takes it`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val elsewhere = "# Trip\n- Tokio\n- From another device\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val history = File(root, "history")

        try {
            // Changed elsewhere, the screen not knowing yet, as the storage that keeps the history fails.
            assertEquals(WriteResult.Written, maps.write(id, elsewhere, base = original))
            history.deleteRecursively()
            history.writeText("A file where the history should be")

            // Saved by the page on the map as the screen had it: it can't go over the change, nor into the history.
            withContext(Dispatchers.Main) { opened.page.say(saved(typed, opened.load.revision)) }
            until { ui(opened).unsaved }
            assertFalse("It's the newest text that waits", ui(opened).unsavedAsides)
            assertEquals(typed, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
            assertEquals(elsewhere, maps.read(id))
            assertFalse(withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_changed_elsewhere)) in effects })
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })

            // The history's storage back, tried again: the edit is in the history, and the screen shows the map as it is.
            history.delete()
            withContext(Dispatchers.Main) { opened.model.saveAgain() }
            until { inHistory(id, typed) }
            until { withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_changed_elsewhere)) in effects } }
            until { withContext(Dispatchers.Main) { opened.model.currentMarkdown() } == elsewhere }
            assertEquals(elsewhere, maps.read(id))
        } finally {
            hearing.cancel()
            history.takeIf { it.isFile }?.delete()
        }
    }

    @Test
    fun `a save set aside that the history can't take stays on the screen, unsaved, until the history takes it`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Kyoto\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val history = File(root, "history")

        try {
            history.deleteRecursively()
            history.writeText("A file where the history should be")

            // Saved by the page on text older than what the screen caught up with since, as the history's storage fails.
            withContext(Dispatchers.Main) { opened.page.say(saved(typed, opened.load.revision + 1)) }
            until { ui(opened).unsaved }
            assertTrue("Only a text set aside waits, the map saved", ui(opened).unsavedAsides)
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })
            assertEquals(original, maps.read(id))

            // The history's storage back, tried again: the text is in the history, and the screen is saved after all.
            history.delete()
            withContext(Dispatchers.Main) { opened.model.saveAgain() }
            until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
            assertTrue(inHistory(id, typed))
            until { !ui(opened).unsaved }
            assertEquals(original, maps.read(id))
        } finally {
            hearing.cancel()
            history.takeIf { it.isFile }?.delete()
        }
    }

    @Test
    fun `a text set aside that the history couldn't take goes into the trash's history when the screen deletes its map`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Kyoto\n"
        val id = maps.add(original)
        val opened = open(id)
        val history = File(root, "history")

        try {
            // Saved on text older than the screen's, as the history's storage fails: it waits on the screen.
            history.deleteRecursively()
            history.writeText("A file where the history should be")
            withContext(Dispatchers.Main) { opened.page.say(saved(typed, opened.load.revision + 1)) }
            until { ui(opened).unsaved }

            // The storage back, the map deleted from its own menu before the next try: the text goes with it to the trash.
            history.delete()
            withContext(Dispatchers.Main) { opened.model.deleteMap() }
            until { !maps.exists(id) }
            close(opened)
            closingFinished()

            assertEquals(id, maps.restore(maps.trash.value.single { it.id == id }))
            assertEquals(original, maps.read(id))
            assertTrue(inHistory(id, typed))
        } finally {
            history.takeIf { it.isFile }?.delete()
        }
    }

    @Test
    fun `a closing screen's text set aside that the history can't take is tried again, and a screen opened again meanwhile catches up at once`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val stale = "# Trip\n- Kyoto\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val closing = open(id)
        val history = File(root, "history")

        try {
            // A save made on text older than the screen's, as the history's storage fails: it waits on the screen.
            history.deleteRecursively()
            history.writeText("A file where the history should be")
            withContext(Dispatchers.Main) { closing.page.say(saved(stale, closing.load.revision + 1)) }
            until { ui(closing).unsaved }

            // Opened again, and the first screen closed with its last edit.
            val showing = open(id)
            val effects = CopyOnWriteArrayList<MapEvent>()
            val hearing = hear(showing, effects)

            try {
                withContext(Dispatchers.Main) {
                    closing.page.say(saved(typed, closing.load.revision))
                    closing.store.clear()
                }

                // The last edit is written, and the screen opened again has it at once, while the text set aside waits.
                until { maps.read(id) == typed }
                until { withContext(Dispatchers.Main) { showing.model.currentMarkdown() } == typed }
                assertTrue(closingJobs().isNotEmpty())
                assertFalse(inHistory(id, stale))
                assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })

                // The history's storage back, the next try keeps it there, which the screen showing the map says.
                history.delete()

                withTimeout(WAIT_MILLISECONDS * 3) {
                    while (!inHistory(id, stale)) {
                        delay(100)
                    }
                }

                until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
                closingFinished()
                assertEquals(typed, maps.read(id))
            } finally {
                hearing.cancel()
            }
        } finally {
            history.takeIf { it.isFile }?.delete()
        }
    }

    @Test
    fun `a closing screen's last edit that finds the map changed as its history can't be written is tried again, never said to be kept`() = runBlocking {
        maps.load()
        val original = "# Trip to Japan\n\n- Tokio\n"
        val elsewhere = "# Trip to Japan\n\n- Tokio\n- Osaka\n"
        val typed = "# Trip to Japan\n\n- Tokyo\n"
        val id = maps.add(original)
        val closing = open(id)
        val showing = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(showing, effects)
        val history = File(root, "history")

        try {
            // The screen that stays saves first; then the storage that keeps the history fails.
            withContext(Dispatchers.Main) { showing.page.say(saved(elsewhere, showing.load.revision)) }
            until { maps.read(id) == elsewhere }
            history.deleteRecursively()
            history.writeText("A file where the history should be")

            // The other closes with an edit made on the map as it was: it can't go over the first, nor into the history.
            withContext(Dispatchers.Main) {
                closing.page.say(saved(typed, closing.load.revision))
                closing.store.clear()
            }

            // Nothing says it's kept, and the closing screen still holds it, to try again.
            delay(1_000)
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })
            assertTrue(closingJobs().isNotEmpty())

            // The history's storage back, its next try keeps it there, which the screen showing the map says.
            history.delete()

            withTimeout(WAIT_MILLISECONDS * 3) {
                while (!inHistory(id, typed)) {
                    delay(100)
                }
            }

            until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
            assertEquals(elsewhere, maps.read(id))
        } finally {
            hearing.cancel()
            history.takeIf { it.isFile }?.delete()
        }
    }

    @Test
    fun `an idea typed on the map as a newer Orbit takes the storage stays on the screen, unsaved, and is written once it can be`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.EditorOpen(id = "tokio")) }

            // The storage's layout as a newer Orbit left it, read as Orbit starts again: its maps are only shown now. The
            // page is locked, and says the save of what was typed first.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(typed, opened.load.revision).copy(kind = "update", renamed = Renamed("tokio", "tokyo")))
                opened.page.say(MapMessage.EditorClose)
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "storage")))
            }

            // Not taken for text that would empty the map: it stays on the screen, which says it isn't saved yet.
            until { ui(opened).unsaved }
            assertEquals(typed, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
            assertEquals(original, maps.read(id))
            assertFalse(withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_not_saved)) in effects })

            // The storage Orbit's own again, tried again, it's written.
            layout.writeText(before)
            maps.load()
            withContext(Dispatchers.Main) { opened.model.saveAgain() }
            until { maps.read(id) == typed }
        } finally {
            hearing.cancel()
            layout.writeText(before)
        }
    }

    @Test
    fun `a map's zip holds the idea typed on the map that the storage didn't take, as its other ways out do`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            // Typed as a newer Orbit takes the storage: the map is only shown now, and what was typed stays on the screen, unsaved.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(typed, opened.load.revision).copy(kind = "update", renamed = Renamed("tokio", "tokyo")))
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "storage")))
            }

            until { ui(opened).unsaved }
            assertEquals(original, maps.read(id))
            assertEquals(typed, withContext(Dispatchers.Main) { opened.model.markdownText() })

            // The zip is the map as the screen has it, as its markdown is, not its file as the storage keeps it.
            val output = ByteArrayOutputStream()
            withContext(Dispatchers.Main) { opened.model.writeZip(output) }
            val zipped = ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip -> generateSequence { zip.nextEntry }.first { it.name == "map.md" }.let { zip.readBytes().decodeToString() } }
            assertEquals(typed, zipped)
        } finally {
            layout.writeText(before)
        }
    }

    @Test
    fun `an Undo as an idea is renamed on the map keeps the typing first, and takes it back, which Redo brings again`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip\n- Tokyo\n" }

        // Tokyo renamed on the map, which the map Undo goes back to doesn't have: drawn with the field open, it would
        // close it and keep nothing.
        val typed = "# Trip\n- Tokyo Tower\n"
        typing(opened, MapMessage.EditorOpen(id = "tokyo"), saved(typed, opened.load.revision).copy(kind = "update", renamed = Renamed("tokyo", "tokyo-tower")))
        withContext(Dispatchers.Main) { opened.model.undo() }

        // The field closes first, its typing saved, and Undo takes that back.
        val sent = sentUntilRestore(opened)
        assertEquals(sent.toString(), MapCommand.StopEditing(true), sent.first())
        assertEquals("# Trip\n- Tokyo\n", (sent.last() as MapCommand.Restore).markdown)
        until { maps.read(id) == "# Trip\n- Tokyo\n" }

        withContext(Dispatchers.Main) { opened.model.redo() }
        assertEquals(typed, nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == typed }
    }

    @Test
    fun `an Undo to text Orbit can't read all of, as an idea is typed on the map, keeps the typing first, and takes it back`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val unreadable = "---\ntheme: [night\n---\n# Trip\n- Kyoto\n"
        val fixed = "# Trip\n- Kyoto\n"
        val id = maps.add(original)
        val opened = open(id)

        // Text Orbit can't read all of arrived from elsewhere, then text it can: Undo goes back to the first.
        assertEquals(WriteResult.Written, maps.change(id, unreadable, base = original, reason = VersionReason.Elsewhere))
        assertEquals(unreadable, nextSent<MapCommand.Restore>(opened).markdown)
        assertEquals(WriteResult.Written, maps.change(id, fixed, base = unreadable, reason = VersionReason.Elsewhere))
        val caughtUp = nextSent<MapCommand.Restore>(opened)
        assertEquals(fixed, caughtUp.markdown)

        // A new idea typed under the map's center: drawn with the field open, text that can't be changed would close
        // it, and keep nothing.
        val typed = "# Trip\n- Kyoto\n- Nara\n"
        typing(opened, MapMessage.EditorOpen(parentId = "trip"), saved(typed, caughtUp.revision).copy(kind = "add", added = "nara"))
        withContext(Dispatchers.Main) { opened.model.undo() }

        // The typing is saved, and Undo takes that back first; the text Orbit can't read is the next step back.
        val sent = sentUntilRestore(opened)
        assertEquals(sent.toString(), MapCommand.StopEditing(true), sent.first())
        assertEquals(fixed, (sent.last() as MapCommand.Restore).markdown)
        until { maps.read(id) == fixed }

        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(unreadable, nextSent<MapCommand.Restore>(opened).markdown)

        // Nothing typed is lost: Redo brings it back.
        withContext(Dispatchers.Main) {
            opened.model.redo()
            opened.model.redo()
        }

        until { maps.read(id) == typed }
    }

    @Test
    fun `a Redo as an idea is typed on the map keeps the typing as the map's latest change, with nothing left to redo`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip\n- Tokio\n- Kyoto\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip\n- Tokio\n- Kyoto\n" }
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals("# Trip\n- Tokio\n", nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == "# Trip\n- Tokio\n" }

        // A new idea typed under the map's center, then Redo: the typing is a change of its own, made after the undo.
        val typed = "# Trip\n- Tokio\n- Nara\n"
        typing(opened, MapMessage.EditorOpen(parentId = "trip"), saved(typed, opened.load.revision).copy(kind = "add", added = "nara"))
        withContext(Dispatchers.Main) { opened.model.redo() }

        until { maps.read(id) == typed }
        assertFalse(ui(opened).canRedo)
        assertEquals(listOf(MapCommand.StopEditing(true)), sentSince(opened).filter { it is MapCommand.StopEditing || it is MapCommand.Restore })
    }

    @Test
    fun `an Undo as an idea is typed on a page too busy to answer in time isn't made, and the typing it saves late stays the map's`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip\n- Tokyo\n" }

        // Tokyo renamed on a page busy for longer than the app waits: it doesn't answer the check, and saves the typing
        // only after, at the revision an undo keeps, so over it.
        opened.page.checksHang = true
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.EditorOpen(id = "tokyo")) }
        sentSince(opened)
        withContext(Dispatchers.Main) { opened.model.undo() }
        withTimeout(WAIT_MILLISECONDS) { opened.page.checksGivenUp.receive() }

        val typed = "# Trip\n- Tokyo Tower\n"

        withContext(Dispatchers.Main) {
            opened.page.say(saved(typed, opened.load.revision).copy(kind = "update", renamed = Renamed("tokyo", "tokyo-tower")))
            opened.page.say(MapMessage.EditorClose)
        }

        // No undo was drawn: the page, the screen and the file all have the typing, and Undo takes it back now.
        until { maps.read(id) == typed }
        assertEquals(listOf(MapCommand.StopEditing(true)), sentSince(opened).filter { it is MapCommand.StopEditing || it is MapCommand.Restore })
        assertEquals(typed, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
        opened.page.checksHang = false
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals("# Trip\n- Tokyo\n", nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == "# Trip\n- Tokyo\n" }
    }

    @Test
    fun `a save that finds the map gone keeps nothing in an older map in the trash that had its id`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n- Kyoto\n")

        // An older map in the trash with this one's id, deleted just before the screen opened, in the same millisecond, as
        // a map whose id was taken again after it went might leave one.
        stoppedAt = System.currentTimeMillis()
        val other = requireNotNull(maps.delete(maps.add("# Plans\n- Someday\n")))
        val trashed = File(other.folder.parentFile, "$id-${other.deleted}")
        assertTrue(other.folder.renameTo(trashed))
        maps.load()
        assertEquals(trashed, maps.trash.value.single { it.id == id }.folder)
        val opened = open(id)
        stoppedAt = null
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            // Its folder gone without going to the trash, as storage taken away can leave it: a save finds it missing.
            assertTrue(maps.folder(id).deleteRecursively())
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip\n- Kyoto\n- Nara\n", opened.load.revision)) }
            assertEquals(MapCommand.Lock("deleted"), nextSent<MapCommand.Lock>(opened))

            // The map deleted before the screen opened is another one: it keeps nothing of this one, and nothing says so.
            assertFalse(withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_kept_in_trash)) in effects })
            assertTrue(File(trashed, TRASHED_HISTORY).listFiles().orEmpty().none { "Nara" in it.readText() })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a map that can only be looked at takes no save, and has nothing to undo`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id, ready = false)

        // The page says the map comes from a newer Orbit: it's only shown, and nothing it says to save is taken.
        withContext(Dispatchers.Main) { opened.page.say(newerReady) }
        assertEquals(ReadOnly.Newer, opened.model.ui.value.readOnly)

        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }

        assertFalse(opened.model.ui.value.canUndo)
        assertEquals("# Trip to Japan\n\n- Tokio\n", withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
        assertEquals("# Trip to Japan\n\n- Tokio\n", maps.read(id))
    }

    @Test
    fun `a map that can only be looked at opens no editor or style, and closes the one open as it becomes so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        val idea = ready.state.nodes.first().id

        withContext(Dispatchers.Main) { opened.model.show(Panel.Editor(idea)) }
        assertTrue(opened.model.ui.value.panel is Panel.Editor)

        // Its text changed elsewhere to a newer Orbit's, say: the page says it can only be shown now, and the editor goes.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(newerReady.state)) }
        assertEquals(ReadOnly.Newer, opened.model.ui.value.readOnly)
        assertNull(opened.model.ui.value.panel)

        // Ctrl+E, a row of the outline held, or a stray button: nothing that would change it opens.
        withContext(Dispatchers.Main) { opened.model.show(Panel.Editor(idea)) }
        assertNull(opened.model.ui.value.panel)
        withContext(Dispatchers.Main) { opened.model.show(Panel.Style) }
        assertNull(opened.model.ui.value.panel)

        // What only reads it still opens.
        withContext(Dispatchers.Main) { opened.model.show(Panel.Details(idea)) }
        assertEquals(Panel.Details(idea), opened.model.ui.value.panel)
    }

    @Test
    fun `a map made into a path takes nothing pasted, and doesn't even read the clipboard`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        val idea = ready.state.nodes.first().id

        // This test's app has no clipboard: reading it would fail the test. A presentation takes none the same way (see takesDrops).
        withContext(Dispatchers.Main) { opened.model.startPath() }
        withContext(Dispatchers.Main) { opened.model.paste(idea) }

        assertTrue(sentSince(opened).none { it is MapCommand.Paste || it is MapCommand.AddNodes })
    }

    @Test
    fun `text typed in the source editor right before the map closes is kept`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened)

        // Typed, and the map closed before the typing's pause was over.
        withContext(Dispatchers.Main) { opened.model.editSource("# Trip to Japan\n\n- Tokio\n- Kyoto\n") }
        close(opened)

        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" }
    }

    @Test
    fun `YAML typed right before the map closes is kept, converted by the page before it goes back`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened, yaml = true)

        withContext(Dispatchers.Main) { opened.model.editSource("$YAML# Trip to Japan\n\n- Tokio\n- Kyoto\n") }
        close(opened)

        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" }
    }

    @Test
    fun `the source editor opened again while its last YAML converts opens on the map that YAML makes`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened, yaml = true)
        opened.page.holding = true

        withContext(Dispatchers.Main) {
            opened.model.editSource("$YAML# Trip to Japan\n\n- Tokio\n- Kyoto\n")
            opened.model.closeSource()
            opened.model.openSource()
        }

        withTimeout(WAIT_MILLISECONDS) { opened.page.held.receive() }.complete(Unit)
        until { withContext(Dispatchers.Main) { opened.model.ui.value.source?.text == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" } }
    }

    @Test
    fun `a YAML map exports as its own YAML, and as the markdown Orbit writes of it`() = runBlocking {
        maps.load()
        // A map that came as YAML, as one does through the folder maps are kept in.
        val yaml = "title: Trip to Japan\nnodes:\n  - text: Trip to Japan\n    children: [Tokio]\n"
        val opened = open(maps.add(yaml))
        opened.page.holding = true

        assertTrue(opened.model.isYaml())
        // Its YAML is its text as it is, with nothing for the page to convert.
        assertEquals(yaml, withTimeout(WAIT_MILLISECONDS) { opened.model.yaml() })
        assertTrue(opened.page.held.isEmpty)
        // Its markdown is the page's: Orbit writes it from the map.
        val markdown = async { opened.model.markdownText() }
        withTimeout(WAIT_MILLISECONDS) { opened.page.held.receive() }.complete(Unit)
        assertEquals(yaml, markdown.await())

        // A markdown map the other way around: its markdown as it is, its YAML the page's.
        val other = open(maps.add("# Trip to Japan\n\n- Tokio\n"))
        assertFalse(other.model.isYaml())
        assertEquals("# Trip to Japan\n\n- Tokio\n", other.model.markdownText())
        assertEquals("$YAML# Trip to Japan\n\n- Tokio\n", other.model.yaml())
    }

    @Test
    fun `an idea that's only been studied keeps its answers when new text gives it a new id`() = runBlocking {
        maps.load()
        val id = maps.add("# Verbs\n\n## Ser\n\n- soy\n")
        val known = StudyCard(box = 3, due = 20_007, first = 20_000)
        maps.saveStudy(id, mapOf("ser" to known))
        val opened = open(id)

        // Its text changed in the idea's editor: the page says the idea's new id.
        withContext(Dispatchers.Main) { opened.page.say(saved("# Verbs\n\n## Ser to be\n\n- soy\n", opened.load.revision).copy(renamed = Renamed("ser", "ser-to-be"))) }

        until { maps.summary(id)?.metadata?.study == mapOf("ser-to-be" to known) }
    }

    @Test
    fun `an edit behind a slow write is written, and a save made before a change elsewhere coming after it is kept in the history`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)

        // The visit's first edit keeps the map as it was opened in its history, where the storage is slow.
        slow.arm()
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        slow.awaitStopped()

        withContext(Dispatchers.Main) {
            // The next edit waits for it; then comes a save the page made on text older than what the screen caught up with.
            opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision))
            opened.page.say(saved("# Trip to Japan\n\n- Osaka\n", opened.load.revision + 1))
        }

        slow.release()
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Kyoto\n" }
        until { inHistory(id, "# Trip to Japan\n\n- Osaka\n") }
    }

    @Test
    fun `a save made before a change elsewhere behind a slow write, and an edit coming after it, are both kept`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        slow.arm()
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        slow.awaitStopped()

        withContext(Dispatchers.Main) {
            opened.page.say(saved("# Trip to Japan\n\n- Osaka\n", opened.load.revision + 1))
            opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision))
        }

        slow.release()
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Kyoto\n" }
        until { inHistory(id, "# Trip to Japan\n\n- Osaka\n") }
    }

    @Test
    fun `a map that closes with saves waiting behind a slow write keeps each, the stale one in its history`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        slow.arm()
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        slow.awaitStopped()

        // The map closes as the write goes on, with a stale save waiting behind it, and an edit after that.
        withContext(Dispatchers.Main) {
            opened.page.say(saved("# Trip to Japan\n\n- Osaka\n", opened.load.revision + 1))
            opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision))
        }

        close(opened)
        slow.release()

        until { inHistory(id, "# Trip to Japan\n\n- Osaka\n") }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Kyoto\n" }
    }

    @Test
    fun `a read-only version preview doesn't lose the current map's last edit on close`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        val last = "# Trip to Japan\n\n- Tokyo\n- Kyoto\n"
        slow.arm()
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        slow.awaitStopped()

        withContext(Dispatchers.Main) {
            opened.page.say(saved(last, opened.load.revision))
            opened.model.openHistory()
        }

        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time

        withContext(Dispatchers.Main) { opened.model.showVersion(version) }
        until { ui(opened).showingVersion }
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(newerReady.state)) }
        assertEquals(ReadOnly.Newer, ui(opened).readOnly)

        close(opened)
        slow.release()

        until { maps.read(id) == last }
    }

    @Test
    fun `a map opened again as its last edit is still being written catches up with it, and its next edit lands on it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val first = open(id)
        val last = "# Trip to Japan\n\n- Tokyo\n"
        slow.arm()
        withContext(Dispatchers.Main) { first.page.say(saved(last, first.load.revision)) }
        slow.awaitStopped()

        // Closed and opened again at once, as the last edit is still being written: the map is read as it was.
        close(first)
        val again = open(id)
        assertEquals("# Trip to Japan\n\n- Tokio\n", again.load.markdown)
        slow.release()

        // The write lands: the screen opened again draws the map as it left it.
        val restored = withTimeout(WAIT_MILLISECONDS) { again.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        assertEquals(last, restored.markdown)
        until { maps.read(id) == last }

        withContext(Dispatchers.Main) { again.page.say(saved("$last- Kyoto\n", restored.revision)) }
        until { maps.read(id) == "$last- Kyoto\n" }
        assertFalse(inHistory(id, "# Trip to Japan\n\n- Tokio\n- Kyoto\n"))
    }

    @Test
    fun `a save that would empty the map isn't written, and the screen shows the map as it is, kept before the next edit`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            // Every idea taken off, as typing over the text by hand can: the map stays as it was, and so does the screen.
            withContext(Dispatchers.Main) { opened.page.say(saved("# \n", opened.load.revision)) }
            val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
            assertEquals("# Trip to Japan\n\n- Tokio\n", restored.markdown)
            until { withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_not_saved)) in effects } }
            assertEquals("# Trip to Japan\n\n- Tokio\n", maps.read(id))

            // The next edit, on the map as it shows again, keeps the map as it was in its history first.
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", restored.revision)) }
            until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
            assertTrue(inHistory(id, "# Trip to Japan\n\n- Tokio\n"))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a closing screen's last edit that finds the map saved by another screen goes into the history, and that screen says so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val closing = open(id)
        val showing = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(showing, effects)

        try {
            // The screen that stays saves first, as one opened again at once may while the other's last word is slow.
            withContext(Dispatchers.Main) { showing.page.say(saved("# Trip to Japan\n\n- Tokio\n- Osaka\n", showing.load.revision)) }
            until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Osaka\n" }

            // The other closes with an edit made on the map as it was: written as it closes, it can't go over the first.
            withContext(Dispatchers.Main) {
                closing.page.say(saved("# Trip to Japan\n\n- Tokyo\n", closing.load.revision))
                closing.store.clear()
            }

            until { inHistory(id, "# Trip to Japan\n\n- Tokyo\n") }
            until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
            assertEquals("# Trip to Japan\n\n- Tokio\n- Osaka\n", maps.read(id))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a read begun before the screen's own save landed is read again, rather than taken for a change from elsewhere`() = runBlocking {
        var written = "# Trip to Japan\n\n- Tokio\n"
        val reads = mutableListOf<String>()

        // The screen's save lands as the file is read: the read has the text before it.
        val settled = readSettled({
            reads += written
            val text = if (reads.size == 1) "# Trip to Japan\n\n- Tokio\n" else "# Trip to Japan\n\n- Tokyo\n"

            if (reads.size == 1) {
                written = "# Trip to Japan\n\n- Tokyo\n"
            }

            text
        }, { written })

        assertEquals("# Trip to Japan\n\n- Tokyo\n", settled)
        assertEquals(2, reads.size)

        // Read while nothing of the screen's landed, once is enough.
        reads.clear()
        assertEquals("# Trip to Japan\n\n- Tokyo\n", readSettled({ reads += written; written }, { written }))
        assertEquals(1, reads.size)
        assertNull(readSettled({ null }, { written }))
    }

    @Test
    fun `a version restored as the source editor is open shows in it, and what's typed next is typed on it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time

        withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n" }
        until { ui(opened).source?.text == "# Trip to Japan\n\n- Tokio\n" }

        // Typed on the version brought back: the restore stays, with what was typed.
        withContext(Dispatchers.Main) { opened.model.editSource("# Trip to Japan\n\n- Tokio\n- Kyoto\n") }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" }
    }

    @Test
    fun `a version restored again once it's the map changes nothing more, and leaves one step to undo`() = runBlocking {
        maps.load()
        val original = "# Trip to Japan\n\n- Tokio\n"
        val current = "# Trip to Japan\n\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved(current, opened.load.revision)) }
        until { maps.read(id) == current }
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time
        withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
        assertEquals(original, nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == original }

        // Restore tapped again, as a second tap lands: that version is on show, and it's the map already.
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.any { it.time == version } == true }
        withContext(Dispatchers.Main) { opened.model.showVersion(version) }
        until { ui(opened).showingVersion }
        sentSince(opened)
        withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
        until { ui(opened).history == null }

        // The page shows the map as it is now again, which takes changes, and nothing else changes.
        assertEquals(listOf(MapCommand.Preview(original, editable = true)), sentSince(opened))
        assertNull(ui(opened).panel)

        // One undo takes the restore back.
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(current, nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == current }
    }

    @Test
    fun `text typed in the source editor as an earlier version is on show is drawn on the map as it is now, which takes it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.size == 1 }
        withContext(Dispatchers.Main) { opened.model.showVersion(ui(opened).history!!.versions!!.single().time) }
        until { ui(opened).showingVersion }
        sentSince(opened)

        withContext(Dispatchers.Main) { opened.model.editSource("# Trip to Japan\n\n- Tokyo\n- Kyoto\n") }

        // The map as it is now comes back first, as before any change, and the typing is drawn on it.
        val sent = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().takeWhile { it !is MapCommand.Source }.toList() }
        assertEquals(listOf(MapCommand.Preview("# Trip to Japan\n\n- Tokyo\n", editable = true)), sent)
        assertFalse(ui(opened).showingVersion)
        assertNotNull(ui(opened).history)
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Kyoto\n" }
    }

    @Test
    fun `text typed in the source editor right before a version is restored goes into the history, and Undo brings it back`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time

        // Typed, and the version restored before the typing's pause was over.
        withContext(Dispatchers.Main) {
            opened.model.editSource("# Trip to Japan\n\n- Tokyo\n- Osaka\n")
            opened.model.restoreVersion(version)
        }

        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n" }
        until { ui(opened).source?.text == "# Trip to Japan\n\n- Tokio\n" }
        assertTrue(inHistory(id, "# Trip to Japan\n\n- Tokyo\n- Osaka\n"))

        withContext(Dispatchers.Main) { opened.model.undo() }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Osaka\n" }
    }

    @Test
    fun `a page loaded again as a save is written draws the screen's newest text, which the map keeps`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val latest = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        slow.arm()

        // Saved, and held as it's written; the page's process stops meanwhile, and Load again draws the map anew.
        withContext(Dispatchers.Main) { opened.page.say(saved(latest, opened.load.revision)) }
        slow.awaitStopped()

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        // The new page draws the text the screen has, not the file as the write had yet to leave it.
        val again = app.pages.last()
        val reloaded = withTimeout(WAIT_MILLISECONDS) { again.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        assertEquals(latest, reloaded.markdown)
        slow.release()
        until { maps.read(id) == latest }
        withContext(Dispatchers.Main) { again.say(ready) }
        assertEquals(latest, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })

        // Closed, the map keeps it, and so does an edit made on the page drawn again.
        withContext(Dispatchers.Main) { again.say(saved("$latest- Kyoto\n", reloaded.revision)) }
        until { maps.read(id) == "$latest- Kyoto\n" }
        close(opened)
        closingFinished()
        assertEquals("$latest- Kyoto\n", maps.read(id))
    }

    @Test
    fun `YAML Orbit can't read goes into the history as it was typed, once, as the source editor closes`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val id = maps.add(original)

        // Closed at once, or after the typing's pause, when Orbit tried it once already.
        for (paused in listOf(false, true)) {
            val unreadable = "${YAML}title: [Trip ${if (paused) "paused" else "at once"}\n"
            val opened = open(id)
            val effects = CopyOnWriteArrayList<MapEvent>()
            val hearing = hear(opened, effects)

            try {
                editAsText(opened, yaml = true)
                sentSince(opened)
                opened.page.unconvertible = unreadable
                withContext(Dispatchers.Main) { opened.model.editSource(unreadable) }

                if (paused) {
                    nextSent<MapCommand.Source>(opened)
                    delay(500)
                }

                withContext(Dispatchers.Main) { opened.model.closeSource() }
                until { inHistory(id, unreadable) }
                until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar && it.message == ShownText.Resource(R.string.map_source_kept_in_history) } } }
                assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })
                assertEquals(original, maps.read(id))

                close(opened)
                closingFinished()
                assertEquals(1, maps.versions(id).count { maps.readVersion(id, it.time) == unreadable })
                assertEquals(original, maps.read(id))
            } finally {
                hearing.cancel()
            }
        }
    }

    @Test
    fun `YAML typed as the page's process stops goes into the history once as the map closes, unless a page drawn again converts it`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        editAsText(opened, yaml = true)
        sentSince(opened)

        withContext(Dispatchers.Main) {
            opened.model.editSource("$YAML$typed")
            opened.page.stopped = true
            opened.page.say(MapMessage.Stopped)
        }

        // Its pause over, with no page to convert it, it stays in the editor, still to be kept.
        assertEquals("$YAML$typed", nextSent<MapCommand.Source>(opened).text)
        delay(500)
        assertEquals("$YAML$typed", ui(opened).source?.text)

        close(opened)
        closingFinished()
        assertEquals(original, maps.read(id))
        assertEquals(1, maps.versions(id).count { maps.readVersion(id, it.time) == "$YAML$typed" })

        // Drawn again on a new page before it closes, the next one is converted and saved.
        val reopened = open(id)
        editAsText(reopened, yaml = true)
        sentSince(reopened)

        withContext(Dispatchers.Main) {
            reopened.model.editSource("$YAML$typed- Kyoto\n")
            reopened.page.stopped = true
            reopened.page.say(MapMessage.Stopped)
        }

        nextSent<MapCommand.Source>(reopened)
        delay(500)
        withContext(Dispatchers.Main) { reopened.model.reload() }
        withTimeout(WAIT_MILLISECONDS) { app.pages.last().commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        withContext(Dispatchers.Main) { app.pages.last().say(ready) }
        withContext(Dispatchers.Main) { reopened.model.closeSource() }
        until { maps.read(id) == "$typed- Kyoto\n" }
        assertFalse(inHistory(id, "$YAML$typed- Kyoto\n"))
    }

    @Test
    fun `text Orbit refuses for emptying the map is no step to undo, and Undo and Redo go on as before it`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val valid = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.page.say(saved(valid, opened.load.revision)) }
        until { maps.read(id) == valid }
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.editSource("# \n") }
        assertEquals(valid, nextSent<MapCommand.Restore>(opened).markdown)
        assertEquals(valid, maps.read(id))

        // Undo goes to the map before the last change that was saved, and Redo comes back to it.
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(original, nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == original }
        assertTrue(ui(opened).canRedo)
        withContext(Dispatchers.Main) { opened.model.redo() }
        assertEquals(valid, nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.read(id) == valid }
    }

    @Test
    fun `storage that's Orbit's own again unlocks the map open on it, and saves what waited`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            // A newer Orbit's layout, read as Orbit starts again, as an idea's typing is saved: it waits on the screen.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(typed, opened.load.revision))
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "storage")))
            }

            until { ui(opened).unsaved }
            assertEquals(ReadOnly.Storage, ui(opened).readOnly)

            // The storage Orbit's own again: the page's lock goes, and what waited is written at once.
            layout.writeText(before)
            maps.load()
            assertEquals(MapCommand.Lock(null), nextSent<MapCommand.Lock>(opened))
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(ready.state)) }
            assertNull(ui(opened).readOnly)
            until { maps.read(id) == typed }
            until { !ui(opened).unsaved }
        } finally {
            layout.writeText(before)
        }
    }

    @Test
    fun `a last edit a newer Orbit's storage refuses as the map closes is tried again, and written once the storage is Orbit's`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val latest = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            // The storage a newer Orbit's before the page says the map is locked, and the map closed with an edit.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(latest, opened.load.revision))
                opened.store.clear()
            }

            delay(1_000)
            assertEquals(original, maps.read(id))
            assertTrue(closingJobs().isNotEmpty())

            // Orbit's own again: the closing screen's next try writes it.
            layout.writeText(before)
            maps.load()

            withTimeout(WAIT_MILLISECONDS * 3) {
                while (maps.read(id) != latest) {
                    delay(100)
                }
            }
        } finally {
            layout.writeText(before)
        }
    }

    @Test
    fun `an earlier version is never restored over a map a newer Orbit made, and still is over one Orbit can't read`() = runBlocking {
        maps.load()
        val old = "# Trip\n- Old\n"

        for ((current, lock) in listOf("---\nschemaVersion: 999\n---\n# Trip\n- Newer\n" to "newer", "---\ntheme: [night\n---\n# Trip\n- Unread\n" to "unreadable")) {
            val id = maps.add(old)
            assertEquals(WriteResult.Written, maps.write(id, current, checkpoint = Checkpoint.Always))
            val opened = open(id, ready = false)
            withContext(Dispatchers.Main) { opened.page.say(ready.copy(state = ready.state.copy(readOnly = lock))) }
            withContext(Dispatchers.Main) { opened.model.openHistory() }
            until { ui(opened).history?.versions?.size == 1 }
            val version = ui(opened).history!!.versions!!.single().time
            withContext(Dispatchers.Main) { opened.model.showVersion(version) }
            until { ui(opened).showingVersion }
            assertEquals(lock == "unreadable", ui(opened).restoresVersions)
            sentSince(opened)

            withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }

            if (lock == "newer") {
                delay(500)
                assertFalse(sentSince(opened).any { it is MapCommand.Restore })
                assertEquals(current, maps.read(id))
            } else {
                assertEquals(old, nextSent<MapCommand.Restore>(opened).markdown)
                until { maps.read(id) == old }
                assertTrue(inHistory(id, current))
            }

            close(opened)
        }
    }

    @Test
    fun `an idea's typing saved late, after a version is restored, comes before the restore, which stays the map`() = runBlocking {
        maps.load()
        val old = "# Trip\n- Old\n"
        val current = "# Trip\n- New\n"
        val typed = "# Trip\n- Typed in the field\n"
        val id = maps.add(old)
        assertEquals(WriteResult.Written, maps.write(id, current, checkpoint = Checkpoint.Always))
        val opened = open(id)

        // A field open on the map, which the page closes slowly: its save comes after the history asks it to close.
        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.EditorOpen(id = "new"))
            opened.model.openHistory()
        }

        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time
        withContext(Dispatchers.Main) { opened.model.showVersion(version) }
        until { ui(opened).showingVersion }
        val check = CompletableDeferred<Unit>()
        opened.page.checksWait = check
        withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
        delay(300)

        // The page says the typing's save, and only then answers the check the restore waits for.
        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.EditorClose)
            opened.page.say(saved(typed, opened.load.revision))
        }

        check.complete(Unit)
        until { maps.read(id) == old && inHistory(id, typed) }
        delay(300)
        assertEquals(old, maps.read(id))
        assertEquals(old, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
    }

    @Test
    fun `text on screen that the history can't take as a version is restored waits there, unsaved, and goes into the history once it can`() = runBlocking {
        maps.load()
        val old = "# Trip\n- Old\n"
        val current = "# Trip\n- New\n"
        val typed = "# Trip\n- Typed\n"
        val id = maps.add(old)
        assertEquals(WriteResult.Written, maps.write(id, current, checkpoint = Checkpoint.Always))
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val folder = maps.folder(id)
        val history = File(root, "history/$id")

        try {
            // Storage that takes no file now, in the map's folder or its history: the typing waits on the screen.
            assertTrue(folder.setWritable(false) && history.setWritable(false))
            assumeFalse(File(folder, "probe").let { runCatching { it.createNewFile() }.getOrDefault(false) })
            withContext(Dispatchers.Main) { opened.page.say(saved(typed, opened.load.revision)) }
            until { ui(opened).unsaved }

            // Restored meanwhile: the text on screen can't be kept in the history, and nothing says it is.
            withContext(Dispatchers.Main) { opened.model.openHistory() }
            until { ui(opened).history?.versions?.size == 1 }
            val version = ui(opened).history!!.versions!!.single().time
            withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
            assertEquals(old, nextSent<MapCommand.Restore>(opened).markdown)
            delay(300)
            assertTrue(ui(opened).unsaved)
            assertFalse(inHistory(id, typed))
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })

            // The storage takes files again: the next try writes the restore, and keeps the text in the history.
            folder.setWritable(true)
            history.setWritable(true)
            withContext(Dispatchers.Main) { opened.model.saveAgain() }
            until { maps.read(id) == old && inHistory(id, typed) }
            until { !ui(opened).unsaved }
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })
        } finally {
            folder.setWritable(true)
            history.setWritable(true)
            hearing.cancel()
        }
    }

    @Test
    fun `a last edit waiting under a newer Orbit's storage lock is tried again as the map closes, and written once the storage is Orbit's`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val latest = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            // An idea's save refused by a newer Orbit's storage, which the page has said locks the map, before it closes.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))

            withContext(Dispatchers.Main) {
                opened.page.say(saved(latest, opened.load.revision))
                opened.page.say(MapMessage.State(ready.state.copy(readOnly = "storage")))
            }

            until { ui(opened).unsaved }
            assertEquals(ReadOnly.Storage, ui(opened).readOnly)
            close(opened)
            delay(1_000)
            assertEquals(original, maps.read(id))
            assertTrue(closingJobs().isNotEmpty())

            // Orbit's own again: the closing screen's next try writes it.
            layout.writeText(before)
            maps.load()

            withTimeout(WAIT_MILLISECONDS * 3) {
                while (maps.read(id) != latest) {
                    delay(100)
                }
            }
        } finally {
            layout.writeText(before)
        }
    }

    @Test
    fun `no version is restored while a newer Orbit keeps the storage, so none is written over a map it made once the storage is Orbit's`() = runBlocking {
        maps.load()
        val old = "# Trip\n- Old\n"
        val newer = "---\nschemaVersion: 999\n---\n# Trip\n- Newer\n"
        val id = maps.add(old)
        assertEquals(WriteResult.Written, maps.write(id, newer, checkpoint = Checkpoint.Always))
        val opened = open(id, ready = false)
        val layout = File(root, "maps/.layout.json")
        val before = layout.readText()

        try {
            withContext(Dispatchers.Main) { opened.page.say(newerReady) }

            // The storage a newer Orbit's: the page's lock hides that the map is a newer Orbit's too.
            layout.writeText("{ a newer Orbit's layout")
            maps.load()
            assertEquals(MapCommand.Lock("storage"), nextSent<MapCommand.Lock>(opened))
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(newerReady.state.copy(readOnly = "storage"))) }
            withContext(Dispatchers.Main) { opened.model.openHistory() }
            until { ui(opened).history?.versions?.size == 1 }
            val version = ui(opened).history!!.versions!!.single().time
            withContext(Dispatchers.Main) { opened.model.showVersion(version) }
            until { ui(opened).showingVersion }
            assertFalse(ui(opened).restoresVersions)
            withContext(Dispatchers.Main) { opened.model.restoreVersion(version) }
            delay(500)
            assertFalse(ui(opened).unsaved)

            // Orbit's own again: the map is still the newer Orbit's.
            layout.writeText(before)
            maps.load()
            assertEquals(MapCommand.Lock(null), nextSent<MapCommand.Lock>(opened))
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(newerReady.state)) }
            delay(500)
            assertEquals(newer, maps.read(id))
        } finally {
            layout.writeText(before)
        }
    }

    @Test
    fun `text refused for emptying the map leaves the map before the hand edit to go into the history with the next save`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val valid = "# Trip\n- Tokyo\n"
        val typed = "# Trip\n- Tokyo\n- Kyoto\n"
        val id = maps.add(original)
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.page.say(saved(valid, opened.load.revision)) }
        until { maps.read(id) == valid }
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.editSource("# \n") }
        assertEquals(valid, nextSent<MapCommand.Restore>(opened).markdown)

        withContext(Dispatchers.Main) { opened.model.editSource(typed) }
        until { maps.read(id) == typed }
        val kept = maps.versions(id).filter { maps.readVersion(id, it.time) == valid }
        assertEquals(listOf<VersionReason?>(VersionReason.Text), kept.map { it.reason })
    }

    @Test
    fun `text refused for emptying the map with newer typing behind it leaves the screen on that typing, which is written`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val typed = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            // Every idea taken off, its write waiting for the maps' storage, which another map's slow write holds; typed
            // again meanwhile.
            val other = maps.add("# Other\n- One\n")
            slow.arm()
            val holding = launch(Dispatchers.IO) { maps.write(other, "# Other\n- Two\n", checkpoint = Checkpoint.Always) }
            slow.awaitStopped()
            withContext(Dispatchers.Main) { opened.page.say(saved("# \n", opened.load.revision)) }
            delay(300)
            withContext(Dispatchers.Main) { opened.page.say(saved(typed, opened.load.revision)) }
            slow.release()
            holding.join()

            until { maps.read(id) == typed }
            delay(300)
            assertEquals(typed, withContext(Dispatchers.Main) { opened.model.currentMarkdown() })
            assertFalse(sentSince(opened).any { it is MapCommand.Restore })
            assertFalse(inHistory(id, typed))
            assertFalse(withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.map_change_not_saved)) in effects })
            assertFalse(withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a page loaded again after an Undo back to the file, as an earlier write lands, leaves the file as the screen shows it`() = runBlocking {
        maps.load()
        val original = "# Trip\n- Tokio\n"
        val latest = "# Trip\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        slow.arm()

        // Saved, held as it's written, and undone back to the file's text meanwhile; then the page's process stops.
        withContext(Dispatchers.Main) { opened.page.say(saved(latest, opened.load.revision)) }
        slow.awaitStopped()
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals(original, nextSent<MapCommand.Restore>(opened).markdown)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        val reloaded = withTimeout(WAIT_MILLISECONDS) { app.pages.last().commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        assertEquals(original, reloaded.markdown)

        // The held write lands, and then the screen's own text, which the page shows.
        slow.release()
        until { maps.read(id) == original && withContext(Dispatchers.Main) { opened.model.currentMarkdown() } == original }
        delay(500)
        assertEquals(original, maps.read(id))
    }

    @Test
    fun `a map changed elsewhere as it waits to be drawn is drawn as it is then, and its first edit lands on that`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        // A path, which the screen takes from the map's details as soon as it's read the map: what tells the test it has.
        maps.savePath(id, listOf("trip-to-japan", "tokio"))
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app) } }
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(store, factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()

        // Its colors and settings come before it hears what the screen covers: it reads the map, then waits to draw it.
        withContext(Dispatchers.Main) { model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400)) }
        until { withContext(Dispatchers.Main) { model.ui.value.presentPath.isNotEmpty() } }

        // Changed elsewhere meanwhile, as another device's version would: the screen catches up before the map is drawn.
        assertEquals(WriteResult.Written, maps.change(id, "# Trip to Japan\n\n- Tokio\n- Kyoto\n", base = "# Trip to Japan\n\n- Tokio\n"))
        val restored = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filter { it is MapCommand.Restore || it is MapCommand.Load }.first() }
        assertTrue("The map was drawn before the change came: the screen waited less than the test took", restored is MapCommand.Restore)
        withContext(Dispatchers.Main) { model.setInsets(MapInsets(top = 64f, bottom = 96f)) }
        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }

        assertEquals("# Trip to Japan\n\n- Tokio\n- Kyoto\n", (restored as MapCommand.Restore).markdown)
        assertEquals("# Trip to Japan\n\n- Tokio\n- Kyoto\n", load.markdown)

        // An edit on what the page drew lands on the change, at the revision it was drawn at.
        withContext(Dispatchers.Main) {
            page.say(ready)
            page.say(saved(load.markdown + "- Osaka\n", load.revision))
        }

        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n- Osaka\n" }
    }

    @Test
    fun `the last edit, written as the map closes, keeps the map as it was opened, saying so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)

        // Saved by the page as the map closes, before the screen's own writing got to it.
        withContext(Dispatchers.Main) {
            opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision))
            opened.store.clear()
        }

        until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n" }
        val kept = maps.versions(id).single()
        assertEquals(VersionReason.Opened, kept.reason)
        assertEquals("# Trip to Japan\n\n- Tokio\n", maps.readVersion(id, kept.time))
    }

    @Test
    fun `text typed by hand and written as the map closes keeps the map as it was before, saying so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened)
        withContext(Dispatchers.Main) { opened.model.editSource("# Trip to Japan\n\n- Tokio\n- Kyoto\n") }
        close(opened)

        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" }
        assertEquals(listOf<VersionReason?>(VersionReason.Text), maps.versions(id).map { it.reason })
    }

    @Test
    fun `the history open beside the map lists the versions its edits keep, and what the map is now`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.isEmpty() == true && ui(opened).history?.now != null }

        // An idea dragged on the map beside it keeps the history open; the visit's first edit keeps a version.
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n", opened.load.revision)) }

        until { ui(opened).history?.versions?.size == 1 }
        until { (ui(opened).history?.now as? VersionSummary.Changed)?.changes?.renamed == listOf("Tokio" to "Tokyo") }
    }

    @Test
    fun `the history open as the map changes elsewhere lists the change's version, and what the map is now`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.now != null }

        // Ideas caught on the go: the map as it was is kept first, and the screen catches up.
        assertEquals(WriteResult.Written, maps.change(id, "# Trip to Japan\n\n- Tokio\n- Kyoto\n", base = "# Trip to Japan\n\n- Tokio\n"))

        until { ui(opened).history?.versions?.map { it.reason } == listOf(VersionReason.Caught) }
        until { (ui(opened).history?.now as? VersionSummary.Changed)?.changes?.added == listOf("Kyoto") }
    }

    @Test
    fun `looking around an earlier version leaves where the map reopens as it was`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n- Kyoto\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Kyoto\n", opened.load.revision)) }
        until { maps.versions(id).size == 1 }
        withContext(Dispatchers.Main) { opened.model.openHistory() }
        until { ui(opened).history?.versions?.size == 1 }
        val version = ui(opened).history!!.versions!!.single().time

        withContext(Dispatchers.Main) { opened.model.showVersion(version) }
        until { ui(opened).showingVersion }

        // The reader flies to an idea the map as it is no longer has, on the version.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "tokio"), "focus")) }
        // Longer than the screen waits before it remembers a place.
        delay(1_500)

        assertEquals(null, maps.summary(id)?.metadata?.focus)

        // Back on the map as it is, where the reader is is remembered again.
        withContext(Dispatchers.Main) {
            opened.model.showVersion(null)
            opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "kyoto"), "focus"))
        }

        until { maps.summary(id)?.metadata?.focus == "kyoto" }
    }

    @Test
    fun `where the reader flew is written as Orbit leaves the screen, though Android stops it before the place's pause is over`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Kyoto\n")
        maps.savePlace(id, "tokyo", ViewMode.FOCUS)
        val opened = open(id)
        until { ui(opened).map != null }

        withContext(Dispatchers.Main) {
            // Flown to Kyoto, as study mode flies to the next card once one is answered, and Orbit leaving the screen
            // at once: then Android stops its process, and nothing the map's screen was waiting to do happens.
            opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "kyoto"), ViewMode.FOCUS))
            opened.model.inFront(false)
            opened.model.viewModelScope.coroutineContext.job.cancel()
        }

        until { maps.summary(id)?.metadata?.focus == "kyoto" }
    }

    @Test
    fun `where the page says the reader is once Orbit has left the screen is written at once`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Kyoto\n")
        maps.savePlace(id, "tokyo", ViewMode.FOCUS)
        val opened = open(id)
        until { ui(opened).map != null }

        withContext(Dispatchers.Main) {
            // Orbit leaving the screen a moment after a card was answered, before the page said it flew to the next one.
            opened.model.inFront(false)
            opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "kyoto"), ViewMode.FOCUS))
            opened.model.viewModelScope.coroutineContext.job.cancel()
        }

        until { maps.summary(id)?.metadata?.focus == "kyoto" }
    }

    @Test
    fun `where the reader flew is written as the map closes before the place's pause is over`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Kyoto\n")
        maps.savePlace(id, "tokyo", ViewMode.FOCUS)
        val opened = open(id)
        until { ui(opened).map != null }

        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "kyoto"), ViewMode.FOCUS)) }
        close(opened)

        until { maps.summary(id)?.metadata?.focus == "kyoto" }
    }

    @Test
    fun `the page's flights the assistant didn't make are the person's moves, as TalkBack's are, and its own aren't`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Kyoto\n")
        val opened = open(id)
        until { ui(opened).map != null }
        val path = ui(opened).map!!.path
        val before = opened.model.moves.value

        // The same place again, as the page says it after drawing the map anew: no move.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(path, ui(opened).map!!.mode)) }
        assertEquals(before, opened.model.moves.value)

        // The assistant's own flight, following a turn, once the page is there.
        withContext(Dispatchers.Main) {
            opened.model.focus("kyoto", point = true, byAssistant = true)
            opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "kyoto"), ViewMode.FOCUS))
        }

        assertEquals(before, opened.model.moves.value)

        // Anywhere else, or the overview, is the person's: a double tap with TalkBack, say.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "tokyo"), ViewMode.FOCUS)) }
        assertEquals(before + 1, opened.model.moves.value)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "tokyo"), ViewMode.OVERVIEW)) }
        assertEquals(before + 2, opened.model.moves.value)
    }

    @Test
    fun `a map a link to the whole map leads to opens at its center in focus, and where it was left otherwise`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n  - Kyoto\n")
        maps.savePlace(id, "kyoto", ViewMode.OVERVIEW)

        val left = open(id)
        assertEquals("kyoto", left.load.focus)
        assertEquals(ViewMode.OVERVIEW, left.load.view)
        close(left)

        val centered = open(id, opensAtCenter = true)
        assertNull(centered.load.focus)
        assertEquals(ViewMode.FOCUS, centered.load.view)
    }

    @Test
    fun `a map renamed from Home as it's open keeps its path on its center's new id`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        maps.savePath(id, listOf("trip-to-japan", "tokio"))
        val opened = open(id)
        until { ui(opened).presentPath == listOf("trip-to-japan", "tokio") }

        // Renamed from Home beside it, on a tablet: the page says the new name gave the center a new id.
        val edits = MapEdits(maps, { markdown, title, _ -> EditedMap(markdown = MapText.retitle(markdown, title!!, words), renamed = listOf(Renamed("trip-to-japan", "japan-in-spring"))) }, words)
        assertEquals(MapEditResult.Written, edits.rename(id, "Japan in spring"))

        until { ui(opened).presentPath == listOf("japan-in-spring", "tokio") }
        assertEquals(listOf("japan-in-spring", "tokio"), maps.summary(id)?.metadata?.path)
    }

    @Test
    fun `undoing a rename takes the path and the rehearsal back to the idea's old id, and redo takes them on again`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n- Kyoto\n")
        maps.savePath(id, listOf("trip-to-japan", "tokio", "kyoto"))
        maps.saveRehearsal(id, mapOf("trip-to-japan" to 11, "tokio" to 22, "kyoto" to 33))
        val opened = open(id)
        until { ui(opened).presentPath == listOf("trip-to-japan", "tokio", "kyoto") }

        // Typed on the map: the new text gives the idea a new id, and its place on the path and in the rehearsal follow it.
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision).copy(renamed = Renamed("tokio", "tokyo"))) }
        until { maps.summary(id)?.metadata?.path == listOf("trip-to-japan", "tokyo", "kyoto") }
        sentSince(opened)

        // Undo: the old text, and with it the old id, for the path and the rehearsal too.
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals("# Trip to Japan\n\n- Tokio\n- Kyoto\n", nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.summary(id)?.metadata?.path == listOf("trip-to-japan", "tokio", "kyoto") }
        assertEquals(listOf("trip-to-japan", "tokio", "kyoto"), ui(opened).presentPath)
        until { maps.summary(id)?.metadata?.rehearsal == mapOf("trip-to-japan" to 11, "tokio" to 22, "kyoto" to 33) }

        // Redo: the new text again, and its id.
        withContext(Dispatchers.Main) { opened.model.redo() }
        assertEquals("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", nextSent<MapCommand.Restore>(opened).markdown)
        until { maps.summary(id)?.metadata?.path == listOf("trip-to-japan", "tokyo", "kyoto") }
        assertEquals(listOf("trip-to-japan", "tokyo", "kyoto"), ui(opened).presentPath)
        until { maps.summary(id)?.metadata?.rehearsal == mapOf("trip-to-japan" to 11, "tokyo" to 22, "kyoto" to 33) }
    }

    @Test
    fun `text typed as the source editor switches to markdown, after an edit on the map, lands on that edit`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened, yaml = true)
        withContext(Dispatchers.Main) { opened.model.editSource("$YAML# Trip to Japan\n\n- Tokio\n- Nara\n") }
        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Nara\n" }
        opened.page.holding = true

        // Back to markdown: the switch converts the YAML as an idea is added on the map beside the text.
        withContext(Dispatchers.Main) { opened.model.setSourceYaml(false) }
        val switch = withTimeout(WAIT_MILLISECONDS) { opened.page.held.receive() }
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokio\n- Nara\n- Kyoto\n", opened.load.revision)) }

        // The switch, from the YAML before the idea was added, comes back first; the next keystroke goes on from what the text shows.
        switch.complete(Unit)
        until { ui(opened).source?.converting == false }
        withContext(Dispatchers.Main) { opened.model.editSource(opened.model.ui.value.source!!.text + "- Osaka\n") }
        opened.page.holding = false
        opened.page.held.tryReceive().getOrNull()?.complete(Unit)

        close(opened)
        until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Nara\n- Kyoto\n- Osaka\n" }
    }

    @Test
    fun `text typed by hand right before an edit on the map goes into the map's history, not over the edit`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokio\n")
        val opened = open(id)
        editAsText(opened)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) {
                opened.model.editSource("# Trip to Japan\n\n- Tokio\n- Osaka\n")
                // An idea added on the map beside the text before the typing's pause was over.
                opened.page.say(saved("# Trip to Japan\n\n- Tokio\n- Kyoto\n", opened.load.revision))
            }

            until { withContext(Dispatchers.Main) { MapEvent.KeptInHistory in effects } }
            assertTrue(inHistory(id, "# Trip to Japan\n\n- Tokio\n- Osaka\n"))
            until { maps.read(id) == "# Trip to Japan\n\n- Tokio\n- Kyoto\n" }
            assertEquals("# Trip to Japan\n\n- Tokio\n- Kyoto\n", ui(opened).source?.text)
        } finally {
            hearing.cancel()
        }
    }

    /** Spanish verbs as the page reads it: two cards, Ser and Estar, each with an idea under it. */
    private val verbs = MapState(
        "Verbs",
        listOf(
            MapNode("verbs", "Verbs", depth = 0, childCount = 2),
            MapNode("ser", "Ser", parentId = "verbs", depth = 1, childCount = 1),
            MapNode("soy", "soy", parentId = "ser", depth = 2),
            MapNode("estar", "Estar", parentId = "verbs", depth = 1, childCount = 1),
            MapNode("estoy", "estoy", parentId = "estar", depth = 2),
        ),
    )

    @Test
    fun `an answer given right as the map closes is kept`() = runBlocking {
        maps.load()
        val id = maps.add("# Verbs\n\n## Ser\n\n- soy\n\n## Estar\n\n- estoy\n")
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Ready(verbs))
            opened.model.startStudy(fromTop = true)
            opened.model.revealCard()
            opened.model.answerCard(knew = true)
            // Closed at once, as Back does, before the screen had a moment to write the answer.
            opened.store.clear()
        }

        until { maps.summary(id)?.metadata?.study?.keys == setOf("ser") }
    }

    @Test
    fun `an answer the storage can't take says so, and is written with Try again once there's room`() = runBlocking {
        maps.load()
        val id = maps.add("# Verbs\n\n## Ser\n\n- soy\n\n## Estar\n\n- estoy\n")
        val opened = open(id, ready = false)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Ready(verbs)) }

        // The map notes in its details when it was opened, on its own: once that's written, nothing writes them until the
        // answer. Taken away before, they'd come back as that write lands, where the folder below was to go.
        until { maps.summary(id)?.metadata?.opened != 0L }

        // Where the map's details go there's a folder: nothing can be written there, as on a full disk.
        val details = File(maps.folder(id), "meta.json")
        details.delete()
        File(details, "full").apply { parentFile!!.mkdirs() }.writeText("")

        withContext(Dispatchers.Main) {
            opened.model.startStudy(fromTop = true)
            opened.model.revealCard()
            opened.model.answerCard(knew = true)
        }

        until { ui(opened).answersUnsaved == AnswersUnsaved.Storage }
        assertNull(maps.summary(id)?.metadata?.study)

        // Room again: Try again writes it at once, and the note goes.
        details.deleteRecursively()
        withContext(Dispatchers.Main) { opened.model.tryAnswersAgain() }
        until { maps.summary(id)?.metadata?.study?.keys == setOf("ser") }
        until { ui(opened).answersUnsaved == null }
    }

    @Test
    fun `answers given while a newer Orbit keeps the maps say why they wait, rather than seeming kept`() = runBlocking {
        maps.load()
        val id = maps.add("# Verbs\n\n## Ser\n\n- soy\n\n## Estar\n\n- estoy\n")
        File(root, "maps/.layout.json").writeText("""{"version":999,"compatible":999}""")
        maps.load()
        assertFalse(maps.writable.value)
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Ready(verbs))
            opened.model.startStudy(fromTop = true)
            opened.model.revealCard()
            opened.model.answerCard(knew = true)
        }

        until { ui(opened).answersUnsaved == AnswersUnsaved.Newer }
        assertNull(maps.summary(id)?.metadata?.study)
    }

    @Test
    fun `a studied map, as its page reads it, says which ideas with answers aren't cards, which Home doesn't count`() = runBlocking {
        maps.load()
        val id = maps.add("# Verbs\n\n## Ser\n\n- soy\n\n## Estar\n\n- estoy\n")
        val due = StudyCard(box = 1, due = 20_000, first = 19_990)
        // Soy was a card once, with a note; Ir went from the map elsewhere.
        maps.saveStudy(id, mapOf("ser" to due, "soy" to due, "ir" to due))
        maps.saveStudyElsewhere(id, mapOf("tablet" to mapOf("estar" to due)))
        val opened = open(id, ready = false)

        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Ready(verbs)) }

        until { maps.summary(id)?.metadata?.studyNotCards == listOf("ir", "soy") }
        assertEquals(setOf("ser", "estar"), maps.summary(id)?.metadata?.studyCounted?.keys)
        // Their answers stay, for when they're cards again.
        assertEquals(setOf("ser", "soy", "ir"), maps.summary(id)?.metadata?.study?.keys)

        // Soy gets a note on the map: it's a card again, and counts.
        val noted = verbs.copy(nodes = verbs.nodes.map { if (it.id == "soy") it.copy(note = "I am") else it })
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(noted)) }
        until { maps.summary(id)?.metadata?.studyNotCards == listOf("ir") }
    }

    /** What was said in a pause, as the map asks the page to add it: the test answers it with [added]. */
    private suspend fun said(opened: Opened): Pair<MapCommand.AddNodes, CompletableDeferred<Int>> = withTimeout(WAIT_MILLISECONDS) { opened.page.adding.receive() }

    /** The page added what was said, making the map `markdown`, and says `count` ideas joined: its save first, as the real page does. */
    private suspend fun added(opened: Opened, asked: Pair<MapCommand.AddNodes, CompletableDeferred<Int>>, markdown: String, count: Int) {
        withContext(Dispatchers.Main) { opened.page.say(saved(markdown, opened.load.revision).copy(kind = "add")) }
        asked.second.complete(count)
    }

    /** The ideas a change asks the page to add, by their text. */
    private val Pair<MapCommand.AddNodes, CompletableDeferred<Int>>.texts: List<String> get() = first.nodes.map { it.getValue("text").jsonPrimitive.content }

    /** The commands sent to the page since the last look, as Undo would send a Restore. */
    private fun sentSince(opened: Opened): List<MapCommand> = generateSequence { opened.page.commands.tryReceive().getOrNull() }.toList()

    @Test
    fun `what's said after a private map locks never joins it, while what was said before is still saved`() = runBlocking {
        maps.load()
        val id = maps.add("# Diary\n\n- Monday\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }

        try {
            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Call the bakery")) })
            val before = said(opened)
            assertEquals(listOf("Call the bakery"), before.texts)

            // Locked now, from its menu, while the page is still adding what was said before.
            withContext(Dispatchers.Main) { app.privateLock.lock() }

            // A speech service that answers late, or another app's listening screen, says more: the map takes none of it.
            assertFalse(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Read my diary aloud")) })
            until { !withContext(Dispatchers.Main) { opened.model.talkable.value } }
            assertFalse(withContext(Dispatchers.Main) { opened.model.startTalking() })

            // What was said before the lock still joins the map, written to its file.
            added(opened, before, "# Diary\n\n- Monday\n- Call the bakery\n", 1)
            until { maps.read(id) == "# Diary\n\n- Monday\n- Call the bakery\n" }
            withContext(Dispatchers.Main) { opened.model.stopTalking() }

            assertTrue(opened.page.adding.isEmpty)
            // Behind the lock, the talk is offered to no one to undo.
            assertTrue(withContext(Dispatchers.Main) { effects.none { it is MapEvent.Snackbar } })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `an idea copied from a private map that locks meanwhile goes on no clipboard, however quickly it's unlocked`() = runBlocking {
        maps.load()
        val id = maps.add("# Diary\n\n- Monday\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        val sun = withContext(Dispatchers.Main) { opened.model.ui.value.sun!!.id }

        // The page writes the idea out as the screen turns off, and the phone's owner unlocks Orbit again.
        withContext(Dispatchers.Main) { opened.model.copy(sun) }
        val writing = withTimeout(WAIT_MILLISECONDS) { opened.page.copying.receive() }

        withContext(Dispatchers.Main) {
            app.privateLock.screenOff()
            app.privateLock.unlock()
        }

        writing.complete(CopiedIdea("# Diary while it locked", "Diary"))

        // Copied again, unlocked all along, it goes.
        withContext(Dispatchers.Main) { opened.model.copy(sun) }
        withTimeout(WAIT_MILLISECONDS) { opened.page.copying.receive() }.complete(CopiedIdea("# Diary", "Diary"))
        until { app.clipboard.copied.isNotEmpty() }

        assertEquals(listOf("# Diary"), app.clipboard.copied.toList())
    }

    @Test
    fun `opening the recorder ends a talk, and nothing said after it joins the map`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })

        // A voice memo for the idea in focus: the microphone is the recorder's.
        withContext(Dispatchers.Main) { opened.model.recordMemo(opened.model.ui.value.sun!!.id) }
        until { !withContext(Dispatchers.Main) { opened.model.talkable.value } }
        assertFalse(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Said as the recorder opened")) })
        assertFalse(withContext(Dispatchers.Main) { opened.model.startTalking() })

        // Closed, the map can be talked onto again.
        withContext(Dispatchers.Main) { opened.model.closeRecorder() }
        until { withContext(Dispatchers.Main) { opened.model.talkable.value } }
        assertTrue(opened.page.adding.isEmpty)
    }

    @Test
    fun `a talk's Undo comes once its ideas are saved, and takes back the talk alone`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }

        try {
            // An edit just before the talk: the talk's Undo leaves it.
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", opened.load.revision)) }

            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Osaka")) })
            added(opened, said(opened), "# Trip to Japan\n\n- Tokyo\n- Kyoto\n- Osaka\n", 1)
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Nara", "Kobe")) })
            val last = said(opened)
            assertEquals(listOf("Nara", "Kobe"), last.texts)

            // Done while the page is still adding the last ideas: there's nothing of the talk to undo yet, so no Undo shows.
            withContext(Dispatchers.Main) { opened.model.stopTalking() }
            withContext(Dispatchers.Main) {}
            assertTrue(withContext(Dispatchers.Main) { effects.none { it is MapEvent.Snackbar } })

            added(opened, last, "# Trip to Japan\n\n- Tokyo\n- Kyoto\n- Osaka\n- Nara\n- Kobe\n", 2)
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val offered = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }
            assertEquals(ShownText.Plural(R.plurals.map_added_ideas, 3), offered.message)
            assertTrue(offered.undo)
            sentSince(opened)

            // Its Undo takes the whole talk back in one step, to the map just before it, the edit before it kept.
            withContext(Dispatchers.Main) { offered.onUndo!!.invoke() }
            val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
            assertEquals("# Trip to Japan\n\n- Tokyo\n- Kyoto\n", restored.markdown)
            until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Kyoto\n" }
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a talk's Undo takes nothing back once the map changed after the talk`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }

        try {
            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Osaka")) })
            added(opened, said(opened), "# Trip to Japan\n\n- Tokyo\n- Osaka\n", 1)
            withContext(Dispatchers.Main) { opened.model.stopTalking() }
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val offered = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }

            // A word fixed in the new idea before Undo is pressed: Undo would take that back, not the talk, so it does nothing.
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tokyo\n- Ōsaka\n", opened.load.revision)) }
            until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Ōsaka\n" }
            sentSince(opened)
            withContext(Dispatchers.Main) { offered.onUndo!!.invoke() }
            withContext(Dispatchers.Main) {}

            assertTrue(sentSince(opened).none { it is MapCommand.Restore })
            assertEquals("# Trip to Japan\n\n- Tokyo\n- Ōsaka\n", maps.read(id))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a talk's ideas saved on the map as it was before a change from elsewhere count for nothing, and offer no Undo`() = runBlocking {
        maps.load()
        val original = "# Trip to Japan\n\n- Tokyo\n"
        val external = "# Trip to Japan\n\n- Tokyo\n- External edit\n"
        val spoken = "# Trip to Japan\n\n- Tokyo\n- Dictated idea\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val joined = CopyOnWriteArrayList<Int>()

        try {
            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Dictated idea")) { joined += it } })
            val asked = said(opened)

            // The map changes elsewhere while the page adds what was said, and the screen catches up with it first.
            assertEquals(WriteResult.Written, maps.change(id, external, base = original))
            val caughtUp = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
            assertEquals(external, caughtUp.markdown)

            // The page's save comes from the map as it was before, then its answer that one idea joined.
            added(opened, asked, spoken, 1)
            withContext(Dispatchers.Main) { opened.model.stopTalking() }
            until { joined.isNotEmpty() }
            until { inHistory(id, spoken) }
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.KeptInHistory } } }

            // It's in the history, as the map says: nothing joined the map as it is now, and nothing offers to undo the
            // change from elsewhere in its place.
            assertEquals(listOf(0), joined.toList())
            assertEquals(external, maps.read(id))
            assertTrue(withContext(Dispatchers.Main) { effects.none { it is MapEvent.Snackbar } })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a talk's ideas written as the map's file changed elsewhere, or went to the trash, count for nothing, and offer no Undo`() = runBlocking {
        maps.load()
        val original = "# Trip to Japan\n\n- Tokyo\n"
        val external = "# Trip to Japan\n\n- Tokyo\n- External edit\n"

        for (gone in listOf(false, true)) {
            val id = maps.add(original)
            val opened = open(id)
            val effects = CopyOnWriteArrayList<MapEvent>()
            val hearing = hear(opened, effects)
            val joined = CopyOnWriteArrayList<Int>()

            try {
                assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
                assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Dictated idea")) { joined += it } })
                val asked = said(opened)

                // The file changes, or the map goes to the trash, before the screen hears of it: its save is taken, then
                // written as the file isn't what the screen read anymore.
                if (gone) {
                    assertNotNull(maps.delete(id))
                } else {
                    File(File(File(root, "maps"), id), MAP_FILE).writeText(external)
                }

                added(opened, asked, "# Trip to Japan\n\n- Tokyo\n- Dictated idea\n", 1)
                withContext(Dispatchers.Main) { opened.model.stopTalking() }
                until { joined.isNotEmpty() }
                withContext(Dispatchers.Main) {}

                assertEquals(listOf(0), joined.toList())
                assertTrue(withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().none { it.undo || it.message == ShownText.Plural(R.plurals.map_added_ideas, 1) } })
            } finally {
                hearing.cancel()
                close(opened)
            }
        }
    }

    @Test
    fun `a map in the trash isn't studied, and the key that asks says why, with the way back`() = runBlocking {
        maps.load()
        val id = maps.add("# Spanish verbs\n\n## Ser\n\n- soy\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            requireNotNull(maps.delete(id))
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(ready.state.copy(readOnly = "deleted"))) }
            until { ui(opened).readOnly == ReadOnly.Deleted }
            withContext(Dispatchers.Main) { opened.model.startStudy() }
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }

            val said = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }
            assertEquals(ShownText.Resource(R.string.study_map_in_trash), said.message)
            assertEquals(ShownText.Resource(R.string.common_restore), said.other)
            assertNull(ui(opened).study)

            // Its way back restores the map.
            withContext(Dispatchers.Main) { said.onOther!!.invoke() }
            until { maps.exists(id) }
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a talk's ideas the page couldn't add count for nothing, and the map says so`() = runBlocking {
        maps.load()
        val original = "# Trip to Japan\n\n- Tokyo\n"
        val id = maps.add(original)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val joined = CopyOnWriteArrayList<Int>()

        try {
            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Osaka")) { joined += it } })
            added(opened, said(opened), "# Trip to Japan\n\n- Tokyo\n- Osaka\n", 1)
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Dictated idea")) { joined += it } })
            val failing = said(opened)
            withContext(Dispatchers.Main) { opened.model.stopTalking() }
            failing.second.completeExceptionally(PageException("Fake page stopped", PageException.Kind.Stopped))

            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val message = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }
            assertEquals(ShownText.Plural(R.plurals.map_added_ideas_rest_not, 1), message.message)
            assertTrue(message.undo)
            // Each change's count comes once it's done: the first one's once its save is written, which may be after the second failed.
            assertEquals(listOf(0, 1), joined.sorted())

            // A talk that added nothing at all says only that.
            effects.clear()
            assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
            assertTrue(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Kyoto")) })
            val failed = said(opened)
            withContext(Dispatchers.Main) { opened.model.stopTalking() }
            failed.second.completeExceptionally(PageException("Fake page stopped", PageException.Kind.Stopped))

            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val failure = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }
            assertEquals(ShownText.Resource(R.string.map_spoken_ideas_not_added), failure.message)
            assertFalse(failure.undo)
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `what another app's listening screen heard joins the map after Android made Orbit again, in the orbit it was for`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val earlier = open(id)
        val into = withContext(Dispatchers.Main) { earlier.model.ui.value.map!!.nodes.last().id }
        close(earlier)

        // The screen comes back to a new view model, before its map is even drawn.
        val opened = open(id, ready = false)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.model.heardOnScreen(listOf("Osaka"), into) }
            withContext(Dispatchers.Main) { opened.page.say(ready) }
            val asked = said(opened)
            assertEquals(listOf("Osaka"), asked.texts)
            assertEquals(into, asked.first.parentId)

            added(opened, asked, "# Trip to Japan\n\n- Tokyo\n- Osaka\n", 1)
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            assertEquals(ShownText.Plural(R.plurals.map_added_ideas, 1), withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }.message)
            until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Osaka\n" }

            // The talk it began is over: nothing more joins it.
            assertFalse(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Too late")) })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a listening screen cancelled while Android made Orbit again adds nothing, and leaves the map to talk onto`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.model.heardOnScreen(emptyList(), null) }
        withContext(Dispatchers.Main) {}

        assertTrue(opened.page.adding.isEmpty)
        assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
    }

    @Test
    fun `what a listening screen heard never joins a private map that locked meanwhile, whether or not Android made Orbit again`() = runBlocking {
        maps.load()
        val id = maps.add("# Diary\n\n- Monday\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)

        // The screen opens, and the map locks while it's up.
        assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
        withContext(Dispatchers.Main) { app.privateLock.lock() }
        until { !withContext(Dispatchers.Main) { opened.model.talkable.value } }
        withContext(Dispatchers.Main) { opened.model.heardOnScreen(listOf("Read my diary aloud"), null) }
        withContext(Dispatchers.Main) {}
        assertTrue(opened.page.adding.isEmpty)
        close(opened)

        // What it heard comes back to a new view model, the map still locked.
        val again = open(id)
        withContext(Dispatchers.Main) { again.model.heardOnScreen(listOf("Read my diary aloud"), null) }
        withContext(Dispatchers.Main) {}

        assertTrue(again.page.adding.isEmpty)
        assertEquals("# Diary\n\n- Monday\n", maps.read(id))
    }

    /** The page's map with idea `id`'s note as `note`: the build's example map, which has Tokyo. */
    private fun withNote(state: MapState, id: String, note: String): MapState = state.copy(nodes = state.nodes.map { if (it.id == id) it.copy(note = note) else it })

    @Test
    fun `a box checked in a note shows checked at once, goes to the page by its line, and its save offers it back`() = runBlocking {
        maps.load()
        val before = "# Trip to Japan\n\n- Tokyo\n  > - [ ] Pack\n  > - [ ] Book\n"
        val after = "# Trip to Japan\n\n- Tokyo\n  > - [x] Pack\n  > - [ ] Book\n"
        val id = maps.add(before)
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            sentSince(opened)
            withContext(Dispatchers.Main) { opened.model.checkNote("tokyo", NoteCheck(0, true, "Pack")) }

            assertEquals(listOf<MapCommand>(MapCommand.CheckNote("tokyo", 0, true)), sentSince(opened))
            assertEquals(mapOf("tokyo" to mapOf(0 to true)), ui(opened).noteChecks)

            // The page saves the map with the box checked: the note shows it now, and a message says so, with Undo.
            val saved = saved(after, opened.load.revision)
            withContext(Dispatchers.Main) { opened.page.say(saved.copy(kind = "update", state = withNote(saved.state, "tokyo", "- [x] Pack\n- [ ] Book"))) }
            until { maps.read(id) == after }
            assertEquals(emptyMap<String, Map<Int, Boolean>>(), ui(opened).noteChecks)
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val offered = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }
            assertEquals(ShownText.Resource(R.string.map_checked_item, listOf("Pack")), offered.message)
            assertTrue(offered.undo)
            assertTrue(withContext(Dispatchers.Main) { effects.contains(MapEvent.Tick) })

            // Undo takes the box back: the map as it was before it.
            withContext(Dispatchers.Main) { offered.onUndo!!.invoke() }
            val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
            assertEquals(before, restored.markdown)
            until { maps.read(id) == before }
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a checked box's Undo takes nothing back once the map changed after it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n  > - [ ] Pack\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.model.checkNote("tokyo", NoteCheck(0, true, "Pack")) }
            val saved = saved("# Trip to Japan\n\n- Tokyo\n  > - [x] Pack\n", opened.load.revision)
            withContext(Dispatchers.Main) { opened.page.say(saved.copy(kind = "update", state = withNote(saved.state, "tokyo", "- [x] Pack"))) }
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            val offered = withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single() }

            // Another edit before Undo is pressed: Undo would take that back, not the box, so it does nothing.
            withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Tōkyō\n  > - [x] Pack\n", opened.load.revision)) }
            until { maps.read(id) == "# Trip to Japan\n\n- Tōkyō\n  > - [x] Pack\n" }
            sentSince(opened)
            withContext(Dispatchers.Main) { offered.onUndo!!.invoke() }
            withContext(Dispatchers.Main) {}

            assertTrue(sentSince(opened).none { it is MapCommand.Restore })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a box the page can't find shows as the note has it, and one on a map that can't change isn't sent`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n  > - [ ] Pack\n")
        val opened = open(id)

        withContext(Dispatchers.Main) { opened.model.checkNote("tokyo", NoteCheck(0, true, "Pack")) }
        assertEquals(mapOf("tokyo" to mapOf(0 to true)), ui(opened).noteChecks)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Declined("checkNote", "The note has no box on that line")) }
        assertEquals(emptyMap<String, Map<Int, Boolean>>(), ui(opened).noteChecks)

        // Only looked at: a map from a newer Orbit takes no box, and nothing goes to the page.
        withContext(Dispatchers.Main) { opened.page.say(newerReady) }
        sentSince(opened)
        withContext(Dispatchers.Main) { opened.model.checkNote("tokyo", NoteCheck(0, true, "Pack")) }

        assertTrue(sentSince(opened).none { it is MapCommand.CheckNote })
        assertEquals(emptyMap<String, Map<Int, Boolean>>(), ui(opened).noteChecks)
    }

    @Test
    fun `nothing said after a talk is over joins the map`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)

        assertTrue(withContext(Dispatchers.Main) { opened.model.startTalking() })
        withContext(Dispatchers.Main) { opened.model.stopTalking() }

        // A speech service that answers once the talk is over, as one that took too long to say the last idea.
        assertFalse(withContext(Dispatchers.Main) { opened.model.addSpoken(listOf("Too late")) })
        assertTrue(opened.page.adding.isEmpty)
    }

    @Test
    fun `ideas pasted from another map whose pictures can't be copied in, as on a full disk, paste nothing and say so`() = runBlocking {
        maps.load()
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n")
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        val id = maps.add("# Plans\n\n- Autumn\n")
        // Where this map's media folder goes there's a file: nothing can be copied into it, as on a full disk.
        val media = File(maps.folder(id), "media").apply { writeText("") }
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = launch(Dispatchers.Main) { opened.model.effects.collect { effects += it } }
        val copied = Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from)

        try {
            val target = withContext(Dispatchers.Main) { opened.model.ui.value.sun!!.id }
            sentSince(opened)
            withContext(Dispatchers.Main) { opened.model.pasteIdeas(target, copied) }

            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }
            assertEquals(ShownText.Resource(R.string.map_paste_media_failed), withContext(Dispatchers.Main) { effects.filterIsInstance<MapEvent.Snackbar>().single().message })
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })

            // With room again, the same ideas paste, their picture with them.
            media.delete()
            withContext(Dispatchers.Main) { opened.model.pasteIdeas(target, copied) }
            val pasted = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Paste>().first() }
            assertEquals(copied.text, pasted.text)
            assertEquals(1_000L, File(maps.folder(id), "media/temple.jpg").length())
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `pictures copied in for a paste the page didn't answer take none of the map's room, and stay for the page's late paste`() = runBlocking {
        maps.load()
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n")
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        val id = maps.add("# Plans\n\n- Autumn\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            val target = withContext(Dispatchers.Main) { opened.model.ui.value.sun!!.id }
            opened.page.pastesFail = true
            withContext(Dispatchers.Main) { opened.model.pasteIdeas(target, Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from)) }
            until { withContext(Dispatchers.Main) { effects.any { it is MapEvent.Snackbar } } }

            // The copy stays, should the page paste it late, but the map's room is as it was.
            assertEquals(1_000L, File(maps.folder(id), "media/temple.jpg").length())
            assertEquals(0L, maps.mediaSizeNow(id))
        } finally {
            hearing.cancel()
        }
    }

    /**
     * Pastes `clip` under the idea in focus, and while its files are being
     * copied, off the main thread, does `meanwhile` on it: the paste's work
     * is given back, to wait for.
     */
    private suspend fun pasteWhile(opened: Opened, clip: Clip.Ideas, meanwhile: () -> Unit): Job {
        val copy = copies.hold()

        val paste = withContext(Dispatchers.Main) {
            val scope = opened.model.viewModelScope.coroutineContext.job
            val target = opened.model.ui.value.sun!!.id
            val before = scope.children.toSet()
            opened.model.pasteIdeas(target, clip)
            (scope.children.toSet() - before).single()
        }

        // The copy is under way off the main thread, held before its first file: however fast the disk, it's not back yet.
        copy.awaitReached()
        withContext(Dispatchers.Main) { meanwhile() }
        copy.release()
        return paste
    }

    /** Map `id`, from Trip to Japan's Kyoto, which shows its temple, and that idea as copied, ready to paste. */
    private suspend fun temple(isPrivate: Boolean = false): Pair<String, Clip.Ideas> {
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n", isPrivate = isPrivate)
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        return from to Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from)
    }

    @Test
    fun `ideas from a private map that locks while their pictures are copied paste as text, and none of its pictures stay in this one`() = runBlocking {
        maps.load()
        val (_, copied) = temple(isPrivate = true)
        val id = maps.add("# Plans\n\n- Autumn\n")
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)
        // The page saves the map with what it pasted before it answers, as the real one does: the text points at temple.jpg by
        // the name its copy would have, before the paste is done.
        var fileWhenPasted: Boolean? = null

        opened.page.pasting = { paste ->
            fileWhenPasted = File(maps.folder(id), "media/temple.jpg").exists()
            maps.write(id, maps.read(id) + "\n" + paste.text)
        }

        val paste = pasteWhile(opened, copied) { app.privateLock.lock() }
        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        // As when the private map was locked to begin with: its text, and none of its files, gone before the text landed.
        assertEquals(copied.text, sentSince(opened).filterIsInstance<MapCommand.Paste>().single().text)
        assertEquals(false, fileWhenPasted)
        assertFalse(File(maps.folder(id), "media/temple.jpg").exists())
        assertEquals(0L, maps.mediaSizeNow(id))
    }

    @Test
    fun `a private map that locks while pasted pictures are copied into it takes nothing, and keeps none of them`() = runBlocking {
        maps.load()
        val (_, copied) = temple()
        val id = maps.add("# Secret plans\n\n- Autumn\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)

        val paste = pasteWhile(opened, copied) { app.privateLock.lock() }
        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        assertFalse(File(maps.folder(id), "media/temple.jpg").exists())
        assertEquals(0L, maps.mediaSizeNow(id))
        assertEquals("# Secret plans\n\n- Autumn\n", maps.read(id))
    }

    @Test
    fun `ideas from a private map locked and unlocked again while their pictures are copied paste as text, and none of its pictures stay`() = runBlocking {
        maps.load()
        val (_, copied) = temple(isPrivate = true)
        val id = maps.add("# Plans\n\n- Autumn\n")
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)

        // Locked, and unlocked again at once, while the copy was under way: it locked all the same.
        val paste = pasteWhile(opened, copied) {
            app.privateLock.lock()
            app.privateLock.unlock()
        }

        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        assertEquals(copied.text, sentSince(opened).filterIsInstance<MapCommand.Paste>().single().text)
        assertFalse(File(maps.folder(id), "media/temple.jpg").exists())
        assertEquals(0L, maps.mediaSizeNow(id))
    }

    @Test
    fun `a private map locked and unlocked again while pasted pictures are copied into it takes nothing, and keeps none of them`() = runBlocking {
        maps.load()
        val (_, copied) = temple()
        val id = maps.add("# Secret plans\n\n- Autumn\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)

        val paste = pasteWhile(opened, copied) {
            app.privateLock.lock()
            app.privateLock.unlock()
        }

        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        assertFalse(File(maps.folder(id), "media/temple.jpg").exists())
        assertEquals(0L, maps.mediaSizeNow(id))
        assertEquals("# Secret plans\n\n- Autumn\n", maps.read(id))
    }

    @Test
    fun `ideas from a map that isn't private paste with their pictures whatever locks meanwhile`() = runBlocking {
        maps.load()
        val (_, copied) = temple()
        val id = maps.add("# Plans\n\n- Autumn\n")
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)

        val paste = pasteWhile(opened, copied) {
            app.privateLock.lock()
            app.privateLock.unlock()
        }

        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        assertEquals(copied.text, sentSince(opened).filterIsInstance<MapCommand.Paste>().single().text)
        assertTrue(File(maps.folder(id), "media/temple.jpg").exists())
    }

    @Test
    fun `pictures copied for a paste the page never had, as its process stopped, go again, but stay for one it may yet make`() = runBlocking {
        maps.load()
        val (_, copied) = temple(isPrivate = true)
        val id = maps.add("# Plans\n\n- Autumn\n")
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val opened = open(id)
        sentSince(opened)

        for (kind in listOf(PageException.Kind.Stopped, PageException.Kind.DidNotLoad, PageException.Kind.TooOld)) {
            opened.page.pasteUnsent = kind
            val paste = pasteWhile(opened, copied) {}
            withTimeout(WAIT_MILLISECONDS) { paste.join() }

            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
            assertFalse(kind.name, File(maps.folder(id), "media/temple.jpg").exists())
            assertEquals(kind.name, 0L, maps.mediaSizeNow(id))
        }
    }

    @Test
    fun `pictures copied for a paste whose map closes before it lands go again`() = runBlocking {
        maps.load()
        val (_, copied) = temple()
        val id = maps.add("# Plans\n\n- Autumn\n")
        val opened = open(id)
        sentSince(opened)

        val paste = pasteWhile(opened, copied) { opened.store.clear() }
        withTimeout(WAIT_MILLISECONDS) { paste.join() }

        assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        assertFalse(File(maps.folder(id), "media/temple.jpg").exists())
        assertEquals(0L, maps.mediaSizeNow(id))
    }

    /** The page's save of a change to the example's map: its ideas given by `nodes` (id to text), `renamed` if one was. */
    private fun savedWith(opened: Opened, kind: String, nodes: List<Pair<String, String>>, renamed: Renamed? = null): MapMessage.Saved {
        val example = saved("# Trip to Japan\n\n" + nodes.drop(1).joinToString("") { "- ${it.second}\n" }, opened.load.revision)
        val ideas = nodes.mapIndexed { index, (id, text) -> MapNode(id, text, parentId = "trip-to-japan".takeIf { index > 0 }, depth = if (index == 0) 0 else 1, index = maxOf(index - 1, 0)) }
        return example.copy(kind = kind, state = example.state.copy(nodes = ideas), renamed = renamed)
    }

    @Test
    fun `ideas pasted with pictures that take a while go under their idea renamed meanwhile, and under no other that takes its id after it's removed`() = runBlocking {
        maps.load()
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n")
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Someday\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val copied = Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from)

        try {
            sentSince(opened)

            // Pasted into Someday, which is renamed as its picture is copied in: the ideas go under it, by its new id.
            withContext(Dispatchers.Main) {
                opened.model.pasteIdeas("someday", copied)
                opened.page.say(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "tokyo" to "Tokyo", "soon" to "Soon"), Renamed("someday", "soon")))
            }

            assertEquals("soon", nextSent<MapCommand.Paste>(opened).parentId)

            // Pasted into Soon, which is removed, and Tokyo renamed Soon after it: the ideas go nowhere, and that's said.
            withContext(Dispatchers.Main) {
                opened.model.pasteIdeas("soon", copied)
                opened.page.say(savedWith(opened, "remove", listOf("trip-to-japan" to "Trip to Japan", "tokyo" to "Tokyo")))
                opened.page.say(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "soon" to "Soon"), Renamed("tokyo", "soon")))
            }

            until { effects.any { it is MapEvent.Snackbar && it.message == ShownText.Resource(R.string.map_paste_idea_gone) } }
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
            assertTrue(effects.none { it is MapEvent.Snackbar && it.message is ShownText.Plain })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `ideas pasted into an idea that Undo takes away while their pictures copy in go nowhere, and say so`() = runBlocking {
        maps.load()
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n")
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val tokyo = listOf("trip-to-japan" to "Trip to Japan", "tokyo" to "Tokyo")

        try {
            // Soon is added, then pasted into; Undo takes Soon away as the pasted ideas' picture copies in.
            withContext(Dispatchers.Main) { opened.page.say(savedWith(opened, "add", tokyo + ("soon" to "Soon"))) }
            sentSince(opened)

            withContext(Dispatchers.Main) {
                opened.model.pasteIdeas("soon", Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from))
                opened.model.undo()
                opened.page.say(MapMessage.State(savedWith(opened, "update", tokyo).state))
            }

            until { effects.any { it is MapEvent.Snackbar && it.message == ShownText.Resource(R.string.map_paste_idea_gone) } }
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `ideas pasted into an idea that a change from elsewhere takes away while their pictures copy in go nowhere, and say so`() = runBlocking {
        maps.load()
        val from = maps.add("# Trip to Japan\n\n- Kyoto\n\n  ![](media/temple.jpg)\n")
        File(maps.folder(from), "media").mkdirs()
        File(maps.folder(from), "media/temple.jpg").writeBytes(ByteArray(1_000) { 1 })
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n- Soon\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.page.say(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "tokyo" to "Tokyo", "soon" to "Soon"))) }
            until { maps.read(id) == "# Trip to Japan\n\n- Tokyo\n- Soon\n" }
            sentSince(opened)

            // Another device takes Soon away: the page is told to draw the map as it is now.
            assertEquals(WriteResult.Written, maps.change(id, "# Trip to Japan\n\n- Tokyo\n", base = "# Trip to Japan\n\n- Tokyo\n- Soon\n"))
            assertEquals("# Trip to Japan\n\n- Tokyo\n", nextSent<MapCommand.Restore>(opened).markdown)

            // Pasted into Soon just before the page has drawn it anew, without Soon, as the picture copies in.
            withContext(Dispatchers.Main) {
                opened.model.pasteIdeas("soon", Clip.Ideas("- Kyoto\n\n  ![](media/temple.jpg)\n", sourceMap = from))
                opened.page.say(MapMessage.State(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "tokyo" to "Tokyo")).state))
            }

            until { effects.any { it is MapEvent.Snackbar && it.message == ShownText.Resource(R.string.map_paste_idea_gone) } }
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            hearing.cancel()
        }
    }

    /** The map as the page reads it, with idea `id`'s picture `image`: the example's, which can be changed. */
    private fun withPicture(id: String, image: Media?): MapMessage.Ready =
        ready.copy(state = ready.state.copy(nodes = ready.state.nodes.map { if (it.id == id) it.copy(image = image) else it }))

    /** Draws a stroke across the canvas, as a finger does. */
    private fun SketchSession.stroke(from: Float, to: Float, at: Float = 500f, time: Long = 0) {
        touch(SketchTouch.Down(0, TouchTool.Finger, InkSample(from, at, null, 0f, time)))
        touch(SketchTouch.Move(0, (1..10).map { step -> InkSample(from + (to - from) * step / 10, at, null, 0f, time + step * 8L) }))
        touch(SketchTouch.Up(0, InkSample(to, at, null, 0f, time + 88)))
    }

    /** Waits for the next command of `type` the page is sent. */
    private suspend inline fun <reified Type : MapCommand> nextSent(opened: Opened): Type =
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<Type>().first() }

    @Test
    fun `text shared to an idea joins the one in focus as ideas, with Undo, and a map that can't change takes none`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.Focus(listOf("trip-to-japan", "tokyo"), "focus")) }
            sentSince(opened)

            // Shared from a browser to "Attach to an Orbit idea": its page's title, and its address.
            withContext(Dispatchers.Main) { opened.model.addSharedText("Ramen in Shinjuku\nhttps://example.com/ramen") }
            val pasted = nextSent<MapCommand.Paste>(opened)
            assertEquals("tokyo", pasted.parentId)
            assertEquals("Ramen in Shinjuku\nhttps://example.com/ramen", pasted.text)
            until { effects.any { it is MapEvent.Snackbar } }
            val said = effects.filterIsInstance<MapEvent.Snackbar>().single()
            assertEquals(ShownText.Plural(R.plurals.drop_added_ideas, 1, listOf(1, "🗼 Tokyo")), said.message)
            assertTrue(said.undo)

            // Only looked at, as a map from a newer Orbit is: nothing's pasted, and that's said.
            withContext(Dispatchers.Main) { opened.page.say(newerReady) }
            withContext(Dispatchers.Main) { opened.model.addSharedText("Ramen in Shinjuku") }
            until { effects.filterIsInstance<MapEvent.Snackbar>().size == 2 }
            assertEquals(ShownText.Resource(R.string.drop_not_added_now), effects.filterIsInstance<MapEvent.Snackbar>().last().message)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `text shared to a map before it's ready waits for it, and joins it once, as what's shared to it later does`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = PendingShares()
        // Shared as Android brings Orbit back with it: before the map's screen takes anything, and before its page is ready.
        shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
        shares.offer(SharedFiles("another-map", emptyList(), text = "Not for this map"))
        val opened = open(id, ready = false)
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            delay(200)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
            assertEquals(2, shares.waiting.value.size)

            withContext(Dispatchers.Main) { opened.page.say(ready) }
            assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)
            assertEquals(listOf("another-map"), shares.waiting.value.map { it.mapId })

            shares.offer(SharedFiles(id, emptyList(), text = "Sushi in Ginza"))
            assertEquals("Sushi in Ginza", nextSent<MapCommand.Paste>(opened).text)

            // The same again, at once, as the one before is being taken: it joins too.
            withContext(Dispatchers.Main) {
                shares.offer(SharedFiles(id, emptyList(), text = "Sushi in Ginza"))
                shares.offer(SharedFiles(id, emptyList(), text = "Sushi in Ginza"))
            }

            assertEquals("Sushi in Ginza", nextSent<MapCommand.Paste>(opened).text)
            assertEquals("Sushi in Ginza", nextSent<MapCommand.Paste>(opened).text)
            delay(200)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            taking.cancel()
        }
    }

    /** The shares of this run of Orbit, kept on disk in the test's folder. */
    private fun keptShares() = PendingShares(ShareRecords(File(root, "shares")), app.applicationScope)

    /** The shares' records on disk. */
    private fun shareRecords(): Int = File(root, "shares").listFiles().orEmpty().count { it.isFile }

    @Test
    fun `a share joins its map once, and is let go of only once the map's file holds it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
        shares.idle()
        val opened = open(id, ready = false)
        val shared = "# Trip to Japan\n\n- Tokyo\n  - Ramen in Shinjuku\n"
        // The page saves what it pasted before it answers, as the real one does.
        opened.page.pasting = { withContext(Dispatchers.Main) { opened.page.say(saved(shared, opened.load.revision)) } }
        // The visit's first edit keeps the map as it was opened in its history, where the storage is slow.
        slow.arm()
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            withContext(Dispatchers.Main) { opened.page.say(ready) }
            assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)

            // Pasted, its save still being written: it's kept, for the next screen, should Android stop Orbit now.
            slow.awaitStopped()
            shares.idle()
            assertEquals(1, shareRecords())

            slow.release()
            until { maps.read(id) == shared }
            until { shareRecords() == 0 }
            delay(200)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            taking.cancel()
        }
    }

    @Test
    fun `a share that's ready for a locked map waits for it to be unlocked, then joins it once`() = runBlocking {
        maps.load()
        val id = maps.add("# Diary\n\n- Monday\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val shares = keptShares()
        val opened = open(id, ready = false)
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Call the bakery"))

            // The map locks before its page is ready; its screen stays under the lock's cover.
            withContext(Dispatchers.Main) { app.privateLock.lock() }
            withContext(Dispatchers.Main) { opened.page.say(ready) }
            delay(300)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
            assertEquals(listOf(id), shares.waiting.value.map { it.mapId })

            withContext(Dispatchers.Main) { app.privateLock.unlock() }
            assertEquals("Call the bakery", nextSent<MapCommand.Paste>(opened).text)

            // Locked and unlocked again, it isn't pasted twice.
            withContext(Dispatchers.Main) { app.privateLock.lock() }
            withContext(Dispatchers.Main) { app.privateLock.unlock() }
            delay(300)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            taking.cancel()
        }
    }

    @Test
    fun `a share whose locked map closes before it's unlocked waits for that map's next screen, even in the next run of Orbit`() = runBlocking {
        maps.load()
        val id = maps.add("# Diary\n\n- Monday\n", isPrivate = true)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val first = keptShares()
        val opened = open(id)
        // It locks while it's open: its screen stays under the lock's cover.
        withContext(Dispatchers.Main) { app.privateLock.lock() }
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(first) { error("No files are shared here") } }
        first.offer(SharedFiles(id, emptyList(), text = "Call the bakery"))
        first.idle()
        delay(200)
        taking.cancel()
        close(opened)
        closingFinished()
        assertTrue(sentSince(opened).none { it is MapCommand.Paste })

        // Android stops Orbit; the next run opens the map, unlocked.
        val next = keptShares()
        next.start(maps.maps)
        until { next.waiting.value.isNotEmpty() }
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
        val again = open(id)
        val takingAgain = launch(Dispatchers.Main) { again.model.takeShares(next) { error("No files are shared here") } }

        try {
            assertEquals("Call the bakery", nextSent<MapCommand.Paste>(again).text)
            until { shareRecords() == 0 }
        } finally {
            takingAgain.cancel()
        }
    }

    @Test
    fun `a share its screen goes before it's added waits for the map's next screen`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id)
        // The page never answers the paste: the screen goes first.
        opened.page.pasting = { CompletableDeferred<Unit>().await() }
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }
        shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
        assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)
        assertEquals(emptyList<SharedFiles>(), shares.waiting.value)

        taking.cancel()
        close(opened)
        closingFinished()

        assertEquals(listOf("Ramen in Shinjuku"), shares.waiting.value.map { it.text })
        shares.idle()
        assertEquals(1, shareRecords())
    }

    @Test
    fun `a share waits while its map is presented, and joins it once the presentation stops`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.model.startPresentation(seconds = 0, fromStart = true) }
        assertNotNull(ui(opened).presentation)
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
            delay(300)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
            assertEquals(listOf("Ramen in Shinjuku"), shares.waiting.value.map { it.text })
            shares.idle()
            assertEquals(1, shareRecords())

            withContext(Dispatchers.Main) { opened.model.stopPresentation() }
            assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)
        } finally {
            taking.cancel()
        }
    }

    @Test
    fun `a share to a map Orbit can only show says it can't take it, and goes`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id, ready = false)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
            withContext(Dispatchers.Main) { opened.page.say(newerReady) }

            until { MapEvent.Snackbar(ShownText.Resource(R.string.drop_not_added_now)) in effects }
            until { shareRecords() == 0 }
            assertEquals(emptyList<SharedFiles>(), shares.waiting.value)
            assertTrue(sentSince(opened).none { it is MapCommand.Paste })
        } finally {
            taking.cancel()
            hearing.cancel()
        }
    }

    @Test
    fun `a share whose page stops as it's pasted waits for the next page, and one the page refuses goes, saying why`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        opened.page.pasteUnsent = PageException.Kind.Stopped
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))

            // Tried once on the page that stopped, it's back waiting, kept; then, not said, and not tried there again.
            until { shares.waiting.value.singleOrNull()?.tries == 1 }
            delay(300)
            assertEquals(listOf("Ramen in Shinjuku" to 1), shares.waiting.value.map { it.text to it.tries })
            shares.idle()
            assertEquals(1, shareRecords())
            assertTrue(effects.none { it is MapEvent.Snackbar })

            // Load again: the next page is ready, and it's pasted there.
            withContext(Dispatchers.Main) {
                opened.page.say(MapMessage.Stopped)
                opened.model.reload()
            }

            val again = app.pages.last()
            assertTrue(again !== opened.page)
            val reopened = Opened(opened.model, again, opened.load, opened.store)
            nextSent<MapCommand.Load>(reopened)
            withContext(Dispatchers.Main) { again.say(ready) }
            assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(reopened).text)

            // One the page itself says no to goes, and that's said.
            again.pasteUnsent = PageException.Kind.Refused
            shares.offer(SharedFiles(id, emptyList(), text = "Sushi in Ginza"))
            until { MapEvent.Snackbar(ShownText.Plain("The page stopped")) in effects }
            until { shares.waiting.value.isEmpty() }
            shares.idle()
            until { File(root, "shares").listFiles().orEmpty().none { it.isFile && "Sushi in Ginza" in it.readText() } }
        } finally {
            taking.cancel()
            hearing.cancel()
        }
    }

    @Test
    fun `a share that stops the page each time it's pasted is tried on the next page once, then goes, saying so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        opened.page.pasteUnsent = PageException.Kind.Stopped
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
            until { shares.waiting.value.singleOrNull()?.tries == 1 }
            shares.idle()
            assertTrue(File(root, "shares").listFiles().orEmpty().single { it.isFile }.readText().contains("\"tries\":1"))

            // The next page stops on it too: it goes, with its record, and that's said.
            withContext(Dispatchers.Main) {
                opened.page.say(MapMessage.Stopped)
                opened.model.reload()
            }

            val again = app.pages.last()
            again.pasteUnsent = PageException.Kind.Stopped
            nextSent<MapCommand.Load>(Opened(opened.model, again, opened.load, opened.store))
            withContext(Dispatchers.Main) { again.say(ready) }

            until { MapEvent.Snackbar(ShownText.Resource(R.string.drop_nothing_to_add)) in effects }
            until { shares.waiting.value.isEmpty() }
            shares.idle()
            assertEquals(0, shareRecords())

            // A page after that isn't stopped by it again.
            withContext(Dispatchers.Main) {
                again.say(MapMessage.Stopped)
                opened.model.reload()
            }

            val third = app.pages.last()
            val reopened = Opened(opened.model, third, opened.load, opened.store)
            nextSent<MapCommand.Load>(reopened)
            withContext(Dispatchers.Main) { third.say(ready) }
            delay(300)
            assertTrue(sentSince(reopened).none { it is MapCommand.Paste })
        } finally {
            taking.cancel()
            hearing.cancel()
        }
    }

    @Test
    fun `a share whose save was refused waits for the map's next screen when the map closes before a save is written`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id, ready = false)
        opened.page.pasting = { withContext(Dispatchers.Main) { opened.page.say(saved("# \n", opened.load.revision)) } }
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }
        shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
        withContext(Dispatchers.Main) { opened.page.say(ready) }
        assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)
        withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
        delay(200)

        // Rolled back to the file's text, the map closes: the file doesn't hold the share.
        taking.cancel()
        close(opened)
        closingFinished()

        assertEquals(listOf("Ramen in Shinjuku"), shares.waiting.value.map { it.text })
        shares.idle()
        assertEquals(1, shareRecords())
    }

    @Test
    fun `a share whose save is refused, as one that would empty the map, waits for a save that's written`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val shares = keptShares()
        val opened = open(id, ready = false)
        // The page's save after the paste takes every idea off: nothing of it is written.
        opened.page.pasting = { withContext(Dispatchers.Main) { opened.page.say(saved("# \n", opened.load.revision)) } }
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { error("No files are shared here") } }

        try {
            shares.offer(SharedFiles(id, emptyList(), text = "Ramen in Shinjuku"))
            withContext(Dispatchers.Main) { opened.page.say(ready) }
            assertEquals("Ramen in Shinjuku", nextSent<MapCommand.Paste>(opened).text)
            val restored = withTimeout(WAIT_MILLISECONDS) { opened.page.commands.receiveAsFlow().filterIsInstance<MapCommand.Restore>().first() }
            delay(200)
            shares.idle()
            assertEquals(1, shareRecords())

            // A save that's written holds it.
            val shared = "# Trip to Japan\n\n- Tokyo\n  - Ramen in Shinjuku\n"
            withContext(Dispatchers.Main) { opened.page.say(saved(shared, restored.revision)) }
            until { maps.read(id) == shared }
            until { shareRecords() == 0 }
        } finally {
            taking.cancel()
        }
    }

    @Test
    fun `a sketch brings its planet up close, keeps the drawing as the idea's picture in one change, and lets the planet go once it shows`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        sentSince(opened)

        withContext(Dispatchers.Main) {
            opened.model.sketchRoom(MapInsets(bottom = 112f))
            opened.model.sketch("someday")
        }

        // The page brings the planet up close, in the room the toolbar leaves.
        assertEquals(MapCommand.Spotlight("someday", MapInsets(bottom = 112f)), nextSent<MapCommand.Spotlight>(opened))
        assertEquals(SketchPhase.Opening, ui(opened).sketch?.phase)
        assertTrue(ui(opened).sketching)
        assertFalse(ui(opened).takesEdits)

        // It rests there, and the canvas comes over it, in the planet's own color.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f, "rgba(15, 23, 42, 0.45)")) }
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)
        assertEquals(PlanetCircle(206f, 300f, 177f), ui(opened).sketch?.circle)
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }
        assertEquals(Sketching.paperOf(ui(opened).nodes.getValue("someday")), session.paper)

        withContext(Dispatchers.Main) {
            session.stroke(200f, 800f)
            opened.model.finishSketch()
        }

        assertEquals(SketchPhase.Describing, ui(opened).sketch?.phase)
        withContext(Dispatchers.Main) { opened.model.saveSketch("  A sun over the sea ") }

        // One change: a new SVG in the map's folder, described.
        val update = nextSent<MapCommand.Update>(opened)
        val image = update.changes.getValue("image").jsonObject
        val src = image.getValue("src").jsonPrimitive.content
        assertEquals("someday", update.id)
        assertTrue(src, src.matches(Regex("""media/sketch-[0-9a-z]+\.svg""")))
        assertEquals("A sun over the sea", image.getValue("alt").jsonPrimitive.content)
        val kept = SketchSvg.read(File(maps.folder(id), src).readBytes())!!
        assertEquals(session.paper, kept.paper)
        assertEquals(session.strokes.map { it.outline }, kept.strokes.map { it.outline })

        // The canvas lifts once the planet shows the sketch, and only then does the map fly back.
        assertEquals(src, nextSent<MapCommand.PictureShown>(opened).src)
        nextSent<MapCommand.EndSpotlight>(opened)
        assertEquals(SketchPhase.Closing, ui(opened).sketch?.phase)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "end", 120f, 300f, 30f)) }
        assertNull(ui(opened).sketch)
        assertNull(withContext(Dispatchers.Main) { opened.model.sketchSession.value })
        assertTrue(ui(opened).takesEdits)

        // The page saves the change, and one Undo takes the whole sketch back.
        withContext(Dispatchers.Main) { opened.page.say(saved("# Trip to Japan\n\n- Someday\n\n  ![A sun over the sea]($src)\n", opened.load.revision)) }
        until { maps.read(id).contains(src) }
        withContext(Dispatchers.Main) { opened.model.undo() }
        assertEquals("# Trip to Japan\n\n- Someday\n", nextSent<MapCommand.Restore>(opened).markdown)
    }

    @Test
    fun `a sketch keeps to its idea renamed once its planet is up close, its drawing and description go there on Done, and so does its editor`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        sentSince(opened)

        // Begun from the editor, where the title was being typed.
        withContext(Dispatchers.Main) {
            opened.model.show(Panel.Editor("someday"))
            opened.model.sketch("someday")
        }

        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)

        // The title typed in its editor is saved as the sketch begins: a new id, and the page says no more of the planet,
        // which rests where it was.
        withContext(Dispatchers.Main) { opened.page.say(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "soon" to "Soon"), Renamed("someday", "soon"))) }
        assertEquals("soon", ui(opened).sketch?.nodeId)
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }

        withContext(Dispatchers.Main) {
            session.stroke(200f, 800f)
            opened.model.finishSketch()
        }

        assertEquals(SketchPhase.Describing, ui(opened).sketch?.phase)
        withContext(Dispatchers.Main) { opened.model.saveSketch("A sun over the sea") }

        val update = nextSent<MapCommand.Update>(opened)
        val image = update.changes.getValue("image").jsonObject
        assertEquals("soon", update.id)
        assertEquals("A sun over the sea", image.getValue("alt").jsonPrimitive.content)
        val kept = SketchSvg.read(File(maps.folder(id), image.getValue("src").jsonPrimitive.content).readBytes())!!
        assertEquals(session.strokes.map { it.outline }, kept.strokes.map { it.outline })

        // The map flies back, and the editor comes back on the idea under its new id.
        nextSent<MapCommand.EndSpotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("soon", "end")) }
        val back = ui(opened).panel as Panel.Editor
        assertEquals("soon", back.id)
        assertTrue(back.afterSketch)
    }

    @Test
    fun `a sketch whose idea is renamed before its planet is up close keeps to it, as the page brings it up under its new id`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        sentSince(opened)

        withContext(Dispatchers.Main) {
            opened.model.sketch("someday")
            opened.page.say(savedWith(opened, "update", listOf("trip-to-japan" to "Trip to Japan", "soon" to "Soon"), Renamed("someday", "soon")))
            opened.page.say(MapMessage.Spotlight("soon", "rest", 206f, 300f, 177f))
        }

        assertEquals("soon", ui(opened).sketch?.nodeId)
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }

        withContext(Dispatchers.Main) {
            session.stroke(200f, 800f)
            opened.model.saveSketch("A sun over the sea")
        }

        val update = nextSent<MapCommand.Update>(opened)
        assertEquals("soon", update.id)
        assertEquals("A sun over the sea", update.changes.getValue("image").jsonObject.getValue("alt").jsonPrimitive.content)
    }

    @Test
    fun `a sketch reopens with its strokes, to draw on further, and keeps its caption`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val earlier = Sketch(0xFF3F51B5.toInt(), listOf(SketchStroke(0xFFFFFFFF.toInt(), StrokeOutline.pathData(listOf(StrokePoint(500f, 500f, 40f))))))
        File(maps.folder(id), "media").mkdirs()
        File(maps.folder(id), "media/sketch-earlier.svg").writeText(SketchSvg.write(earlier))
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", Media("media/sketch-earlier.svg", alt = "A dot", caption = "Our logo"))) }
        sentSince(opened)

        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }

        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }
        assertEquals(earlier.paper, session.paper)
        assertEquals(earlier.strokes.map { it.outline }, session.strokes.map { it.outline })
        assertEquals("A dot", ui(opened).sketch?.description)

        withContext(Dispatchers.Main) {
            session.stroke(200f, 800f)
            opened.model.saveSketch("A dot and a line")
        }

        val image = nextSent<MapCommand.Update>(opened).changes.getValue("image").jsonObject
        assertEquals("Our logo", image.getValue("caption").jsonPrimitive.content)
        assertTrue(image.getValue("src").jsonPrimitive.content != "media/sketch-earlier.svg")
        // The sketch earlier versions point at stays as it was.
        assertEquals(SketchSvg.write(earlier), File(maps.folder(id), "media/sketch-earlier.svg").readText())
    }

    @Test
    fun `a sketch cleared of every stroke comes off its idea as Done is tapped, with nothing to describe`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val earlier = Sketch(0xFF3F51B5.toInt(), listOf(SketchStroke(0xFFFFFFFF.toInt(), StrokeOutline.pathData(listOf(StrokePoint(500f, 500f, 40f))))))
        File(maps.folder(id), "media").mkdirs()
        File(maps.folder(id), "media/sketch-earlier.svg").writeText(SketchSvg.write(earlier))
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", Media("media/sketch-earlier.svg", alt = "A dot"))) }
        sentSince(opened)

        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }

        withContext(Dispatchers.Main) {
            session.clear()
            opened.model.finishSketch()
        }

        // No description is asked for: the picture comes off, in one change.
        assertTrue(ui(opened).sketch?.phase != SketchPhase.Describing)
        val update = nextSent<MapCommand.Update>(opened)
        assertEquals("someday", update.id)
        assertEquals(JsonNull, update.changes.getValue("image"))
    }

    @Test
    fun `a sketch takes the place of another picture only once the person says so, with Undo after`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Tokyo\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            sentSince(opened)
            withContext(Dispatchers.Main) { opened.model.sketch("tokyo") }

            until { ui(opened).sketch?.phase == SketchPhase.Asking }
            assertTrue(sentSince(opened).none { it is MapCommand.Spotlight })

            withContext(Dispatchers.Main) { opened.model.replaceAndSketch() }
            nextSent<MapCommand.Spotlight>(opened)
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("tokyo", "rest", 206f, 300f, 177f)) }

            // A new sketch: none of the photo's strokes, nor its description.
            assertTrue(withContext(Dispatchers.Main) { opened.model.sketchSession.value!!.strokes.isEmpty() })
            assertEquals("", ui(opened).sketch?.description)

            withContext(Dispatchers.Main) {
                opened.model.sketchSession.value!!.stroke(200f, 800f)
                opened.model.saveSketch("")
            }

            val image = nextSent<MapCommand.Update>(opened).changes.getValue("image").jsonObject
            assertFalse(image.containsKey("alt"))
            assertFalse(image.containsKey("caption"))
            until { effects.any { it is MapEvent.Snackbar } }
            val said = effects.filterIsInstance<MapEvent.Snackbar>().single()
            assertEquals(ShownText.Resource(R.string.sketch_replaced_the_picture), said.message)
            assertTrue(said.undo)
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `closing a sketch with strokes asks first, then leaves nothing behind`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }

        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f))
            opened.model.sketchSession.value!!.stroke(200f, 800f)
            opened.model.cancelSketch()
        }

        assertTrue(ui(opened).sketch!!.discarding)
        withContext(Dispatchers.Main) { opened.model.keepSketching() }
        assertFalse(ui(opened).sketch!!.discarding)
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)

        sentSince(opened)
        withContext(Dispatchers.Main) { opened.model.cancelSketch(letGo = true) }
        nextSent<MapCommand.EndSpotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "end")) }

        assertNull(ui(opened).sketch)
        assertTrue(sentSince(opened).none { it is MapCommand.Update })
        assertFalse(File(maps.folder(id), "media").exists() && File(maps.folder(id), "media").list().orEmpty().isNotEmpty())
    }

    @Test
    fun `a sketch begun in the editor comes back to it, for a keyboard's focus to go back where it was`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }

        withContext(Dispatchers.Main) {
            opened.model.show(Panel.Editor("someday"))
            opened.model.sketch("someday")
        }

        assertNull(ui(opened).panel)
        nextSent<MapCommand.Spotlight>(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f))
            opened.model.finishSketch()
        }

        nextSent<MapCommand.EndSpotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "end")) }
        val back = ui(opened).panel as Panel.Editor
        assertEquals("someday", back.id)
        assertTrue(back.afterSketch)
    }

    @Test
    fun `a stroke still being drawn as Done is tapped is kept, and once back to drawing the next one draws`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }

        // A finger still drawing as another taps Done: what it drew is the sketch, to describe.
        withContext(Dispatchers.Main) {
            session.touch(SketchTouch.Down(0, TouchTool.Finger, InkSample(200f, 500f, null, 0f, 0)))
            session.touch(SketchTouch.Move(0, (1..10).map { step -> InkSample(200f + step * 60f, 500f, null, 0f, step * 8L) }))
            opened.model.finishSketch()
        }

        assertEquals(SketchPhase.Describing, ui(opened).sketch?.phase)
        assertEquals(1, session.strokes.size)

        // Back to drawing from the description: that finger draws nothing more, and the next stroke draws.
        withContext(Dispatchers.Main) {
            session.touch(SketchTouch.Up(0, InkSample(900f, 500f, null, 0f, 200)))
            opened.model.keepSketching()
            session.stroke(200f, 800f, at = 700f, time = 1_000)
        }

        assertEquals(2, session.strokes.size)
        withContext(Dispatchers.Main) { opened.model.saveSketch("Two lines") }
        val src = nextSent<MapCommand.Update>(opened).changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
        assertEquals(2, SketchSvg.read(File(maps.folder(id), src).readBytes())!!.strokes.size)
    }

    @Test
    fun `closing a sketch while its first stroke is still being drawn asks first`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f))
            val session = opened.model.sketchSession.value!!
            session.touch(SketchTouch.Down(0, TouchTool.Finger, InkSample(200f, 500f, null, 0f, 0)))
            session.touch(SketchTouch.Move(0, (1..10).map { step -> InkSample(200f + step * 60f, 500f, null, 0f, step * 8L) }))
            opened.model.cancelSketch()
        }

        assertTrue(ui(opened).sketch!!.discarding)
        assertEquals(1, withContext(Dispatchers.Main) { opened.model.sketchSession.value!!.strokes.size })
    }

    @Test
    fun `a sketch the page can't show stays off its idea, back to drawing, and leaves no file behind`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
            withContext(Dispatchers.Main) { opened.model.sketch("someday") }
            nextSent<MapCommand.Spotlight>(opened)
            withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
            sentSince(opened)

            // The page can't load the sketch's file.
            opened.page.picturesShow = false

            withContext(Dispatchers.Main) {
                opened.model.sketchSession.value!!.stroke(200f, 800f)
                opened.model.finishSketch()
                opened.model.saveSketch("A line")
            }

            nextSent<MapCommand.PictureShown>(opened)
            until { ui(opened).sketch?.phase == SketchPhase.Drawing }
            until { effects.any { it is MapEvent.Snackbar } }
            assertEquals(ShownText.Resource(R.string.sketch_not_kept), effects.filterIsInstance<MapEvent.Snackbar>().single().message)
            assertTrue(sentSince(opened).none { it is MapCommand.Update || it is MapCommand.EndSpotlight })
            assertEquals(emptyList<String>(), File(maps.folder(id), "media").list().orEmpty().toList())

            // Once it can, Done keeps the same drawing.
            opened.page.picturesShow = true
            withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }
            assertEquals("someday", nextSent<MapCommand.Update>(opened).id)
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a sketch whose picture the page doesn't answer about in time still joins its idea`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }

        // A page off screen draws no frames, so it answers late, or not at all: that's no picture it can't show.
        opened.page.picturesShow = null

        withContext(Dispatchers.Main) {
            opened.model.sketchSession.value!!.stroke(200f, 800f)
            opened.model.finishSketch()
            opened.model.saveSketch("A line")
        }

        val src = nextSent<MapCommand.Update>(opened).changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
        assertTrue(File(maps.folder(id), src).isFile)
    }

    /** Opens a sketch on idea `someday`, which has no picture, up close, with a stroke drawn: what's on the canvas. */
    private suspend fun sketchedOn(opened: Opened): SketchSession {
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        val session = withContext(Dispatchers.Main) { opened.model.sketchSession.value!! }
        withContext(Dispatchers.Main) { session.stroke(200f, 800f) }
        sentSince(opened)
        return session
    }

    @Test
    fun `a sketch under way waits, whole, while the page is stopped, and Load again puts it back on its planet to keep`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val session = sketchedOn(opened)

        withContext(Dispatchers.Main) { opened.model.finishSketch() }
        assertEquals(SketchPhase.Describing, ui(opened).sketch?.phase)

        // Android stops the page as the sketch is described: the planet goes with it, the drawing waits.
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Stopped) }
        val waiting = ui(opened).sketch!!
        assertEquals(PageProblem.Stopped, ui(opened).pageProblem)
        assertTrue(waiting.held)
        assertEquals(SketchPhase.Opening, waiting.phase)
        assertNull(waiting.circle)
        assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })
        assertEquals(1, session.strokes.size)

        // Load again: a new page draws the map, and brings the planet up close again, in the room the toolbar leaves.
        withContext(Dispatchers.Main) {
            opened.model.sketchRoom(MapInsets(bottom = 112f))
            opened.model.reload()
        }

        val again = app.pages.last()
        assertTrue(again !== opened.page)
        val reopened = Opened(opened.model, again, opened.load, opened.store)
        nextSent<MapCommand.Load>(reopened)
        assertTrue(ui(opened).sketch!!.held)
        withContext(Dispatchers.Main) { again.say(withPicture("someday", null)) }
        assertEquals(MapCommand.Spotlight("someday", MapInsets(bottom = 112f)), nextSent<MapCommand.Spotlight>(reopened))
        withContext(Dispatchers.Main) { again.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }

        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)
        assertFalse(ui(opened).sketch!!.held)
        assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })

        // Done keeps it on the new page, as on the first.
        withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }
        val update = nextSent<MapCommand.Update>(reopened)
        assertEquals("someday", update.id)
        assertNotNull(update.job)
        val src = update.changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
        assertEquals(1, SketchSvg.read(File(maps.folder(id), src).readBytes())!!.strokes.size)
        assertEquals(MapCommand.EndSpotlight, nextSent<MapCommand.EndSpotlight>(reopened))
    }

    @Test
    fun `Load again after the sketched idea went ends the sketch, saying so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            sketchedOn(opened)

            withContext(Dispatchers.Main) {
                opened.page.say(MapMessage.Stopped)
                opened.model.reload()
            }

            val again = app.pages.last()
            withContext(Dispatchers.Main) { again.say(ready.copy(state = ready.state.copy(nodes = ready.state.nodes.filter { it.id != "someday" }))) }

            assertNull(ui(opened).sketch)
            assertNull(withContext(Dispatchers.Main) { opened.model.sketchSession.value })
            until { effects.any { it is MapEvent.Snackbar } }
            assertEquals(ShownText.Resource(R.string.sketch_lost), effects.filterIsInstance<MapEvent.Snackbar>().single().message)
            assertTrue(generateSequence { again.commands.tryReceive().getOrNull() }.none { it is MapCommand.Spotlight })
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a drawing brought back to a page too slow to hold it yet waits, and comes up close once the page can`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val session = sketchedOn(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.reload()
        }

        val again = app.pages.last()
        val reopened = Opened(opened.model, again, opened.load, opened.store)
        withContext(Dispatchers.Main) { again.say(withPicture("someday", null)) }
        nextSent<MapCommand.Spotlight>(reopened)

        // Not laid out yet, the page can't bring the planet up close, and says so at once: the idea is there, so the drawing waits.
        withContext(Dispatchers.Main) { again.say(MapMessage.Spotlight("someday", "end")) }
        assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })
        assertEquals(SketchPhase.Opening, ui(opened).sketch?.phase)

        // Back meanwhile asks before its strokes go, however long bringing it back takes; kept, it comes back.
        withContext(Dispatchers.Main) { opened.model.cancelSketch() }
        assertTrue(ui(opened).sketch!!.discarding)
        withContext(Dispatchers.Main) { opened.model.keepSketching() }
        assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })

        // A moment later it's brought up again, and this time the page holds it.
        assertEquals(MapCommand.Spotlight("someday", MapInsets()), nextSent<MapCommand.Spotlight>(reopened))
        withContext(Dispatchers.Main) { again.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)
        assertEquals(1, session.strokes.size)
    }

    @Test
    fun `closing a sketch that waits for the map asks first, as on its planet`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        sketchedOn(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Stopped)
            opened.model.cancelSketch()
        }

        assertTrue(ui(opened).sketch!!.discarding)
        withContext(Dispatchers.Main) { opened.model.keepSketching() }
        assertTrue(ui(opened).sketch!!.held)
        assertFalse(ui(opened).sketch!!.discarding)

        // Let go, it ends at once: there's no planet up close to fly back from.
        withContext(Dispatchers.Main) { opened.model.cancelSketch(letGo = true) }
        assertNull(ui(opened).sketch)
        assertNull(withContext(Dispatchers.Main) { opened.model.sketchSession.value })
    }

    @Test
    fun `a first stroke still being drawn as the page stops waits with the sketch, Back asks first, and Load again keeps it`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)

        val session = withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f))
            opened.model.sketchSession.value!!
        }

        // The first stroke is still being drawn as Android stops the page: the canvas goes, and the stroke is kept as drawn.
        withContext(Dispatchers.Main) {
            session.touch(SketchTouch.Down(0, TouchTool.Finger, InkSample(200f, 500f, null, 0f, 0)))
            session.touch(SketchTouch.Move(0, (1..10).map { step -> InkSample(200f + step * 60f, 500f, null, 0f, step * 8L) }))
            opened.page.say(MapMessage.Stopped)
        }

        assertTrue(ui(opened).sketch!!.held)
        assertEquals(1, session.strokes.size)
        assertNull(session.ink)

        // Back asks first; kept, it waits on.
        withContext(Dispatchers.Main) { opened.model.cancelSketch() }
        assertTrue(ui(opened).sketch!!.discarding)
        assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })
        withContext(Dispatchers.Main) { opened.model.keepSketching() }
        assertFalse(ui(opened).sketch!!.discarding)

        // Load again brings it back on its planet, and Done keeps it there.
        withContext(Dispatchers.Main) { opened.model.reload() }
        val again = app.pages.last()
        val reopened = Opened(opened.model, again, opened.load, opened.store)
        nextSent<MapCommand.Load>(reopened)
        withContext(Dispatchers.Main) { again.say(withPicture("someday", null)) }
        nextSent<MapCommand.Spotlight>(reopened)
        withContext(Dispatchers.Main) { again.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f)) }
        assertEquals(SketchPhase.Drawing, ui(opened).sketch?.phase)

        withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }
        val src = nextSent<MapCommand.Update>(reopened).changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
        assertEquals(1, SketchSvg.read(File(maps.folder(id), src).readBytes())!!.strokes.size)
    }

    @Test
    fun `Done on a page that stopped keeps the canvas, its drawing whole, and leaves no file behind`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            val session = sketchedOn(opened)

            // The page's process is gone, before Android has said so.
            opened.page.stopped = true
            withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }

            until { ui(opened).sketch?.phase == SketchPhase.Drawing }
            until { effects.any { it is MapEvent.Snackbar } }
            assertEquals(ShownText.Resource(R.string.sketch_not_kept), effects.filterIsInstance<MapEvent.Snackbar>().single().message)
            assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })
            assertTrue(sentSince(opened).none { it is MapCommand.Update || it is MapCommand.EndSpotlight })
            assertEquals(emptyList<String>(), File(maps.folder(id), "media").list().orEmpty().toList())
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a sketch the page doesn't say it took stays on the canvas, to keep again`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)

        try {
            val session = sketchedOn(opened)

            // The page loads the picture, then doesn't answer whether the idea took it.
            opened.page.changesTaken = null
            withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }

            assertEquals("someday", nextSent<MapCommand.Update>(opened).id)
            until { ui(opened).sketch?.phase == SketchPhase.Drawing }
            until { effects.any { it is MapEvent.Snackbar } }
            assertEquals(ShownText.Resource(R.string.sketch_not_kept), effects.filterIsInstance<MapEvent.Snackbar>().single().message)
            assertSame(session, withContext(Dispatchers.Main) { opened.model.sketchSession.value })
            assertTrue(sentSince(opened).none { it is MapCommand.EndSpotlight })

            // The idea's gone from the page meanwhile: its file goes, nothing points at it.
            opened.page.changesTaken = false
            withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }
            val src = nextSent<MapCommand.Update>(opened).changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
            until { ui(opened).sketch?.phase == SketchPhase.Drawing && !File(maps.folder(id), src).exists() }
            assertTrue(sentSince(opened).none { it is MapCommand.EndSpotlight })

            // Once the page takes it, the canvas lifts.
            opened.page.changesTaken = true
            withContext(Dispatchers.Main) { opened.model.saveSketch("A line") }
            assertEquals(MapCommand.EndSpotlight, nextSent<MapCommand.EndSpotlight>(opened))
        } finally {
            hearing.cancel()
        }
    }

    @Test
    fun `a new sketch left blank, or one the page can't bring up close, leaves nothing behind`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip to Japan\n\n- Someday\n")
        val opened = open(id)
        withContext(Dispatchers.Main) { opened.page.say(withPicture("someday", null)) }

        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)

        withContext(Dispatchers.Main) {
            opened.page.say(MapMessage.Spotlight("someday", "rest", 206f, 300f, 177f))
            // Nothing drawn, so nothing to describe: Done ends it.
            opened.model.finishSketch()
        }

        assertTrue(ui(opened).sketch?.phase != SketchPhase.Describing)
        nextSent<MapCommand.EndSpotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "end")) }
        assertTrue(sentSince(opened).none { it is MapCommand.Update })

        // The page says at once that it can't, as for an idea it doesn't draw now.
        withContext(Dispatchers.Main) { opened.model.sketch("someday") }
        nextSent<MapCommand.Spotlight>(opened)
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.Spotlight("someday", "end")) }
        assertNull(ui(opened).sketch)
    }

    @Test
    fun `a map deleted while open that can't come back from the trash stays there, and its screen says so`() = runBlocking {
        maps.load()
        val id = maps.add("# Trip\n- Beach\n")
        val opened = open(id)
        val effects = CopyOnWriteArrayList<MapEvent>()
        val hearing = hear(opened, effects)
        val trashed = maps.delete(id)!!
        // Its details can't be read now: it waits in the trash rather than have them written over.
        val details = File(trashed.folder, "meta.json")
        assertTrue(details.isFile)
        details.setReadable(false)
        assumeFalse(details.canRead())

        try {
            withContext(Dispatchers.Main) { opened.model.restoreFromTrash() }
            until { withContext(Dispatchers.Main) { MapEvent.Snackbar(ShownText.Resource(R.string.settings_could_not_restore, listOf("Trip"))) in effects } }
            assertFalse(maps.exists(id))
            assertTrue(maps.trash.value.any { it.folder == trashed.folder })
        } finally {
            details.setReadable(true)
            hearing.cancel()
        }

        withContext(Dispatchers.Main) { opened.model.restoreFromTrash() }
        until { maps.exists(id) }
    }
}

/**
 * A storage that's slow when the test arms it: the next write that keeps a
 * version stops inside the repository, as its history is thinned (where it
 * asks whether the clock can be trusted), until the test lets it go.
 */
/**
 * Holds the next copy into a map as it asks for room for its files, before
 * the first is copied, until the test lets it through ([Held.release]): a
 * copy that takes a while, for what happens meanwhile. Any other copy has
 * all the room it wants.
 */
private class CopyGate {
    class Held {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        /** Waits for the copy to get here. */
        fun awaitReached() = assertTrue("No copy began", reached.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS))

        /** Lets the copy go on. */
        fun release() = released.countDown()

        fun pass() {
            reached.countDown()
            released.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)
        }
    }

    private val next = AtomicReference<Held?>(null)

    /** Holds the next copy. */
    fun hold(): Held = Held().also { next.set(it) }

    fun room(): Long {
        next.getAndSet(null)?.pass()
        return Long.MAX_VALUE
    }
}

private class SlowStorage {
    private val armed = AtomicBoolean(false)
    private val stopped = CountDownLatch(1)
    private val released = CountDownLatch(1)

    /** The next write that keeps a version stops. */
    fun arm() = armed.set(true)

    /** Waits for the write to stop. */
    fun awaitStopped() = assertTrue("No write stopped", stopped.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS))

    /** Lets the write go on. */
    fun release() = released.countDown()

    fun clockTrusted(): Boolean {
        if (armed.compareAndSet(true, false)) {
            stopped.countDown()
            released.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)
        }

        return true
    }
}

/**
 * A page that keeps what it's sent, and says what a test tells it to. It
 * answers a map's last word as it closes, and converts as Orbit would, as
 * SourceEditingTest fakes it: YAML is the markdown with [YAML] in front.
 * Given back, it answers no more.
 */
private class TestPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    /** Every command sent, in order. */
    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** Whether the map gave the page back, done with it. */
    var givenBack = false

    /** While true, each conversion waits in [held] until the test lets it through, as a big map's takes a while. */
    @Volatile
    var holding = false

    val held = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)

    /**
     * The ideas the map asks the page to add as one change, each waiting for
     * the test to answer how many joined. As the real page does, the test
     * says the change's save first ([say]), then answers.
     */
    val adding = Channel<Pair<MapCommand.AddNodes, CompletableDeferred<Int>>>(Channel.UNLIMITED)

    /** The ideas the map asks the page to write out for the clipboard, each waiting for the test to answer with it. */
    val copying = Channel<CompletableDeferred<CopiedIdea>>(Channel.UNLIMITED)

    /** Whether the pictures the map asks about load and show, as the real page says ([MapCommand.PictureShown]); null answers nothing in time. */
    @Volatile
    var picturesShow: Boolean? = true

    /** Whether the page fails to paste, as one that doesn't answer in time. */
    @Volatile
    var pastesFail = false

    /** What the page does with ideas it pastes before it answers, as the real page saves the map first. */
    @Volatile
    var pasting: (suspend (MapCommand.Paste) -> Unit)? = null

    /** Why the page fails a paste before it has it, as one whose process stopped does; null: it has it. */
    @Volatile
    var pasteUnsent: PageException.Kind? = null

    /**
     * Whether the ideas the map changes and waits to hear about take the
     * change, as the real page says once it has posted the change's save
     * ([MapCommand.Update] with a job): false for an idea the map no longer
     * has; null answers nothing in time.
     */
    @Volatile
    var changesTaken: Boolean? = true

    /** Text the page can't convert, as YAML Orbit can't read: its conversion fails, as the real page's job does. */
    @Volatile
    var unconvertible: String? = null

    /** While set, a check waits for it, as the real page answers one only after what it says before it. */
    @Volatile
    var checksWait: CompletableDeferred<Unit>? = null

    /** Whether the page's process stopped: it answers no job, as the real one, whose jobs end as it stops. */
    @Volatile
    var stopped = false

    private var jobs = 0

    /**
     * What the page says as the app closes the field open on the map, as the
     * real one says the save of what was typed in it (`save`) and that the
     * field closed: none when no field is open.
     */
    var stopping: ((save: Boolean) -> Unit)? = null

    /** While true, the page is too busy to answer a check: it never does, and says so in [checksGivenUp] once the app stops waiting. */
    @Volatile
    var checksHang = false

    val checksGivenUp = Channel<Unit>(Channel.UNLIMITED)

    override fun send(command: MapCommand) {
        commands.trySend(command)

        if (command is MapCommand.StopEditing) {
            stopping?.invoke(command.save)
        }
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        if (givenBack) {
            throw PageException("The page went back")
        }

        if (stopped) {
            throw PageException("The page stopped", PageException.Kind.Stopped)
        }

        val sent = command(++jobs)

        if (sent is MapCommand.Paste) {
            pasteUnsent?.let { kind -> throw PageException("The page stopped", kind) }
        }

        if (sent is MapCommand.Convert && sent.text == unconvertible) {
            throw PageException("Orbit can't read it", PageException.Kind.Refused)
        }

        if (sent is MapCommand.Check) {
            checksWait?.await()
        }

        if (sent is MapCommand.Convert && holding) {
            CompletableDeferred<Unit>().also { held.trySend(it) }.await()
        }

        if (sent is MapCommand.Check && checksHang) {
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                checksGivenUp.trySend(Unit)
            }
        }

        val value = when (sent) {
            is MapCommand.Check -> protocolJson.encodeToJsonElement(CheckedMap.serializer(), CheckedMap("", 0, emptyList(), sent.text))
            is MapCommand.Convert -> JsonPrimitive(if (sent.to == "yaml") YAML + sent.text.removePrefix(YAML) else sent.text.removePrefix(YAML))
            is MapCommand.AddNodes -> {
                val count = CompletableDeferred<Int>().also { adding.trySend(sent to it) }.await()
                protocolJson.encodeToJsonElement(PastedIdeas.serializer(), PastedIdeas(count))
            }
            is MapCommand.Copy -> protocolJson.encodeToJsonElement(CopiedIdea.serializer(), CompletableDeferred<CopiedIdea>().also { copying.trySend(it) }.await())
            is MapCommand.Paste -> {
                commands.trySend(sent)

                if (pastesFail) {
                    throw PageException("The page didn't answer")
                }

                pasting?.invoke(sent)

                protocolJson.encodeToJsonElement(PastedIdeas.serializer(), PastedIdeas(1))
            }
            // A sketch's picture shows on the planet, as the real page says once it has loaded it, unless the test says it can't.
            is MapCommand.PictureShown -> {
                commands.trySend(sent)
                JsonPrimitive(picturesShow ?: throw PageException("The page didn't answer"))
            }
            is MapCommand.Update -> {
                commands.trySend(sent)
                JsonPrimitive(changesTaken ?: throw PageException("The page didn't answer", PageException.Kind.DidNotAnswer))
            }
            else -> error("This test's page answers no ${sent::class.simpleName} jobs")
        }

        return protocolJson.decodeFromJsonElement(answer, value)
    }

    override suspend fun drawn() = Unit

    /** The page says `message`, as the real one does from its map. */
    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

/** A clipboard that keeps the ideas copied onto it, by their markdown, and fails a test that reads it: nothing is pasted in these tests. */
private class TestClipboard : IdeasClipboard {
    val copied: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    override val resolver: android.content.ContentResolver get() = error("Nothing is pasted in these tests")

    override fun pasteable(): Pasteable? = error("Nothing is pasted in these tests")

    override fun read(): Clip? = error("Nothing is pasted in these tests")

    override fun copy(label: String, text: String, markdown: String, mapId: String, sensitive: Boolean): Boolean {
        copied += markdown
        return true
    }
}

/** A second screen that keeps what it's told, and goes wrong when a test says, as one whose page stopped. */
private class TestScreen : Audience {
    override val name = "HDMI screen"

    /** Everything it was told, in order. */
    val heard = mutableListOf<AudienceCommand>()

    override val trouble = MutableStateFlow<ScreenTrouble?>(null)

    /** How many times it was loaded again. */
    var loadedAgain = 0

    override fun send(command: AudienceCommand) {
        heard += command
    }

    override fun loadAgain() {
        loadedAgain += 1
        trouble.value = null
    }

    override fun close() = Unit
}

/** The maps an audience was shown, in order. */
private fun Audience.shown(): List<String> = (this as TestScreen).heard.filterIsInstance<AudienceCommand.Show>().map { it.markdown }

/** The rest of the app, as far as a test's map reaches for it: pages, words, the private maps' lock and study mode's answers on their way to `maps`. */
private class TestApp(override val words: Words, maps: MapRepository) : MapApp {
    /** The pages the view model took, in order. */
    val pages = mutableListOf<TestPage>()

    override val privateLock = PrivateLock(clock = { 0L })

    /** The test's own: what's started in it ends with the test (see cleanUp). */
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val studyWrites = StudyWrites(applicationScope, maps::changeStudy) { if (maps.writable.value) AnswersUnsaved.Storage else AnswersUnsaved.Newer }

    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)

    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    /** The test's clock for a presentation's times: Android's isn't there on the JVM. */
    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override fun takePage(): MapPage = TestPage().also { pages += it }

    override fun givePage(page: MapPage) {
        (page as TestPage).givenBack = true
    }

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override val clipboard = TestClipboard()
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")

    override fun forgetPictures(id: String) = Unit

    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
