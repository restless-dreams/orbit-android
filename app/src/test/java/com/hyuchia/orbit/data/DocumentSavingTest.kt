package com.hyuchia.orbit.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.random.Random

/**
 * Saving into a document another app keeps, as the save screen gives it:
 * a new one, empty, or one already there to save over. It ends holding
 * exactly what was saved, or exactly what it held before, whichever way its
 * app or the save fails, and the copy kept to put back goes every time.
 */
@RunWith(AndroidJUnit4::class)
class DocumentSavingTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver get() = context.contentResolver
    private val longer = "ORIGINAL-LONG-DATA".toByteArray()
    private lateinit var copies: File
    private lateinit var originals: File
    private lateinit var kept: KeptCopies

    @Before
    fun start() {
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("app"))
        copies = disk.newFolder("kept")
        originals = disk.newFolder("originals")
        kept = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
    }

    private fun file(name: String) = File(FolderApp.folder, name)

    private fun writing(bytes: ByteArray): suspend (OutputStream) -> Unit = { output -> output.write(bytes) }

    /** Whether no copy of a document is left in the cache. */
    private fun noCopiesLeft() = assertEquals(emptyList<File>(), copies.walkTopDown().filter { it.isFile }.toList())

    /** The document `uri`'s app hands out `streams` in turn as it's opened for writing, then the file itself, as an app keeping it elsewhere does. */
    private fun opening(uri: Uri, target: File, vararg streams: () -> OutputStream) {
        var opened = 0

        shadowOf(resolver).registerOutputStreamSupplier(uri) {
            streams.getOrNull(opened++)?.invoke() ?: FileOutputStream(target)
        }
    }

    /** An app that takes `taken` bytes of a write into `target`, emptied as it opens, then fails, as a full drive does. */
    private fun failingAfter(target: File, taken: Int, failure: () -> Exception = { IOException("No room left on the drive") }): () -> OutputStream = {
        object : OutputStream() {
            private val output = FileOutputStream(target)

            override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                output.write(bytes, offset, minOf(taken, length))
                output.close()
                throw failure()
            }

            override fun close() = output.close()
        }
    }

    /** An app that takes every byte into `target`, and says as the document closes that it couldn't keep them. */
    private fun failingAsItCloses(target: File): () -> OutputStream = {
        object : FilterOutputStream(FileOutputStream(target)) {
            override fun close() {
                super.close()
                throw IOException("The upload failed")
            }
        }
    }

    @Test
    fun `a shorter text saved over a longer one leaves exactly the new text`() = runTest {
        file("Map.md").writeBytes(longer)

        saveIntoDocument(resolver, FolderApp.document("Map.md"), kept, write = writing("new".toByteArray()))

        assertEquals("new", file("Map.md").readText())
        noCopiesLeft()
    }

    @Test
    fun `a smaller zip saved over a bigger one leaves exactly its bytes`() = runTest {
        val bigger = Random(1).nextBytes(200_000)
        val smaller = Random(2).nextBytes(70_001)
        file("Map.zip").writeBytes(bigger)

        saveIntoDocument(resolver, FolderApp.document("Map.zip"), kept, write = writing(smaller))

        assertArrayEquals(smaller, file("Map.zip").readBytes())
        noCopiesLeft()
    }

    @Test
    fun `an app that refuses wt is written with w, and what it held past the new text goes`() = runTest {
        file("Map.md").writeBytes(longer)
        val modes = mutableListOf<String>()

        FolderApp.beforeOpening = { _, mode ->
            modes += mode

            if (mode == "wt") {
                throw IllegalArgumentException("Bad mode: $mode")
            }
        }

        saveIntoDocument(resolver, FolderApp.document("Map.md"), kept, write = writing("new".toByteArray()))

        assertEquals(listOf("r", "wt", "w"), modes)
        assertEquals("new", file("Map.md").readText())
    }

    @Test
    fun `a new document whose app stops partway goes, and so does one that fails as it closes`() = runTest {
        for (failing in listOf(failingAfter(file("Map.md"), taken = 0), failingAfter(file("Map.md"), taken = 3), failingAsItCloses(file("Map.md")))) {
            file("Map.md").createNewFile()
            val uri = FolderApp.document("Map.md")
            opening(uri, file("Map.md"), failing)

            val failed = runCatching { saveIntoDocument(resolver, uri, kept, opener = StreamOpener, write = writing("new map".toByteArray())) }.exceptionOrNull()

            assertTrue("$failed", failed is IOException && failed !is DocumentNotPutBack)
            assertFalse(file("Map.md").exists())
            noCopiesLeft()
        }
    }

    @Test
    fun `a document saved over is put back as it was when its app stops at the first write, partway, or as it closes`() = runTest {
        for (failing in listOf(failingAfter(file("Map.md"), taken = 0), failingAfter(file("Map.md"), taken = 3), failingAsItCloses(file("Map.md")))) {
            file("Map.md").writeBytes(longer)
            val uri = FolderApp.document("Map.md")
            opening(uri, file("Map.md"), failing)

            val failed = runCatching { saveIntoDocument(resolver, uri, kept, opener = StreamOpener, write = writing("new map".toByteArray())) }.exceptionOrNull()

            assertTrue("$failed", failed is IOException && failed !is DocumentNotPutBack)
            assertArrayEquals(longer, file("Map.md").readBytes())
            noCopiesLeft()
        }
    }

    @Test
    fun `an unexpected error from the document's app puts it back, and is thrown as it was`() = runTest {
        file("Map.md").writeBytes(longer)
        val uri = FolderApp.document("Map.md")
        opening(uri, file("Map.md"), failingAfter(file("Map.md"), taken = 3) { IllegalStateException("The app stopped") })

        val failed = runCatching { saveIntoDocument(resolver, uri, kept, opener = StreamOpener, write = writing("new map".toByteArray())) }.exceptionOrNull()

        assertTrue("$failed", failed is IllegalStateException)
        assertArrayEquals(longer, file("Map.md").readBytes())
        noCopiesLeft()
    }

    @Test
    fun `a document that can't be opened is left as it was, and a new empty one goes`() = runTest {
        for (refusal in listOf(FileNotFoundException("The drive is offline"), IllegalStateException("The app stopped"), SecurityException("Not yours"))) {
            file("Map.md").writeBytes(longer)
            file("New.md").createNewFile()
            var written = false

            FolderApp.beforeOpening = { _, mode ->
                if (mode != "r") {
                    throw refusal
                }
            }

            for (name in listOf("Map.md", "New.md")) {
                val failed = runCatching {
                    saveIntoDocument(resolver, FolderApp.document(name), kept) {
                        written = true
                    }
                }.exceptionOrNull()

                assertEquals(refusal.javaClass, failed?.javaClass)
                assertEquals(refusal.message, failed?.message)
            }

            assertFalse(written)
            assertArrayEquals(longer, file("Map.md").readBytes())
            assertFalse(file("New.md").exists())
            noCopiesLeft()
        }
    }

    @Test
    fun `a document that can't be put back is deleted, or emptied by an app that won't delete it`() = runTest {
        for (refusesDeleting in listOf(false, true)) {
            file("Map.md").writeBytes(longer)
            FolderApp.refusesDeleting = refusesDeleting
            val uri = FolderApp.document("Map.md")
            opening(uri, file("Map.md"), failingAfter(file("Map.md"), taken = 3), failingAfter(file("Map.md"), taken = 3))

            val failed = runCatching { saveIntoDocument(resolver, uri, kept, opener = StreamOpener, write = writing("new map".toByteArray())) }.exceptionOrNull()

            assertTrue("$failed", failed is DocumentNotPutBack)

            if (refusesDeleting) {
                assertEquals(0L, file("Map.md").length())
            } else {
                assertFalse(file("Map.md").exists())
            }

            // What it held is kept off the cache, to save somewhere else.
            val original = (failed as DocumentNotPutBack).kept!!
            assertEquals(original, kept.originalsKept.value.last())
            assertArrayEquals(longer, original.file.readBytes())
            assertEquals("Map.md", original.name)
            assertTrue(original.file.startsWith(originals))
            noCopiesLeft()
        }
    }

    @Test
    fun `what a document held is kept and offered when its app fails as it closes, then as it's put back`() = runTest {
        file("Map.md").writeBytes(longer)
        val uri = FolderApp.document("Map.md")
        opening(uri, file("Map.md"), failingAsItCloses(file("Map.md")), failingAsItCloses(file("Map.md")))

        val failed = runCatching { saveIntoDocument(resolver, uri, kept, map = "trip", private = false, opener = StreamOpener, write = writing("new map".toByteArray())) }.exceptionOrNull()

        assertTrue("$failed", failed is DocumentNotPutBack)
        val original = kept.originalsKept.value.single()
        assertArrayEquals(longer, original.file.readBytes())
        assertEquals("trip", original.map)
        assertFalse(original.private)
        noCopiesLeft()

        // Orbit starts again: it's still offered, until it's let go.
        val again = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
        assertEquals(listOf(original), again.originalsKept.value)
        again.letGo(again.originalsKept.value.single())
        assertEquals(emptyList<KeptOriginal>(), again.originalsKept.value)
        assertFalse(original.folder.exists())
    }

    @Test
    fun `a write given up closes the document as given up, never as finished`() = runTest {
        file("Map.md").writeBytes(longer)
        val closes = mutableListOf<String>()

        val recording = DocumentOpener { resolver, uri, mode ->
            val opened = checkNotNull(StreamOpener.open(resolver, uri, mode))
            OpenedDocument(opened.output, finished = { closes += "finished"; opened.finish() }, abandoned = { closes += "given up"; opened.abandon() })
        }

        val failed = runCatching {
            saveIntoDocument(resolver, FolderApp.document("Map.md"), kept, opener = recording) { output ->
                output.write("new".toByteArray())
                throw IOException("A map's file went")
            }
        }.exceptionOrNull()

        assertTrue("$failed", failed is IOException)

        // Given up, then the earlier text put back and finished.
        assertEquals(listOf("given up", "finished"), closes)
        assertArrayEquals(longer, file("Map.md").readBytes())
    }

    @Test
    fun `an app that refuses wt and keeps what's past the new text in its own copy fails the save, and the document is put back`() = runTest {
        file("Map.md").writeBytes(longer)

        // It takes "w" as a stream it writes over its copy from the start, never cutting it.
        val keepsTheEnd = DocumentOpener { _, _, mode ->
            if (mode == "wt") {
                throw IllegalArgumentException("Bad mode: $mode")
            }

            val copy = java.io.RandomAccessFile(file("Map.md"), "rw")

            val output = object : OutputStream() {
                override fun write(byte: Int) = copy.write(byte)

                override fun write(bytes: ByteArray, offset: Int, length: Int) = copy.write(bytes, offset, length)

                override fun close() = copy.close()
            }

            OpenedDocument(output, finished = output::close, abandoned = output::close)
        }

        val failed = runCatching { saveIntoDocument(resolver, FolderApp.document("Map.md"), kept, opener = keepsTheEnd, write = writing("new".toByteArray())) }.exceptionOrNull()

        assertTrue("$failed", failed is IOException && failed !is DocumentNotPutBack)
        assertArrayEquals(longer, file("Map.md").readBytes())
    }

    @Test
    fun `a new empty document goes when there's nowhere to copy anything aside`() = runTest {
        file("New.md").createNewFile()
        val nowhere = File(disk.root, "not a folder").apply { writeText("") }
        val stuck = KeptCopies(nowhere, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())

        val failed = runCatching { saveIntoDocument(resolver, FolderApp.document("New.md"), stuck, write = writing("new".toByteArray())) }.exceptionOrNull()

        assertTrue("$failed", failed is IOException)
        assertFalse(file("New.md").exists())
    }

    @Test
    fun `a document that can't be copied aside first, for room or as it can't be read, isn't touched`() = runTest {
        file("Map.md").writeBytes(longer)
        var written = false

        // No room for its copy: its app says it's bigger than any storage.
        FolderApp.sizeOf = { Long.MAX_VALUE / 2 }
        val tooBig = runCatching { saveIntoDocument(resolver, FolderApp.document("Map.md"), kept) { written = true } }.exceptionOrNull()

        // It can't be read.
        FolderApp.sizeOf = { it.length() }
        shadowOf(resolver).registerInputStream(
            FolderApp.document("Map.md"),
            object : InputStream() {
                override fun read(): Int = throw IOException("The drive is offline")
            },
        )

        val unreadable = runCatching { saveIntoDocument(resolver, FolderApp.document("Map.md"), kept) { written = true } }.exceptionOrNull()

        assertTrue("$tooBig", tooBig is DocumentNotKept)
        assertTrue("$unreadable", unreadable is IOException && unreadable !is DocumentNotKept)
        assertFalse(written)
        assertArrayEquals(longer, file("Map.md").readBytes())
        noCopiesLeft()
    }

    @Test
    fun `a save stopped partway puts the document back, and stops`() = runTest {
        for (existing in listOf(true, false)) {
            if (existing) {
                file("Map.md").writeBytes(longer)
            } else {
                file("Map.md").delete()
                file("Map.md").createNewFile()
            }

            var failed: Throwable? = null

            launch {
                failed = runCatching {
                    saveIntoDocument(resolver, FolderApp.document("Map.md"), kept) { output ->
                        output.write("new".toByteArray())
                        currentCoroutineContext().cancel()
                        currentCoroutineContext().ensureActive()
                        output.write(" map".toByteArray())
                    }
                }.exceptionOrNull()
            }.join()

            assertTrue("$failed", failed is CancellationException)

            if (existing) {
                assertArrayEquals(longer, file("Map.md").readBytes())
            } else {
                assertFalse(file("Map.md").exists())
            }

            noCopiesLeft()
        }
    }

    @Test
    fun `what's thrown before the document is touched leaves it as it was, and a new empty one goes`() = runTest {
        file("Map.md").writeBytes(longer)
        file("New.md").createNewFile()

        for (name in listOf("Map.md", "New.md")) {
            try {
                saveIntoDocument(resolver, FolderApp.document(name), kept, before = { throw IOException("A map's file went") }, write = writing("new".toByteArray()))
                fail()
            } catch (expected: IOException) {
                assertEquals("A map's file went", expected.message)
            }
        }

        assertArrayEquals(longer, file("Map.md").readBytes())
        assertFalse(file("New.md").exists())
    }

    @Test
    fun `a copy an earlier run was still making goes as Orbit starts again, and this run's own stay`() = runTest {
        val earlierRun = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
        val leftover = File(earlierRun.newFolder(), "document").apply { writeText("A private map's text") }

        // Orbit starts again, and a save starts before the copies an earlier run left are looked for.
        val starting = StandardTestDispatcher(testScheduler)
        val thisRun = KeptCopies(copies, originals, TestScope(starting), io = starting)
        val ours = File(thisRun.newFolder(), "document").apply { writeText("Being saved over") }
        testScheduler.advanceUntilIdle()

        assertFalse(leftover.exists())
        assertFalse(leftover.parentFile!!.exists())
        assertTrue(ours.exists())
    }

    @Test
    fun `what a document held is kept and offered when Orbit stops partway through saving over it`() = runTest {
        file("Map.md").writeBytes(longer)
        val uri = FolderApp.document("Map.md")
        val writing = CompletableDeferred<Unit>()
        val earlierRun = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())

        // The save gets as far as writing, and Orbit's process stops there: nothing after runs.
        val stopped = CoroutineScope(Job())

        stopped.launch {
            saveIntoDocument(resolver, uri, earlierRun, map = "diary", private = true, opener = StreamOpener) {
                writing.complete(Unit)
                awaitCancellation()
            }
        }

        writing.await()
        assertEquals(0L, file("Map.md").length())

        // Orbit starts again: the copy is all that's left of what the document held, so it's kept and offered.
        val again = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
        val original = again.originalsRead().single()
        assertArrayEquals(longer, original.file.readBytes())
        assertEquals("Map.md", original.name)
        assertEquals("diary", original.map)
        assertTrue(original.private)
        noCopiesLeft()
        assertEquals(emptyList<File>(), copies.listFiles().orEmpty().toList())
    }

    @Test
    fun `a copy whose save was done when Orbit stopped goes as Orbit starts again, and nothing is kept`() = runTest {
        val done = File(copies, "earlier-run.done").apply { mkdirs() }
        File(done, "document").writeText("What the document held")
        File(done, "kept.json").writeText("""{"name":"Map.md","type":"text/markdown","map":"trip","private":false}""")

        val again = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())

        assertEquals(emptyList<KeptOriginal>(), again.originalsRead())
        assertFalse(done.exists())
    }

    @Test
    fun `a save that ends leaves no copy for a later run to keep`() = runTest {
        file("Map.md").writeBytes(longer)
        saveIntoDocument(resolver, FolderApp.document("Map.md"), kept, map = "trip", private = false, write = writing("new".toByteArray()))

        assertEquals(emptyList<File>(), copies.listFiles().orEmpty().toList())
        val again = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
        assertEquals(emptyList<KeptOriginal>(), again.originalsRead())
    }

    @Test
    fun `an original whose note is missing or can't be read is unnamed, and taken as a private map's`() = runTest {
        val unreadable = File(originals, "unreadable").apply { mkdirs() }
        File(unreadable, "original").writeBytes(longer)
        File(unreadable, "kept.json").writeText("{ not a note")
        val missing = File(originals, "missing").apply { mkdirs() }
        File(missing, "original").writeBytes(longer)

        val read = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher()).originalsRead()

        assertEquals(setOf(unreadable, missing), read.map { it.folder }.toSet())

        read.forEach { original ->
            assertEquals("", original.name)
            assertEquals(null, original.map)
            assertTrue(original.private)
            assertArrayEquals(longer, original.file.readBytes())
        }
    }

    @Test
    fun `an original is never there without its note, and is listed once as Orbit starts`() = runTest {
        val starting = StandardTestDispatcher(testScheduler)
        val again = KeptCopies(copies, originals, TestScope(starting), io = starting)
        val copy = disk.newFile().apply { writeBytes(longer) }

        // Kept before the originals are read back, which then find it too.
        val original = again.keepOriginal(copy, "Diary.md", "text/markdown", "diary", private = true)
        assertTrue(File(original.folder, "kept.json").isFile)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(original), again.originalsRead())
    }

    @Test
    fun `the originals kept before Orbit stopped are waited for until they're read back`() = runTest {
        val made = File(originals, "an-original").apply { mkdirs() }
        File(made, "original").writeBytes(longer)
        File(made, "kept.json").writeText("""{"name":"Map.md","type":"text/markdown","map":"trip","private":false}""")
        val starting = StandardTestDispatcher(testScheduler)
        val again = KeptCopies(copies, originals, TestScope(starting), io = starting)

        val read = async { again.originalsRead() }

        assertEquals(emptyList<KeptOriginal>(), again.originalsKept.value)
        assertFalse(read.isCompleted)
        testScheduler.advanceUntilIdle()
        assertEquals("Map.md", read.await().single().name)
    }

    @Test
    fun `a new document Orbit stopped partway through saving into goes as it starts again, or is emptied by an app that won't delete it`() = runTest {
        for (refusesDeleting in listOf(false, true)) {
            file("New.md").writeText("")
            FolderApp.refusesDeleting = refusesDeleting
            val uri = FolderApp.document("New.md")
            val writing = CompletableDeferred<Unit>()
            val earlierRun = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())

            // Part of the new file is written, and Orbit's process stops there: nothing after runs.
            CoroutineScope(Job()).launch {
                saveIntoDocument(resolver, uri, earlierRun, opener = StreamOpener) { output ->
                    output.write("# Part of a ma".toByteArray())
                    output.flush()
                    writing.complete(Unit)
                    awaitCancellation()
                }
            }

            writing.await()
            assertTrue(file("New.md").length() > 0)

            val again = KeptCopies(copies, originals, TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher(), resolver = resolver, opener = StreamOpener)
            assertEquals(emptyList<KeptOriginal>(), again.originalsRead())

            if (refusesDeleting) {
                assertEquals(0L, file("New.md").length())
            } else {
                assertFalse(file("New.md").exists())
            }

            assertEquals(emptyList<File>(), copies.listFiles().orEmpty().toList())
        }
    }
}
