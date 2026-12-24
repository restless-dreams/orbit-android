package com.hyuchia.orbit.map

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Conversation
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.PickedModel
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnEnd
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Kimi, connected with K3.1 Pro, whose conversation picked K3 before Kimi let it go. */
private val KIMI = Connection("2f9c4a5e-0000-4000-8000-00000000000d", Makers.kimi.id, "kimi-k3.1-pro", "https://api.moonshot.ai/v1")

/**
 * A turn that failed as its maker no longer has the model the conversation
 * picked: its button opens the model chip's menu, where that model says
 * it's gone and another is picked, rather than Settings, which would leave
 * the conversation's pick as it was. One that met too many requests offers
 * the menu too, beside Try again, when there's another model to choose.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-port-mdpi")
class AssistantModelMenuTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a model gone from the maker opens the chip's menu, which marks it gone and picks another for the conversation`() {
        val failed = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = KIMI.id, end = TurnEnd.Failed, error = AssistantError.ModelNotFound("kimi-k3"))

        val view = AssistantView(
            loaded = true,
            conversation = Conversation("c", "trip", 0, KIMI.id, listOf(failed), model = PickedModel(KIMI.id, "kimi-k3")),
            connections = listOf(KIMI),
            connection = KIMI.copy(model = "kimi-k3"),
            picked = "kimi-k3",
        )

        var chosen: Pair<String, String?>? = null
        var settings = false
        val actions = AssistantActions(choose = { ai, model -> chosen = ai.id to model }, settings = { settings = true }, thisMap = "trip")
        val where = AssistantContext("Trip", idea = null, subject = null, readOnly = false, private = false)

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    AssistantFrame(sheet = false, onDismiss = {}, view = view, actions = actions) {
                        AssistantPane(view, where, actions, TextFieldState(), emptyList(), adding = false, listening = false, heard = "", revision = null, keptAboveKeyboard = false)
                    }
                }
            }
        }

        compose.onNode(hasText("Choose a model") and hasClickAction()).performClick()
        compose.onNodeWithText("Not available with this key").assertIsDisplayed()
        compose.onNode(hasText("Kimi K3") and hasClickAction()).assertIsNotEnabled()

        compose.onNodeWithText("Kimi K3.1 Pro").performClick()
        assertEquals(KIMI.id to "kimi-k3.1-pro", chosen)
        assertEquals(false, settings)
    }

    @Test
    fun `too many requests offer the chip's other models beside Try again, and the chip names the model, the AI too for TalkBack`() {
        val fast = KIMI.copy(model = "kimi-k3.1-pro-highspeed")
        val failed = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = KIMI.id, end = TurnEnd.Failed, error = AssistantError.RateLimited(null))

        val view = AssistantView(
            loaded = true,
            conversation = Conversation("c", "trip", 0, KIMI.id, listOf(failed), model = PickedModel(KIMI.id, fast.model)),
            connections = listOf(KIMI),
            connection = fast,
            picked = fast.model,
        )

        var chosen: Pair<String, String?>? = null
        var retried = false
        val actions = AssistantActions(choose = { ai, model -> chosen = ai.id to model }, retry = { retried = true }, thisMap = "trip")
        val where = AssistantContext("Trip", idea = null, subject = null, readOnly = false, private = false)

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    AssistantFrame(sheet = false, onDismiss = {}, view = view, actions = actions) {
                        AssistantPane(view, where, actions, TextFieldState(), emptyList(), adding = false, listening = false, heard = "", revision = null, keptAboveKeyboard = false)
                    }
                }
            }
        }

        compose.onNodeWithText("Too many requests: wait a minute and try again, or choose another model.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Kimi, K3.1 Pro Highspeed").assertIsDisplayed()

        compose.onNode(hasText("Choose a model") and hasClickAction()).performClick()
        compose.onNodeWithText("Kimi K3.1 Pro").performClick()
        assertEquals(KIMI.id to "kimi-k3.1-pro", chosen)

        compose.onNode(hasText("Try again") and hasClickAction()).performClick()
        assertTrue(retried)
    }

    @Test
    fun `with no other model to choose, too many requests say only to wait`() {
        val own = Connection("2f9c4a5e-0000-4000-8000-00000000000e", Makers.openAiCompatible.id, "llama-4-scout", "https://llm.example.com/v1")
        val failed = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = own.id, end = TurnEnd.Failed, error = AssistantError.RateLimited(null))
        val view = AssistantView(loaded = true, conversation = Conversation("c", "trip", 0, own.id, listOf(failed)), connections = listOf(own), connection = own)
        val where = AssistantContext("Trip", idea = null, subject = null, readOnly = false, private = false)

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    AssistantFrame(sheet = false, onDismiss = {}, view = view, actions = AssistantActions(thisMap = "trip")) {
                        AssistantPane(view, where, AssistantActions(thisMap = "trip"), TextFieldState(), emptyList(), adding = false, listening = false, heard = "", revision = null, keptAboveKeyboard = false)
                    }
                }
            }
        }

        compose.onNodeWithText("Too many requests: wait a minute, then try again.").assertIsDisplayed()
        compose.onNode(hasText("Choose a model") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("llama-4-scout").assertIsDisplayed()
    }

    /** DeepSeek, connected beside Kimi. */
    private val deepSeek = Connection("2f9c4a5e-0000-4000-8000-00000000000f", Makers.deepSeek.id, "deepseek-flash", "https://api.deepseek.com")

    private fun panel(view: AssistantView, actions: AssistantActions = AssistantActions(thisMap = "trip")) {
        val where = AssistantContext("Trip", idea = null, subject = null, readOnly = false, private = false)

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    AssistantFrame(sheet = false, onDismiss = {}, view = view, actions = actions) {
                        AssistantPane(view, where, actions, TextFieldState(), emptyList(), adding = false, listening = false, heard = "", revision = null, keptAboveKeyboard = false)
                    }
                }
            }
        }
    }

    @Test
    fun `a busy AI's card names the AI that answered, after another is chosen for the conversation`() {
        val failed = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = KIMI.id, end = TurnEnd.Failed, error = AssistantError.Busy(null))

        // Choose a model → DeepSeek: the chip names it, the card still says who was busy.
        panel(AssistantView(loaded = true, conversation = Conversation("c", "trip", 0, deepSeek.id, listOf(failed)), connections = listOf(KIMI, deepSeek), connection = deepSeek))

        compose.onNodeWithText("Kimi is busy right now. Try again in a moment, or choose another model.").assertIsDisplayed()
        compose.onNodeWithContentDescription("DeepSeek, V4.1 Flash").assertIsDisplayed()
    }

    @Test
    fun `the waiting line names the AI the turn went to, though another is picked for the next question`() {
        val running = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = KIMI.id)
        val view = AssistantView(loaded = true, conversation = Conversation("c", "trip", 0, deepSeek.id, listOf(running)), running = Running("t1", waitingSince = 1_000_000), connections = listOf(KIMI, deepSeek), connection = deepSeek)

        panel(view, AssistantActions(thisMap = "trip", now = { 1_030_000 }))

        compose.onNodeWithText("Waiting for Kimi…").assertIsDisplayed()
    }

    @Test
    fun `a stream that pauses once it began keeps thinking, however long the pause`() {
        val running = Turn("t1", ChatMessage.User("Plan the trip"), "", TurnPlace("trip", "trip", null), 0, connectionId = KIMI.id)
        val view = AssistantView(loaded = true, conversation = Conversation("c", "trip", 0, KIMI.id, listOf(running)), running = Running("t1", thinkingSince = 1_000_000), connections = listOf(KIMI), connection = KIMI)

        panel(view, AssistantActions(thisMap = "trip", now = { 1_060_000 }))

        compose.onNodeWithText("Thinking…").assertIsDisplayed()
        compose.onNodeWithText("Waiting for Kimi…").assertDoesNotExist()
    }
}
