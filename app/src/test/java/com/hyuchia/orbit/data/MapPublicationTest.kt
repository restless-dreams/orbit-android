package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Maps that show up together, as a workbook's sheets do: all of them or
 * none, whenever Orbit stops, and an import run again after it stopped
 * makes none of them twice.
 */
class MapPublicationTest {
    private val files: File = Files.createTempDirectory("orbit-publication").toFile()
    private val maps = File(files, "maps")
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    private fun repository() = MapRepository(maps, File(files, "trash"), starters, words)

    /** A map filled whole in hidden folder `staging`, as [MapStore.settleAll] fills one. */
    private fun staged(staging: String, markdown: String) {
        val folder = File(maps, staging).apply { mkdirs() }
        File(folder, METADATA_FILE).writeText("""{"created":1}""")
        File(folder, MAP_FILE).writeText(markdown)
    }

    @Test
    fun `maps Orbit stopped giving their names to between two of them all show up at the next start`() = runTest {
        repository().load()
        // The first of two sheets had its name when Orbit stopped; the second was still in its hidden folder.
        staged("lisbon", "# Lisbon\n")
        staged(".new-porto", "# Porto\n")
        File(files, "publishing").mkdirs()

        File(files, "publishing/workbook.json").writeText(
            """{"key":null,"maps":[{"staging":".new-lisbon","id":"lisbon"},{"staging":".new-porto","id":"porto"}],"published":false,"at":1}""",
        )

        val restarted = repository().also { it.load() }

        assertEquals(listOf("Lisbon", "Porto"), restarted.maps.value!!.map { it.title }.sorted())
        assertEquals(emptyList<String>(), maps.list()!!.filter { it.startsWith(".new-") })
        assertFalse(File(files, "publishing/workbook.json").exists())
    }

    /** Runs [PublicationDeath] in a process of its own, on this test's own classes, until it stops dead. */
    private fun stopped(renames: Int, key: String? = null) {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val command = listOfNotNull(java, "-cp", System.getProperty("java.class.path"), PublicationDeath::class.java.name, files.path, renames.toString(), key)
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, PublicationDeath.STOPPED, process.waitFor())
    }

    @Test
    fun `a workbook's maps are all there at the next start, whichever of them had its name when Orbit stopped dead`() = runTest {
        for (renames in 0..PublicationDeath.SHEETS.size) {
            files.listFiles().orEmpty().forEach { it.deleteRecursively() }
            stopped(renames)

            val restarted = repository().also { it.load() }

            assertEquals("Stopped after $renames", listOf("Faro", "Lisbon", "Porto"), restarted.maps.value!!.map { it.title }.sorted())
            assertEquals(emptyList<String>(), maps.list()!!.filter { it.startsWith(".new-") })
            assertEquals(emptyList<String>(), File(files, PUBLISHING_DIRECTORY).list().orEmpty().toList())
        }
    }

    @Test
    fun `an import whose maps were all there when Orbit stopped dead, before it kept them, finds them rather than make them again`() = runTest {
        stopped(PublicationDeath.SHEETS.size, key = "import-1")

        val restarted = repository().also { it.load() }
        val made = restarted.published("import-1")!!

        assertEquals(listOf("Lisbon", "Porto", "Faro"), made.map { restarted.summary(it)!!.title })
        assertEquals(3, restarted.maps.value!!.size)

        // Forgotten once the import keeps them, or is gone.
        restarted.forgetPublication("import-1")
        assertNull(restarted.published("import-1"))
    }

    @Test
    fun `what notes an import's maps is no map, and goes nowhere maps go`() = runTest {
        val repository = repository().also { it.load() }
        repository.addAll(listOf("# Lisbon\n" to emptyMap(), "# Porto\n" to emptyMap()), publication = "import-1")
        assertEquals(2, repository.published("import-1")!!.size)
        val notes = File(files, PUBLISHING_DIRECTORY).walkTopDown().filter { it.isFile }.toSet()
        assertEquals(1, notes.size)

        // Not among the maps, read again; nor in a backup, nor in a zip of every map.
        val restarted = repository().also { it.load() }
        assertEquals(listOf("Lisbon", "Porto"), restarted.maps.value!!.map { it.title }.sorted())
        assertEquals(emptySet<File>(), backupFiles(files, Long.MAX_VALUE, newPhone = true).toSet() intersect notes)
        val zip = ByteArrayOutputStream().also { restarted.exportAll(it) }.toByteArray()
        val entries = ZipInputStream(zip.inputStream()).use { input -> generateSequence { input.nextEntry?.name }.toList() }
        assertTrue(entries.isNotEmpty())
        assertEquals(emptyList<String>(), entries.filter { "publish" in it || it.endsWith("import-1.json") })

        // Nor in the trash with a map.
        restarted.delete(restarted.maps.value!!.first().id)
        assertEquals(emptyList<File>(), File(files, "trash").walkTopDown().filter { it.name.endsWith("import-1.json") }.toList())
    }

    @Test
    fun `maps shown together before the maps are read show up whole, even when another change saw the files unread as they began`() = runTest {
        var renames = 0
        lateinit var repository: MapRepository

        // A change that doesn't wait for the maps (a picture, say) saw the layout unread as this one read it, and reads it once it may.
        val readLayout = MapRepository::class.java.getDeclaredMethod("readLayout", Boolean::class.javaPrimitiveType).apply { isAccessible = true }

        val reading = { from: File, to: File ->
            renames += 1

            from.renameTo(to).also {
                if (renames == 1) {
                    readLayout.invoke(repository, false)
                }
            }
        }

        repository = MapRepository(maps, File(files, "trash"), starters, words, rename = reading)

        val ids = repository.addAll(listOf("# Lisbon\n" to emptyMap(), "# Porto\n" to emptyMap()))
        repository.load()

        assertEquals(2, ids.size)
        assertEquals(listOf("Lisbon", "Porto"), repository.maps.value!!.map { it.title }.sorted())
        assertEquals(emptyList<String>(), maps.list()!!.filter { it.startsWith(".new-") })
    }
}
