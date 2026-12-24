package com.hyuchia.orbit

import android.os.Looper
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier
import org.junit.runners.Suite
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.concurrent.thread

/**
 * What each Robolectric test starts with ([FreshStart]), whatever the test
 * before it in the JVM left behind: each test that leaves something runs
 * first, then the one that would see it, in one JVM.
 */
@RunWith(Suite::class)
@Suite.SuiteClasses(
    FreshStartTest.StateWrittenAsTheScreenCloses::class,
    FreshStartTest.ComposeMainDispatcherRuns::class,
    FreshStartTest.SettingsChosen::class,
    FreshStartTest.SettingsAsInstalled::class,
    FreshStartTest.CrashesOnOtherThreads::class,
)
class FreshStartTest {
    /**
     * Ends with state written as its screen closes, which Compose's
     * dispatcher for the main thread is sent to tell of once Robolectric
     * has run the main looper for the last time in the test: as a message
     * over a sheet, whose wait for its answer ends as the screen does.
     */
    @RunWith(AndroidJUnit4::class)
    class StateWrittenAsTheScreenCloses {
        @get:Rule
        val compose = createComposeRule()

        @Test
        fun `a state written as the screen closes`() {
            val closed = mutableStateOf(false)

            compose.setContent {
                LaunchedEffect(Unit) {
                    try {
                        awaitCancellation()
                    } finally {
                        closed.value = true
                    }
                }
            }
        }
    }

    /** Compose's dispatcher for the main thread runs what it's sent, and with it Compose hears of state written outside a screen. */
    @RunWith(AndroidJUnit4::class)
    class ComposeMainDispatcherRuns {
        @get:Rule
        val compose = createComposeRule()

        @Test
        fun `state written outside the screen is told of, and Compose's dispatcher for the main thread runs`() {
            // A screen, so Compose follows state written outside one, even with nothing before this test.
            compose.setContent { }
            val state = mutableStateOf(0)
            val told = mutableListOf<Set<Any>>()
            val observer = Snapshot.registerApplyObserver { changed, _ -> told += changed }

            try {
                state.value = 1
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue("Compose never heard of the state written", told.any { state in it })
            } finally {
                observer.dispose()
            }

            var ran = false
            CoroutineScope(AndroidUiDispatcher.Main).launch { ran = true }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Compose's dispatcher for the main thread ran nothing", ran)
        }
    }

    /** Chooses settings other than a fresh install's, kept as the app keeps them. */
    @RunWith(AndroidJUnit4::class)
    @Config(application = OrbitApplication::class)
    class SettingsChosen {
        @Test
        fun `settings chosen`() {
            val settings = ApplicationProvider.getApplicationContext<OrbitApplication>().container.settings
            assertTrue(runBlocking { settings.update { it.copy(haptics = false, notificationsAsked = true) } })
            assertEquals(AppSettings(haptics = false, notificationsAsked = true), runBlocking { settings.settings.first() })
        }
    }

    @RunWith(AndroidJUnit4::class)
    @Config(application = OrbitApplication::class)
    class SettingsAsInstalled {
        @Test
        fun `the settings are a fresh install's`() {
            val settings = ApplicationProvider.getApplicationContext<OrbitApplication>().container.settings
            assertEquals(AppSettings(), runBlocking { settings.settings.first() })
        }
    }

    /**
     * An exception nothing caught on a thread of a test's own fails the test
     * it was thrown in, or the next one on Robolectric if it came once that
     * test had ended, with the JVM and the tests after it going on. Each
     * runs tests of its own on Robolectric, to see them fail.
     */
    class CrashesOnOtherThreads {
        @Test
        fun `an exception nothing caught on another thread fails the test it was thrown in`() {
            val failure = failureOf(CrashOnAWorker::class.java)

            assertEquals("Thrown on the thread \"Worker\" during this test, and caught by nothing", failure?.message)
            assertEquals("A crash at work", failure?.cause?.message)
        }

        @Test
        fun `one thrown once the test had ended fails the next test, and no later one`() {
            assertNull(failureOf(Passes::class.java))
            val crash = IllegalStateException("A crash between tests")

            // Between tests on Robolectric, as in a test that runs without it, or on a thread a test left running.
            thread(name = "Worker") { throw crash }.join()

            val failure = failureOf(Passes::class.java)
            assertTrue(failure?.message, failure?.message.orEmpty().startsWith("Thrown on the thread \"Worker\" after the test before this one had ended"))
            assertSame(crash, failure?.cause)
            assertNull(failureOf(Passes::class.java))
        }

        /** What [probe]'s test failed with, run on Robolectric as Gradle runs it, or null if it passed. */
        private fun failureOf(probe: Class<*>): Throwable? {
            val failures = mutableListOf<Throwable>()

            val notifier = RunNotifier().apply {
                addListener(
                    object : RunListener() {
                        override fun testFailure(failure: Failure) {
                            failures += failure.exception
                        }
                    },
                )
            }

            RobolectricTestRunner(probe).run(notifier)
            assertTrue("$probe failed more than once: $failures", failures.size <= 1)
            return failures.singleOrNull()
        }
    }

    /** Throws on a thread of its own, with the app's crash log there: the crash log still keeps what it threw. */
    @Ignore("CrashesOnOtherThreads runs it, to see it fail")
    @Config(application = OrbitApplication::class)
    class CrashOnAWorker {
        @Test
        fun `an exception nothing caught on another thread`() {
            val app = ApplicationProvider.getApplicationContext<OrbitApplication>()
            thread(name = "Worker") { throw IllegalStateException("A crash at work") }.join()
            assertTrue(app.container.crashes.reports().single().text().contains("Thread: Worker"))
        }
    }

    /** Does nothing: it passes, unless something thrown before it fails it. */
    @Ignore("CrashesOnOtherThreads runs it, to see what fails it")
    class Passes {
        @Test
        fun `nothing at all`() = Unit
    }
}
