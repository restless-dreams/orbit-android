package com.hyuchia.orbit.map

import android.content.ClipData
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
import com.hyuchia.orbit.data.MAP_MEDIA_LIMIT
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.DropPlace
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.PastedIdeas
import com.hyuchia.orbit.page.protocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * An iPhone's live photo let go on a map whose room has space for its
 * picture but not its motion: the picture comes alone, and the message it
 * was added with says why, let go on an idea or among other pictures.
 */
@RunWith(AndroidJUnit4::class)
// Pictures from the phone are decoded as they come in, as Android does: with its own graphics.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DroppedLivePhotosTest {
    class Gallery : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val file = FILES.getValue(uri.lastPathSegment)
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(file.name, file.file.length())) }
        }

        override fun getType(uri: Uri): String = FILES.getValue(uri.lastPathSegment).type

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(FILES.getValue(uri.lastPathSegment).file, ParcelFileDescriptor.MODE_READ_ONLY)

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    class Shared(val name: String, val type: String, val file: File)

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said = mutableListOf<MapEvent>()
    private val changed = mutableListOf<JsonElement?>()
    private val added = mutableListOf<JsonObject>()
    private var files = 0
    private lateinit var maps: MapRepository
    private lateinit var drops: MapDrops

    private val starters = object : StarterMaps {
        override fun samples(): List<String> = emptyList()

        override fun welcome(): StarterMap? = null
    }

    /** The page: the drop goes into Lake, and the ideas it's asked to add, it adds. */
    private val page = object : MapPage {
        override var listener: ((MapMessage) -> Unit)? = null
        override var incognito = false

        override fun send(command: MapCommand) = Unit

        override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
            val answered = when (val asked = command(1)) {
                is MapCommand.DropAt -> protocolJson.encodeToJsonElement(DropPlace.serializer(), DropPlace("lake"))
                is MapCommand.AddFiles -> {
                    files += asked.files.size
                    protocolJson.encodeToJsonElement(Boolean.serializer(), true)
                }
                is MapCommand.AddNodes -> {
                    added += asked.nodes
                    protocolJson.encodeToJsonElement(PastedIdeas.serializer(), PastedIdeas(asked.nodes.size))
                }
                else -> error("Not asked here: $asked")
            }

            return protocolJson.decodeFromJsonElement(answer, answered)
        }

        override suspend fun drawn() = Unit
    }

    private fun address(key: String): Uri = Uri.parse("content://$AUTHORITY/$key")

    @Before
    fun start() = runBlocking {
        Robolectric.setupContentProvider(Gallery::class.java, AUTHORITY)
        FILES.clear()
        FILES["still"] = Shared("IMG_0911.JPG", "image/jpeg", File("src/test/resources/live/iphone-still.jpg"))
        FILES["movie"] = Shared("IMG_0911.MOV", "video/quicktime", File("src/test/resources/live/iphone-live.mov"))
        FILES["plain"] = Shared("Pier.jpg", "image/jpeg", File("src/test/resources/live/plain.jpg"))
        maps = MapRepository(folder.newFolder("maps"), folder.newFolder("trash"), starters, FileWords(Locale.US))
        maps.load()

        // 30 kB short of the map's room: a picture fits, an iPhone's movie of 35 kB doesn't.
        val id = maps.add("# Trip\n- Lake\n- Filler <!-- orbit video: media/video-1.mp4 -->\n")
        val media = File(maps.folder(id), "media").apply { mkdirs() }
        RandomAccessFile(File(media, "video-1.mp4"), "rw").use { it.setLength(MAP_MEDIA_LIMIT - 30_000) }
        val nodes = listOf(MapNode("trip", "Trip"), MapNode("lake", "Lake", parentId = "trip"), MapNode("filler", "Filler", parentId = "trip"))
        val ui = MutableStateFlow(MapUi(ready = true, map = MapState("Trip", nodes)))

        drops = MapDrops(scope, id, maps, { error("No maps are let go here") }, words = FileWords(Locale.US), ui = ui, locked = MutableStateFlow(false), page = { page }, change = { _, key, value ->
            if (key == "image") {
                changed += value
            }

            true
        }, tell = { said += it })
    }

    @After
    fun stop() {
        scope.cancel()
    }

    private fun clip(vararg keys: String): ClipData = ClipData.newRawUri(keys.first(), address(keys.first())).apply {
        keys.drop(1).forEach { addItem(ClipData.Item(address(it))) }
    }

    /** What the snackbars said, as the screen shows them, and whether each offered Undo. */
    private fun snackbars(): List<Pair<String, Boolean>> = said.filterIsInstance<MapEvent.Snackbar>().map { it.message.text(context.resources) to it.undo }

    @Test
    fun `a live photo let go on an idea whose motion doesn't fit comes as its picture, and says why`() = runBlocking {
        drops.land(clip("still", "movie"), context.contentResolver, own = null, x = 10f, y = 20f)

        val image = changed.single()!!.jsonObject
        assertFalse(image.toString(), image.containsKey("motion"))
        assertEquals(listOf("Added the picture to Lake. The live photo's motion was too big to keep, so only its picture was added." to true), snackbars())
    }

    @Test
    fun `a live photo let go among other pictures whose motion doesn't fit comes as its picture, and the message says why`() = runBlocking {
        drops.land(clip("still", "movie", "plain"), context.contentResolver, own = null, x = 10f, y = 20f)

        assertEquals(2, added.size)
        assertFalse(added.toString(), added.any { it["image"]?.jsonObject?.containsKey("motion") == true })
        assertEquals(listOf("Added 2 pictures to Lake. The live photo's motion was too big to keep, so only its picture was added." to true), snackbars())
    }

    @Test
    fun `files let go on an idea, one too big for the map's room, say what was added and why the other wasn't, as two sentences`() = runBlocking {
        FILES["tickets"] = Shared("Tickets.pdf", "application/pdf", folder.newFile("Tickets.pdf").apply { writeBytes(ByteArray(1_000)) })
        FILES["hotel"] = Shared("Hotel.pdf", "application/pdf", folder.newFile("Hotel.pdf").apply { writeBytes(ByteArray(50_000)) })

        drops.land(clip("tickets", "hotel"), context.contentResolver, own = null, x = 10f, y = 20f)

        assertEquals(1, files)
        val (message, undo) = snackbars().single()
        assertTrue(message, message.startsWith("Added a file to “Lake”. This map's pictures, videos, sounds and files come to"))
        assertTrue(undo)
    }

    private companion object {
        const val AUTHORITY = "com.hyuchia.orbit.test.dropped.live.photos"
        val FILES = mutableMapOf<String?, Shared>()
    }
}
