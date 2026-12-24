package com.hyuchia.orbit.data

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import java.io.IOException
import java.util.Locale

/**
 * A map's first write to the folder, through a folder's app ([FolderApp])
 * that fails it partway and won't delete what it left: the map's record
 * says the file is being written before the file is made, so what's left is
 * this device's own write cut short, never a map of its own.
 */
@RunWith(AndroidJUnit4::class)
class FolderSyncFirstWriteTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private inner class Device(name: String) {
        val root: File = disk.newFolder(name)
        val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
        val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))

        val sync = FolderSync(maps, settings, CoroutineScope(Dispatchers.Default), File(root, "folder-notes.json"), words, TestEditor(words)) { address ->
            DocumentFolder(context.contentResolver, address.toUri(), words)
        }

        suspend fun start(): Device {
            maps.load()
            settings.update { it.copy(syncFolder = FolderApp.tree.toString()) }
            return this
        }
    }

    @Before
    fun start() {
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("provider"))
    }

    private fun file(name: String) = File(FolderApp.folder, name)

    private fun markdownFiles() = FolderApp.folder.list().orEmpty().filter { it.endsWith(".md") }.sorted()

    /**
     * After a private map's first write whose name another device's file
     * took just before it was made: that file is as it came, and comes in
     * as a map, never a copy "changed elsewhere"; the private map is still
     * private, whole in a file of its own; and nothing of its text is in a
     * map that isn't private.
     */
    private suspend fun assertKeptApart(phone: Device, trip: String, whole: String, theirs: String) {
        val maps = phone.maps.maps.value!!
        val record = phone.maps.summary(trip)!!.metadata.sync!!

        assertEquals(theirs, file("Trip.md").readText())
        assertTrue(maps.any { phone.maps.read(it.id) == theirs })
        assertTrue(maps.none { it.title == words.string(R.string.data_changed_elsewhere_title, "Trip") })
        assertTrue(phone.maps.summary(trip)!!.metadata.isPrivate)
        assertEquals(whole, phone.maps.read(trip))
        assertNotEquals("Trip.md", record.file)
        assertEquals(whole, file(record.file).readText())

        for (map in maps.filter { phone.maps.read(it.id).startsWith("# Trip\n- Lis") }) {
            assertTrue("${map.title} holds the private map's text", map.metadata.isPrivate)
        }
    }

    @Test
    fun `a private map's first write the folder's app cut short and wouldn't delete is written again whole, with no public copy`() = runBlocking {
        val phone = Device("phone").start()
        val whole = "# Trip\n- Lisbon\n- Porto\n"
        val trip = phone.maps.add(whole, isPrivate = true)
        FolderApp.refusesDeleting = true

        FolderApp.beforeOpening = { target, mode ->
            if (target.name == "Trip.md" && mode == "wt") {
                FolderApp.beforeOpening = null
                target.writeText("# Trip\n- Lis")
                throw IOException("Storage full")
            }
        }

        phone.sync.syncNow()
        assertEquals("# Trip\n- Lis", file("Trip.md").readText())
        // From before its file was made, the map's record says it's being written there.
        assertNotNull(phone.maps.summary(trip)!!.metadata.sync!!.writing)

        FolderApp.refusesDeleting = false
        phone.sync.syncNow()

        assertEquals(listOf(trip), phone.maps.maps.value!!.map { it.id })
        assertEquals(listOf("Trip.md"), markdownFiles())
        assertEquals(whole, file("Trip.md").readText())
        assertTrue(phone.maps.summary(trip)!!.metadata.isPrivate)
        assertNull(phone.maps.summary(trip)!!.metadata.sync!!.writing)
    }

    @Test
    fun `a map's first write whose leftover the folder's app deleted is written again, once`() = runBlocking {
        val phone = Device("phone").start()
        val trip = phone.maps.add("# Trip\n- Lisbon\n")

        FolderApp.beforeOpening = { target, mode ->
            if (target.name == "Trip.md" && mode == "wt") {
                FolderApp.beforeOpening = null
                throw IOException("Storage full")
            }
        }

        phone.sync.syncNow()
        assertEquals(emptyList<String>(), markdownFiles())

        phone.sync.syncNow()

        assertEquals(listOf(trip), phone.maps.maps.value!!.map { it.id })
        assertEquals(listOf("Trip.md"), markdownFiles())
        assertEquals("# Trip\n- Lisbon\n", file("Trip.md").readText())
    }

    @Test
    fun `another device's file made by a private map's first write's name, as the write failed and wasn't deleted, is never written over`() = runBlocking {
        val phone = Device("phone").start()
        val whole = "# Trip\n- Lisbon\n- Porto\n"
        val theirs = "# Trip\n- Madrid\n"
        val trip = phone.maps.add(whole, isPrivate = true)
        FolderApp.refusesDeleting = true

        // Another device's Trip.md arrives after the listing, as the map's file is made: the folder's app names that one Trip (1).md.
        FolderApp.naming = { parent, type, name ->
            if (name == "Trip.md" && !File(parent, name).exists()) {
                File(parent, name).writeText(theirs)
            }

            FolderApp.storageName(parent, type, name)
        }

        FolderApp.beforeOpening = { target, mode ->
            if (target.name == "Trip (1).md" && mode == "wt") {
                FolderApp.beforeOpening = null
                target.writeText("# Trip\n- Lis")
                throw IOException("Storage full")
            }
        }

        phone.sync.syncNow()
        // The record follows what the write left.
        assertEquals("Trip (1).md", phone.maps.summary(trip)!!.metadata.sync!!.file)

        FolderApp.refusesDeleting = false
        FolderApp.naming = FolderApp::storageName
        phone.sync.syncNow()
        phone.sync.syncNow()

        assertKeptApart(phone, trip, whole, theirs)
    }

    @Test
    fun `another device's file made by a private map's first write's name is never written over, whenever Orbit stopped as it wrote`() = runBlocking {
        val whole = "# Trip\n- Lisbon\n- Porto\n"
        val theirs = "# Trip\n- Madrid\n"

        // Stopped before the record could follow the file made: as it was made, partway through its write, once it was written.
        for ((step, left) in listOf(null, "", "# Trip\n- Lis", whole).withIndex()) {
            FolderApp.reset(disk.newFolder("provider-$step"))
            val phone = Device("phone-$step")
            phone.maps.load()
            val trip = phone.maps.add(whole, isPrivate = true)
            phone.maps.setSyncRecord(trip, SyncRecord(FolderApp.tree.toString(), "Trip.md", digest(""), writing = digest(whole)))
            FolderApp.folder.mkdirs()
            file("Trip.md").writeText(theirs)
            left?.let { file("Trip (1).md").writeText(it) }

            phone.start()
            phone.sync.syncNow()
            phone.sync.syncNow()

            assertKeptApart(phone, trip, whole, theirs)
        }
    }

    @Test
    fun `another device's file that only starts as a private map does, by the name its first write asked for as Orbit stopped, is never written over`() = runBlocking {
        val whole = "# Trip\n- Lisbon\n- Porto\n"
        val phone = Device("phone")
        phone.maps.load()
        val trip = phone.maps.add(whole, isPrivate = true)
        phone.maps.setSyncRecord(trip, SyncRecord(FolderApp.tree.toString(), "Trip.md", digest(""), writing = digest(whole)))
        // Another device's Trip.md, holding only the start of the map, took the name; the write went to Trip (1).md, and stopped.
        file("Trip.md").writeText("# Trip\n")
        file("Trip (1).md").writeText("# Trip\n- Lis")

        phone.start()
        phone.sync.syncNow()
        phone.sync.syncNow()

        val record = phone.maps.summary(trip)!!.metadata.sync!!

        assertEquals("# Trip\n", file("Trip.md").readText())
        assertTrue(phone.maps.summary(trip)!!.metadata.isPrivate)
        assertEquals(whole, phone.maps.read(trip))
        assertNotEquals("Trip.md", record.file)
        assertEquals(whole, file(record.file).readText())

        for (map in phone.maps.maps.value!!.filter { phone.maps.read(it.id).startsWith("# Trip\n- Lis") }) {
            assertTrue("${map.title} holds the private map's text", map.metadata.isPrivate)
        }
    }
}
