package com.hyuchia.orbit.settings

import android.Manifest
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Settings' card for notifications that are off: its Allow asks Android the
 * first time, and whatever the prompt's answer, a no or the prompt backed out
 * of, nothing opens; the card stays, and its next Allow opens Orbit's
 * notification settings, where they're turned on.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "en-rUS")
class RemindersSettingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Android's permission prompt: what Allow asked for, answered by the test. */
    private val prompts = object : ActivityResultRegistry() {
        val asked = mutableListOf<Int>()

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            asked += requestCode
        }
    }

    private val application get() = ApplicationProvider.getApplicationContext<OrbitApplication>()

    /** The settings Settings shows: reminders on, and notifications not asked for yet. */
    private var settings by mutableStateOf(AppSettings(reminders = true, notificationsAsked = false))

    /** Allow tapped on the card, and Android's prompt answered with no. */
    private fun turnedDown() {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner { override val activityResultRegistry = prompts }) {
                // Its choices made as Settings makes them: kept by the settings, whatever becomes of the screen.
                OrbitTheme(dark = false) { RemindersSetting(settings, change = { update -> application.container.settings.choose(change = update) }) }
            }
        }

        compose.onNodeWithText("Allow").performClick()
        compose.runOnIdle { assertEquals(1, prompts.asked.size) }
        compose.runOnIdle { prompts.dispatchResult(prompts.asked.single(), false) }
        compose.waitForIdle()

        // Read afresh until it's kept, as it's written in the background: one reading that starts while it's written
        // can go on without it.
        compose.waitRunningMainUntil(60_000) { runBlocking { application.container.settings.settings.first().notificationsAsked } }
    }

    @Test
    fun `turned down the first time, nothing opens`() {
        shadowOf(compose.activity.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        turnedDown()
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun `the prompt backed out of, or Android not asking, opens nothing either`() {
        // Android says no without asking, or the prompt is backed out of: neither would ask again, and they can't be told apart.
        shadowOf(compose.activity.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, false)
        turnedDown()
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun `asked once, the card's next Allow opens Orbit's notification settings`() {
        turnedDown()
        // As Settings has it from the settings kept.
        settings = settings.copy(notificationsAsked = true)
        compose.onNodeWithText("Allow").performClick()
        compose.runOnIdle { assertEquals(1, prompts.asked.size) }
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(application).nextStartedActivity?.action)
    }
}
