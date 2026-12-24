package com.hyuchia.orbit.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.IdeaDate
import com.hyuchia.orbit.map.NotificationsState
import com.hyuchia.orbit.map.rememberNotificationsState
import com.hyuchia.orbit.reminders.REMINDERS_CHANNEL
import com.hyuchia.orbit.ui.NoticeButton
import com.hyuchia.orbit.ui.NoticeCard
import com.hyuchia.orbit.ui.rememberTimeWords

/**
 * Reminders, on or off on this device, and, while they're on and Orbit may
 * not post notifications, a card that says so and asks for them: Android's
 * own question the first time, and Orbit's notification settings after that,
 * where only the phone's owner can turn them back on.
 */
@Composable
internal fun RemindersSetting(settings: AppSettings, change: ((AppSettings) -> AppSettings) -> Unit) {
    val context = LocalContext.current
    val notifications = rememberNotificationsState()

    val openSettings = {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }

    // Orbit's reminders turned off on their own, its other notifications on: their own switch is where they go on again.
    val openReminderSettings = {
        context.startActivity(
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, REMINDERS_CHANNEL),
        )
    }

    // Turned down, or the prompt backed out of, that's the answer: nothing else opens, and the card stays, its Allow
    // opening Orbit's notification settings from then on.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        change { it.copy(notificationsAsked = true) }

        // Allowed from the prompt, which leaves Orbit on screen: the reminders that waited for it show now.
        if (granted) {
            (context.applicationContext as OrbitApplication).showWaitingReminders()
        }
    }

    SettingToggle(
        stringResource(R.string.settings_reminders),
        stringResource(R.string.settings_reminders_description, rememberTimeWords().clock(IdeaDate.REMINDER_TIME)),
        settings.reminders,
        onChange = { on -> change { it.copy(reminders = on) } },
    )

    if (settings.reminders && notifications != NotificationsState.Allowed) {
        val remindersOff = notifications == NotificationsState.RemindersOff

        NoticeCard(
            icon = Icons.Outlined.NotificationsOff,
            title = stringResource(if (remindersOff) R.string.settings_reminder_notifications_off else R.string.settings_reminders_notifications_off),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            body = {
                Text(stringResource(if (remindersOff) R.string.settings_reminder_notifications_off_description else R.string.settings_reminders_notifications_off_description))
            },
            actions = {
                NoticeButton(stringResource(R.string.reminders_ask_allow), onClick = {
                    if (remindersOff) {
                        openReminderSettings()
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !settings.notificationsAsked) {
                        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openSettings()
                    }
                })
            },
        )
    }
}
