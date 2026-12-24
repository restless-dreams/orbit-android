package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale

/**
 * Orbit, as a process of its own, adding a workbook's three sheets as maps
 * that show up together, for import `key` when there's one, and stopping
 * dead (`Runtime.halt`, which runs nothing more) once `renames` of them
 * have their names: what's on disk then is what Android stopping Orbit
 * there leaves. `renames` past the last one stops it right after the maps
 * are there, before the import keeps them.
 */
object PublicationDeath {
    const val STOPPED = 3

    val SHEETS = listOf("# Lisbon\n- Alfama\n", "# Porto\n- Ribeira\n", "# Faro\n- Ria Formosa\n")

    @JvmStatic
    fun main(arguments: Array<String>) {
        val files = File(arguments[0])
        val renames = arguments[1].toInt()
        val key = arguments.getOrNull(2)
        var done = 0

        val starters = object : StarterMaps {
            override fun samples() = emptyList<String>()

            override fun welcome(): StarterMap? = null
        }

        val stopping = { from: File, to: File ->
            if (done == renames) {
                Runtime.getRuntime().halt(STOPPED)
            }

            from.renameTo(to).also { done += 1 }
        }

        val maps = MapRepository(File(files, "maps"), File(files, "trash"), starters, FileWords(Locale.US), rename = stopping)

        runBlocking {
            maps.load()
            maps.addAll(SHEETS.map { it to emptyMap() }, publication = key)
        }

        Runtime.getRuntime().halt(STOPPED)
    }
}
