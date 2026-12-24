package com.hyuchia.orbit.map

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TrashedMap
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
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.page.Renamed
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.study.StudyWrites
import com.hyuchia.orbit.ui.TimeWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val WAIT_MILLISECONDS = 10_000L
private const val AUTHORITY = "com.example.picturesfromelsewhere"

/** The picture another device put on Kyoto, as the folder maps are kept in brings it. */
private const val ELSEWHERE = "media/kyoto-from-elsewhere.webp"

/** The map these tests open: Tokio and Kyoto, with no pictures yet. */
private val TRIP = MapState(
    title = "Trip",
    nodes = listOf(
        MapNode(id = "trip", text = "Trip", childCount = 2),
        MapNode(id = "tokio", text = "Tokio", parentId = "trip", depth = 1, index = 0),
        MapNode(id = "kyoto", text = "Kyoto", parentId = "trip", depth = 1, index = 1),
    ),
    path = listOf("trip"),
)

/** The map with Kyoto's picture from another device. */
private val FROM_ELSEWHERE = TRIP.copy(nodes = TRIP.nodes.map { if (it.id == "kyoto") it.copy(image = Media(ELSEWHERE)) else it })

/**
 * A picture chosen on the phone takes a while to copy in, from a cloud drive
 * say, and meanwhile another device's picture for the same idea arrives, as
 * the map drawn anew: that newer picture stays, and the late copy goes,
 * quietly, whether the screen heard of the newer one before the copy
 * finished or only as the page left the copy's change. A change the page
 * leaves for any other reason is said.
 */
@RunWith(AndroidJUnit4::class)
class PicturesFromElsewhereTest {
    /** Another app's pictures, each read only once the test lets it, as a slow cloud provider's are. */
    class SlowGallery : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(PICTURE.name, PICTURE.length())) }

        override fun getType(uri: Uri): String = "image/webp"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (!PICTURE.isFile) {
                throw FileNotFoundException(uri.toString())
            }

            reached.countDown()
            held.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)
            return ParcelFileDescriptor.open(PICTURE, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private val root: File = Files.createTempDirectory("orbit-pictures-from-elsewhere").toFile()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val app = ElsewhereApp(words)
    private val models = mutableListOf<MapViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        Robolectric.setupContentProvider(SlowGallery::class.java, AUTHORITY)
        reached = CountDownLatch(1)
        held = CountDownLatch(1)
    }

    @After
    fun cleanUp() {
        held.countDown()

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

    private class Opened(val id: String, val model: MapViewModel, val page: ElsewherePage, val events: MutableList<MapEvent>, val revision: Int?)

    /** Opens the trip as its screen does, and hears what it says. */
    private suspend fun open(): Opened {
        maps.load()
        val id = maps.add("# Trip\n\n- Tokio\n- Kyoto\n")
        val factory = viewModelFactory { initializer { MapViewModel(id, maps, settings, app) } }
        val model = withContext(Dispatchers.Main) { ViewModelProvider.create(ViewModelStore(), factory)[MapViewModel::class] }
        models += model
        val page = app.pages.last()
        val events = Collections.synchronizedList(mutableListOf<MapEvent>())
        model.viewModelScope.launch { model.effects.collect { events += it } }

        withContext(Dispatchers.Main) {
            model.setInsets(MapInsets(top = 64f, bottom = 96f))
            model.configure(AppTheme(dark = false, tokens = emptyMap()), MapSettings(haptics = true, snap = true, longPressDelay = 400))
        }

        val load = withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        page.state = TRIP
        withContext(Dispatchers.Main) { page.say(MapMessage.Ready(TRIP)) }
        return Opened(id, model, page, events, load.revision)
    }

    /** Chooses the picture for Kyoto, as its editor does, and gives the copy that starts: it's held until [held] lets it go. */
    private suspend fun choose(opened: Opened): Job = withContext(Dispatchers.Main) {
        val running = opened.model.viewModelScope.coroutineContext.job
        val before = running.children.toSet()
        opened.model.addPicture("kyoto", Uri.parse("content://$AUTHORITY/pictures/lake"), context.contentResolver)
        (running.children.toSet() - before).single()
    }

    private suspend fun reached() = withContext(Dispatchers.IO) { assertTrue(reached.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)) }

    private fun media(opened: Opened): List<String> = File(maps.folder(opened.id), "media").list().orEmpty().sorted()

    /** What the map's messages said, once the main thread, where they're heard after the work that said them, has done what it had to. */
    private suspend fun snackbars(opened: Opened): List<MapEvent.Snackbar> {
        withContext(Dispatchers.Main) {}
        return synchronized(opened.events) { opened.events.filterIsInstance<MapEvent.Snackbar>() }
    }

    @Test
    fun `a picture copied in lands on its idea, with nothing newer there`() = runBlocking {
        val opened = open()
        val copy = choose(opened)
        reached()
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }

        val taken = opened.page.taken.single()
        assertEquals("kyoto", taken.id)
        assertEquals(mapOf("image" to null), taken.onto)
        val src = taken.changes.getValue("image").jsonObject.getValue("src").jsonPrimitive.content
        assertEquals(listOf(src.removePrefix("media/")), media(opened))
    }

    @Test
    fun `another device's picture that arrives while one copies in stays, and the late copy goes quietly`() = runBlocking {
        val opened = open()
        val copy = choose(opened)
        reached()

        // The folder brings another device's picture for Kyoto: the page draws the map anew with it, and says so.
        opened.page.state = FROM_ELSEWHERE
        withContext(Dispatchers.Main) { opened.page.say(MapMessage.State(FROM_ELSEWHERE)) }
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }

        assertEquals(emptyList<Any>(), opened.page.asked + opened.page.taken)
        assertEquals(Media(ELSEWHERE), opened.page.state.nodes.single { it.id == "kyoto" }.image)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(emptyList<MapEvent.Snackbar>(), snackbars(opened))
    }

    @Test
    fun `another device's picture the page draws just before the copy's change stays, and the late copy goes quietly`() = runBlocking {
        val opened = open()
        val copy = choose(opened)
        reached()

        // The change from elsewhere reaches the page just before the copy's own: it draws it, and says so, then leaves the copy's.
        opened.page.drawing = FROM_ELSEWHERE
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }

        assertEquals("kyoto", opened.page.asked.single().id)
        assertEquals(emptyList<MapCommand.Update>(), opened.page.taken)
        assertEquals(Media(ELSEWHERE), opened.page.state.nodes.single { it.id == "kyoto" }.image)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(emptyList<MapEvent.Snackbar>(), snackbars(opened))
    }

    @Test
    fun `a picture a map that can't change now leaves says so, and its copy goes`() = runBlocking {
        val opened = open()
        val copy = choose(opened)
        reached()

        // The map takes no change now, as one a newer Orbit keeps: the page leaves the picture with nothing newer there.
        opened.page.refusing = true
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }

        assertEquals(emptyList<MapCommand.Update>(), opened.page.taken)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(listOf<ShownText>(ShownText.Resource(R.string.map_picture_idea_gone)), snackbars(opened).map { it.message })
    }

    @Test
    fun `a picture for an idea the page renamed just before the copy's change says so, and its copy goes`() = runBlocking {
        val opened = open()
        val copy = choose(opened)
        reached()

        // Kyoto's title typed as Kioto, saved on the page just before the copy's change: the screen hears it only then.
        val renamed = TRIP.copy(nodes = TRIP.nodes.map { if (it.id == "kyoto") it.copy(id = "kioto", text = "Kioto") else it })
        opened.page.drawing = renamed
        opened.page.saying = MapMessage.Saved(kind = "update", markdown = "# Trip\n\n- Tokio\n- Kioto\n", state = renamed, renamed = Renamed("kyoto", "kioto"), revision = opened.revision)
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }

        assertEquals("kyoto", opened.page.asked.single().id)
        assertEquals(emptyList<MapCommand.Update>(), opened.page.taken)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(listOf<ShownText>(ShownText.Resource(R.string.map_picture_idea_gone)), snackbars(opened).map { it.message })
    }

    private companion object {
        /** The picture the other app gives. */
        val PICTURE = File("src/test/resources/animations/orbit.webp")

        /** The other app has been asked for the picture. */
        @Volatile
        var reached = CountDownLatch(1)

        /** The other app gives the picture once this lets it. */
        @Volatile
        var held = CountDownLatch(1)
    }
}

/**
 * The map's page as these tests have it answer an idea's change, as the real
 * one does: left when the map can't change now, the idea isn't there, or it
 * doesn't have the picture `onto` names (see [MapCommand.Update]); taken
 * otherwise. What it drew just before, from a command that reached it first,
 * it says before its answer, as the real page posts its state as it draws.
 */
private class ElsewherePage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** The map as the page has it drawn. */
    @Volatile
    var state = TRIP

    /** The map the page draws, and what it says of it, as the next change reaches it: from a command sent just before. */
    @Volatile
    var drawing: MapState? = null

    @Volatile
    var saying: MapMessage? = null

    /** Whether the map takes no change now, as one a newer Orbit keeps. */
    @Volatile
    var refusing = false

    /** The ideas' changes the screen asked for, and those of them the page took. */
    val asked: MutableList<MapCommand.Update> = Collections.synchronizedList(mutableListOf())

    val taken: MutableList<MapCommand.Update> = Collections.synchronizedList(mutableListOf())

    override fun send(command: MapCommand) {
        commands.trySend(command)
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        val value: JsonElement = when (val sent = command(1)) {
            is MapCommand.Update -> JsonPrimitive(take(sent))
            else -> error("This page answers no ${sent::class.simpleName}")
        }

        return protocolJson.decodeFromJsonElement(answer, value)
    }

    private fun take(update: MapCommand.Update): Boolean {
        asked += update

        drawing?.let { drawn ->
            state = drawn
            drawing = null
            say(saying ?: MapMessage.State(drawn))
            saying = null
        }

        if (refusing) {
            return false
        }

        val node = state.nodes.firstOrNull { it.id == update.id } ?: return false
        val onto = update.onto.orEmpty()

        if ("image" in onto && onto["image"] != node.image?.src) {
            return false
        }

        taken += update
        val src = ((update.changes["image"] as? JsonObject)?.get("src") as? JsonPrimitive)?.content
        state = state.copy(nodes = state.nodes.map { if (it.id == update.id) it.copy(image = src?.let(::Media)) else it })
        return true
    }

    override suspend fun drawn() = Unit

    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

/** The rest of the app, as far as a picture copied in reaches for it. */
private class ElsewhereApp(override val words: Words) : MapApp {
    val pages = mutableListOf<ElsewherePage>()

    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, { _, _, _ -> error("Nothing is studied in these tests") })
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun takePage(): MapPage = ElsewherePage().also { pages += it }

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override val clipboard: IdeasClipboard get() = error("Nothing is copied in these tests")
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
