package com.hyuchia.orbit.map

import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.R
import com.hyuchia.orbit.media.RecorderPhase
import com.hyuchia.orbit.media.VoiceRecorder
import com.hyuchia.orbit.media.rememberVoiceRecorder
import com.hyuchia.orbit.media.soundTime
import com.hyuchia.orbit.privacy.LocalMapLocked
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The voice memo's recorder ([RecorderSheet]): a private map that locks
 * over it pauses its take, which waits under the cover until it's tapped
 * again; and its buttons fit the narrowest window Android makes and a phone
 * on its side, in every language, with the largest text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w900dp-h900dp-mdpi")
class RecorderSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val folder = File(context.cacheDir, "recordings")

    /** The recorder's clock, never moved on: these tests look at its buttons and its phase. */
    private val clock = CoroutineScope(StandardTestDispatcher())

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `Lock now pauses a take being recorded, and it goes on only once it's tapped again`() {
        var locked by mutableStateOf(false)
        var recorder: VoiceRecorder? = null

        compose.setContent {
            CompositionLocalProvider(LocalMapLocked provides locked) {
                val recording = rememberVoiceRecorder(folder, { Long.MAX_VALUE }, clock)
                recorder = recording
                PausesAway(recording.phase) { recording.pause() }
            }
        }

        val recording = compose.runOnIdle { recorder!!.also { assertTrue(it.record()) } }
        assertEquals(RecorderPhase.Recording, recording.phase)

        // Ctrl+L, or the menu's Lock now, with the recorder open: the cover comes over it, and the microphone hears no more.
        locked = true
        compose.waitForIdle()
        assertEquals(RecorderPhase.Paused, recording.phase)

        // Unlocked, the take waits, paused, for the person to go on.
        locked = false
        compose.waitForIdle()
        assertEquals(RecorderPhase.Paused, recording.phase)

        compose.runOnIdle { assertTrue(recording.record()) }
        assertEquals(RecorderPhase.Recording, recording.phase)
        compose.runOnIdle { recording.release() }
    }

    @Test
    fun `a take that starts under the lock's cover is paused at once`() {
        var recorder: VoiceRecorder? = null

        compose.setContent {
            CompositionLocalProvider(LocalMapLocked provides true) {
                val recording = rememberVoiceRecorder(folder, { Long.MAX_VALUE }, clock)
                recorder = recording
                PausesAway(recording.phase) { recording.pause() }
            }
        }

        val recording = compose.runOnIdle { recorder!!.also { it.record() } }
        compose.waitForIdle()
        assertEquals(RecorderPhase.Paused, recording.phase)
        compose.runOnIdle { recording.release() }
    }

    @Test
    fun `the microphone allowed once the lock came over the recorder starts nothing, and allowed in the open it records`() {
        var locked by mutableStateOf(false)
        var recorder: VoiceRecorder? = null
        var press: (() -> Unit)? = null
        var refused: Boolean? = null

        // Android's permission dialog, which stays up until the test answers it.
        val asked = mutableListOf<Int>()

        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked += requestCode
            }
        }

        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }

        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, LocalMapLocked provides locked) {
                val recording = rememberVoiceRecorder(folder, { Long.MAX_VALUE }, clock)
                recorder = recording
                press = rememberRecordPress(recording, onStarting = {}, onPressed = {}, onRefused = { refused = it })
            }
        }

        // Record, with no microphone yet: Android asks. Meanwhile the screen goes off, and private maps lock.
        compose.runOnIdle { press!!() }
        assertEquals(1, asked.size)
        locked = true
        compose.waitForIdle()

        // Allowed with the lock over the sheet: nothing records.
        compose.runOnIdle { registry.dispatchResult(asked.single(), true) }
        compose.waitForIdle()
        assertEquals(false, refused)
        assertEquals(RecorderPhase.Ready, recorder!!.phase)

        // Unlocked, the same answer records, as it always did.
        locked = false
        compose.waitForIdle()
        compose.runOnIdle { press!!() }
        assertEquals(2, asked.size)
        compose.runOnIdle { registry.dispatchResult(asked.last(), true) }
        compose.waitForIdle()
        assertEquals(RecorderPhase.Recording, recorder.phase)
        compose.runOnIdle { recorder.release() }
    }

    @Test
    fun `on a short screen the buttons go beside the waveform only while it keeps its room`() {
        // A phone on its side: as wide as they like.
        assertEquals(360.dp, shortControlsWidth(592.dp))
        // About 400 by 300 dp, inside the sheet's margins: the waveform keeps its room, the buttons take the rest.
        assertEquals(168.dp, shortControlsWidth(352.dp))
        assertTrue(shortControlsWidth(352.dp)!! >= SmallestRecordingControls)
        // Narrower than that, they go under the waveform.
        assertNull(shortControlsWidth(300.dp))
    }

    @Test
    fun `the buttons are whole, a touch's size and apart, however narrow the window`() = buttons(fontScale = 1f)

    @Test
    fun `with the largest text, the buttons and their words are whole, however narrow the window`() = buttons(fontScale = 2f)

    @Test
    @Config(qualifiers = "+es")
    fun `in Spanish, with the largest text, the buttons and their words are whole, however narrow the window`() = buttons(fontScale = 2f)

    @Test
    @Config(qualifiers = "+pt-rBR")
    fun `in Brazilian Portuguese, with the largest text, the buttons and their words are whole, however narrow the window`() = buttons(fontScale = 2f)

    /** The recorder's buttons, and the take's once it's finished, at the widths a phone, a phone on its side, a split screen and the narrowest window give them. */
    private fun buttons(fontScale: Float) {
        var width by mutableStateOf(363.dp)
        var finished by mutableStateOf(false)
        val take = TakePlayer(context, clock)

        compose.setContent {
            OrbitTheme(dark = false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    val recorder = rememberVoiceRecorder(folder, { Long.MAX_VALUE }, clock)

                    Column(Modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally) {
                        RecorderClock(recorder, take, short = false)

                        if (finished) {
                            TakeControls(take, ready = true, saving = false, onAgain = {}, onSave = {})
                        } else {
                            RecordingControls(recorder, enabled = true, onRecord = {}, onDiscard = {}, onFinish = {})
                        }
                    }
                }
            }
        }

        // A phone's sheet, a phone on its side beside its waveform (about 400 by 300 dp), and the narrowest window Android
        // makes, 220 dp, inside the sheet's margins.
        val widths = listOf<Dp>(363.dp, shortControlsWidth(352.dp)!!, 172.dp, SmallestRecordingControls)

        for (shown in widths) {
            width = shown
            finished = false
            compose.waitForIdle()
            val names = listOf(R.string.audio_discard, R.string.audio_record, R.string.audio_finish_recording).map(context::getString)
            whole(shown, names.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() })

            // The take's time, big, on one line, shrunk to fit if it must.
            val time = compose.onNodeWithContentDescription(soundTime(0)).getUnclippedBoundsInRoot()
            val tapToRecord = compose.onNodeWithText(context.getString(R.string.audio_tap_to_record)).getUnclippedBoundsInRoot()
            assertTrue("The time is cut off at $shown: $time", time.left >= 0.dp && time.right <= shown)
            assertTrue("The time is on more than one line at $shown: $time", time.height < tapToRecord.height * 4)

            finished = true
            compose.waitForIdle()
            val play = compose.onNodeWithContentDescription(context.getString(R.string.audio_play)).getUnclippedBoundsInRoot()
            val labels = listOf(R.string.audio_record_again, R.string.audio_save).map(context::getString)
            val takeButtons = labels.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
            whole(shown, listOf(play) + takeButtons)

            for ((label, button) in labels.zip(takeButtons)) {
                val words = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue("“$label” is cut off at $shown: $words in $button", words.left >= button.left && words.right <= button.right && words.top >= button.top && words.bottom <= button.bottom)
            }
        }

        compose.runOnIdle { take.release() }
    }

    /** Each of `buttons` is inside the window's `width`, a touch's size at least, and over none of the others. */
    private fun whole(width: Dp, buttons: List<DpRect>) {
        for (button in buttons) {
            assertTrue("A button is cut off at $width: $button", button.left >= 0.dp && button.right <= width)
            assertTrue("A button is smaller than a touch at $width: $button", button.width >= 48.dp && button.height >= 48.dp)
        }

        for ((index, button) in buttons.withIndex()) {
            for (later in buttons.drop(index + 1)) {
                val apart = button.right <= later.left || later.right <= button.left || button.bottom <= later.top || later.bottom <= button.top
                assertTrue("Two buttons overlap at $width: $button, $later", apart)
            }
        }
    }
}
