package com.hyuchia.orbit.nearby

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.data.AsTheyAreFiles
import com.hyuchia.orbit.data.MEDIA_DIRECTORY
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.ZIP_ENTRY_LIMIT_UP_TO_0_4_0
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Sending the open map, to a device or as a file, sends it as its screen
 * has it, as Export does, though the storage hasn't taken what was typed;
 * sent from Home, it goes as its file is.
 */
class SentMapTest {
    private val root: File = Files.createTempDirectory("orbit-sent-map").toFile()

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, FileWords(Locale.US))

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private suspend fun zippedText(sent: SentMap): String {
        val output = ByteArrayOutputStream()
        sent.writeZip(output, AsTheyAreFiles.NONE)
        return ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip -> generateSequence { zip.nextEntry }.first { it.name == "map.md" }.let { zip.readBytes().decodeToString() } }
    }

    @Test
    fun `the open map goes as its screen has it, with what goes with it, and from Home as its file is`() = runTest {
        maps.load()
        val id = maps.add("# Trip\n- Tokio\n")
        RandomAccessFile(File(File(maps.folder(id), MEDIA_DIRECTORY).apply { mkdirs() }, "video-1.mp4"), "rw").use { it.setLength(ZIP_ENTRY_LIMIT_UP_TO_0_4_0 + 1) }
        val typed = "# Trip\n- Tokyo ![](media/video-1.mp4)\n"
        val open = SentMap(maps, id) { typed }
        val fromHome = SentMap(maps, id)

        assertEquals(typed, zippedText(open))
        assertEquals("# Trip\n- Tokio\n", zippedText(fromHome))

        // What the screen shows goes with it, and says what older versions open.
        assertEquals(1, open.mediaSummary(emptySet()).videos)
        assertEquals(0, fromHome.mediaSummary(emptySet()).videos)
        assertTrue(open.pastOlderZips(emptySet()))
        assertFalse(fromHome.pastOlderZips(emptySet()))
    }
}
