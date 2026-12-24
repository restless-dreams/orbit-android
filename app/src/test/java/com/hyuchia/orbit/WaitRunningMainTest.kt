package com.hyuchia.orbit

import androidx.compose.material3.Text
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch

/** A wait for what isn't on the screen sees what comes back to the main thread once the screen is idle ([waitRunningMainUntil]). */
@RunWith(AndroidJUnit4::class)
class WaitRunningMainTest {
    @get:Rule
    val compose = createComposeRule()

    /** Work that starts on the main thread, goes on on another, and ends on the main thread once the screen is idle, as a view model's does: whether it ended. */
    private fun workEndingOnMain(): () -> Boolean {
        compose.setContent { Text("Idle") }
        compose.waitForIdle()
        val elsewhere = CountDownLatch(1)
        var ended = false

        CoroutineScope(Dispatchers.Main.immediate).launch {
            withContext(Dispatchers.IO) { elsewhere.await() }
            ended = true
        }

        elsewhere.countDown()
        return { ended }
    }

    @Test
    fun `waitUntil alone never runs what comes back to the main thread once the screen is idle`() {
        val ended = workEndingOnMain()

        assertThrows(ComposeTimeoutException::class.java) { compose.waitUntil(timeoutMillis = 1_000) { ended() } }
    }

    @Test
    fun `waitRunningMainUntil runs it as it looks`() {
        val ended = workEndingOnMain()

        compose.waitRunningMainUntil(timeoutMillis = 10_000) { ended() }
    }
}
