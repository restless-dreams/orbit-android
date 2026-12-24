package com.hyuchia.orbit.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyuchia.orbit.data.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

private const val LISBON = "content://com.android.externalstorage.documents/tree/primary%3ALisbon"

private const val GARDEN = "content://com.android.externalstorage.documents/tree/primary%3AGarden"

/** Settings kept in memory, whose writes fail while `full` (the phone's storage, full). */
private class Storage(folder: String?) : DataStore<Preferences> {
    var full = false

    override val data = MutableStateFlow(if (folder == null) preferencesOf() else preferencesOf(stringPreferencesKey("sync_folder") to folder))

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        if (full) {
            throw IOException("No space left on device")
        }

        return transform(data.value).also { data.value = it }
    }
}

/**
 * Choosing another folder for the maps, or none: the access Android gave to the one they leave goes back only once
 * the settings say they left it, so settings that couldn't be written leave the maps where they were, still reachable.
 */
class FolderChangeTest {
    private val released = mutableListOf<String>()

    private suspend fun folderIn(settings: SettingsRepository): String? = settings.settings.first().syncFolder

    @Test
    fun `another folder chosen gives the one left its access back`() = runTest {
        val settings = SettingsRepository(Storage(LISBON))

        assertTrue(changeFolder(settings, LISBON, GARDEN) { released += it })

        assertEquals(GARDEN, folderIn(settings))
        assertEquals(listOf(LISBON), released)
    }

    @Test
    fun `another folder chosen that the settings couldn't keep leaves the maps where they were, with its access`() = runTest {
        val storage = Storage(LISBON).apply { full = true }
        val settings = SettingsRepository(storage)

        assertFalse(changeFolder(settings, LISBON, GARDEN) { released += it })

        assertEquals(LISBON, folderIn(settings))
        // The folder they're kept in keeps its access; the one chosen, not kept, has its access back.
        assertEquals(listOf(GARDEN), released)
    }

    @Test
    fun `stopping that the settings couldn't keep leaves the maps in the folder, with its access`() = runTest {
        val settings = SettingsRepository(Storage(LISBON).apply { full = true })

        assertFalse(changeFolder(settings, LISBON, null) { released += it })

        assertEquals(LISBON, folderIn(settings))
        assertEquals(emptyList<String>(), released)
    }

    @Test
    fun `stopping gives the folder its access back, and choosing the first folder gives none back`() = runTest {
        val settings = SettingsRepository(Storage(LISBON))

        assertTrue(changeFolder(settings, LISBON, null) { released += it })
        assertEquals(null, folderIn(settings))
        assertEquals(listOf(LISBON), released)

        assertTrue(changeFolder(settings, null, GARDEN) { released += it })
        assertEquals(GARDEN, folderIn(settings))
        assertEquals(listOf(LISBON), released)
    }
}
