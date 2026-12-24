package com.hyuchia.orbit

import android.os.Looper
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.Shadows.shadowOf

/**
 * Waits until `condition` holds, running what came to Android's main thread
 * each time it looks, for a wait on anything but what the screen shows: a
 * view model's state, a file, a fake's flag, the settings. On Robolectric,
 * `Dispatchers.Main` is the main looper, which Robolectric keeps paused, and
 * `waitUntil` alone only moves Compose's clock: it runs the main looper only
 * as it reads the screen, so what comes back to Main once the screen is idle
 * would wait there until the wait gave up. A wait for what the screen shows
 * needs no more than `waitUntil`.
 */
fun ComposeTestRule.waitRunningMainUntil(timeoutMillis: Long = 1_000, condition: () -> Boolean) {
    waitUntil(timeoutMillis) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }
}
