package com.hyuchia.orbit.data

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.util.Locale

/**
 * Another device's edit that leaves its file at the same size and time as
 * before, as an app that sets a file's time back leaves it, is taken in, or
 * kept beside this device's own change: never skipped, and never written
 * over. On the device's own storage, the file's stamp tells; on a cloud
 * drive's, whose files have none, a fresh Orbit reads each file once, and a
 * map changed here has its file read before it's written over.
 */
@RunWith(AndroidJUnit4::class)
class FolderSyncSameTimeTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private lateinit var maps: MapRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun start() = runBlocking<Unit> {
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("app"))
        maps = MapRepository(disk.newFolder("maps"), disk.newFolder("trash"), starters, words)
        settings = SettingsRepository(settingsStoreIn(File(disk.root, "settings.preferences_pb")))
        maps.load()
        settings.update { it.copy(syncFolder = FolderApp.tree.toString()) }
    }

    /** Orbit as it starts: a sync of its own, with nothing it read before, over a folder on this device or a cloud drive's. */
    private fun orbit(onThisDevice: Boolean): FolderSync =
        FolderSync(maps, settings, CoroutineScope(Dispatchers.Default), File(disk.root, "folder-notes.json"), words, TestEditor(words)) { address ->
            DocumentFolder(context.contentResolver, address.toUri(), words, onThisDevice = onThisDevice)
        }

    private fun file(name: String) = File(FolderApp.folder, name)

    private fun map(title: String) = maps.maps.value!!.single { it.title == title }

    /** Another device's edit that keeps the file's size and, as its sync app sets it back, its time. */
    private fun editKeepingSizeAndTime(file: File, text: String) {
        val modified = file.lastModified()
        assertEquals(file.length(), text.toByteArray().size.toLong())
        file.writeText(text)
        assertTrue(file.setLastModified(modified))
    }

    /** How many times the folder's app opens `name` to read it from now on. */
    private fun countReads(name: String): () -> Int {
        var reads = 0

        FolderApp.beforeOpening = { target, mode ->
            if (target.name == name && mode == "r") {
                reads += 1
            }
        }

        return { reads }
    }

    @Test
    fun aChangeThatKeepsTheSizeAndTimeOnTheDevicesStorageIsTakenIn() = runBlocking {
        val sync = orbit(onThisDevice = true)
        val trip = maps.add("# Trip\n- Lisbon\n")
        sync.syncNow()
        assertNotNull(maps.summary(trip)!!.metadata.sync!!.stamp)

        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        sync.syncNow()

        assertEquals("# Trip\n- Madrid\n", maps.read(trip))
        assertEquals(emptyList<String>(), sync.state.value.notes.keptBoth)
    }

    @Test
    fun aChangeThatKeepsTheSizeAndTimeWithTheMapChangedHereIsKeptTwiceOnTheDevicesStorage() = runBlocking {
        keptTwice(onThisDevice = true)
    }

    @Test
    fun aChangeThatKeepsTheSizeAndTimeWithTheMapChangedHereIsKeptTwiceOnACloudDrive() = runBlocking {
        keptTwice(onThisDevice = false)
    }

    /** The folder's file changed at the same size and time, then the map here, before the next sync. */
    private suspend fun keptTwice(onThisDevice: Boolean) {
        val sync = orbit(onThisDevice)
        val trip = maps.add("# Trip\n- Lisbon\n")
        sync.syncNow()

        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        maps.write(trip, "# Trip\n- Lisbon\n- Porto\n")
        sync.syncNow()

        assertEquals(listOf("Trip (changed elsewhere)"), sync.state.value.notes.keptBoth)
        assertEquals("# Trip\n- Lisbon\n- Porto\n", maps.read(trip))
        assertTrue(maps.read(map("Trip (changed elsewhere)").id).contains("- Madrid"))
        assertTrue(FolderApp.folder.listFiles()!!.any { it.readText().contains("- Madrid") })
    }

    @Test
    fun aFreshOrbitTakesInAChangeThatKeptTheSizeAndTimeOnACloudDrive() = runBlocking {
        val trip = maps.add("# Trip\n- Lisbon\n")
        orbit(onThisDevice = false).syncNow()

        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        val restarted = orbit(onThisDevice = false)
        restarted.syncNow()

        assertEquals("# Trip\n- Madrid\n", maps.read(trip))
        assertEquals(emptyList<String>(), restarted.state.value.notes.keptBoth)
    }

    @Test
    fun aCloudDrivesFileReadOnceIsNotReadAgainWhileItsTimeAndSizeStay() = runBlocking {
        val sync = orbit(onThisDevice = false)
        maps.add("# Trip\n- Lisbon\n")
        sync.syncNow()
        val reads = countReads("Trip.md")

        sync.syncNow()

        assertEquals(0, reads())
    }

    @Test
    fun aChangeThatLandsAtTheSameSizeAndTimeBetweenTheReadAndTheWriteIsNotWrittenOver() = runBlocking {
        raceBeforeTheWrite(onThisDevice = true)
    }

    @Test
    fun aChangeThatLandsAtTheSameSizeAndTimeBetweenTheReadAndTheWriteIsNotWrittenOverOnACloudDrive() = runBlocking {
        raceBeforeTheWrite(onThisDevice = false)
    }

    /**
     * The map changed here, and the other device's edit lands, at the same
     * size and time, as the sync opens the file a second time: after its
     * stamp or its read, as it checks the file right before writing over it.
     */
    private suspend fun raceBeforeTheWrite(onThisDevice: Boolean) {
        val sync = orbit(onThisDevice)
        val trip = maps.add("# Trip\n- Lisbon\n")
        sync.syncNow()
        maps.write(trip, "# Trip\n- Lisbon\n- Porto\n")
        var opened = 0

        FolderApp.beforeOpening = { target, mode ->
            if (target.name == "Trip.md" && mode == "r") {
                opened += 1

                if (opened == 2) {
                    FolderApp.beforeOpening = null
                    editKeepingSizeAndTime(target, "# Trip\n- Madrid\n")
                }
            }
        }

        sync.syncNow()
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())

        sync.syncNow()
        assertEquals(listOf("Trip (changed elsewhere)"), sync.state.value.notes.keptBoth)
        assertEquals("# Trip\n- Lisbon\n- Porto\n", maps.read(trip))
        assertTrue(maps.read(map("Trip (changed elsewhere)").id).contains("- Madrid"))
    }

    @Test
    fun aDeletedMapsFileChangedAtTheSameSizeAndTimeComesBackAsAMapOnACloudDrive() = runBlocking {
        val sync = orbit(onThisDevice = false)
        val trip = maps.add("# Trip\n- Lisbon\n")
        sync.syncNow()

        // Deleted here after this Orbit read its file, which changes elsewhere at the same size and time: the deletion finds it
        // changed as it's about to delete it, and leaves it.
        maps.delete(trip)
        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        sync.syncNow()
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())

        sync.syncNow()
        assertEquals("# Trip\n- Madrid\n", maps.read(map("Trip").id))
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())
    }

    @Test
    fun aDeletedMapsFileChangedThoughItsStampSaysNotComesBackAsAMapOnTheDevicesStorage() = runBlocking {
        val trip = maps.add("# Trip\n- Lisbon\n")
        orbit(onThisDevice = true).syncNow()
        maps.delete(trip)
        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")

        // A stamp that didn't tell the change, as no stamp should fail to: the deletion's, as the file is now.
        val folder = DocumentFolder(context.contentResolver, FolderApp.tree, words, onThisDevice = true).apply { files() }
        val deletion = maps.folderDeletions().single()
        maps.setFolderDeletionGone(deletion, deletion.copy(stamp = folder.stamp("Trip.md")))

        // Found changed as it's about to be deleted, it stays, and its stamp says nothing more, even to an Orbit started again.
        orbit(onThisDevice = true).syncNow()
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())
        assertNull(maps.folderDeletions().single().stamp)

        orbit(onThisDevice = true).syncNow()
        assertEquals("# Trip\n- Madrid\n", maps.read(map("Trip").id))
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())
    }

    @Test
    fun aMapsFileChangedThoughItsStampSaysNotIsKeptTwiceOnTheDevicesStorage() = runBlocking {
        val trip = maps.add("# Trip\n- Lisbon\n")
        orbit(onThisDevice = true).syncNow()
        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        maps.write(trip, "# Trip\n- Lisbon\n- Porto\n")

        // A stamp that didn't tell the change: the record's, as the file is now.
        val folder = DocumentFolder(context.contentResolver, FolderApp.tree, words, onThisDevice = true).apply { files() }
        val record = maps.summary(trip)!!.metadata.sync!!
        maps.setSyncRecord(trip, record.copy(stamp = folder.stamp("Trip.md")))

        val sync = orbit(onThisDevice = true)
        sync.syncNow()
        assertEquals("# Trip\n- Madrid\n", file("Trip.md").readText())
        assertNull(maps.summary(trip)!!.metadata.sync!!.stamp)

        val restarted = orbit(onThisDevice = true)
        restarted.syncNow()
        assertEquals(listOf("Trip (changed elsewhere)"), restarted.state.value.notes.keptBoth)
        assertEquals("# Trip\n- Lisbon\n- Porto\n", maps.read(trip))
        assertTrue(maps.read(map("Trip (changed elsewhere)").id).contains("- Madrid"))
    }

    @Test
    fun aRecordWithNoStampIsReadOnceOnTheDevicesStorageThenStamped() = runBlocking {
        // As an earlier version left it: a record with the file's time and size alone.
        val trip = maps.add("# Trip\n- Lisbon\n")
        orbit(onThisDevice = false).syncNow()
        assertNull(maps.summary(trip)!!.metadata.sync!!.stamp)

        editKeepingSizeAndTime(file("Trip.md"), "# Trip\n- Madrid\n")
        val upgraded = orbit(onThisDevice = true)
        upgraded.syncNow()
        assertEquals("# Trip\n- Madrid\n", maps.read(trip))
        assertNotNull(maps.summary(trip)!!.metadata.sync!!.stamp)

        // Stamped, it's opened once a sync, for its stamp alone.
        val reads = countReads("Trip.md")
        upgraded.syncNow()
        assertEquals(1, reads())
        assertEquals("# Trip\n- Madrid\n", maps.read(trip))
    }
}
