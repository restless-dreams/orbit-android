package com.hyuchia.orbit.ui

import com.hyuchia.orbit.privacy.PrivateCopies
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class SharingTest {
    private val directory: File = Files.createTempDirectory("orbit-exports").toFile()
    private val now = 1_000_000_000_000L
    private val hour = 60 * 60 * 1000L

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun `an export shared a moment ago stays for the app it went to, and day-old ones go`() {
        val shared = exportDestination(directory, "Trip.zip", now)
        shared.writeText("shared")
        shared.parentFile!!.setLastModified(now)
        val old = File(directory, "old")
        old.mkdirs()
        File(old, "Plan.md").writeText("old")
        old.setLastModified(now - 25 * hour)
        // Written before each export had a folder of its own.
        val older = File(directory, "Walk.md")
        older.writeText("older")
        older.setLastModified(now - 48 * hour)

        val next = exportDestination(directory, "Trip.zip", now + hour)

        assertEquals("shared", shared.readText())
        assertEquals("Trip.zip", next.name)
        assertNotEquals(shared.parentFile, next.parentFile)
        assertFalse(old.exists())
        assertFalse(older.exists())
    }

    @Test
    fun `only exports and the media in a map's folder are handed out to other apps`() {
        val exports = File(directory, "cache/exports")
        val maps = File(directory, "files/maps")
        File(maps, "trip/media").mkdirs()
        File(maps, "trip/map.md").writeText("# Trip")

        assertTrue(sharesFile(File(exports, "1234/Trip.zip"), exports, maps))
        assertTrue(sharesFile(File(maps, "trip/media/video-1.mp4"), exports, maps))

        // A map's text, its details and its versions never are, nor what ".." or a link reaches from the media folder.
        assertFalse(sharesFile(File(maps, "trip/map.md"), exports, maps))
        assertFalse(sharesFile(File(maps, "trip/meta.json"), exports, maps))
        assertFalse(sharesFile(File(maps, "trip/media/../map.md"), exports, maps))
        assertFalse(sharesFile(File(maps, "trip/history/media/1.md"), exports, maps))
        val link = Files.createSymbolicLink(File(maps, "trip/media/video-2.mp4").toPath(), File(maps, "trip/map.md").toPath()).toFile()
        assertFalse(sharesFile(link, exports, maps))

        // Nor the folders themselves, or a map in the trash.
        assertFalse(sharesFile(exports, exports, maps))
        assertFalse(sharesFile(File(directory, "files/trash/trip/media/video-1.mp4"), exports, maps))
    }

    @Test
    fun `a private map's clean copy opened in another app goes as private maps lock, and only a private map's`() = runTest {
        val exports = File(directory, "exports")
        val locks = MutableSharedFlow<Unit>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val copies = PrivateCopies(backgroundScope, locks, exports, io = dispatcher)
        val opened = mutableListOf<File>()

        suspend fun open(private: Boolean): File {
            openExport(exports, "clip.mp4", { output -> output.write("a clean video".toByteArray()) }, hides = { false }, isPrivate = { private }, keep = copies::keep) { file ->
                opened += file
                true
            }

            return opened.last()
        }

        // A video app plays the clean copy of a private map's video, and a public map's.
        val private = open(private = true)
        val public = open(private = false)
        assertEquals("a clean video", private.readText())

        // The phone's screen goes off, and private maps lock: nothing of theirs stays where the video app can read it.
        advanceUntilIdle()
        locks.emit(Unit)
        advanceUntilIdle()
        assertFalse(private.exists())
        assertFalse(private.parentFile!!.exists())
        assertEquals("a clean video", public.readText())
    }

    @Test
    fun `a private map's copy whose folder can't be marked is opened in no app, and nothing of it outlives Orbit stopping`() = runTest {
        val exports = File(directory, "exports")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val copies = PrivateCopies(backgroundScope, MutableSharedFlow(), exports, io = dispatcher)
        val opened = mutableListOf<File>()

        // Something already in the way of the mark beside the copy, as a storage that takes no new file would leave it.
        val failed = runCatching {
            openExport(exports, "clip.mp4", { output -> output.write("a clean video".toByteArray()) }, hides = { false }, isPrivate = { true }, keep = { file ->
                File(file.parentFile, ".private").mkdir()
                copies.keep(file)
            }) { file ->
                opened += file
                true
            }
        }

        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(emptyList<File>(), opened)
        assertEquals(emptyList<File>(), exports.walkTopDown().filter { it.isFile }.toList())

        // Orbit started again before private maps locked: no copy of the private map's was left unmarked for it to miss.
        PrivateCopies(backgroundScope, MutableSharedFlow(), exports, io = dispatcher)
        advanceUntilIdle()
        assertEquals(emptyList<File>(), exports.walkTopDown().filter { it.isFile }.toList())
    }

    @Test
    fun `an export no app opens goes at once, a private map's too`() = runTest {
        val exports = File(directory, "exports")
        val kept = mutableListOf<File>()

        for (private in listOf(false, true)) {
            val opened = openExport(exports, "clip.mp4", { output -> output.write("a clean video".toByteArray()) }, hides = { false }, isPrivate = { private }, keep = { kept += it }) { false }
            assertEquals(Opened.NoApp, opened)
        }

        assertEquals(emptyList<File>(), exports.walkTopDown().filter { it.isFile }.toList())
        assertEquals(1, kept.size)

        // One an app opens stays for it, as long as it may read it.
        assertEquals(Opened.InApp, openExport(exports, "clip.mp4", { output -> output.write("a clean video".toByteArray()) }, hides = { false }, isPrivate = { false }, keep = {}) { true })
        assertEquals(listOf("clip.mp4"), exports.walkTopDown().filter { it.isFile }.map { it.name }.toList())
    }

    @Test
    fun `an export stopped once it's whole, before it's handed on, goes`() = runTest {
        val exports = File(directory, "exports")

        // Stopped as its last byte is written, when the export is whole, and as it starts.
        val whole = launch {
            makeExport(exports, "Map.md") { output ->
                output.write("the whole map".toByteArray())
                currentCoroutineContext().job.cancel()
                true
            }
        }

        whole.join()
        assertTrue(whole.isCancelled)
        assertEquals(emptyList<File>(), exports.walkTopDown().filter { it.isFile }.toList())
        assertEquals(emptyList<String>(), exports.list().orEmpty().toList())
    }

    @Test
    fun `copies a presentation's browsers were served as they are go as Orbit starts again, after it stopped before the end`() = runTest {
        val served = File(directory, "outgoing/as-they-are/12345/abcdef").apply { mkdirs() }
        File(served, "picture-cut.jpg").writeText("as it is")

        PrivateCopies(backgroundScope, MutableSharedFlow(), File(directory, "exports"), servedAsTheyAre = File(directory, "outgoing/as-they-are"), io = UnconfinedTestDispatcher(testScheduler))
        advanceUntilIdle()

        assertFalse(File(directory, "outgoing/as-they-are").exists())
    }
}
