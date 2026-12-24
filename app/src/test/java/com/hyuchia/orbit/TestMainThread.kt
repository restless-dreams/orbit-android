package com.hyuchia.orbit

import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** How long a test waits for what it waits for. */
private const val WAIT_MILLISECONDS = 10_000L

/** How often it looks again while nothing comes to the main thread. */
private const val LOOK_AGAIN_MILLISECONDS = 10L

/**
 * What kotlinx-coroutines-test does with an exception a coroutine threw
 * and nothing caught: once a `runTest` has run in this JVM, one thrown
 * while no `runTest` runs is kept, and the next `runTest` to start fails
 * with it, whichever test that is. A [TestMainThread] takes them itself
 * while it runs, as `runTest` does, so its own test fails with them and
 * none is left for a later one. The library keeps its callbacks for them
 * to itself, so they're found by their names here.
 */
private object UncaughtInCoroutines {
    private val collector = Class.forName("kotlinx.coroutines.test.internal.ExceptionCollector")
    private val instance = collector.getField("INSTANCE").get(null)
    private val add = collector.getMethod("addOnExceptionCallback", Any::class.java, Function1::class.java)
    private val remove = collector.getMethod("removeOnExceptionCallback", Any::class.java)

    /** Hands `owner` what's thrown from now on, and what was kept for the next test meanwhile. */
    fun take(owner: Any, taken: (Throwable) -> Unit) {
        add.invoke(instance, owner, taken)
    }

    /** Stops handing `owner` what's thrown. */
    fun leave(owner: Any) {
        remove.invoke(instance, owner)
    }
}

/**
 * The app's main thread, for a view model's test without Android: the
 * test's own thread, which runs what comes back to `Dispatchers.Main`
 * whenever the test waits ([until], [end]). As in the app, a model's work
 * after a `withContext(io)` comes back to this one thread, where the test's
 * own steps run too, so nothing the model shows (its snapshot state, its
 * `TextFieldState`s) is ever changed from two threads at once.
 * `Dispatchers.Main.immediate`, `viewModelScope`'s, runs at once when it's
 * already on it, as Android's does.
 *
 * Started on the test's thread, in `@Before` ([start]), which it takes
 * as the main thread. Any snapshot state written on another thread
 * meanwhile fails the test as it [end]s: the model did on a worker what
 * the app would do on the main thread. So does an exception that a
 * coroutine threw and nothing caught, on whichever thread it ran, which
 * would close the app: it fails this test, and no later one. (One that a
 * thread of the test's own throws goes to the JVM's handler instead.)
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TestMainThread : MainCoroutineDispatcher() {
    /** The test's thread, from [start]. */
    @Volatile
    private var thread: Thread? = null

    /** What was dispatched to Main and waits for the test to wait. */
    private val waiting = LinkedBlockingQueue<Runnable>()

    /** Where and what snapshot state was written off the main thread. */
    private val offMain = CopyOnWriteArrayList<String>()

    /** What a coroutine threw that nothing caught. */
    private val uncaught = CopyOnWriteArrayList<Throwable>()

    private var writes: ObserverHandle? = null

    override val immediate: MainCoroutineDispatcher = Immediate()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        waiting.put(block)
    }

    override fun toString(): String = "TestMainThread"

    /** Takes this thread as the main thread, sets it as `Dispatchers.Main`, and starts watching for state written elsewhere and for exceptions nothing caught. */
    fun start() {
        val thread = Thread.currentThread()
        this.thread = thread
        UncaughtInCoroutines.take(this) { failure -> uncaught += failure }
        Dispatchers.setMain(this)

        writes = Snapshot.registerGlobalWriteObserver { state ->
            if (Thread.currentThread() != thread) {
                offMain += "${Thread.currentThread().name} wrote $state"
            }
        }
    }

    /**
     * Runs what comes to the main thread until `condition` holds, failing
     * after 10 s. What waits for it already runs first, as the app's main
     * thread runs it before the next tap reaches it: `condition` sees what
     * the screen would.
     */
    fun until(what: String, condition: () -> Boolean) {
        check(Thread.currentThread() == thread) { "Waiting for $what off the main thread" }
        val end = System.currentTimeMillis() + WAIT_MILLISECONDS

        while (true) {
            runWaiting(what, end)

            if (condition()) {
                return
            }

            check(System.currentTimeMillis() < end) { "Never: $what" }
            waiting.poll(LOOK_AGAIN_MILLISECONDS, TimeUnit.MILLISECONDS)?.run()
        }
    }

    /**
     * Lets `working` end, as what they were doing on other threads comes
     * back to Main even cancelled, then gives Main back, failing should any
     * state have been written off the main thread, or a coroutine have
     * thrown what nothing caught.
     */
    fun end(working: List<Job>) {
        try {
            until("the models' work ends") { working.all { it.isCompleted } }
        } finally {
            writes?.dispose()
            Dispatchers.resetMain()
            UncaughtInCoroutines.leave(this)
        }

        uncaught.firstOrNull()?.let { failure ->
            throw AssertionError("Thrown in a coroutine, and caught by nothing (${uncaught.size} in all)", failure)
        }

        check(offMain.isEmpty()) { "State written off the main thread:\n" + offMain.distinct().joinToString("\n") }
    }

    /** Runs what waits for the main thread now, and what that sends it meanwhile, until `end` at the latest: Main sent work forever. */
    private fun runWaiting(what: String, end: Long) {
        while (true) {
            val next = waiting.poll() ?: return
            next.run()
            check(System.currentTimeMillis() < end) { "Never: $what, as the main thread never ran out of work" }
        }
    }

    /** `Dispatchers.Main.immediate`: at once on the main thread, else after what waits for it. */
    private inner class Immediate : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher get() = this

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() != thread

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            this@TestMainThread.dispatch(context, block)
        }

        override fun toString(): String = "TestMainThread.immediate"
    }
}
