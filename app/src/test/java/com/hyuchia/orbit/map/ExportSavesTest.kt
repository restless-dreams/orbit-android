package com.hyuchia.orbit.map

import com.hyuchia.orbit.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Export's saves, in the app's scope: one at a time, going on as Export
 * and its map close, and how each ended told to Export open on its map,
 * else to the map, else in a message of its own.
 */
class ExportSavesTest {
    private fun TestScope.saves(said: MutableList<Int> = mutableListOf()) = ExportSaves(backgroundScope, say = { said += it }, main = UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `a save goes on as the Export that started it closes, and is told over the map`() = runTest {
        val saves = saves()
        val overTheMap = mutableListOf<ExportSaves.Ended>()
        saves.listen("trip") { overTheMap += it }
        val goOn = CompletableDeferred<Unit>()
        var finished = false

        // Export's own scope starts the save, then ends as Export closes.
        val panel = CoroutineScope(Job())

        panel.launch {
            saves.start(ExportSaves.Saving("trip", Format.Markdown)) {
                goOn.await()
                finished = true
                null
            }
        }.join()

        panel.cancel()
        goOn.complete(Unit)
        saves.saving.first { it == null }

        assertTrue(finished)
        assertEquals(listOf(ExportSaves.Ended(Format.Markdown, problem = null)), overTheMap)
    }

    @Test
    fun `one save at a time, on any map, and the next starts once it ends`() = runTest {
        val saves = saves()
        val goOn = CompletableDeferred<Unit>()

        assertTrue(saves.start(ExportSaves.Saving("trip", Format.Markdown)) { goOn.await().let { null } })
        assertEquals(ExportSaves.Saving("trip", Format.Markdown), saves.saving.value)
        assertFalse(saves.start(ExportSaves.Saving("trip", Format.Yaml)) { null })
        assertFalse(saves.start(ExportSaves.Saving("diary", Format.Zip)) { null })

        goOn.complete(Unit)
        saves.saving.first { it == null }
        assertTrue(saves.start(ExportSaves.Saving("diary", Format.Zip)) { null })
    }

    @Test
    fun `Export open on the map hears how its save ended before the map does, and another map's hear nothing`() = runTest {
        val said = mutableListOf<Int>()
        val saves = saves(said)
        val overTheMap = mutableListOf<ExportSaves.Ended>()
        val inTheRow = mutableListOf<ExportSaves.Ended>()
        val elsewhere = mutableListOf<ExportSaves.Ended>()
        saves.listen("trip") { overTheMap += it }
        saves.listen("trip") { inTheRow += it }
        saves.listen("diary") { elsewhere += it }

        saves.start(ExportSaves.Saving("trip", Format.Zip)) { R.string.export_could_not_keep }
        saves.saving.first { it == null }

        assertEquals(listOf(ExportSaves.Ended(Format.Zip, R.string.export_could_not_keep)), inTheRow)
        assertEquals(emptyList<ExportSaves.Ended>(), overTheMap)
        assertEquals(emptyList<ExportSaves.Ended>(), elsewhere)
        assertEquals(emptyList<Int>(), said)
    }

    @Test
    fun `with nothing open on its map, how it ended is said in a message of its own`() = runTest {
        val said = mutableListOf<Int>()
        val saves = saves(said)
        val stopMap = saves.listen("trip") { error("The map closed: it hears nothing") }
        stopMap()

        saves.start(ExportSaves.Saving("trip", Format.Markdown)) { R.string.export_could_not_put_back }
        saves.saving.first { it == null }
        saves.start(ExportSaves.Saving("trip", Format.Markdown)) { null }
        saves.saving.first { it == null }

        assertEquals(listOf(R.string.export_could_not_put_back, R.string.export_saved), said)
    }
}
