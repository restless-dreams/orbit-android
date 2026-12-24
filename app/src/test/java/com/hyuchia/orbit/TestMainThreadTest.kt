package com.hyuchia.orbit

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** What [TestMainThread] holds a view model's test to: one main thread, as the app's. */
class TestMainThreadTest {
    private val main = TestMainThread()

    @Test
    fun `work after another thread comes back to the test's thread, and Main immediate runs at once on it`() {
        main.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val threads = mutableListOf<Thread>()

        // The other thread's work ends only once the coroutine waits for it: work that ended first would go on at once, never coming back.
        val launched = CountDownLatch(1)

        val job = scope.launch {
            threads += Thread.currentThread()
            withContext(Dispatchers.IO) { launched.await() }
            threads += Thread.currentThread()
        }

        assertEquals(listOf(Thread.currentThread()), threads)
        launched.countDown()
        main.until("it's done") { job.isCompleted }
        assertEquals(listOf(Thread.currentThread(), Thread.currentThread()), threads)
        main.end(listOf(job))
    }

    @Test
    fun `state written on another thread fails the test`() {
        main.start()
        val state = mutableStateOf(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val job = scope.launch { withContext(Dispatchers.IO) { state.value = 1 } }

        val failure = assertThrows(IllegalStateException::class.java) { main.end(listOf(job)) }
        assertTrue(failure.message, failure.message!!.contains("written off the main thread"))
    }

    @Test
    fun `an exception nothing caught on the main thread fails the test`() {
        main.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val job = scope.launch {
            withContext(Dispatchers.IO) { }
            error("A crash")
        }

        val failure = assertThrows(AssertionError::class.java) { main.end(listOf(job)) }
        assertEquals("A crash", failure.cause?.message)
    }

    @Test
    fun `an exception nothing caught on another thread fails the test too`() {
        main.start()

        // As a model's work launched on Dispatchers.IO, which would close the app as well.
        val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { error("A crash at work") }

        val failure = assertThrows(AssertionError::class.java) { main.end(listOf(job)) }
        assertEquals("A crash at work", failure.cause?.message)
    }

    @Test
    fun `an exception nothing caught fails its own test, and not the next one's runTest`() {
        // Once a runTest ran in this JVM, kotlinx-coroutines-test keeps what's thrown while none runs for the next one.
        runTest { }
        main.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val job = scope.launch {
            withContext(Dispatchers.IO) { }
            error("A crash")
        }

        assertThrows(AssertionError::class.java) { main.end(listOf(job)) }

        // The next test's runTest finds nothing kept for it.
        runTest { }
    }

    @Test
    fun `a main thread that never runs out of work stops the wait`() {
        main.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        val job = scope.launch {
            while (true) {
                yield()
            }
        }

        val failure = assertThrows(IllegalStateException::class.java) { main.until("never") { false } }
        assertTrue(failure.message, failure.message!!.contains("never ran out of work"))
        job.cancel()
        main.end(listOf(job))
    }
}
