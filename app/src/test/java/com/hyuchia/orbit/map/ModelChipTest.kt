package com.hyuchia.orbit.map

import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.ListedModel
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.modelName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kimi, on its fast model. */
private val KIMI = Connection("2f9c4a5e-0000-4000-8000-00000000000e", Makers.kimi.id, "kimi-k3.1-pro-highspeed", "https://api.moonshot.ai/v1")

/** A server of the person's own, which lists one model. */
private val OWN_SERVER = Connection("2f9c4a5e-0000-4000-8000-00000000000f", Makers.openAiCompatible.id, "llama-4-scout", "https://llm.example.com/v1")

/**
 * What the assistant's model chip names, whether a turn that met too many
 * requests can offer another model, and when the panel says Orbit is
 * waiting for the AI.
 */
class ModelChipTest {
    @Test
    fun `the chip names the model by its short name where the AI's adds nothing, else whole`() {
        assertEquals("K3.1 Pro Highspeed", chipName(KIMI))
        assertEquals("K3.1 Pro", chipName(KIMI.copy(model = "kimi-k3.1-pro")))
        assertEquals("K3", chipName(KIMI.copy(model = "kimi-k3")))
        assertEquals("Opus 5.5", chipName(Connection("a", Makers.anthropic.id, "claude-opus-5-5", "https://api.anthropic.com/v1")))
        assertEquals("V4.1 Flash", chipName(Connection("d", Makers.deepSeek.id, "deepseek-flash", "https://api.deepseek.com")))

        // Where the AI's name is the model's own, it stays.
        assertEquals("Mistral Small 4", chipName(Connection("m", Makers.mistral.id, "mistral-small-2603", "https://api.mistral.ai/v1")))
        assertEquals("Gemini 4 Hydrogen", chipName(Connection("g", Makers.gemini.id, "gemini-4-hydrogen", "https://generativelanguage.googleapis.com/v1beta")))
        assertEquals("Grok 4.7", chipName(Connection("x", Makers.xAi.id, "grok-4.7", "https://api.x.ai/v1")))
        assertEquals("GPT-6.2 Sol", chipName(Connection("o", Makers.openAi.id, "gpt-6.2-sol", "https://api.openai.com/v1")))
        assertEquals("Auto Router", chipName(Connection("r", Makers.openRouter.id, "openrouter/auto", "https://openrouter.ai/api/v1")))
    }

    @Test
    fun `every recommended model's short name fits the chip's room beside the map, and none is only a number`() {
        Makers.all.flatMap { it.recommended }.forEach { model ->
            assertTrue(model.short, model.short.length <= 22)
            assertTrue(model.short, model.short.first().isLetter())
        }
    }

    @Test
    fun `a model Orbit has no name for goes by its id, as does a server of the person's own`() {
        assertEquals("kimi-k2.6", chipName(KIMI.copy(model = "kimi-k2.6")))
        assertEquals("llama-4-scout", chipName(OWN_SERVER))
        assertEquals("llama-4-scout", chipName(OWN_SERVER.copy(name = "Home server")))
    }

    @Test
    fun `a model chosen from more models goes by its maker's name, short on the chip, whole in its menu`() {
        val claude = Connection("c", Makers.anthropic.id, "claude-fable-5-2", "https://api.anthropic.com/v1", listed = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true))

        assertEquals("Fable 5.2", chipName(claude))
        assertEquals("Claude Fable 5.2", claude.modelName())

        // The chip may pick one Orbit recommends for the conversation: it goes by Orbit's names.
        assertEquals("Opus 5.5", chipName(claude.copy(model = "claude-opus-5-5")))
        assertEquals("Claude Sonnet 5.5", claude.modelName("claude-sonnet-5-5"))

        // What the maker listed of another model says nothing of this one, which goes by its id.
        assertEquals("claude-opus-4-8", chipName(claude.copy(model = "claude-opus-4-8")))
        assertEquals("claude-opus-4-8", claude.modelName("claude-opus-4-8"))

        // A maker's name that's only the AI's own stays whole.
        assertEquals("Claude", chipName(claude.copy(listed = ListedModel("claude-fable-5-2", "Claude"))))
        assertEquals("Gemini 2.5 Flash", chipName(Connection("g", Makers.gemini.id, "gemini-2.5-flash", "https://generativelanguage.googleapis.com/v1beta", listed = ListedModel("gemini-2.5-flash", "Gemini 2.5 Flash"))))
    }

    @Test
    fun `another model is there to choose when the AI has one besides the model in use, or another AI is connected`() {
        assertTrue(hasAnotherModel(AssistantView(connections = listOf(KIMI), connection = KIMI)))
        assertFalse(hasAnotherModel(AssistantView(connections = listOf(OWN_SERVER), connection = OWN_SERVER)))
        assertTrue(hasAnotherModel(AssistantView(connections = listOf(OWN_SERVER, OWN_SERVER.copy(id = "second", model = "qwen-3")), connection = OWN_SERVER)))
        assertFalse(hasAnotherModel(AssistantView()))
    }

    @Test
    fun `Orbit says it's waiting once nothing at all has come from the AI for 20 seconds`() {
        val heard = 1_000_000L

        assertFalse(quietFor(heard, seconds = 1_019))
        assertTrue(quietFor(heard, seconds = 1_020))
        assertTrue(quietFor(heard, seconds = 1_120))
    }
}
