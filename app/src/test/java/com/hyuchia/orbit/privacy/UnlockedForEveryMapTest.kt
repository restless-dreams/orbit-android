package com.hyuchia.orbit.privacy

import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What takes every map out decides whether to ask as the lock is when the maps would go, once the maps are read,
 * and runs at most once: never on a cancelled prompt, one that couldn't start, or a screen that went first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnlockedForEveryMapTest {
    private val journal = MapSummary("journal", MapOutline("Secret journal", branches = 0, ideas = 0), 0, MapMetadata(isPrivate = true), "", "")

    @Test
    fun `while the maps are still being read nothing is decided, and a private map locked by then asks`() = runTest {
        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val decided = async(start = CoroutineStart.UNDISPATCHED) { asksBeforeEveryMapNow(MutableStateFlow(PrivateView(locked = true)), maps, flowOf(AppSettings())) }

        runCurrent()
        assertFalse(decided.isCompleted)

        maps.value = listOf(journal)
        assertTrue(decided.await())
    }

    @Test
    fun `unlocked, or with no private map, nothing asks`() = runTest {
        assertFalse(asksBeforeEveryMapNow(MutableStateFlow(PrivateView(locked = false)), MutableStateFlow(listOf(journal)), flowOf(AppSettings())))
        assertFalse(asksBeforeEveryMapNow(MutableStateFlow(PrivateView(locked = true)), MutableStateFlow(emptyList()), flowOf(AppSettings())))
    }

    @Test
    fun `it runs once the owner says so, and never when the prompt is cancelled, fails or can't start`() = runTest {
        for (answer in listOf(Unlocked.Yes, Unlocked.Cancelled, Unlocked.Failed("Too many attempts"), null)) {
            val ran = mutableListOf<String>()
            val failures = mutableListOf<String>()
            val gate = UnlockedForEveryMap(this, asks = { true }, unlock = { then -> answer?.let(then) != null }, failed = { failures += it })

            gate.run(otherwise = { ran += "otherwise" }) { ran += "action" }
            runCurrent()

            assertEquals(listOf(if (answer == Unlocked.Yes) "action" else "otherwise"), ran)
            assertEquals(if (answer is Unlocked.Failed) listOf("Too many attempts") else emptyList<String>(), failures)
        }
    }

    @Test
    fun `a screen that goes while the maps are read runs nothing but what's left to undo`() {
        val scheduler = TestCoroutineScheduler()
        val screen = CoroutineScope(StandardTestDispatcher(scheduler) + Job())
        val ran = mutableListOf<String>()
        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val gate = UnlockedForEveryMap(screen, asks = { asksBeforeEveryMapNow(MutableStateFlow(PrivateView(locked = false)), maps, flowOf(AppSettings())) }, unlock = { false }, failed = {})

        gate.run(otherwise = { ran += "otherwise" }) { ran += "action" }
        scheduler.runCurrent()
        screen.cancel()
        scheduler.runCurrent()
        maps.value = listOf(journal)
        scheduler.runCurrent()

        assertEquals(listOf("otherwise"), ran)
    }
}
