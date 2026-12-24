package com.hyuchia.orbit.settings

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.assistant.FAKE_KEY
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.keyInModel
import com.hyuchia.orbit.assistant.keyInWorkspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The key's field keeps the key from everything but the keyboard it's
 * typed on and the screen, while it's shown: accessibility services see
 * dots, autofill hears there's nothing to fill or save, keyboards are asked
 * not to learn it, and the keyboard stays a password keyboard when the key
 * shows.
 */
@RunWith(AndroidJUnit4::class)
class KeyFieldTest {
    @get:Rule
    val compose = createComposeRule()

    private val entry = KeyEntry(Makers.anthropic)
    private lateinit var view: View

    private fun field(): SemanticsNodeInteraction = compose.onNode(hasSetTextAction())

    private fun keyboard(): EditorInfo {
        compose.waitForIdle()
        val asked = EditorInfo()
        compose.runOnUiThread { view.onCreateInputConnection(asked) }
        return asked
    }

    private fun draw() {
        entry.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)

        compose.setContent {
            view = LocalView.current
            KeyField(entry, "Key", onPaste = {}, onTyped = {}, onDone = {})
        }
    }

    @Test
    fun `accessibility services and autofill get dots for a hidden key, never the key`() {
        draw()
        val semantics = field().fetchSemanticsNode().config

        assertEquals("•".repeat(FAKE_KEY.length), semantics.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("•".repeat(FAKE_KEY.length), semantics.getOrNull(SemanticsProperties.InputText)?.text)
        assertEquals(ContentDataType.None, semantics.getOrNull(SemanticsProperties.ContentDataType))
        assertTrue(SemanticsProperties.Password in semantics)
        assertFalse(semantics.toString().contains(FAKE_KEY))
    }

    @Test
    fun `keyboards are asked not to learn it, on a password keyboard, shown or not`() {
        draw()
        field().performClick()
        val hidden = keyboard()
        assertNotEquals(0, hidden.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, hidden.inputType and InputType.TYPE_MASK_VARIATION)

        compose.onNodeWithContentDescription("Show the key").performClick()
        val shown = keyboard()
        assertNotEquals(0, shown.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, shown.inputType and InputType.TYPE_MASK_VARIATION)

        // Shown, the key is on the screen: accessibility reads what the screen shows, as for Android's own fields.
        assertEquals(FAKE_KEY, field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    @Test
    fun `its window is kept out of autofill while the field is there`() {
        draw()
        compose.waitForIdle()
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, (view.parent as View).importantForAutofill)
        assertFalse(view.isImportantForAutofill)
    }

    private fun guarded(): SemanticsNodeInteraction = compose.onNodeWithTag("guarded")

    /** Types `text` into the guarded field one character at a time, as by hand, checking no part of a key stays after each. */
    private fun typeByHand(text: String, held: () -> String) {
        text.forEach { character ->
            guarded().performTextInput(character.toString())
            val now = held()
            assertFalse("kept \"$now\"", keyInModel(now) || keyInWorkspace(now) || now.length > 3 && text.startsWith(now))
        }
    }

    /** Leaves the guarded field for another, as a person taps elsewhere, and comes back to it. */
    private fun refocus() {
        compose.onNodeWithTag("elsewhere").performClick()
        guarded().performClick()
    }

    /** `field` with another field beside it, to leave it for. */
    private fun withAnother(field: @Composable (Modifier) -> Unit) {
        compose.setContent {
            view = LocalView.current

            Column {
                field(Modifier.testTag("guarded"))
                BasicTextField(TextFieldState(), Modifier.testTag("elsewhere"))
            }
        }
    }

    @Test
    fun `a key pasted or typed by hand into the workspace's field leaves none of it, saying so, and a workspace's id stays`() {
        val anthropic = KeyEntry(Makers.anthropic)
        withAnother { modifier -> WorkspaceField(anthropic, isError = false, enabled = true, onDone = {}, modifier = modifier) }

        guarded().performTextInput("sk-ant-api03-FAKEKEY0123456789abcdefghijklmnop")
        assertEquals("", anthropic.workspace.text.toString())
        assertTrue(anthropic.workspaceHadAKey)
        compose.onNodeWithText("That looked like a key", substring = true).assertExists()
        assertNotEquals(0, keyboard().imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals(ContentDataType.None, guarded().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDataType))

        // By hand: emptied at its start, and the rest of the key goes nowhere.
        refocus()
        typeByHand("sk-ant-WSMARK0123456789abcdefghij") { anthropic.workspace.text.toString() }
        assertEquals("", anthropic.workspace.text.toString())
        assertTrue(anthropic.workspaceHadAKey)

        refocus()
        assertFalse(anthropic.workspaceHadAKey)
        guarded().performTextInput("wrkspc_01AbCdEfGhIjKlMnOpQrStUv")
        assertEquals("wrkspc_01AbCdEfGhIjKlMnOpQrStUv", anthropic.workspace.text.toString())
    }

    @Test
    fun `a model's field leaves no key in it, typed or pasted, and takes model ids as servers name them`() {
        val typed = TextFieldState()
        var hadAKey by mutableStateOf(false)
        withAnother { modifier -> KeyGuardedField(typed, "Model", ::keyInModel, hadAKey, onHadAKey = { hadAKey = it }, onDone = {}, modifier = modifier) }

        guarded().performClick()
        assertNotEquals(0, keyboard().imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals(ContentDataType.None, guarded().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDataType))

        typeByHand("AIzaSyMODELMARK0123456789abcdef") { typed.text.toString() }
        assertEquals("", typed.text.toString())
        assertTrue(hadAKey)

        refocus()
        assertFalse(hadAKey)
        guarded().performTextInput("sk-test-MODELMARK0123456789abcdefghijk")
        assertEquals("", typed.text.toString())
        assertTrue(hadAKey)

        listOf("Qwen/Qwen3-235B-A22B-Instruct-2507", "moonshotai/Kimi-K2-Instruct-0905", "llama_3_1_405b_instruct_q4_k_m_gguf").forEach { id ->
            refocus()
            guarded().performTextReplacement(id)
            assertEquals(id, typed.text.toString())
            assertFalse(hadAKey)
        }
    }

    @Test
    fun `the engine's checks take the makers' keys and their starts for keys, never a workspace's or a model's id`() {
        listOf("sk-", "sk-ant-api03-abcdefghijklmnop", "AIza", "AIzaSyFAKEKEY0123456789", "xai-FAKEKEY0123456789abcd", "gsk_FAKEKEY0123456789abcd", " sk-proj-FAKEKEY0123456789 ").forEach {
            assertTrue(it, keyInModel(it))
            assertTrue(it, keyInWorkspace(it))
        }

        // A long run of a key's characters is a key in the workspace's field, which ids never have, but not in a model's.
        assertTrue(keyInWorkspace("FAKEKEY0123456789abcdefghij"))
        assertFalse(keyInModel("llama_3_1_405b_instruct_q4_k_m_gguf"))

        listOf("", "Qwen/Qwen3-235B-A22B-Instruct-2507", "moonshotai/Kimi-K2-Instruct-0905", "claude-opus-5-5", "deepseek-flash", "risk-model-2026", "my-sk-model", "xai-org/grok-1", "xai-org/grok-2").forEach {
            assertFalse(it, keyInModel(it))
        }

        // A key with a model's name after it is still a key, and so is one in an owner's place.
        listOf("xai-FAKEKEY0123456789abcdefghij/grok-2", "sk-proj-FAKEKEY0123456789abcdef/gpt-5", "xai-org/FAKEKEY0123456789abcdefghij").forEach {
            assertTrue(it, keyInModel(it))
        }

        listOf("", "wrkspc_01AbCdEfGhIjKlMnOpQrStUvWxYz", "wrkspc_1", "my workspace", "default").forEach {
            assertFalse(it, keyInWorkspace(it))
        }
    }

    @Test
    fun `a paste is told from typing by the characters that went in, a paste over a selection included`() {
        assertEquals(1, changedCharacters("sk-tes", "sk-test"))
        assertEquals(0, changedCharacters("sk-test", "sk-tes"))
        assertEquals(FAKE_KEY.length, changedCharacters("", FAKE_KEY))
        // The whole key selected and another of the same length pasted over it.
        val other = "sk-test-OTHERKEY9876543210zyxwvutsrqponm"
        assertEquals(other.length - "sk-test-".length, changedCharacters(FAKE_KEY, other))
        assertEquals(3, changedCharacters("abcdef", "abXYZef"))
    }
}
