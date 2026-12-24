package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * What the maps tell a screen showing one: that another version took its
 * place, that its last edit went into its history, that its ideas got new
 * ids. A screen busy with one of them, as it waits for typing to stop before
 * catching up, still hears of the next, however many other maps changed
 * meanwhile, as a sync brings many at once.
 */
class MapNotificationsTest {
    private val files: File = Files.createTempDirectory("orbit-notifications").toFile()

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome() = StarterMap("# Welcome\n- Hello\n")
    }

    private val words = FileWords(Locale.US)

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    private suspend fun loaded(): MapRepository = MapRepository(File(files, "maps"), File(files, "trash"), starters, words).also { it.load() }

    /**
     * A screen on `id`, hearing `heard` as [com.hyuchia.orbit.map.MapViewModel] does: what's for its map, one at a
     * time, the first held until `busy` is done. Says what it heard so far.
     */
    private fun <T> TestScope.screen(heard: Flow<T>, mine: (T) -> Boolean, busy: CompletableDeferred<Unit>): List<T> {
        val got = mutableListOf<T>()

        backgroundScope.launch {
            heard.filter(mine).collect {
                got += it
                busy.await()
            }
        }

        runCurrent()
        return got
    }

    @Test
    fun `a screen busy catching up still hears that its map was replaced again after many others were`() = runTest {
        val maps = loaded()
        val open = maps.create("Trip")
        val others = (1..40).map { maps.create("Map $it") }
        val busy = CompletableDeferred<Unit>()
        val heard = screen(maps.replaced, { it == open }, busy)

        maps.change(open, "# Trip\n- First\n", base = maps.read(open))
        runCurrent()
        assertEquals(1, heard.size)

        // A sync bringing many maps at once, this one again among the last.
        others.forEach { maps.change(it, "${maps.read(it)}- Changed\n", base = maps.read(it)) }
        maps.change(open, "# Trip\n- First\n- Second\n", base = maps.read(open))

        busy.complete(Unit)
        runCurrent()
        assertEquals(listOf(open, open), heard)
    }

    @Test
    fun `a screen busy still hears that its map's last edit went into its history`() = runTest {
        val maps = loaded()
        val open = maps.create("Trip")
        val others = (1..40).map { maps.create("Map $it") }
        (others + open).forEach { maps.showing(it, true) }
        val busy = CompletableDeferred<Unit>()
        val heard = screen(maps.keptAside, { it == open }, busy)

        maps.lastWritten(open, keptAside = true)
        runCurrent()
        others.forEach { maps.lastWritten(it, keptAside = true) }
        maps.lastWritten(open, keptAside = true)

        busy.complete(Unit)
        runCurrent()
        assertEquals(listOf(open, open), heard)
    }

    @Test
    fun `a screen busy still hears that its map's ideas got new ids`() = runTest {
        val maps = loaded()
        val open = maps.create("Trip")
        val others = (1..40).map { maps.create("Map $it") }
        val busy = CompletableDeferred<Unit>()
        val heard = screen(maps.ideasRenamed, { it.map == open }, busy)

        fun renamed(n: Int) = mapOf("idea-$n" to "idea-${n + 1}")

        maps.change(open, "# Trip\n- First\n", base = maps.read(open), renamed = renamed(1))
        runCurrent()
        others.forEachIndexed { n, it -> maps.change(it, "${maps.read(it)}- Changed\n", base = maps.read(it), renamed = renamed(n + 10)) }
        maps.change(open, "# Trip\n- First\n- Second\n", base = maps.read(open), renamed = renamed(2))

        busy.complete(Unit)
        runCurrent()
        assertEquals(listOf(renamed(1), renamed(2)), heard.map { it.renames })
    }
}
