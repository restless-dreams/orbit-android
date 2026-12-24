package com.hyuchia.orbit.nearby

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Which version of a map a computer's page and zip are made from, by its files as they are now. */
class PageVersionTest {
    private val files: File = Files.createTempDirectory("orbit-page-version").toFile()
    private val map = File(files, "map")
    private val media = File(map, "media").apply { mkdirs() }

    @After
    fun tidy() {
        files.deleteRecursively()
    }

    @Test
    fun `a picture put in another's place, at its size and time, makes a new version`() {
        val modified = 1_700_000_000_000L
        val picture = File(media, "photo.jpg").apply { writeText("old-picture") }
        picture.setLastModified(modified)
        val before = pageVersion(null, map)
        assertEquals(before, pageVersion(null, map))

        // Another file of the same length moved in under its name, its time set back, as a sync app sets it.
        val replacement = File(files, "replacement").apply { writeText("new-picture") }
        replacement.setLastModified(modified)
        Files.move(replacement.toPath(), picture.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        picture.setLastModified(modified)

        assertEquals(modified, picture.lastModified())
        assertEquals("old-picture".length.toLong(), picture.length())
        assertNotEquals(before, pageVersion(null, map))
    }
}
