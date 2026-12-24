package com.hyuchia.orbit.widget

import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** When the home screen's widgets are drawn again as the maps change. */
class WidgetRedrawsTest {
    private fun map(id: String, title: String = id, private: Boolean = false) =
        MapSummary(id, MapOutline(title, branches = 0, ideas = 0), 0, MapMetadata(isPrivate = private), "", "")

    @Test
    fun `an edit waits for the maps to settle, and a map made private is drawn at once`() = runTest {
        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val drawn = mutableListOf<Long>()
        val drawing = launch { widgetRedraws(maps, 2.seconds).collect { drawn += currentTime } }
        runCurrent()

        // The maps as they're first read: the widgets drew them already.
        maps.value = listOf(map("journal"), map("garden"))
        advanceTimeBy(5_000)
        assertEquals(emptyList<Long>(), drawn)

        // Typing: drawn once it settles, not on every letter.
        maps.value = listOf(map("journal", "Journ"), map("garden"))
        advanceTimeBy(1_000)
        maps.value = listOf(map("journal", "Journal"), map("garden"))
        advanceTimeBy(1_999)
        assertEquals(emptyList<Long>(), drawn)
        advanceTimeBy(2)
        assertEquals(listOf(8_000L), drawn)

        // Made private: its widget shows its lock right away, with no name or picture for a moment longer.
        maps.value = listOf(map("journal", "Journal", private = true), map("garden"))
        runCurrent()
        assertEquals(listOf(8_000L, 8_001L), drawn)

        // Even while an edit waits to be drawn.
        maps.value = listOf(map("journal", "Journal", private = true), map("garden", "Garden"))
        advanceTimeBy(500)
        maps.value = listOf(map("journal", "Journal", private = true), map("garden", "Garden", private = true))
        runCurrent()
        assertEquals(listOf(8_000L, 8_001L, 8_501L), drawn)

        // Not private anymore, it shows its name once the maps settle, as any change does.
        maps.value = listOf(map("journal", "Journal"), map("garden", "Garden", private = true))
        runCurrent()
        assertEquals(3, drawn.size)
        advanceTimeBy(2_001)
        assertEquals(listOf(8_000L, 8_001L, 8_501L, 10_501L), drawn)
        drawing.cancel()
    }

    @Test
    fun `a drawing that fails doesn't stop the widgets following the maps`() = runTest {
        val maps = MutableStateFlow<List<MapSummary>?>(listOf(map("journal"), map("garden")))
        var drawings = 0

        val drawing = launch {
            widgetRedraws(maps, 2.seconds).collect {
                updateMapWidgets {
                    drawings++

                    // Glance's work, or its store, refuses the first one.
                    if (drawings == 1) {
                        throw IllegalStateException("WorkManager is not initialized properly")
                    }
                }
            }
        }

        runCurrent()

        maps.value = listOf(map("journal", private = true), map("garden"))
        runCurrent()
        assertEquals(1, drawings)
        assertTrue(drawing.isActive)

        // The next change draws them again, and the one after.
        maps.value = listOf(map("journal", private = true), map("garden", private = true))
        runCurrent()
        assertEquals(2, drawings)
        maps.value = listOf(map("journal", private = true), map("garden", "Garden", private = true))
        advanceTimeBy(2_001)
        assertEquals(3, drawings)
        drawing.cancel()
    }

    @Test
    fun `a drawing that fails as a map is made private is tried again until it takes`() = runTest {
        val maps = MutableStateFlow<List<MapSummary>?>(listOf(map("journal"), map("garden")))
        val drawn = mutableListOf<Long>()
        var failures = 1
        val redrawing = WidgetRedrawing({ drawn += currentTime; failures-- <= 0 })
        val following = launch { redrawing.follow(widgetRedraws(maps, 2.seconds)) }
        runCurrent()

        // Drawn at once, which fails: the widget would keep the map's name and picture. Again 5 seconds later, which takes.
        maps.value = listOf(map("journal", private = true), map("garden"))
        runCurrent()
        assertEquals(listOf(0L), drawn)
        advanceTimeBy(5_001)
        assertEquals(listOf(0L, 5_000L), drawn)

        // And no more.
        advanceTimeBy(10 * 60_000)
        assertEquals(2, drawn.size)
        following.cancel()
    }

    @Test
    fun `the next change stops the retries, and after the last, the widgets are drawn as Orbit comes back`() = runTest {
        val maps = MutableStateFlow<List<MapSummary>?>(listOf(map("journal"), map("garden")))
        val drawn = mutableListOf<Long>()
        var drawing = false
        val redrawing = WidgetRedrawing({ drawn += currentTime; drawing })
        val following = launch { redrawing.follow(widgetRedraws(maps, 2.seconds)) }
        runCurrent()

        maps.value = listOf(map("journal", private = true), map("garden"))
        runCurrent()
        advanceTimeBy(6_001)
        assertEquals(listOf(0L, 5_000L), drawn)

        // Another map made private draws them itself, and its retries take the place of the first's: none at 35 seconds.
        maps.value = listOf(map("journal", private = true), map("garden", private = true))
        runCurrent()
        advanceTimeBy(10 * 60_000)
        assertEquals(listOf(0L, 5_000L, 6_001L, 11_001L, 41_001L, 161_001L), drawn)

        // Every one failed: as Orbit comes back on screen, they're drawn again, and only while they're behind.
        drawing = true
        redrawing.cameBack()
        assertEquals(7, drawn.size)
        redrawing.cameBack()
        assertEquals(7, drawn.size)
        following.cancel()
    }

    @Test
    fun `a widget given its map is drawn only once the map is kept, and says what it came to`() = runTest {
        var drawings = 0

        // The store refuses, as on a full phone: nothing's drawn, and the widget's settings say so.
        assertEquals(WidgetGiven.NotKept, giveWidgetItsMap(keep = { throw IOException("No space left on device") }, draw = { drawings++ }))
        assertEquals(0, drawings)

        // Kept, but Glance's work refuses the drawing: it's drawn again later, as after any drawing that failed.
        assertEquals(WidgetGiven.Kept, giveWidgetItsMap(keep = {}, draw = { throw IllegalStateException("WorkManager is not initialized properly") }))
        assertEquals(WidgetGiven.Shown, giveWidgetItsMap(keep = {}, draw = { drawings++ }))
        assertEquals(1, drawings)
    }

    @Test
    fun `widgets a drawing left behind as Android stopped Orbit before its retry are drawn as Orbit starts again`() = runTest {
        val folder = Files.createTempDirectory("orbit-widgets").toFile()
        val note = File(folder, "widgets-behind")

        try {
            // Made private, and the drawing fails: Android stops Orbit before the retry 5 seconds later.
            val maps = MutableStateFlow<List<MapSummary>?>(listOf(map("journal"), map("garden")))
            var drawings = 0
            val first = WidgetRedrawing({ drawings++; false }, behind = WidgetsBehind(note))
            val following = launch { first.follow(widgetRedraws(maps, 2.seconds)) }
            runCurrent()
            maps.value = listOf(map("journal", private = true), map("garden"))
            runCurrent()
            assertEquals(1, drawings)
            following.cancel()
            assertTrue(note.exists())

            // The next start reads the maps as they are now, which alone draws nothing: the note does.
            val drawn = mutableListOf<Long>()
            val next = WidgetRedrawing({ drawn += currentTime; true }, behind = WidgetsBehind(note))
            val again = MutableStateFlow<List<MapSummary>?>(null)
            val followingAgain = launch { next.follow(widgetRedraws(again, 2.seconds)) }
            again.value = listOf(map("journal", private = true), map("garden"))
            runCurrent()
            assertEquals(emptyList<Long>(), drawn)
            next.caughtUp()
            assertEquals(1, drawn.size)
            assertFalse(note.exists())
            followingAgain.cancel()

            // Drawn, the start after draws nothing more.
            val third = WidgetRedrawing({ drawn += currentTime; true }, behind = WidgetsBehind(note))
            third.caughtUp()
            assertEquals(1, drawn.size)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `a drawing that takes clears the note only when none began after it`() = runTest {
        val folder = Files.createTempDirectory("orbit-widgets").toFile()
        val note = File(folder, "widgets-behind")

        try {
            val release = CompletableDeferred<Unit>()
            var calls = 0

            // The first drawing takes, but only after a second began, which fails.
            val draw: suspend () -> Boolean = {
                val call = ++calls

                if (call == 1) {
                    release.await()
                }

                call == 1
            }

            val redrawing = WidgetRedrawing(draw, retries = emptyList(), behind = WidgetsBehind(note))
            val slow = launch { redrawing.redraw() }
            runCurrent()
            redrawing.redraw()
            release.complete(Unit)
            slow.join()

            assertTrue(note.exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `a drawing that begins as another takes keeps the note, however the two fall`() {
        val folder = Files.createTempDirectory("orbit-widgets").toFile()
        val note = File(folder, "widgets-behind")

        try {
            val behind = WidgetsBehind(note)

            // B begins after A drew, before A's drawing is said to have taken: A leaves the note to B, which fails.
            val first = behind.began()
            val second = behind.began()
            behind.took(first)
            assertTrue(note.exists())

            // Android stops Orbit: the next start finds the note.
            assertTrue(WidgetsBehind(note).isSet())
            behind.took(second)
            assertFalse(note.exists())

            // B begins only once A took and cleared it: B notes it again, so its failing still leaves the note.
            val third = behind.began()
            behind.took(third)
            assertFalse(note.exists())
            behind.began()
            assertTrue(note.exists())
            assertTrue(WidgetsBehind(note).isSet())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `drawings beginning and taking on many threads leave the note as the file is, and a failing one last keeps it`() {
        val folder = Files.createTempDirectory("orbit-widgets").toFile()
        val note = File(folder, "widgets-behind")

        try {
            val behind = WidgetsBehind(note)
            val start = CountDownLatch(1)

            val threads = List(4) { index ->
                thread {
                    start.await()

                    repeat(500) { turn ->
                        val drawing = behind.began()

                        // Now and then a drawing fails, and says nothing.
                        if ((turn + index) % 7 != 0) {
                            behind.took(drawing)
                        }
                    }
                }
            }

            start.countDown()
            threads.forEach { it.join() }

            // What it remembers is what's on the disk, as a start after Android stopped Orbit finds it.
            assertEquals(note.exists(), behind.isSet())
            assertEquals(note.exists(), WidgetsBehind(note).isSet())

            // The last drawing fails: whatever took before it, the note stays.
            behind.began()
            assertTrue(WidgetsBehind(note).isSet())
        } finally {
            folder.deleteRecursively()
        }
    }
}
