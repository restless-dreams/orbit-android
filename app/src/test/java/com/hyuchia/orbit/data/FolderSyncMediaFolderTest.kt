package com.hyuchia.orbit.data

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Two writers making the folder's first `media/` at once, each with its own
 * picture by the same name: each map points at its own picture, on the
 * device that wrote it and on any other, and Orbit's pictures only ever go
 * in the one `media/` the maps' texts point at.
 */
@RunWith(AndroidJUnit4::class)
class FolderSyncMediaFolderTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val ours = ByteArray(300) { 1 }
    private val theirs = ByteArray(300) { 2 }

    /** A device with Orbit, keeping its maps in the folder [FolderApp] holds. */
    private inner class Device(name: String) {
        private val root = disk.newFolder(name)
        val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
        private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))

        val sync = FolderSync(maps, settings, CoroutineScope(Dispatchers.Default), File(root, "folder-notes.json"), words, TestEditor(words)) { address ->
            DocumentFolder(context.contentResolver, address.toUri(), words)
        }

        suspend fun start(): Device {
            maps.load()
            settings.update { it.copy(syncFolder = FolderApp.tree.toString()) }
            return this
        }

        /** The bytes of the picture the map titled `title` points at, here. */
        suspend fun picture(title: String): ByteArray {
            val map = maps.maps.value!!.single { it.title == title }
            val name = pictureName(maps.read(map.id))
            return maps.picture(map.id, name)!!.readBytes()
        }
    }

    @Before
    fun start() {
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("app"))
    }

    private fun file(name: String) = File(FolderApp.folder, name)

    private fun pictureName(text: String): String = Regex("""!\[]\(media/([^)]+)\)""").find(text)!!.groupValues[1]

    /** The folder's picture that its file `name` points at. */
    private fun folderPicture(name: String): ByteArray = file("media/${pictureName(file(name).readText())}").readBytes()

    /** Another app's map and picture, as it writes them into the folder. */
    private fun theirMapAndPicture() {
        file("media").mkdir()
        file("media/photo.jpg").writeBytes(theirs)
        file("Theirs.md").writeText("# Theirs\n![](media/photo.jpg)\n")
    }

    /** Syncs until Trip's file is in the folder: a picture that met another by its name goes under one of its own at the next. */
    private suspend fun Device.syncUntilWritten() {
        repeat(3) {
            if (!file("Trip.md").exists()) {
                sync.syncNow()
            }
        }
    }

    /** Each map shows its own picture, here, in the folder, and on a device that arrives after. */
    private suspend fun assertEachHasItsOwn(here: Device) {
        assertArrayEquals(theirs, file("media/photo.jpg").readBytes())
        assertArrayEquals(ours, folderPicture("Trip.md"))
        assertArrayEquals(theirs, folderPicture("Theirs.md"))
        assertArrayEquals(ours, here.picture("Trip"))
        assertArrayEquals(theirs, here.picture("Theirs"))

        val another = Device("another").start()
        another.sync.syncNow()
        assertArrayEquals(ours, another.picture("Trip"))
        assertArrayEquals(theirs, another.picture("Theirs"))
    }

    @Test
    fun aMediaFolderMadeRightAfterTheListingIsTheOneOrbitsPicturesGoIn() = runBlocking {
        val device = Device("device").start()
        device.maps.add("# Trip\n![](media/photo.jpg)\n", pictures = mapOf("photo.jpg" to ours))

        FolderApp.afterListing = { listed ->
            if (listed == FolderApp.folder) {
                FolderApp.afterListing = null
                theirMapAndPicture()
            }
        }

        device.syncUntilWritten()
        device.sync.syncNow()

        assertFalse(file("media (1)").exists())
        assertEachHasItsOwn(device)
    }

    @Test
    fun aMediaFolderMadeInTheVeryMomentOrbitMakesItsIsTheOneOrbitsPicturesGoIn() = runBlocking {
        madeInTheVeryMoment(deletes = true)
    }

    @Test
    fun anEmptyCopyOfTheMediaFolderTheFoldersAppWontDeleteIsLeftUnused() = runBlocking {
        madeInTheVeryMoment(deletes = false)
    }

    /** Another app makes `media/` as Orbit asks the folder's app to make it: that app names Orbit's `media (1)`. */
    private suspend fun madeInTheVeryMoment(deletes: Boolean) {
        val device = Device("device").start()
        device.maps.add("# Trip\n![](media/photo.jpg)\n", pictures = mapOf("photo.jpg" to ours))
        FolderApp.refusesDeleting = !deletes

        FolderApp.naming = { parent, type, name ->
            if (name == "media" && parent == FolderApp.folder && !file("media").exists()) {
                theirMapAndPicture()
            }

            FolderApp.storageName(parent, type, name)
        }

        device.syncUntilWritten()
        FolderApp.refusesDeleting = false
        device.sync.syncNow()

        if (deletes) {
            assertFalse(file("media (1)").exists())
        } else {
            assertTrue(file("media (1)").list()!!.isEmpty())
        }

        assertEachHasItsOwn(device)
    }

    @Test
    fun twoOrbitsMakingTheFirstMediaFolderAtOnceEachKeepTheirOwnPicture() = runBlocking {
        val first = Device("first").start()
        val second = Device("second").start()
        first.maps.add("# Trip\n![](media/photo.jpg)\n", pictures = mapOf("photo.jpg" to ours))
        second.maps.add("# Theirs\n![](media/photo.jpg)\n", pictures = mapOf("photo.jpg" to theirs))

        // The second syncs, making `media/` and its picture there, right after the first listed the folder.
        FolderApp.afterListing = { listed ->
            if (listed == FolderApp.folder) {
                FolderApp.afterListing = null
                runBlocking { second.sync.syncNow() }
            }
        }

        first.syncUntilWritten()
        first.sync.syncNow()
        second.sync.syncNow()

        assertEquals(setOf("media"), FolderApp.folder.listFiles()!!.filter { it.isDirectory }.map { it.name }.toSet())
        assertEachHasItsOwn(first)
        assertArrayEquals(ours, second.picture("Trip"))
        assertArrayEquals(theirs, second.picture("Theirs"))
    }
}
