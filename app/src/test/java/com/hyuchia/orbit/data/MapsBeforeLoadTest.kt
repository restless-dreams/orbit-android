package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.study.StudyCard
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

/**
 * Changes asked for before the maps are first read, as a share Orbit is
 * started with may ask: nothing changes before the files' layout is read,
 * so a newer Orbit's layout is never written to.
 */
class MapsBeforeLoadTest {
    private val files: File = Files.createTempDirectory("orbit-before-load").toFile()
    private val maps = File(files, "maps")
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = StarterMap("# Welcome\n- To Orbit\n")
    }

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    private fun repository() = MapRepository(maps, File(files, "trash"), starters, words)

    /** The maps' folder as a newer Orbit laid it out, one this version can't safely change, with one map. */
    private fun newerLayout() {
        File(maps, "existing").mkdirs()
        File(maps, "existing/$MAP_FILE").writeText("# Existing\n")
        File(maps, ".layout.json").writeText("""{"version":${LAYOUT_VERSION + 1},"compatible":${LAYOUT_VERSION + 1}}""")
    }

    /** Every file under the maps' folder and beside it, with what it holds. */
    private fun everything(): Map<String, String> = files.walkTopDown().filter { it.isFile }.associate { it.relativeTo(files).path to it.readText() }

    @Test
    fun `a newer Orbit's layout takes no change asked for before the maps are read`() = runTest {
        newerLayout()
        val before = everything()
        val repository = repository()

        suspend fun refused(change: suspend () -> Unit) {
            try {
                change()
            } catch (expected: IOException) {
                return
            }
        }

        refused { repository.add("# Should not land\n") }
        refused { repository.addAll(listOf("# One\n" to emptyMap(), "# Two\n" to emptyMap())) }
        refused { repository.write("existing", "# Existing\n- Changed\n", base = "# Existing\n") }
        refused { repository.delete("existing") }
        refused { repository.setPinned("existing", true) }
        refused { repository.saveStudy("existing", mapOf("existing" to StudyCard(box = 1, due = 1, first = 1, at = 1))) }

        assertEquals(before, everything())
        assertFalse(repository.writable.value)
    }

    @Test
    fun `a map added before the maps are read goes into this version's layout, and the welcome map still comes`() = runTest {
        val repository = repository()
        val id = repository.add("# Early\n- Shared to Orbit\n")

        repository.load()

        assertTrue(File(maps, ".layout.json").isFile)
        assertEquals(setOf(id, "welcome"), repository.maps.value!!.map { it.id }.toSet())

        // Read again, as the screen made anew does, the welcome map isn't put in again.
        repository.delete("welcome")
        repository.load()
        assertEquals(listOf(id), repository.maps.value!!.map { it.id })
    }

    @Test
    fun `a map can't be added before the maps are read into a newer Orbit's layout`() = runTest {
        newerLayout()
        val repository = repository()

        try {
            repository.add("# Should not land\n")
            fail("A map was added before the newer layout was read")
        } catch (expected: IOException) {
            assertEquals(words.string(R.string.data_newer_version_keeps_maps), expected.message)
        }

        assertFalse(File(maps, "should-not-land").exists())
    }
}
