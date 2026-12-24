package com.hyuchia.orbit.settings

import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Makers
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the AIs connected are called, computed from what the settings keep, which stay as they were written. */
class ConnectionNamesTest {
    private val kimi = Connection("a", Makers.kimi.id, "kimi-k3.1-pro-highspeed", "https://api.moonshot.ai/v1")
    private val otherKimi = Connection("b", Makers.kimi.id, "kimi-k3.1-pro", "https://api.moonshot.cn/v1")
    private val claude = Connection("c", Makers.anthropic.id, "claude-opus-5-5", "https://api.anthropic.com/v1")
    private val local = Connection("d", Makers.openAiCompatible.id, "qwen3.7-plus", "https://llm.example/v1")

    @Test
    fun `an AI Orbit named goes by its maker's product, whatever its model, one the person named by that, a server of their own by its model`() {
        assertEquals("Kimi", connectionName(kimi))
        assertEquals("Work Kimi", connectionName(kimi.copy(name = "Work Kimi")))
        assertEquals("qwen3.7-plus", connectionName(local))
    }

    @Test
    fun `two Orbit named after the same maker are told apart by their keys' ends, and nothing else changes`() {
        val keys = mapOf("a" to "…a1b2", "b" to "…c3d4", "c" to "…e5f6")
        val names = connectionNames(listOf(kimi, otherKimi, claude, otherKimi.copy(id = "e", name = "Home Kimi"))) { keys[it.id] }

        assertEquals(mapOf("a" to "Kimi · …a1b2", "b" to "Kimi · …c3d4", "c" to "Claude", "e" to "Home Kimi"), names)
        // A key that can't be read leaves the name as it is.
        assertEquals("Kimi", connectionNames(listOf(kimi, otherKimi)) { null }.getValue("a"))
    }
}
