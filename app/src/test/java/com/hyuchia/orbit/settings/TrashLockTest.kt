package com.hyuchia.orbit.settings

import android.app.KeyguardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.filesLock
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The trash restoring or deleting a private map for good while private maps
 * lock with Orbit away, as the screen goes off: the files take a moment, and
 * the screen hears of the lock only once it's back. What it says then names
 * the map as they are then, by its cover, never by its title.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class TrashLockTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private val screen = object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle get() = registry
    }

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** A private map in the trash, unlocked, with the trash open on it. */
    private fun trashWithAPrivateMap(hiding: Boolean = false) {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.container.privateMaps.refreshScreenLock()

        runBlocking {
            val maps = app.container.maps
            maps.load()
            val id = maps.create("Secret journal")
            maps.setPrivate(id, true)
            maps.delete(id)
        }

        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }

        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen, LocalAppSettings provides AppSettings(dynamicColor = false, hideLockedPrivateMaps = hiding)) {
                OrbitTheme(dark = false) { TrashScreen(onOpen = {}, onBack = {}) }
            }
        }

        compose.waitUntil(timeoutMillis = 20_000) { shows("Secret journal") }
    }

    /** Runs `act`, which starts changing the trash, with its files held until private maps have locked with Orbit away; then Orbit comes back. */
    private fun lockingAwayWhile(act: () -> Unit) {
        val files = app.container.maps.filesLock()
        runBlocking { files.lock() }
        act()
        compose.waitForIdle()

        // Away: the screen stops hearing what changes, and the screen going off locks private maps.
        compose.runOnUiThread {
            screen.registry.currentState = Lifecycle.State.CREATED
            app.container.privateMaps.lock.screenOff()
        }

        compose.waitForIdle()
        files.unlock()
        compose.waitRunningMainUntil(timeoutMillis = 20_000) { app.container.maps.trash.value.isEmpty() }
        compose.waitForIdle()

        compose.runOnUiThread { screen.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
    }

    @Test
    fun `a private map restored as private maps lock away isn't named by the message`() {
        trashWithAPrivateMap()

        lockingAwayWhile { compose.onNodeWithContentDescription("Restore “Secret journal”").performClick() }

        assertTrue(app.container.privateMaps.view.value.locked)
        assertFalse(shows("Secret journal"))
        assertTrue(shows("Restored “Private map”"))
    }

    @Test
    fun `a private map deleted for good as private maps lock away isn't named by the message`() {
        trashWithAPrivateMap()
        compose.onNodeWithContentDescription("Delete “Secret journal” for good").performClick()
        compose.waitForIdle()

        lockingAwayWhile { compose.onNodeWithText("Delete for good").performClick() }

        assertFalse(shows("Secret journal"))
        assertTrue(shows("Deleted “Private map” for good"))
    }

    @Test
    fun `while private maps hide, one restored as they lock away isn't spoken of at all`() {
        trashWithAPrivateMap(hiding = true)

        lockingAwayWhile { compose.onNodeWithContentDescription("Restore “Secret journal”").performClick() }

        assertFalse(shows("Secret journal"))
        assertFalse(shows("Restored"))
    }

    @Test
    fun `unlocked, the message names the map it restored`() {
        trashWithAPrivateMap()

        compose.onNodeWithContentDescription("Restore “Secret journal”").performClick()
        compose.waitUntil(timeoutMillis = 20_000) { shows("Restored “Secret journal”") }
    }
}
