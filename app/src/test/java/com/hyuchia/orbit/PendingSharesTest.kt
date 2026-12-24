package com.hyuchia.orbit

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
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What's shared to a map that's open waits for its screen, however soon it
 * came: shared before the screen began to take shares, as Android brings
 * Orbit back with a share, it was lost. Kept on disk, it waits through
 * Android stopping Orbit, and for the map's next screen, until the map
 * holds it, for a week at most, and while its map is there.
 */
@RunWith(AndroidJUnit4::class)
class PendingSharesTest {
    private val files: File = Files.createTempDirectory("orbit-shares").toFile()
    private val words = FileWords(Locale.US)
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    /** The app's scope of each run of Orbit, ended with the test. */
    private val scopes = mutableListOf<CoroutineScope>()

    private lateinit var maps: MapRepository

    @Before
    fun setUp() = runBlocking {
        Robolectric.setupContentProvider(Lent::class.java, AUTHORITY)
        maps = MapRepository(File(files, "maps"), File(files, "trash"), starters, words)
        maps.load()
    }

    @After
    fun cleanUp() {
        Lent.held?.countDown()
        scopes.forEach { it.cancel() }
        files.deleteRecursively()
    }

    /** The shares of a run of Orbit, kept on disk, at `now`. */
    private fun orbitRun(now: () -> Long = System::currentTimeMillis): PendingShares {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return PendingShares(ShareRecords(File(files, "shares")), scope, now)
    }

    /** Waits until `done`, or fails after ten seconds. */
    private suspend fun until(done: suspend () -> Boolean) {
        withTimeout(10_000) {
            while (!done()) {
                delay(20)
            }
        }
    }

    /** The shares' records on disk. */
    private fun kept(): List<String> = File(files, "shares").listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()

    /** Another app's file, lent to Orbit; "gone" is no longer there. */
    class Lent : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>("${uri.lastPathSegment}.pdf", 9L)) }

        override fun getType(uri: Uri): String = "application/pdf"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "gone") {
                throw FileNotFoundException(uri.toString())
            }

            // A big file, read until the test lets it go.
            if (uri.lastPathSegment == "slow") {
                opened?.countDown()
                held?.await(10, TimeUnit.SECONDS)
            }

            val copy = File.createTempFile("lent", ".pdf").apply {
                deleteOnExit()
                writeText("%PDF-tour")
            }

            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            /** Counted down as "slow" is read. */
            @Volatile
            var opened: CountDownLatch? = null

            /** What "slow" waits for before it's read. */
            @Volatile
            var held: CountDownLatch? = null
        }
    }

    @Test
    fun `a share made before any screen takes shares is taken later, by its map, once`() {
        val shares = PendingShares()
        shares.offer(SharedFiles("lisbon", emptyList(), text = "Fado houses"))
        shares.offer(SharedFiles("porto", emptyList(), text = "Livraria Lello"))

        assertEquals(emptyList<SharedFiles>(), shares.take("madrid"))
        assertEquals(listOf("Fado houses"), shares.take("lisbon").map { it.text })
        assertEquals(emptyList<SharedFiles>(), shares.take("lisbon"))
        assertEquals(listOf("porto"), shares.waiting.value.map { it.mapId })
    }

    @Test
    fun `every offer is told, even one like a share taken a moment before`() {
        val shares = PendingShares()
        val share = SharedFiles("lisbon", emptyList(), text = "Fado houses")

        shares.offer(share)
        val first = shares.offers.value
        shares.take("lisbon")
        shares.offer(share)

        // The list is as it was when the first was offered, but the screen hears this one all the same, and takes it.
        assertEquals(listOf(share), shares.waiting.value)
        assertEquals(first + 1, shares.offers.value)
        assertEquals(listOf(share), shares.take("lisbon"))
    }

    @Test
    fun `a share its screen let go of before its map held it waits for the map's next screen`() {
        val shares = PendingShares()
        val share = SharedFiles("lisbon", emptyList(), text = "Fado houses")
        shares.offer(share)
        shares.take("lisbon")
        val before = shares.offers.value

        shares.release(listOf(share.id))

        assertEquals(listOf(share), shares.waiting.value)
        assertEquals(before + 1, shares.offers.value)
        assertEquals(listOf(share), shares.take("lisbon"))

        // Settled, it's let go of for good.
        shares.settled(share.id)
        shares.release(listOf(share.id))
        assertEquals(emptyList<SharedFiles>(), shares.waiting.value)
    }

    @Test
    fun `a share Android stopped Orbit before its map took is taken once by the next run, and goes once its map holds it`() = runBlocking {
        val lisbon = maps.add("# Lisbon\n\n- Alfama\n")
        val first = orbitRun()
        first.offer(SharedFiles(lisbon, emptyList(), text = "Fado houses"))
        // Two alike are two shares.
        first.offer(SharedFiles(lisbon, emptyList(), text = "Fado houses"))
        first.idle()
        assertEquals(2, kept().size)

        // Android stops Orbit before the map's screen took them: the next run has both, once.
        val next = orbitRun()
        next.start(maps.maps)
        until { next.waiting.value.size == 2 }
        val taken = next.take(lisbon)
        assertEquals(listOf("Fado houses", "Fado houses"), taken.map { it.text })
        assertEquals(emptyList<SharedFiles>(), next.take(lisbon))

        // Taken, but not in the map yet: they're still kept.
        next.idle()
        assertEquals(2, kept().size)

        taken.forEach { next.settled(it.id) }
        next.idle()
        assertEquals(emptyList<String>(), kept())

        val third = orbitRun()
        third.start(maps.maps)
        third.idle()
        delay(200)
        assertEquals(emptyList<SharedFiles>(), third.waiting.value)
    }

    @Test
    fun `a week-old share goes, and so does one whose map went to the trash, with the copies of their files`() = runBlocking {
        val lisbon = maps.add("# Lisbon\n\n- Alfama\n")
        val porto = maps.add("# Porto\n\n- Ribeira\n")
        val madrid = maps.add("# Madrid\n\n- Prado\n")
        val now = System.currentTimeMillis()
        val first = orbitRun()
        first.offer(SharedFiles(lisbon, listOf(Uri.parse("content://$AUTHORITY/tickets")), at = now - SHARE_LIFETIME_MILLISECONDS - 1))
        first.offer(SharedFiles(porto, emptyList(), text = "Livraria Lello", at = now))
        first.offer(SharedFiles(madrid, emptyList(), text = "Churros", at = now))
        first.keepFiles(context.contentResolver)
        first.idle()
        assertTrue(File(files, "shares").listFiles().orEmpty().any { it.isDirectory })
        maps.delete(porto)

        val next = orbitRun { now }
        next.start(maps.maps)
        until { next.waiting.value.isNotEmpty() }
        next.idle()

        assertEquals(listOf(madrid), next.waiting.value.map { it.mapId })
        assertEquals(1, kept().size)
        assertFalse(File(files, "shares").listFiles().orEmpty().any { it.isDirectory })

        // Its map going while it waits, it goes too.
        maps.delete(madrid)
        until { next.waiting.value.isEmpty() }
        next.idle()
        assertEquals(emptyList<String>(), kept())
    }

    @Test
    fun `as Orbit goes to the background a share's files are copied beside it, read from there in the next run, and go with it`() = runBlocking {
        val lisbon = maps.add("# Lisbon\n\n- Alfama\n")
        val first = orbitRun()
        first.offer(SharedFiles(lisbon, listOf(Uri.parse("content://$AUTHORITY/tickets"), Uri.parse("content://$AUTHORITY/gone"))))
        first.keepFiles(context.contentResolver)
        first.idle()

        // In the next run, the app that lent the files no longer does: the copy is read instead, and one that couldn't be
        // copied keeps the address it came with.
        val next = orbitRun()
        next.start(maps.maps)
        until { next.waiting.value.isNotEmpty() }
        val shared = next.take(lisbon).single()
        val copy = shared.uris.first()
        assertEquals("file", copy.scheme)
        assertEquals("tickets.pdf", copy.lastPathSegment)
        assertEquals("%PDF-tour", File(copy.path!!).readText())
        assertEquals(Uri.parse("content://$AUTHORITY/gone"), shared.uris.last())

        next.settled(shared.id)
        next.idle()
        assertFalse(File(copy.path!!).exists())
        assertEquals(emptyList<String>(), kept())
    }

    @Test
    fun `what a newer version wrote in a share's record stays as this one writes it`() = runBlocking {
        val lisbon = maps.add("# Lisbon\n\n- Alfama\n")
        val shares = orbitRun()
        val share = SharedFiles(lisbon, listOf(Uri.parse("content://$AUTHORITY/tickets")))
        shares.offer(share)
        shares.idle()
        val record = File(files, "shares/${share.id}.json")
        record.writeText(record.readText().removeSuffix("}") + ""","hologram":{"depth":3}}""")

        shares.keepFiles(context.contentResolver)
        shares.idle()

        assertTrue(record.readText(), "\"hologram\":{\"depth\":3}" in record.readText())
        assertTrue(record.readText(), "\"copied\":true" in record.readText())
    }

    @Test
    fun `a share is kept on disk at once while another's files are copied, and a step that fails stops none after it`() = runBlocking {
        val lisbon = maps.add("# Lisbon\n\n- Alfama\n")
        val shares = orbitRun()
        val reading = CountDownLatch(1)
        Lent.held = CountDownLatch(1)
        Lent.opened = reading
        shares.offer(SharedFiles(lisbon, listOf(Uri.parse("content://$AUTHORITY/slow"))))
        shares.keepFiles(context.contentResolver)
        assertTrue("The file was never read", reading.await(10, TimeUnit.SECONDS))

        // A step that fails for a reason of its own, then a share offered as the big file still copies: it's kept.
        shares.disk { error("Something no one saw coming") }
        shares.offer(SharedFiles(lisbon, emptyList(), text = "Fado houses"))
        until { kept().size == 2 }

        Lent.held?.countDown()
        shares.idle()
        assertTrue(File(files, "shares").listFiles().orEmpty().any { it.isDirectory })
    }

    private companion object {
        const val AUTHORITY = "com.hyuchia.orbit.test.shares"
    }
}
