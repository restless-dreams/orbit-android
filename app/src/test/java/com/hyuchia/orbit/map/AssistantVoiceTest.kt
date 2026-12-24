package com.hyuchia.orbit.map

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.voice.TestRecognizer
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The assistant's microphone ([rememberAssistantVoice]), through a stand-in
 * speech service ([TestRecognizer]): Orbit leaving the screen, the map's
 * lock covering it, and the draft going as private maps lock each stop it
 * at once, the words being said left out; nothing heard after joins the
 * field, from the speech service or another app's listening screen, and it
 * doesn't listen again by itself.
 */
@RunWith(AndroidJUnit4::class)
class AssistantVoiceTest {
    @get:Rule
    val compose = createComposeRule()

    private val screen = object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle get() = registry
    }

    private val field = TextFieldState()
    private val draftGone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val recognizers = mutableListOf<TestRecognizer>()
    private var covered by mutableStateOf(false)
    private lateinit var voice: AssistantVoice

    /** The field's microphone, listening through its speech service, which has heard `said` and is hearing `saying`. */
    private fun listening(said: String, saying: String): TestRecognizer {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen) {
                voice = rememberAssistantVoice(field, covered = covered, draftGone = draftGone, onMessage = {}, recognizers = { listener -> TestRecognizer(listener).also(recognizers::add) })
            }
        }

        compose.runOnIdle {
            voice.listening = true
            voice.listener!!.start()
        }

        val recognizer = recognizers.single()
        recognizer.says(said)
        recognizer.hears(saying)
        compose.waitForIdle()
        assertEquals(saying, voice.words)
        return recognizer
    }

    /** It stopped at once: the words being said left out, the speech service let go, and what it says after joins nothing. */
    private fun stoppedAtOnce(recognizer: TestRecognizer, said: String) {
        compose.waitForIdle()
        val listened = recognizer.listened
        assertFalse(voice.listening)
        assertEquals("", voice.words)
        assertTrue(recognizer.destroyed)

        recognizer.hears("Being said as it stopped")
        recognizer.says("Said after it stopped")
        compose.waitForIdle()
        assertEquals(said, field.text.toString())
        assertEquals("", voice.words)

        // Back on screen, it doesn't listen again by itself.
        screen.registry.currentState = Lifecycle.State.RESUMED
        compose.waitForIdle()
        assertFalse(voice.listening)
        assertEquals(1, recognizers.size)
        assertEquals(listened, recognizer.listened)
    }

    @Test
    fun `Orbit leaving the screen stops listening at once`() {
        val recognizer = listening(said = "Plan the trip", saying = "and the")

        screen.registry.currentState = Lifecycle.State.CREATED
        stoppedAtOnce(recognizer, said = "Plan the trip.")
    }

    @Test
    fun `the draft going as private maps lock stops listening at once`() {
        val recognizer = listening(said = "My secret plans", saying = "for the")

        draftGone.tryEmit(Unit)
        stoppedAtOnce(recognizer, said = "My secret plans.")
    }

    @Test
    fun `the map's lock covering it stops listening at once`() {
        val recognizer = listening(said = "My secret plans", saying = "for the")

        compose.runOnIdle { covered = true }
        stoppedAtOnce(recognizer, said = "My secret plans.")
    }

    @Test
    fun `another app's listening screen answers after Orbit left for it, but not once the draft went as private maps locked`() {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screen) {
                voice = rememberAssistantVoice(field, covered = covered, draftGone = draftGone, onMessage = {})
            }
        }

        // Its screen opens over Orbit, which leaves the screen for it: what it hears comes back to the field.
        compose.runOnIdle {
            voice.listening = true
            voice.waiting = true
        }

        screen.registry.currentState = Lifecycle.State.CREATED
        compose.waitForIdle()
        assertTrue(voice.waiting)
        screen.registry.currentState = Lifecycle.State.RESUMED
        compose.runOnIdle { voice.heardOnScreen("Flights on Friday") }
        assertEquals("Flights on Friday.", field.text.toString())

        // Asked again, the draft goes as private maps lock before it answers: what it heard joins nothing.
        compose.runOnIdle {
            field.edit { replace(0, length, "") }
            voice.listening = true
            voice.waiting = true
        }

        screen.registry.currentState = Lifecycle.State.CREATED
        draftGone.tryEmit(Unit)
        compose.waitForIdle()
        screen.registry.currentState = Lifecycle.State.RESUMED
        compose.runOnIdle { voice.heardOnScreen("My secret plans") }
        assertEquals("", field.text.toString())
        assertFalse(voice.listening)
    }
}
