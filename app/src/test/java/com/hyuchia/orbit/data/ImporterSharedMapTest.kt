package com.hyuchia.orbit.data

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
import com.hyuchia.orbit.R
import com.hyuchia.orbit.page.ImportedFile
import com.hyuchia.orbit.page.ImportedFileMap
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PagePool
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.util.Locale

private const val AUTHORITY = "com.example.shared.maps"

/**
 * Another app's map shared to Orbit while no map is open, as file managers
 * share them, with no type of their own: it becomes that map, as Open a file
 * makes it, and when it can't, a map holding the file says why it isn't one.
 */
@RunWith(AndroidJUnit4::class)
class ImporterSharedMapTest {
    /** Files shared to Orbit, by the name the address ends in, all of them of no particular type. */
    class SharedMaps : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(uri.lastPathSegment!!, 4L)) }

        override fun getType(uri: Uri): String = "application/octet-stream"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val copy = File.createTempFile("shared-map", ".bin").apply {
                deleteOnExit()
                writeBytes(byteArrayOf(1, 2, 3, 4))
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
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples(): List<String> = emptyList()

        override fun welcome(): StarterMap? = null
    }

    private lateinit var maps: MapRepository

    /** The names the page was asked to read files by. */
    private val read = mutableListOf<String?>()

    /** What the page makes of each file: a map, unless a test says otherwise. */
    private var reading: (String?) -> ImportedFile = { name -> ImportedFile(maps = listOf(ImportedFileMap("# ${name!!.substringBeforeLast('.')}\n\n- From the other app\n"))) }

    private lateinit var importer: Importer

    @Before
    fun start() = runBlocking {
        maps = MapRepository(folder.newFolder("maps"), folder.newFolder("trash"), starters, words)
        maps.load()
        Robolectric.setupContentProvider(SharedMaps::class.java, AUTHORITY)

        importer = Importer(maps, PagePool(context, folder.root), words) { _, name ->
            read += name
            reading(name)
        }
    }

    private fun shared(name: String) = Uri.parse("content://$AUTHORITY/$name")

    private fun assertBecameItsMap(name: String) = runBlocking {
        val imported = importer.newMapWithFiles(listOf(shared(name)), context.contentResolver) as ImportResult.Imported

        assertEquals(listOf<String?>(name), read)
        assertEquals(name.substringBeforeLast('.'), imported.title)
        assertEquals(emptyList<String>(), imported.notes)

        val markdown = maps.read(imported.id)
        assertTrue(markdown.contains("- From the other app"))
        assertFalse(markdown.contains("files:"))
        assertFalse(markdown.contains("media/"))
    }

    @Test
    fun `an OPML file shared with no type of its own becomes its map`() = assertBecameItsMap("Plan.opml")

    @Test
    fun `an XMind workbook shared with no type of its own becomes its map, whatever case its name is in`() = assertBecameItsMap("Workshop.XMIND")

    @Test
    fun `a FreeMind map shared with no type of its own becomes its map`() = assertBecameItsMap("Mind.Mm")

    @Test
    fun `one the page can't read makes a map holding the file, which says why it isn't a map`() = runBlocking {
        reading = { throw PageException("not an outline") }

        val imported = importer.newMapWithFiles(listOf(shared("Plan.opml")), context.contentResolver) as ImportResult.Imported

        assertEquals("Plan", imported.title)
        assertEquals(listOf(words.string(R.string.data_could_not_read_that, "not an outline")), imported.notes)
        assertTrue(maps.read(imported.id).contains("files:"))
        assertEquals(listOf(imported.id), maps.maps.value!!.map { it.id })
    }

    @Test
    fun `one the page finds nothing in makes a map holding the file, which says so`() = runBlocking {
        reading = { ImportedFile() }

        val imported = importer.newMapWithFiles(listOf(shared("Workshop.xmind")), context.contentResolver) as ImportResult.Imported

        assertEquals(listOf(words.string(R.string.data_nothing_to_make_a_map_from)), imported.notes)
        assertTrue(maps.read(imported.id).contains("files:"))
    }

    @Test
    fun `other files, and a map shared with other files, still join a new map's idea`() = runBlocking {
        val note = importer.newMapWithFiles(listOf(shared("note.pdf")), context.contentResolver) as ImportResult.Imported
        val both = importer.newMapWithFiles(listOf(shared("Plan.opml"), shared("note.pdf")), context.contentResolver) as ImportResult.Imported

        assertEquals(emptyList<String?>(), read)
        assertTrue(maps.read(note.id).contains("files:"))
        assertTrue(maps.read(both.id).contains("files:"))
        assertEquals("Plan", both.title)
    }
}
