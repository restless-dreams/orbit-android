package com.hyuchia.orbit.privacy

import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateLockTest {
    private var now = 1_000_000L
    private val minute = 60_000L
    private val lock = PrivateLock(clock = { now })

    private fun map(id: String, private: Boolean) = MapSummary(id, MapOutline(id, branches = 0, ideas = 0), 0, MapMetadata(isPrivate = private), "", "")

    @Test
    fun `private maps start locked, and one unlock opens them all until they lock again`() {
        assertTrue(lock.view.value.locked)
        assertTrue(lock.view.value.hides(map("journal", private = true)))
        assertFalse(lock.view.value.hides(map("groceries", private = false)))

        lock.unlock()
        assertFalse(lock.view.value.hides(map("journal", private = true)))
        assertFalse(lock.view.value.hides(map("health", private = true)))

        lock.lock()
        assertTrue(lock.view.value.hides(map("health", private = true)))
    }

    @Test
    fun `they lock again once Orbit was away for the chosen time, and not before`() {
        lock.delay = minute
        lock.unlock()

        lock.left()
        now += minute - 1
        lock.returned()
        assertFalse(lock.view.value.locked)

        lock.left()
        now += minute
        lock.returned()
        assertTrue(lock.view.value.locked)
    }

    @Test
    fun `right away locks them on any return, and coming back without leaving changes nothing`() {
        lock.delay = 0
        lock.unlock()
        lock.returned()
        assertFalse(lock.view.value.locked)

        lock.left()
        lock.returned()
        assertTrue(lock.view.value.locked)
    }

    @Test
    fun `a clock set back while Orbit was away locks them, whatever the setting`() {
        lock.delay = 15 * minute
        lock.unlock()

        lock.left()
        now -= 60 * minute
        lock.returned()
        assertTrue(lock.view.value.locked)
    }

    @Test
    fun `turning the screen off locks them at once, whatever the setting`() {
        lock.delay = 15 * minute
        lock.unlock()
        lock.screenOff()
        assertTrue(lock.view.value.locked)
    }

    @Test
    fun `the phone asking for its screen lock isn't leaving`() {
        lock.delay = 0
        lock.asking = true
        lock.left()
        now += 5 * minute
        lock.asking = false
        lock.unlock()
        lock.returned()
        assertFalse(lock.view.value.locked)
    }

    @Test
    fun `a map made private while the others are locked stays open until they lock again`() {
        lock.keepOpen("journal")
        assertFalse(lock.view.value.hides(map("journal", private = true)))
        assertTrue(lock.view.value.hides(map("health", private = true)))

        lock.lock()
        assertTrue(lock.view.value.hides(map("journal", private = true)))
    }

    @Test
    fun `unlocked, a map made private needs nothing kept, and the next lock covers it`() {
        lock.unlock()
        lock.keepOpen("journal")
        assertEquals(emptySet<String>(), lock.view.value.keptOpen)
        lock.lock()
        assertTrue(lock.view.value.hides(map("journal", private = true)))
    }

    @Test
    fun `without a screen lock nothing locks, and once there is one they lock`() {
        val open = PrivateLock(clock = { now }, screenLock = false)
        assertFalse(open.view.value.locked)
        assertFalse(open.view.value.lockable)
        open.lock()
        assertFalse(open.view.value.hides(map("journal", private = true)))

        open.screenLockIs(true)
        assertTrue(open.view.value.locked)
        assertTrue(open.view.value.lockable)
        assertTrue(open.view.value.hides(map("journal", private = true)))
    }

    @Test
    fun `gaining a screen lock locks every map that showed without one, and screens hear it, once`() = runTest {
        val open = PrivateLock(clock = { now }, screenLock = false)
        var heard = 0
        val listening = launch { open.newlyLocked.collect { heard += 1 } }
        runCurrent()

        // Without a screen lock every private map shows, those made private meanwhile too.
        open.keepOpen("journal")
        assertFalse(open.view.value.hides(map("health", private = true)))
        assertFalse(open.view.value.hides(map("journal", private = true)))

        open.screenLockIs(true)
        runCurrent()
        assertEquals(1, heard)
        assertTrue(open.view.value.hides(map("health", private = true)))
        assertTrue(open.view.value.hides(map("journal", private = true)))
        assertTrue(open.view.value.lockedAway)

        // Looked at again with the same screen lock, nothing locks again; a map made private now stays open until the next lock.
        open.screenLockIs(true)
        open.keepOpen("travel")
        runCurrent()
        assertEquals(1, heard)
        assertFalse(open.view.value.hides(map("travel", private = true)))

        // Losing the screen lock shows them all again, without locking anything.
        open.screenLockIs(false)
        runCurrent()
        assertEquals(1, heard)
        assertFalse(open.view.value.hides(map("health", private = true)))
        listening.cancel()
    }

    @Test
    fun `a map made private while the others were locked locks with them, and screens hear it`() = runTest {
        var heard = 0
        val listening = launch { lock.newlyLocked.collect { heard += 1 } }
        runCurrent()

        // Locked from the start; a map made private now stays as it is, on screen.
        lock.keepOpen("journal")
        runCurrent()
        assertFalse(lock.view.value.hides(map("journal", private = true)))

        lock.screenOff()
        runCurrent()
        assertTrue(lock.view.value.hides(map("journal", private = true)))
        assertEquals(1, heard)
        listening.cancel()
    }

    @Test
    fun `screens hear each time private maps lock, but not that they were locked already`() = runTest {
        var heard = 0
        val listening = launch { lock.newlyLocked.collect { heard += 1 } }
        runCurrent()
        assertEquals(0, heard)

        lock.unlock()
        runCurrent()
        lock.lock()
        runCurrent()
        assertEquals(1, heard)

        // Locked already: nothing changes.
        lock.screenOff()
        runCurrent()
        assertEquals(1, heard)

        lock.unlock()
        runCurrent()
        lock.left()
        now += 5 * minute
        lock.returned()
        runCurrent()
        assertEquals(2, heard)
        listening.cancel()
    }

    @Test
    fun `what names a private map while they're unlocked goes as they lock, even while it waits to show`() = runTest {
        lock.unlock()
        var stopped = false

        // A message about it, waiting for the one before it to go.
        val waiting = async {
            lock.unlessLocked {
                try {
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            }
        }

        runCurrent()
        assertFalse(stopped)

        lock.screenOff()
        runCurrent()
        assertTrue(stopped)
        assertNull(waiting.await())
    }

    @Test
    fun `what's done before they lock gives what it gives, and one they lock before it starts never shows`() = runTest {
        lock.unlock()
        assertEquals("Deleted “Journal”", lock.unlessLocked { "Deleted “Journal”" })

        // Asked for, then locked before it starts: it never shows.
        var shown = false

        val asked = async(start = CoroutineStart.UNDISPATCHED) {
            lock.unlessLocked {
                yield()
                shown = true
                "Deleted “Journal”"
            }
        }

        lock.lock()
        assertNull(asked.await())
        assertFalse(shown)
    }

    @Test
    fun `whoever waits for it can still stop it, and isn't told it locked`() = runTest {
        lock.unlock()
        var given: String? = "nothing yet"
        var stopped = false

        val waiting = launch {
            try {
                given = lock.unlessLocked<String> { awaitCancellation() }
            } catch (cancelled: CancellationException) {
                stopped = true
                throw cancelled
            }
        }

        runCurrent()
        waiting.cancel()
        runCurrent()
        assertTrue(stopped)
        assertEquals("nothing yet", given)
    }
}
