package com.hyuchia.orbit.map

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.media.VideoMaker
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val WAIT_MILLISECONDS = 10_000L
private const val AUTHORITY = "com.example.mediacopies"

/**
 * Files and sounds from the phone that take a while to copy in, from a
 * cloud drive say: Cancel stops the files whose copy shows, never a batch
 * chosen after them that waits its turn, and a copy stopped as the page is
 * putting it on its idea takes none of the map's room from then on.
 */
@RunWith(AndroidJUnit4::class)
class MediaCopiesTest {
    /** Another app's files, by the last part of their address, each read only once the test lets it, as a slow provider's are. */
    class SlowFiles : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            val file = FILES[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(file.name, file.bytes.size.toLong())) }
        }

        override fun getType(uri: Uri): String? = FILES[uri.lastPathSegment]?.type

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val key = uri.lastPathSegment
            val file = FILES[key] ?: throw FileNotFoundException(uri.toString())
            OPENED.add(key!!)
            REACHED[key]?.countDown()
            HELD[key]?.await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS)
            val lent = File(scratch, "lent-$key").apply { writeBytes(file.bytes) }
            return ParcelFileDescriptor.open(lent, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    class Lent(val name: String, val type: String, val bytes: ByteArray)

    private val root: File = Files.createTempDirectory("orbit-media-copies").toFile()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)

    /** The main thread, as Android has one: the copies' work runs on it, one piece at a time, and reads from other apps off it. */
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + main)

    /** The files the page added to an idea, each change as it came. */
    private val attached: MutableList<List<MapFile>> = Collections.synchronizedList(mutableListOf())

    /** What the page does with an idea's change: takes it at once, unless a test holds it. */
    private var change: suspend (String, String, JsonElement?) -> Boolean = { _, _, _ -> true }

    private lateinit var id: String

    private val adding by lazy {
        MediaAdding(
            scope = scope,
            ui = MutableStateFlow(MapUi(ready = true, map = MapState("Trip", listOf(MapNode("trip", "Trip", childCount = 1), MapNode("lake", "Lake", parentId = "trip", depth = 1))))),
            maps = maps,
            id = id,
            bigVideos = BigVideos({ VideoMaker.NONE }, SmallerOffers()),
            maker = { VideoMaker.NONE },
            words = words,
            change = { nodeId, key, value -> change(nodeId, key, value) },
            giveMotion = { _, _, _ -> error("No live photo here") },
            pictures = PictureTurns(),
            addFiles = { _, files ->
                attached += files
                true
            },
            say = {},
            untitled = { "Untitled" },
        )
    }

    @Before
    fun start() = runBlocking {
        Robolectric.setupContentProvider(SlowFiles::class.java, AUTHORITY)
        FILES.clear()
        HELD.clear()
        REACHED.clear()
        OPENED.clear()
        scratch = File(root, "lent").apply { mkdirs() }
        maps.load()
        id = maps.add("# Trip\n- Lake\n")
        // The map is open, and stays open: nothing here closes its screen.
        maps.showing(id, true)
    }

    @After
    fun cleanUp() {
        HELD.values.forEach { it.countDown() }

        runBlocking {
            scope.coroutineContext.job.children.toList().joinAll()
        }

        main.close()
        root.deleteRecursively()
    }

    private fun address(key: String): Uri = Uri.parse("content://$AUTHORITY/$key")

    /** A PDF the other app lends, `size` bytes long, held until the test lets it go when `held`. */
    private fun pdf(key: String, size: Int, held: Boolean = false) {
        FILES[key] = Lent("${key.replaceFirstChar(Char::uppercase)}.pdf", "application/pdf", ByteArray(size) { key.length.toByte() })

        if (held) {
            HELD[key] = CountDownLatch(1)
            REACHED[key] = CountDownLatch(1)
        }
    }

    private suspend fun reached(key: String) = withContext(Dispatchers.IO) {
        assertTrue("$key was never read", REACHED.getValue(key).await(WAIT_MILLISECONDS, TimeUnit.MILLISECONDS))
    }

    private suspend fun choose(vararg keys: String) = withContext(main) { adding.addFiles("lake", keys.map(::address), context.contentResolver) }

    private suspend fun cancel() = withContext(main) { adding.cancelFiles() }

    private suspend fun done() = withTimeout(WAIT_MILLISECONDS) { scope.coroutineContext.job.children.toList().joinAll() }

    @Test
    fun `Cancel stops the files whose copy shows, and the ones chosen after them come next`() = runBlocking {
        pdf("first", 20_000, held = true)
        pdf("second", 30_000)

        choose("first")
        reached("first")
        choose("second")

        // The editor shows the first one copying: that's what Cancel stops.
        cancel()
        HELD.getValue("first").countDown()
        done()

        assertEquals(listOf(listOf("Second.pdf")), attached.map { files -> files.map { it.name } })
        assertEquals(listOf("first", "second"), OPENED.toList())
    }

    @Test
    fun `each Cancel stops the batch that shows then, of three chosen one after another`() = runBlocking {
        pdf("first", 20_000, held = true)
        pdf("second", 30_000, held = true)
        pdf("third", 40_000)

        choose("first")
        reached("first")
        choose("second")
        choose("third")

        cancel()
        HELD.getValue("first").countDown()
        reached("second")
        cancel()
        HELD.getValue("second").countDown()
        done()

        assertEquals(listOf(listOf("Third.pdf")), attached.map { files -> files.map { it.name } })
        assertEquals(listOf("first", "second", "third"), OPENED.toList())
    }

    @Test
    fun `a sound stopped as the page is putting it on its idea takes none of the map's room, and its file stays for the page's late change`() = runBlocking {
        val bytes = "ID3".toByteArray() + ByteArray(20_000)
        FILES["sound"] = Lent("Sound.mp3", "audio/mpeg", bytes)
        val asked = CompletableDeferred<Unit>()

        change = { _, _, _ ->
            asked.complete(Unit)
            awaitCancellation()
        }

        withContext(main) { adding.addSound("lake", address("sound"), context.contentResolver) }
        withTimeout(WAIT_MILLISECONDS) { asked.await() }
        withContext(main) { adding.cancelSound() }
        done()

        assertEquals(listOf(bytes.size.toLong()), File(maps.folder(id), "media").listFiles().orEmpty().map { it.length() })
        assertEquals(0L, maps.mediaSizeNow(id))
    }

    private companion object {
        /** The other app's files, by the last part of their address. */
        val FILES = ConcurrentHashMap<String, Lent>()

        /** The files the other app holds back until the test lets them go, and the ones the test waits for it to be asked for. */
        val HELD = ConcurrentHashMap<String, CountDownLatch>()

        val REACHED = ConcurrentHashMap<String, CountDownLatch>()

        /** The files the other app was asked for, in order. */
        val OPENED: MutableList<String> = Collections.synchronizedList(mutableListOf())

        /** Where the other app keeps what it lends. */
        lateinit var scratch: File
    }
}
