package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * A map's links to other maps, its link id and its ideas' anchors go
 * wherever the map goes as its text, exactly as written: its zip (which
 * sending carries too), Export all, and the folder maps are kept in. The
 * pages that show a map elsewhere show such a link as its words
 * (web/audience.test.ts, web/map-links.test.ts).
 */
class LinksGoingOutTest {
    private val root: File = Files.createTempDirectory("orbit-links-going-out").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val text = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## [Flights](orbit:a000000000#x3f9k2) <!-- orbit anchor: h7q2p1 -->\n\nSee [the budget](orbit:a000000000).\n"

    private fun repository(name: String) = MapRepository(File(root, "$name/maps"), File(root, "$name/trash"), starters, words)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun `a map's zip, as it's shared or sent, carries its text as written`() = runTest {
        val maps = repository("here").also { it.load() }
        val trip = maps.add(text)
        val zip = ByteArrayOutputStream().also { maps.writeZip(trip, it) }.toByteArray()
        val bundle = maps.readBundle(ByteArrayInputStream(zip))!!

        try {
            assertEquals(text, bundle.markdown)
        } finally {
            maps.discard(bundle)
        }
    }

    @Test
    fun `Export all and its import carry the text as written`() = runTest {
        val source = repository("source").also { it.load() }
        source.add(text)
        val exported = ByteArrayOutputStream().also { source.exportAll(it) }.toByteArray()
        val target = repository("target").also { it.load() }

        target.importAll(ByteArrayInputStream(exported))

        assertEquals(text, target.read(target.maps.value!!.single().id))
    }

    @Test
    fun `the folder maps are kept in gets the text as written, and a file's text comes in as written`() = runTest {
        val maps = repository("folder").also { it.load() }
        val folder = TestFolder()
        val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
        val sync = FolderSync(maps, settings, CoroutineScope(Dispatchers.Default), File(root, "folder-notes.json"), words, TestEditor(words)) { folder }
        settings.update { it.copy(syncFolder = "memory") }
        val trip = maps.add(text)

        sync.syncNow()
        assertEquals(mapOf("Trip.md" to text), folder.texts)

        val changed = text.replace("See [the budget]", "See [the plan](orbit:b000000000#y1y1y1) and [the budget]")
        folder.change("Trip.md", changed)
        sync.syncNow()
        assertEquals(changed, maps.read(trip))
    }
}
