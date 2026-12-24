package com.hyuchia.orbit.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.ui.OrbitSnackbarHost
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What a backup came to, as Settings leaves or Orbit goes away just as it's
 * said: a warning that never had its time on screen is said again once
 * Settings is back, and one that had it isn't.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class BackupOutcomeShownTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private val screen = object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle get() = registry
    }

    private var settingsOpen by mutableStateOf(true)

    private val warning = "Orbit couldn't write the backup there."

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun settings() {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen, LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    if (settingsOpen) {
                        val snackbars = remember { SnackbarHostState() }

                        Column {
                            MapSafety(onTrash = {}, snackbars = snackbars)
                            OrbitSnackbarHost(snackbars)
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
    }

    /** A backup that fails once `ends` is completed. */
    private fun failingBackup(ends: CompletableDeferred<Unit>) {
        app.container.backups.start(MapBackups.Work.Exporting) {
            ends.await()
            MapBackups.Outcome(warning, problem = true)
        }
    }

    /** Lets the backup end, and waits for its outcome, without Settings hearing of it yet. */
    private fun end(ends: CompletableDeferred<Unit>) {
        ends.complete(Unit)

        while (app.container.backups.outcome.value == null) {
            Thread.sleep(5)
        }
    }

    @Test
    fun `Back just as a backup's warning comes leaves it to say once Settings opens again`() {
        settings()
        val ends = CompletableDeferred<Unit>()
        failingBackup(ends)
        end(ends)

        // Back, in the same moment: Settings goes before the warning is ever drawn.
        settingsOpen = false
        compose.waitForIdle()
        assertFalse(shows(warning))

        settingsOpen = true
        compose.waitUntil(timeoutMillis = 5_000) { shows(warning) }
    }

    @Test
    fun `a warning that comes while Orbit is away waits for it to come back`() {
        settings()
        compose.runOnUiThread { screen.registry.currentState = Lifecycle.State.CREATED }
        val ends = CompletableDeferred<Unit>()
        failingBackup(ends)
        end(ends)
        compose.waitForIdle()

        // Longer than any message shows: one shown meanwhile would be gone, never seen.
        compose.mainClock.advanceTimeBy(30_000)
        compose.waitForIdle()

        compose.runOnUiThread { screen.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(timeoutMillis = 5_000) { shows(warning) }
    }

    @Test
    fun `a warning that had its time on screen is said once`() {
        settings()
        val ends = CompletableDeferred<Unit>()
        failingBackup(ends)
        end(ends)
        compose.waitUntil(timeoutMillis = 5_000) { shows(warning) }

        compose.mainClock.advanceTimeBy(30_000)
        compose.waitForIdle()
        assertFalse(shows(warning))

        settingsOpen = false
        compose.waitForIdle()
        settingsOpen = true
        compose.waitForIdle()

        assertFalse(shows(warning))
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { app.container.backups.outcome.value == null }
    }
}
