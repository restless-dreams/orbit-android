package com.hyuchia.orbit.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.ResourceWords
import com.hyuchia.orbit.data.ImportResult
import com.hyuchia.orbit.data.ImportedMaps
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.LAYOUT_VERSION
import com.hyuchia.orbit.data.LockedCover
import com.hyuchia.orbit.data.MAP_TEXT_LIMIT
import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.MapVersion
import com.hyuchia.orbit.data.OtherFormat
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.OrbitPage
import com.hyuchia.orbit.page.PagePool
import com.hyuchia.orbit.page.protocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Settings' Import maps: maps from other apps (OPML, FreeMind, XMind) come
 * in as Open a file brings them, anything else as a zip of every map; one
 * that stopped partway says what stopped it, exactly what came, and that
 * the same file brings the rest; and Export all names a map as it is when
 * that's said.
 */
@RunWith(AndroidJUnit4::class)
class ImportIntoTest {
    /** Files the file picker hands Settings, by name. */
    class PickedFiles : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            val bytes = FILES[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(uri.lastPathSegment!!, bytes.size.toLong())) }
        }

        // As a file manager types a file it doesn't know.
        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val bytes = FILES[uri.lastPathSegment] ?: throw FileNotFoundException(uri.toString())
            OPENED += uri.lastPathSegment!!

            val copy = File.createTempFile("picked", ".bin").apply {
                deleteOnExit()
                writeBytes(bytes)
            }

            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = ResourceWords(context)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private lateinit var maps: MapRepository

    /** The pages the importer reads other apps' files on: Robolectric's WebView never loads them, so the test says what one would. */
    private lateinit var pool: PagePool

    private lateinit var importer: Importer

    private fun address(name: String): Uri = Uri.parse("content://$AUTHORITY/files/$name")

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Before
    fun start() = runBlocking {
        Robolectric.setupContentProvider(PickedFiles::class.java, AUTHORITY)
        FILES.clear()
        OPENED.clear()
        FILES["Trip.opml"] = """<opml version="2.0"><body><outline text="Trip"><outline text="Flights"/></outline></body></opml>""".toByteArray()
        FILES["Plan.mm"] = """<map version="1.0.1"><node TEXT="Plan"><node TEXT="Specs"/></node></map>""".toByteArray()
        FILES["Garden.xmind"] = zip(
            "content.json" to """[{"id":"one","rootTopic":{"id":"root","title":"Garden"}},{"id":"two","rootTopic":{"id":"root-2","title":"Shopping"}}]""".toByteArray(),
        )
        FILES["All maps.zip"] = zip("trip/map.md" to "# Trip\n".toByteArray(), "plan/map.md" to "# Plan\n".toByteArray())
        FILES["Trip.md"] = "# Trip\n- Flights\n".toByteArray()
        maps = MapRepository(folder.newFolder("maps"), folder.newFolder("trash"), starters, FileWords(Locale.US))
        maps.load()
        pool = PagePool(context, folder.root)
        importer = Importer(maps, pool, words)
    }

    /** Lets the main thread work until `done`, as what runs off it (reading the file, adding its map) comes back to it. */
    private fun until(done: () -> Boolean) {
        val giveUp = System.currentTimeMillis() + 10_000

        while (!done() && System.currentTimeMillis() < giveUp) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertTrue(done())
    }

    /**
     * Imports the picked file `name` as Import maps does, the page answering
     * with what Orbit reads in it (`read`, as `importFile` in web/other-apps.ts
     * says it): the result.
     */
    private fun importReadAs(name: String, read: String): ImportResult? {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var page: OrbitPage? = null
        val sent = mutableListOf<String>()
        var result: ImportResult? = null

        try {
            scope.launch { pool.work { page = it } }
            until { page != null }
            page?.receive("""{"type":"hello"}""") { sent += it }
            scope.launch { result = importer.importFromOtherAppFile(address(name), context.contentResolver) }

            fun asked() = sent.mapNotNull { runCatching { protocolJson.decodeFromString(MapCommand.serializer(), it) }.getOrNull() }.filterIsInstance<MapCommand.ImportFile>()

            until { asked().isNotEmpty() }
            assertEquals(name, asked().single().name)
            page?.receive("""{"type":"result","job":${asked().single().job},"value":$read}""") {}
            until { result != null }
            return result
        } finally {
            scope.cancel()
            page?.destroy()
        }
    }

    @Test
    fun `OPML, FreeMind and XMind files are other apps' maps, and a zip of maps or a markdown file isn't`() = runBlocking {
        val resolver = context.contentResolver

        assertEquals("Trip.opml" to OtherFormat.Opml, importer.otherAppFile(address("Trip.opml"), resolver))
        assertEquals("Plan.mm" to OtherFormat.FreeMind, importer.otherAppFile(address("Plan.mm"), resolver))
        assertEquals("Garden.xmind" to OtherFormat.XMind, importer.otherAppFile(address("Garden.xmind"), resolver))
        assertNull(importer.otherAppFile(address("All maps.zip"), resolver))
        assertNull(importer.otherAppFile(address("Trip.md"), resolver))
    }

    @Test
    fun `a file from another app named as another format keeps the original what it holds calls for, not what its name says`() {
        // An outline named as a workbook, and a workbook named as an outline, as a mail or a file manager can leave them.
        val outline = "<?xml version=\"1.0\"?>\n<opml version=\"2.0\"><body><outline text=\"Trip\"><outline text=\"Flights\"/></outline></body></opml>\n"
        FILES["Trip.xmind"] = outline.toByteArray()
        FILES["Garden.opml"] = zip("content.json" to """[{"id":"one","rootTopic":{"id":"root","title":"Garden","children":{"attached":[{"id":"a","title":"Roses"}]}}}]""".toByteArray())

        // Orbit reads what each holds, whatever its name: the page says so.
        val trip = importReadAs("Trip.xmind", """{"format":"opml","maps":[{"markdown":"# Trip\n\n## Flights\n"}]}""") as ImportResult.Imported
        val garden = importReadAs("Garden.opml", """{"format":"xmind","maps":[{"markdown":"# Garden\n\n## Roses\n"}]}""") as ImportResult.Imported

        runBlocking {
            // The outline is kept in the map's history exactly as it came in, as an OPML file is.
            assertEquals("# Trip\n\n## Flights\n", maps.read(trip.id))
            assertEquals(outline, maps.readVersion(trip.id, maps.versions(trip.id).single { it.original }.time))

            // The workbook isn't text: nothing of it is kept as the text it came in as.
            assertEquals("# Garden\n\n## Roses\n", maps.read(garden.id))
            assertEquals(emptyList<MapVersion>(), maps.versions(garden.id).filter { it.original })
        }
    }

    @Test
    fun `an outline named as a workbook is no bigger than a map's text may be, as one named for what it holds is`() {
        // An outline of exactly as much text as a map may hold, and one a byte past it, both named as workbooks are.
        val start = "<opml version=\"2.0\"><body><outline text=\"Big\"/>"
        val end = "</body></opml>\n"
        val outline = { size: Long -> start + " ".repeat(size.toInt() - start.length - end.length) + end }
        FILES["Plan.xmind"] = outline(MAP_TEXT_LIMIT).toByteArray()
        FILES["Bigger plan.xmind"] = outline(MAP_TEXT_LIMIT + 1).toByteArray()

        // A workbook carries its pictures, so one past a map's text still comes in.
        FILES["Garden.xmind"] = zip(
            "content.json" to """[{"id":"one","rootTopic":{"id":"root","title":"Garden"}}]""".toByteArray(),
            "resources/roses.jpg" to Random(1).nextBytes(MAP_TEXT_LIMIT.toInt() + 1),
        )

        val plan = importReadAs("Plan.xmind", """{"format":"opml","maps":[{"markdown":"# Big\n"}]}""") as ImportResult.Imported
        val bigger = importReadAs("Bigger plan.xmind", """{"format":"opml","maps":[{"markdown":"# Big\n"}]}""")
        val garden = importReadAs("Garden.xmind", """{"format":"xmind","maps":[{"markdown":"# Garden\n"}]}""") as ImportResult.Imported

        runBlocking {
            assertEquals(MAP_TEXT_LIMIT, maps.readVersion(plan.id, maps.versions(plan.id).single { it.original }.time)?.length?.toLong())

            // Kept as it came, it would be a version too big for a zip of every map to bring back.
            assertEquals(ImportResult.Failed(words.string(R.string.data_file_too_big_for_map)), bigger)
            assertEquals(listOf("Big", "Garden"), maps.maps.value!!.map { it.title }.sorted())
            assertEquals(emptyList<MapVersion>(), maps.versions(garden.id).filter { it.original })
        }
    }

    @Test
    fun `while only a newer Orbit may change the maps, Import maps and Open a file refuse a file before reading a byte of it`() = runBlocking {
        val newer = File(folder.root, "newer/maps").apply { mkdirs() }
        File(newer, ".layout.json").writeText("""{"version":${LAYOUT_VERSION + 1},"compatible":${LAYOUT_VERSION + 1}}""")
        val readOnly = MapRepository(newer, File(folder.root, "newer/trash").apply { mkdirs() }, starters, FileWords(Locale.US))
        readOnly.load()
        assertFalse(readOnly.writable.value)
        val readOnlyImporter = Importer(readOnly, pool, words)
        val resolver = context.contentResolver
        val refused = words.string(R.string.data_newer_version_keeps_maps)

        // Telling a backup not named as a zip from a workbook reads as much of it as a workbook may be.
        FILES["All maps"] = FILES.getValue("All maps.zip")

        for (name in listOf("All maps.zip", "All maps", "Trip.opml", "Garden.xmind")) {
            val outcome = importInto(
                resolver,
                address(name),
                words,
                context.resources,
                mayImport = readOnly::mayImport,
                fromOtherApp = { readOnlyImporter.importFromOtherAppFile(address(name), resolver) },
                importAll = { input -> readOnly.importAll(input) },
            )

            assertEquals(emptyList<String>(), OPENED)
            assertTrue(outcome.problem)
            assertEquals(refused, outcome.said(concealing = false))
        }

        for (name in listOf("All maps.zip", "Trip.md", "Trip.opml")) {
            assertEquals(ImportResult.Failed(refused), readOnlyImporter.importFile(address(name), resolver))
            assertEquals(emptyList<String>(), OPENED)
        }

        assertEquals(emptyList<MapSummary>(), readOnly.maps.value)
    }

    @Test
    fun `Import maps makes maps of other apps' files, as Open a file does, and reads anything else as a zip of maps`() = runBlocking {
        val resolver = context.contentResolver

        for (name in listOf("Trip.opml", "Plan.mm", "Garden.xmind")) {
            var zipRead = false
            val converted = mutableListOf<OtherFormat>()

            // The conversion itself runs on a page, as Open a file's does: here it's only told what to convert.
            val outcome = importInto(
                resolver,
                address(name),
                words,
                context.resources,
                mayImport = maps::mayImport,
                fromOtherApp = {
                    importer.otherAppFile(address(name), resolver)?.let { (_, format) ->
                        converted += format
                        ImportResult.ImportedMany(added = 2, alreadyHere = 0, notes = listOf("Note."))
                    }
                },
                importAll = {
                    zipRead = true
                    ImportedMaps(added = 0, alreadyHere = 0)
                },
            )

            assertEquals(1, converted.size)
            assertFalse(zipRead)
            assertFalse(outcome.problem)
            assertEquals("Added 2 maps. Note.", outcome.said(concealing = false))
        }

        var read = 0

        val outcome = importInto(
            resolver,
            address("All maps.zip"),
            words,
            context.resources,
            mayImport = maps::mayImport,
            fromOtherApp = { importer.otherAppFile(address("All maps.zip"), resolver)?.let { ImportResult.Failed("Converted a zip") } },
            importAll = { input ->
                read = input.readBytes().size
                ImportedMaps(added = 2, alreadyHere = 0)
            },
        )

        assertEquals(FILES.getValue("All maps.zip").size, read)
        assertEquals("Added 2 maps.", outcome.said(concealing = false))
    }

    @Test
    fun `an import that stopped partway says why, exactly what came, and that the same file brings the rest`() {
        val stopped = importOutcome(
            ImportedMaps(added = 1, alreadyHere = 1, privateAlreadyHere = 1, filledIn = 2, privateFilledIn = 2),
            words,
            context.resources,
            stopped = IOException("No space left on device"),
        )

        assertTrue(stopped.problem)
        assertEquals(
            "Orbit had to stop partway through that file: No space left on device. Added 1 map. 1 was here already. " +
                "2 files that maps here were missing came in: pictures, videos, sounds or versions. " +
                "Importing it again brings in the rest, and leaves what came in as it is.",
            stopped.said(concealing = false),
        )
        // While private maps hide, nothing of theirs is counted.
        assertEquals(
            "Orbit had to stop partway through that file: No space left on device. Added 1 map. Importing it again brings in the rest, and leaves what came in as it is.",
            stopped.said(concealing = true),
        )

        // A reason that names a file's path isn't one for people; one stopped after files alone says nothing of the file's maps.
        val onlyFiles = importOutcome(
            ImportedMaps(added = 0, alreadyHere = 1, filledIn = 1),
            words,
            context.resources,
            stopped = FileNotFoundException("/data/user/0/history/second/.1000.md.partial (Permission denied)"),
        )

        assertEquals(
            "Orbit had to stop partway through that file. One file a map here was missing came in: a picture, video, sound or version. " +
                "Importing it again brings in the rest, and leaves what came in as it is.",
            onlyFiles.said(concealing = false),
        )
    }

    @Test
    fun `Export all names a map that couldn't be read as it is when that's said, never by a title it had before it was private`() {
        var current = MapSummary("diary", MapOutline("Secret diary", branches = 0, ideas = 0), 0, MapMetadata(), "", "")
        val outcome = exportOutcome(Exported.Unreadable("diary"), { id -> current.takeIf { it.id == id } }, context.resources)
        assertTrue(outcome.said(concealing = true).contains("Secret diary"))

        current = current.copy(metadata = MapMetadata(isPrivate = true, cover = LockedCover("📓", "Mine")))

        assertFalse(outcome.said(concealing = true).contains("Secret diary"))
        assertEquals("Orbit couldn't read one of your maps' files, so it didn't write a zip that would be missing it.", outcome.said(concealing = true))
        assertTrue(outcome.said(concealing = false).contains("Mine"))
        assertFalse(outcome.said(concealing = false).contains("Secret diary"))
    }

    private companion object {
        const val AUTHORITY = "com.example.picker.files"
        val FILES = mutableMapOf<String, ByteArray>()

        /** The files opened to be read, by name, in the order they were. */
        val OPENED = mutableListOf<String>()
    }
}
