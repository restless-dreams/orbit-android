package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * A map's folder given its name, moved to the trash and back, deleted for
 * good, or copied where it can't be renamed reaches the disk, the folders
 * that hold it included, before what follows it: a power cut right after
 * can't take the step back while what came after it stays.
 */
class MapDurabilityTest {
    private val files: File = Files.createTempDirectory("orbit-durability").toFile()
    private val maps = File(files, "maps")
    private val trash = File(files, "trash")

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome() = StarterMap("# Welcome\n- Hello\n")
    }

    /** Each folder put on the disk, in order, with whether `watched` was still there then. */
    private val synced = mutableListOf<Pair<File, Boolean>>()

    private var watched: File? = null

    @Before
    fun listen() {
        directorySynced = { folder -> synchronized(synced) { synced += folder.absoluteFile to (watched?.exists() == true) } }
    }

    @After
    fun cleanUp() {
        directorySynced = null
        files.deleteRecursively()
    }

    private fun syncedSince(start: Int): List<File> = synchronized(synced) { synced.drop(start).map { it.first } }

    private suspend fun loaded(): MapRepository = MapRepository(maps, trash, starters, FileWords(Locale.US)).also { it.load() }

    @Test
    fun `a new map's folder is on the disk under its name`() = runTest {
        val repository = loaded()
        val start = synced.size
        val id = repository.create("Trip")

        val after = syncedSince(start)
        assertTrue("The maps' folder holds the new map's name: $after", maps.absoluteFile in after)
        assertTrue(File(maps, id).isDirectory)
    }

    @Test
    fun `a map moved to the trash and back is on the disk where it went`() = runTest {
        val repository = loaded()
        val id = repository.create("Trip")

        // The first map deleted makes the trash: its own entry is synced too.
        assertFalse(trash.exists())
        var start = synced.size
        val trashed = repository.delete(id)!!
        assertTrue(syncedSince(start).containsAll(listOf(maps.absoluteFile, trash.absoluteFile, files.absoluteFile)))

        start = synced.size
        assertEquals(id, repository.restore(trashed))
        assertTrue(syncedSince(start).containsAll(listOf(maps.absoluteFile, trash.absoluteFile)))
    }

    @Test
    fun `a map deleted for good is gone from the disk's trash too`() = runTest {
        val repository = loaded()
        val trashed = repository.delete(repository.create("Trip"))!!

        val start = synced.size
        assertTrue(repository.deleteForever(trashed))
        assertTrue(trash.absoluteFile in syncedSince(start))

        val emptied = repository.delete(repository.create("Garden"))!!
        val before = synced.size
        assertEquals(0, repository.emptyTrash())
        assertTrue(!emptied.folder.exists() && trash.absoluteFile in syncedSince(before))
    }

    @Test
    fun `a folder copied where it can't be renamed is on the disk before the one it came from goes`() {
        val from = File(files, "from").apply { File(this, "media").mkdirs() }
        File(from, "map.md").writeText("# Trip\n")
        File(from, "media/photo.jpg").writeBytes(ByteArray(64) { it.toByte() })
        // Something there already, as a copy a crash cut short leaves: it can't just be renamed.
        val to = File(files, "elsewhere/to").apply { mkdirs() }
        watched = from

        assertTrue(move(from, to))

        val steps = synchronized(synced) { synced.toList() }
        val copied = listOf(to.absoluteFile, File(to, "media").absoluteFile, to.absoluteFile.parentFile)
        assertTrue("Every folder of the copy is synced while the original is still there: $steps", copied.all { folder -> steps.any { it == folder to true } })
        assertEquals(from.absoluteFile.parentFile to false, steps.last())
        assertTrue(File(to, "media/photo.jpg").isFile && !from.exists())
    }

    @Test
    fun `folders made for a move are on the disk in the folders that hold them`() {
        val from = File(files, "a/from").apply { mkdirs() }
        File(from, "map.md").writeText("# Trip\n")
        val to = File(files, "b/c/to")

        assertTrue(move(from, to))

        val steps = synchronized(synced) { synced.map { it.first } }
        assertTrue("The new folders' entries are synced: $steps", steps.containsAll(listOf(files.absoluteFile, File(files, "b").absoluteFile, File(files, "b/c").absoluteFile)))
        assertTrue(File(to, "map.md").isFile)
    }
}
