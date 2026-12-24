package com.hyuchia.orbit.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.assistant.Approval
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Conversation
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.Question
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.testConnection
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** DeepSeek, connected too: the one the chip picks while a question waits. */
private val DEEPSEEK = Connection("2f9c4a5e-0000-4000-8000-00000000000c", Makers.deepSeek.id, "deepseek-flash", Makers.deepSeek.baseUrls.first())

/**
 * The question a running turn asks before a file Orbit can't clean goes:
 * it names the AI the turn goes to, as it began with it, never the one the
 * chip picked since for the conversation's next turn.
 */
@RunWith(AndroidJUnit4::class)
class AssistantQuestionCardTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showing(view: AssistantView) {
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    Column(Modifier.fillMaxSize()) {
                        AssistantPane(
                            view,
                            AssistantContext("Trip", idea = null, subject = null, readOnly = false, private = false),
                            AssistantActions(thisMap = "trip"),
                            TextFieldState(),
                            emptyList(),
                            adding = false,
                            listening = false,
                            heard = "",
                            revision = null,
                            keptAboveKeyboard = false,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `a PDF's question names the AI its turn goes to, though the chip picked another since and Claude is disconnected`() {
        val turn = Turn("turn", ChatMessage.User("Read this"), "", TurnPlace("trip", null, null), 0, connectionId = testConnection.id)

        // Claude was disconnected as the question waited: the turn still knows it went to it, and only DeepSeek is left.
        showing(
            AssistantView(
                loaded = true,
                conversation = Conversation("conversation", "trip", 0, DEEPSEEK.id, listOf(turn)),
                running = Running(turn.id, connection = testConnection, question = Question("call", Approval.SendUncleaned("Secret.pdf", UncleanedKind.Document))),
                connections = listOf(DEEPSEEK),
                connection = DEEPSEEK,
            ),
        )

        compose.onNodeWithText("Send “Secret.pdf” to Claude as it is?").assertExists()
        compose.onNodeWithText("Send “Secret.pdf” to DeepSeek as it is?").assertDoesNotExist()
    }

    @Test
    fun `before the turn has found its AI, the question names the turn's own`() {
        val turn = Turn("turn", ChatMessage.User("Read this"), "", TurnPlace("trip", null, null), 0, connectionId = testConnection.id)

        showing(
            AssistantView(
                loaded = true,
                conversation = Conversation("conversation", "trip", 0, DEEPSEEK.id, listOf(turn)),
                running = Running(turn.id, question = Question("call", Approval.SendUncleaned("Secret.pdf", UncleanedKind.Document))),
                connections = listOf(testConnection, DEEPSEEK),
                connection = DEEPSEEK,
            ),
        )

        compose.onNodeWithText("Send “Secret.pdf” to Claude as it is?").assertExists()
        compose.onNodeWithText("Send “Secret.pdf” to DeepSeek as it is?").assertDoesNotExist()
    }
}
