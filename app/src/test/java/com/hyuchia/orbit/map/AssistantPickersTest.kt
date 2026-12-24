package com.hyuchia.orbit.map

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.testConnection
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The photo and file pickers of the assistant's field
 * ([rememberAssistantPickers]), answered through a stand-in for Android's
 * activity results: a picker opened before private maps lock, answered
 * after, adds nothing to the draft that went with the lock, nor to the one
 * the person finds as they unlock.
 */
@RunWith(AndroidJUnit4::class)
class AssistantPickersTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val attachments = AssistantAttachments(scope, AssistantFiles { name, _ -> Attachment(name, "image/jpeg", "clean".toByteArray()) }) { testConnection }
    private val draftGone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var covered by mutableStateOf(false)
    private lateinit var pickers: AssistantPickers

    /** Android's activity results, as the pickers ask for them: each picker opened, by its request's code. */
    private val results = object : ActivityResultRegistry() {
        val opened = mutableListOf<Int>()

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            opened += requestCode
        }
    }

    private val picked: Uri = Uri.fromFile(File(context.cacheDir, "secret.png").apply { writeBytes(byteArrayOf(1, 2, 3)) })

    @After
    fun cleanUp() {
        scope.cancel()
    }

    private fun showing() {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner { override val activityResultRegistry = results }) {
                pickers = rememberAssistantPickers({ attachments.clears }, covered = covered, draftGone = draftGone) { uris -> attachments.add(uris, context.contentResolver) { _, _ -> } }
            }
        }
    }

    /** The picker opened last answers with `uris`, as the person picks them. */
    private fun picks(vararg uris: Uri) {
        compose.runOnIdle { results.dispatchResult(results.opened.last(), uris.toList()) }
        compose.waitRunningMainUntil(10_000) { attachments.adding == 0 }
        compose.waitForIdle()
    }

    @Test
    fun `a photo picked while the picker was open adds it`() {
        showing()
        compose.runOnIdle { pickers.addPhotos() }

        picks(picked)

        compose.waitRunningMainUntil(10_000) { attachments.added.size == 1 }
        assertEquals(listOf("secret.png"), attachments.added.map { it.name })
    }

    @Test
    fun `private maps locking while the photo picker is open, then a photo picked, adds nothing to the draft found on unlocking`() {
        showing()
        compose.runOnIdle { pickers.addPhotos() }

        // Away in the picker, the screen turns off: private maps lock, and the draft goes with them.
        compose.runOnIdle {
            attachments.clear()
            draftGone.tryEmit(Unit)
        }

        picks(picked)

        assertTrue(attachments.added.isEmpty())
        assertTrue(attachments.askFirst.isEmpty())
    }

    @Test
    fun `a file picked after the draft went, before the screen heard of it, adds nothing`() {
        showing()
        compose.runOnIdle { pickers.addFiles() }

        // The draft went as private maps locked, and the picker answers before the screen hears of it.
        compose.runOnIdle { attachments.clear() }
        picks(picked)

        assertTrue(attachments.added.isEmpty())
    }

    @Test
    fun `a file picked while the map's lock covers it adds nothing`() {
        showing()
        compose.runOnIdle { pickers.addFiles() }

        compose.runOnIdle { covered = true }
        picks(picked)

        assertTrue(attachments.added.isEmpty())
    }
}
