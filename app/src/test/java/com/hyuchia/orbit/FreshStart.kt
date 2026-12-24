package com.hyuchia.orbit

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.internal.ClassTracker
import org.robolectric.internal.ShadowProvider
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.lang.reflect.Field
import java.util.function.Supplier
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

private const val IN_THE_TEST = "during this test"

private const val AFTER_THE_TEST_BEFORE =
    "after the test before this one had ended (on a thread a test left running, or in a test that runs without Robolectric)"

private const val AFTER_THE_LAST_TEST = "after the last test on Robolectric had ended"

/**
 * What each Robolectric test starts with, of what the tests of one JVM
 * share and Robolectric doesn't reset between them, as Orbit starts afresh
 * on a phone in a process of its own: Compose's dispatcher for the main
 * thread running, an exception nothing caught failing a test rather than
 * ending the JVM, and the settings of a fresh install. Robolectric calls it
 * as each test begins, on its main thread, in the test's own sandbox
 * (`META-INF/services/org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin`).
 *
 * What it resets is kept to themselves by the libraries and the app, so it's
 * found by name: should one of them change, every test fails here, naming
 * what it couldn't find, rather than fail now and then for what it's for.
 */
class FreshStart : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val handler = UncaughtInTests()

        current = handler
        Thread.setDefaultUncaughtExceptionHandler(handler)
        composeMainDispatcherRuns()
        settingsAfresh()

        // The handler before this one is the last test's, from whichever sandbox it ran in: what came to it once that test had ended fails this one.
        (before as? Supplier<*>)?.get()?.let { throw it as Throwable }
    }

    /**
     * Compose's dispatcher for the main thread ([AndroidUiDispatcher.Main],
     * which Compose's notices of state changed outside a composition go
     * through) is one for the whole JVM. It runs what it's sent in a message
     * it posts to the main looper, and posts no other until that one runs.
     * Robolectric drops what the main looper still had as each test ends, so
     * a test that ends with something on its way there (state written by a
     * coroutine cancelled as the screen closed, say) leaves it waiting for a
     * message that never comes: from then on it runs nothing, in every later
     * test. Here it runs what it was left with, as the main thread would have,
     * and posts again for what's sent to it next.
     */
    private fun composeMainDispatcherRuns() {
        val main = AndroidUiDispatcher::class.java.field("Main\$delegate").get(null) as Lazy<*>

        if (!main.isInitialized()) {
            return
        }

        val dispatcher = (main.value as CoroutineContext)[ContinuationInterceptor] as AndroidUiDispatcher
        val posted = AndroidUiDispatcher::class.java.field("scheduledTrampolineDispatch")
        val postedForFrame = AndroidUiDispatcher::class.java.field("scheduledFrameDispatch")
        val lock = AndroidUiDispatcher::class.java.field("lock").get(dispatcher)!!

        val waiting = synchronized(lock) {
            val waiting = posted.getBoolean(dispatcher) || postedForFrame.getBoolean(dispatcher)
            posted.setBoolean(dispatcher, false)
            postedForFrame.setBoolean(dispatcher, false)
            waiting
        }

        if (!waiting) {
            return
        }

        AndroidUiDispatcher::class.java.getDeclaredMethod("performTrampolineDispatch").apply { isAccessible = true }.invoke(dispatcher)

        // What it was sent as it ran posted again, and Robolectric resets the main looper once more before the test.
        synchronized(lock) {
            posted.setBoolean(dispatcher, false)
            postedForFrame.setBoolean(dispatcher, false)
        }
    }

    /**
     * The app's settings are one store for its process, as Android wants a
     * file's, and the JVM's tests are one process: each would see what the
     * tests before it chose, in the first one's files. Each starts with a
     * store of its own instead, in its own files, as a fresh install has.
     */
    private fun settingsAfresh() {
        val delegate = Class.forName("com.hyuchia.orbit.data.SettingsKt").field("settingsStore\$delegate").get(null)
        val store = delegate.javaClass.field("INSTANCE")

        synchronized(delegate.javaClass.field("lock").get(delegate)!!) {
            store.set(delegate, null)
        }
    }

    /**
     * Fails the test that ends with what its threads threw and nothing
     * caught, after its own failure if it has one. Robolectric resets what
     * each [ShadowProvider] keeps as each test ends, and fails the test with
     * what one throws (`META-INF/services/org.robolectric.internal.ShadowProvider`);
     * this one shadows nothing.
     */
    class AsEachTestEnds : ShadowProvider {
        override fun reset(classTracker: ClassTracker) {
            val handler = current ?: return

            // An app's crash log passes on to the handler it found: between tests, and in the tests without Robolectric, this one is there.
            Thread.setDefaultUncaughtExceptionHandler(handler)
            handler.take(IN_THE_TEST)?.let { throw it }
        }

        override fun getProvidedPackageNames(): Array<String> = emptyArray()

        override fun getShadows(): Collection<Map.Entry<String, String>> = emptyList()
    }

    private companion object {
        /** The handler of the test that runs in this sandbox now, or ran in it last. */
        @Volatile
        var current: UncaughtInTests? = null

        init {
            Runtime.getRuntime().addShutdownHook(Thread(::leftAtTheEnd, "Uncaught after the last test"))
        }

        /**
         * What was thrown once the last test had ended, with no test left
         * to fail: it's written out, and the JVM ends with exit value 1,
         * which fails the test task once every test's result is in.
         */
        private fun leftAtTheEnd() {
            val left = current?.take(AFTER_THE_LAST_TEST) ?: return

            // Past any test runner that takes over System.err, as the app's crash log writes it.
            left.printStackTrace(PrintStream(FileOutputStream(FileDescriptor.err), true))
            Runtime.getRuntime().halt(1)
        }
    }
}

/**
 * Where an exception nothing caught on a thread goes, from the start of
 * the test it was made for until the next test on Robolectric starts. As
 * the JVM's own handler does, it writes the exception out as it comes; then
 * it keeps it until a test fails with it: its own as it ends, or the next
 * one as that one starts. A handler of its own for each test also has the
 * crash log of each test's app pass on to that test's, rather than through
 * the crash logs of every app before it.
 *
 * The next test's handler can be another sandbox's, of another class, so
 * it takes what's left here as a [Supplier], which is the JVM's own.
 */
private class UncaughtInTests :
    Thread.UncaughtExceptionHandler,
    Supplier<Throwable?> {
    /** What was thrown and hasn't failed a test yet, each with the name of its thread. */
    private val waiting = mutableListOf<Pair<String, Throwable>>()

    /** Whether the next test took what was left here: what comes after goes on to the handler there is then. */
    private var handedOver = false

    override fun uncaughtException(thread: Thread, failure: Throwable) {
        val next = synchronized(this) {
            if (handedOver) {
                Thread.getDefaultUncaughtExceptionHandler()?.takeIf { it !== this }
            } else {
                waiting += thread.name to failure
                null
            }
        }

        if (next != null) {
            next.uncaughtException(thread, failure)
        } else {
            System.err.print("Exception in thread \"${thread.name}\" ")
            failure.printStackTrace()
        }
    }

    /** What's waiting, as one failure that says it was thrown [whenThrown], and nothing waiting after it. */
    fun take(whenThrown: String): AssertionError? {
        val taken = synchronized(this) { waiting.toList().also { waiting.clear() } }

        return taken
            .map { (thread, failure) -> AssertionError("Thrown on the thread \"$thread\" $whenThrown, and caught by nothing", failure) }
            .reduceOrNull { first, next -> first.apply { addSuppressed(next) } }
    }

    /** What came here once its test had ended, for the next test as it starts: from then on, it takes nothing more. */
    override fun get(): Throwable? {
        synchronized(this) {
            handedOver = true
        }

        return take(AFTER_THE_TEST_BEFORE)
    }
}

/** The field `name` declared here, to read and write: one that's missing fails the test, naming it. */
private fun Class<*>.field(name: String): Field = runCatching { getDeclaredField(name).apply { isAccessible = true } }.getOrElse { missing ->
    throw IllegalStateException("$name isn't in $this any longer: FreshStart needs to follow it", missing)
}
