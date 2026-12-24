package com.hyuchia.orbit.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.container
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The question about notifications, as the first date is set: however it's
 * answered, it's remembered as asked, even as it closes at once, or the
 * screen is made again just after.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "en-rUS")
class NotificationsAskTest {
    @get:Rule
    val compose = createComposeRule()

    private val restoration = StateRestorationTester(compose)

    /**
     * Waits for the settings to say Orbit asked, as they're written in the background: slowly the first time in a
     * test, as the settings load. They're read afresh each time: one reading that starts while they're written
     * can go on without it.
     */
    private fun assertAsked() {
        compose.waitRunningMainUntil(60_000) { runBlocking { ApplicationProvider.getApplicationContext<OrbitApplication>().container.settings.settings.first().notificationsAsked } }
    }

    @Test
    fun `not now is remembered as the question closes`() {
        var showing by mutableStateOf(true)

        compose.setContent {
            OrbitTheme(dark = false) {
                if (showing) {
                    NotificationsAsk(onDone = { showing = false })
                }
            }
        }

        compose.onNodeWithText("Not now").performClick()
        compose.waitForIdle()
        assertAsked()
    }

    @Test
    fun `not now is remembered with the screen made again just after`() {
        restoration.setContent {
            var showing by rememberSaveable { mutableStateOf(true) }

            OrbitTheme(dark = false) {
                if (showing) {
                    NotificationsAsk(onDone = { showing = false })
                }
            }
        }

        compose.onNodeWithText("Not now").performClick()
        restoration.emulateSavedInstanceStateRestore()
        assertAsked()
    }
}
