package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Tidying up a map's pictures against a long history: each version read once, without holding the maps up, and stopped when asked. */
class HistoryCleanupTest {
    private val files: File = Files.createTempDirectory("orbit-cleanup").toFile()
    private val maps = File(files, "maps")
    private val history = File(files, "history")
    private val now = 1_000_000_000_000L
    private val minute = 60_000L

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    private suspend fun loaded(versionRead: suspend (File, Boolean) -> Unit = { _, _ -> }): MapRepository =
        MapRepository(maps, File(files, "trash"), starters, FileWords(Locale.US), clock = { now }, versionRead = versionRead).also { it.load() }

    /** A new map of `text` with `count` pictures in its folder, from before the last few minutes. */
    private suspend fun withPictures(repository: MapRepository, text: String, count: Int): String {
        val id = repository.add(text)

        repeat(count) { index ->
            repository.addMediaFile(id, "picture-$index.jpg") { it.write(byteArrayOf(1)); true }
            File(maps, "$id/media/picture-$index.jpg").setLastModified(now - 11 * minute)
        }

        return id
    }

    /** Keeps `count` versions of the map in its history, the oldest first, each `text` gives. */
    private fun keepVersions(id: String, count: Int, text: (Int) -> String) {
        val folder = File(history, id).apply { mkdirs() }

        repeat(count) { index ->
            File(folder, "${now - (count - index) * minute}.md").writeText(text(index))
        }
    }

    private fun media(id: String): Set<String> = File(maps, "$id/media").list().orEmpty().toSet()

    /** The names of the map's versions in its history now. */
    private fun versions(id: String): Set<String> = File(history, id).list().orEmpty().filter { it.endsWith(".md") }.toSet()

    @Test
    fun `two hundred versions are each read once, for every file at a time, and none again holding the maps`() = runTest {
        val reads = ConcurrentHashMap<String, Int>()
        val held = ConcurrentHashMap.newKeySet<String>()

        val repository = loaded(
            versionRead = { version, holding ->
                reads.merge(version.name, 1, Int::plus)

                if (holding) {
                    held.add(version.name)
                }
            },
        )

        val id = withPictures(repository, "# Sale\n", 200)
        // Long versions, each with a percent sign, which once had every version decoded again for each file.
        val words = "Ordinary words in a version of the map, 50% done.\n".repeat(400)
        keepVersions(id, 200) { index -> if (index == 7) "$words- Poster ![](media/picture%2D7.jpg)\n" else words }

        repository.removeUnusedPictures(id)

        assertEquals(versions(id), reads.keys)
        assertEquals(200, reads.values.sum())
        // Read again holding the maps, each would hold every save back as long as the whole history takes.
        assertEquals(emptySet<String>(), held)
        assertEquals(setOf("picture-7.jpg"), media(id))
    }

    @Test
    fun `the maps are saved while the history is read, and what's pointed at meanwhile stays`() = runTest {
        var meanwhile: (suspend () -> Unit)? = null
        val held = ConcurrentHashMap.newKeySet<String>()

        val repository = loaded(
            versionRead = { version, holding ->
                if (holding) {
                    held.add(version.name)
                }

                meanwhile?.invoke()
                meanwhile = null
            },
        )

        val id = withPictures(repository, "# Trip\n", 3)
        keepVersions(id, 5) { index -> "# Trip\n- Day $index\n" }
        val before = versions(id)

        meanwhile = {
            // As an Undo brings a picture back while the versions are read: the maps aren't held, so it's saved at once.
            val written = withTimeout(10_000) { repository.write(id, "# Trip\n- Beach ![](media/picture-0.jpg)\n") }
            assertEquals(WriteResult.Written, written)
            // And a version comes meanwhile, as one from another device would, pointing at another.
            File(history, "$id/$now.md").writeText("# Trip\n- Lake ![](media/picture-1.jpg)\n")
        }

        repository.removeUnusedPictures(id)

        assertEquals(setOf("picture-0.jpg", "picture-1.jpg"), media(id))
        // Holding the maps, only the versions that came meanwhile are read.
        assertTrue("$held", "$now.md" in held)
        assertEquals(versions(id) - before, held)
    }

    @Test
    fun `a cleanup stopped while it reads the history reads no further, and deletes nothing`() = runTest {
        val reads = AtomicInteger()
        lateinit var cleanup: Job

        val repository = loaded(
            versionRead = { _, _ ->
                if (reads.incrementAndGet() == 3) {
                    cleanup.cancel()
                }
            },
        )

        val id = withPictures(repository, "# Trip\n", 10)
        keepVersions(id, 200) { index -> "# Trip\n- Day $index\n" }
        cleanup = launch { repository.removeUnusedPictures(id) }
        cleanup.join()

        assertTrue(cleanup.isCancelled)
        assertEquals(3, reads.get())
        assertEquals(10, media(id).size)
    }

    @Test
    fun `the names a text points at are those found looking for one at a time`() {
        val names = listOf("picture-1.jpg", "picture-10.jpg", "picture-2.jpg", "picture-3.jpg", "video-4.mp4", "file-5.pdf", "picture-6.jpg")
        val texts = listOf(
            "![](media/picture-10.jpg) and ![](./media/picture-2.jpg)",
            "![](media/picture%2D3.jpg) and [a talk](media/video%2D4.mp4)",
            "media/media/file-5.pdf, and at the very end media/picture-6.jpg",
            "multimedia/picture-1.jpg, media/picture-1.jp, media/",
            "nothing at all",
        )

        for (text in texts) {
            assertEquals(text, names.filter { pointsAtMedia(text, it) }.toSet(), mediaPointedAt(text, names))
        }

        assertEquals(setOf("picture%2D1.jpg"), mediaPointedAt("![](media/picture-1.jpg)", listOf("picture%2D1.jpg", "picture%2D2.jpg")))
    }

    @Test
    fun `a long version is read through about once, however many names are looked for`() {
        val names = List(200) { "picture-$it.jpg" }
        val written = "Ordinary words in a version of the map, 50% done.\n".repeat(8_000) + "- Poster ![](media/picture%2D7.jpg)\n- Beach ![](media/picture-150.jpg)\n"
        val text = CountedText(written)

        assertEquals(setOf("picture-7.jpg", "picture-150.jpg"), mediaPointedAt(text, names))
        // Looked for one name at a time, the text was read through once for each: 200 times, and decoded 200 times.
        assertTrue("read ${text.reads} letters of ${written.length}", text.reads < 16L * written.length)

        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        mediaPointedAt(written, names)
        val allocated = threads.currentThreadAllocatedBytes - before
        assertTrue("allocated $allocated bytes for ${written.length} letters", allocated < 16L * written.length)
    }

    /**
     * Whether `text` points at the file `name` in its map's media folder, as
     * it's named or with its name's letters percent-encoded: the way the
     * tidying up once looked for each file, one at a time, which
     * [mediaPointedAt] has to agree with.
     */
    private fun pointsAtMedia(text: String, name: String): Boolean {
        val texts = if ('%' in text) listOf(text, percentDecoded(text)) else listOf(text)
        val names = if ('%' in name) listOf(name, percentDecoded(name)) else listOf(name)
        return texts.any { text -> names.any { name -> "$MEDIA_DIRECTORY/$name" in text } }
    }

    /** A text that counts each letter read from it. */
    private class CountedText(private val text: String) : CharSequence {
        var reads = 0L

        override val length: Int get() = text.length

        override fun get(index: Int): Char {
            reads += 1
            return text[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            reads += endIndex - startIndex
            return text.subSequence(startIndex, endIndex)
        }

        override fun toString(): String {
            reads += text.length
            return text
        }
    }
}
