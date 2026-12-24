package com.hyuchia.orbit.map

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentResolver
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
import com.hyuchia.orbit.PendingShares
import com.hyuchia.orbit.R
import com.hyuchia.orbit.SharedFiles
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
import com.hyuchia.orbit.page.DropPlace
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.protocolJson
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonPrimitive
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
private const val AUTHORITY = "com.example.pastedpictures"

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

/**
 * A picture pasted from another app takes a while to copy in, from a cloud
 * drive say: the map is asked again whether it takes it right before it
 * lands, as for ideas pasted, so a private map that locked meanwhile,
 * however quickly it was unlocked again, or a map that stopped taking pastes,
 * takes nothing, and its copy goes. So do a picture let go on the map, one
 * chosen in the editor, and files shared to Orbit, on a private map that
 * locked meanwhile.
 */
@RunWith(AndroidJUnit4::class)
class PastedPicturesTest {
    /** Another app's picture, read only once the test lets it, as a slow cloud provider's is. */
    class SlowGallery : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val file = lent(uri)
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(file.name, file.length())) }
        }

        override fun getType(uri: Uri): String = if (uri.lastPathSegment == "sound") "audio/mpeg" else "image/webp"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = lent(uri)

            if (!file.isFile) {
                throw FileNotFoundException(uri.toString())
            }

            reached.countDown()
            held.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        /** The other app's sound, at `…/sound`, or its picture, at any other address. */
        private fun lent(uri: Uri): File = if (uri.lastPathSegment == "sound") sound else PICTURE

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private val root: File = Files.createTempDirectory("orbit-pasted-pictures").toFile()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val app = PastingApp(words, PictureClipboard(context.contentResolver))
    private val models = mutableListOf<MapViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        Robolectric.setupContentProvider(SlowGallery::class.java, AUTHORITY)
        reached = CountDownLatch(1)
        held = CountDownLatch(1)
        sound = File(root, "Rain.mp3").apply { writeBytes("ID3".toByteArray() + ByteArray(4_096)) }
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

    private class Opened(val id: String, val model: MapViewModel, val page: PastingPage, val events: MutableList<MapEvent>)

    /** Opens the trip, private when `isPrivate`, unlocked, as its screen does. */
    private suspend fun open(isPrivate: Boolean): Opened {
        maps.load()
        val id = maps.add("# Trip\n\n- Tokio\n- Kyoto\n", isPrivate = isPrivate)
        withContext(Dispatchers.Main) { app.privateLock.unlock() }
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

        withTimeout(WAIT_MILLISECONDS) { page.commands.receiveAsFlow().filterIsInstance<MapCommand.Load>().first() }
        withContext(Dispatchers.Main) { page.say(MapMessage.Ready(TRIP)) }
        return Opened(id, model, page, events)
    }

    /** Pastes the other app's picture into Kyoto, and while it's being copied in, does `meanwhile` on the main thread. */
    private suspend fun pasteWhile(opened: Opened, meanwhile: () -> Unit) = copyWhile(opened, { paste("kyoto") }, meanwhile)

    /** Starts bringing the other app's picture into Kyoto with `start`, on the main thread, and while it's being copied in, does `meanwhile` there. */
    private suspend fun copyWhile(opened: Opened, start: MapViewModel.() -> Unit, meanwhile: () -> Unit) {
        val copy = withContext(Dispatchers.Main) {
            val running = opened.model.viewModelScope.coroutineContext.job
            val before = running.children.toSet()
            opened.model.start()
            (running.children.toSet() - before).single()
        }

        withContext(Dispatchers.IO) { assertTrue("The picture was never read", reached.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)) }
        withContext(Dispatchers.Main) { meanwhile() }
        held.countDown()
        withTimeout(WAIT_MILLISECONDS) { copy.join() }
    }

    private val picture: Uri = Uri.parse("content://$AUTHORITY/pictures/lake")

    /** Private maps locked, and unlocked again at once. */
    private fun lockAndUnlock() {
        app.privateLock.lock()
        app.privateLock.unlock()
    }

    private fun media(opened: Opened): List<String> = File(maps.folder(opened.id), "media").list().orEmpty().sorted()

    /**
     * What the map's messages said, each as its words, once the main thread
     * has done what it had to: the messages are heard there, after the work
     * that said them.
     */
    private suspend fun said(opened: Opened): List<ShownText> {
        withContext(Dispatchers.Main) {}
        return synchronized(opened.events) { opened.events.filterIsInstance<MapEvent.Snackbar>().map { it.message } }
    }

    @Test
    fun `a picture pasted into a private map that locks while it copies in stays out, and so does its copy`() = runBlocking {
        val opened = open(isPrivate = true)

        pasteWhile(opened) { app.privateLock.lock() }

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(emptyList<ShownText>(), said(opened))
    }

    @Test
    fun `a picture pasted into a private map locked and unlocked again while it copies in stays out too`() = runBlocking {
        val opened = open(isPrivate = true)

        pasteWhile(opened) {
            app.privateLock.lock()
            app.privateLock.unlock()
        }

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
        assertEquals(emptyList<String>(), media(opened))
    }

    @Test
    fun `a picture pasted into a map whose presentation's path begins to be made while it copies in stays out`() = runBlocking {
        val opened = open(isPrivate = false)

        pasteWhile(opened) { opened.model.startPath() }

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
        assertEquals(emptyList<String>(), media(opened))
    }

    @Test
    fun `a picture let go on a private map locked and unlocked again while it copies in stays out`() = runBlocking {
        val opened = open(isPrivate = true)

        copyWhile(opened, { viewModelScope.launch { drops.land(ClipData.newRawUri("picture", picture), context.contentResolver, own = null, x = 120f, y = 300f) } }, ::lockAndUnlock)

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
    }

    @Test
    fun `a picture chosen in the editor of a private map locked and unlocked again while it copies in stays out, and so does its copy`() = runBlocking {
        val opened = open(isPrivate = true)

        copyWhile(opened, { addPicture("kyoto", picture, context.contentResolver) }, ::lockAndUnlock)

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(listOf<ShownText>(ShownText.Resource(R.string.map_picture_not_added_now)), said(opened))
    }

    @Test
    fun `a sound chosen in the editor of a private map locked and unlocked again while it copies in stays out, which is said`() = runBlocking {
        val opened = open(isPrivate = true)

        copyWhile(opened, { addSound("kyoto", Uri.parse("content://$AUTHORITY/sound"), context.contentResolver) }, ::lockAndUnlock)

        assertEquals(emptyList<MapCommand.Update>(), opened.page.updates)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(listOf<ShownText>(ShownText.Resource(R.string.map_sound_not_added_now)), said(opened))
    }

    @Test
    fun `files shared to a private map locked and unlocked again while they copy in stay out, and so do their copies`() = runBlocking {
        val opened = open(isPrivate = true)

        val shares = PendingShares()
        val taking = launch(Dispatchers.Main) { opened.model.takeShares(shares) { context.contentResolver } }
        shares.offer(SharedFiles(opened.id, listOf(picture)))

        withContext(Dispatchers.IO) { assertTrue("The picture was never read", reached.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)) }
        withContext(Dispatchers.Main) { lockAndUnlock() }
        held.countDown()

        withTimeout(WAIT_MILLISECONDS) {
            while (said(opened).isEmpty()) {
                delay(10)
            }
        }

        taking.cancel()
        assertEquals(emptyList<MapCommand.AddFiles>(), opened.page.files)
        assertEquals(emptyList<String>(), media(opened))
        assertEquals(listOf<ShownText>(ShownText.Resource(R.string.drop_not_added_now)), said(opened))

        // Said, it goes: it's offered to the map no more.
        assertEquals(emptyList<SharedFiles>(), shares.waiting.value)
    }

    @Test
    fun `a picture chosen in the editor of a map that isn't private lands whatever locks meanwhile`() = runBlocking {
        val opened = open(isPrivate = false)

        copyWhile(opened, { addPicture("kyoto", picture, context.contentResolver) }, ::lockAndUnlock)

        assertEquals("kyoto", opened.page.updates.single().id)
    }

    @Test
    fun `a picture pasted into a map that isn't private lands on its idea whatever locks meanwhile`() = runBlocking {
        val opened = open(isPrivate = false)

        pasteWhile(opened) {
            app.privateLock.lock()
            app.privateLock.unlock()
        }

        assertEquals("kyoto", opened.page.updates.single().id)
        assertEquals(1, media(opened).size)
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

        /** The sound the other app gives. */
        @Volatile
        var sound = File("")
    }
}

/** A clipboard that holds the other app's picture, as one copied in a gallery app does. */
private class PictureClipboard(override val resolver: ContentResolver) : IdeasClipboard {
    override fun pasteable(): Pasteable = Pasteable.Picture

    override fun read(): Clip = Clip.Picture(Uri.parse("content://$AUTHORITY/pictures/lake"))

    override fun copy(label: String, text: String, markdown: String, mapId: String, sensitive: Boolean): Boolean = error("Nothing is copied in these tests")
}

/** The map's page as these tests have it: it takes every change to an idea it has, and keeps it, and drops land on Kyoto. */
private class PastingPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    val commands = Channel<MapCommand>(Channel.UNLIMITED)

    /** The ideas' changes the page was asked for, and the files it was asked to add to them. */
    val updates: MutableList<MapCommand.Update> = Collections.synchronizedList(mutableListOf())

    val files: MutableList<MapCommand.AddFiles> = Collections.synchronizedList(mutableListOf())

    override fun send(command: MapCommand) {
        commands.trySend(command)
    }

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        val value = when (val sent = command(1)) {
            is MapCommand.Update -> JsonPrimitive(TRIP.nodes.any { it.id == sent.id }).also { updates += sent }
            is MapCommand.AddFiles -> JsonPrimitive(true).also { files += sent }
            is MapCommand.DropAt -> protocolJson.encodeToJsonElement(DropPlace.serializer(), DropPlace("kyoto"))
            else -> error("This page answers no ${sent::class.simpleName}")
        }

        return protocolJson.decodeFromJsonElement(answer, value)
    }

    override suspend fun drawn() = Unit

    fun say(message: MapMessage) {
        listener?.invoke(message)
    }
}

/** The rest of the app, as far as a picture pasted reaches for it. */
private class PastingApp(override val words: Words, override val clipboard: IdeasClipboard) : MapApp {
    val pages = mutableListOf<PastingPage>()

    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, { _, _, _ -> error("Nothing is studied in these tests") })
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun takePage(): MapPage = PastingPage().also { pages += it }

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
