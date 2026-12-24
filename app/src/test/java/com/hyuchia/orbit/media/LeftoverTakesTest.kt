package com.hyuchia.orbit.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Takes Android closed Orbit with, as they were recorded or saved, go as Orbit starts again; one recorded since stays. */
class LeftoverTakesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `takes from before Orbit started go, and one recorded since stays`() {
        val recordings = folder.newFolder(RECORDINGS_DIRECTORY)
        val started = System.currentTimeMillis()
        val leftover = File(recordings, "take-1.mp4").apply { writeBytes(ByteArray(64)) }
        leftover.setLastModified(started - 60_000)
        val recording = File(recordings, "take-2.mp4").apply { writeBytes(ByteArray(64)) }
        recording.setLastModified(started + 1_000)

        sweepLeftoverTakes(recordings, started)

        assertEquals(listOf(recording), recordings.listFiles().orEmpty().toList())
        assertTrue(recording.isFile)
    }

    @Test
    fun `no recordings yet is nothing to sweep`() {
        sweepLeftoverTakes(File(folder.root, RECORDINGS_DIRECTORY), System.currentTimeMillis())
        assertTrue(folder.root.list().orEmpty().isEmpty())
    }
}
