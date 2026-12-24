package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MakersAndAddressesTest {
    private fun refused(address: String, localServers: Boolean = false) {
        try {
            Addresses.check(address, localServers)
            fail("$address was taken")
        } catch (failure: AssistantFailure) {
            assertEquals(AssistantError.NotHttps, failure.error)
        }
    }

    @Test
    fun `every maker has its own id, HTTPS addresses as connections keep them, and a key page`() {
        assertEquals(Makers.all.size, Makers.all.map { it.id }.toSet().size)

        Makers.all.filterNot { it.customAddress }.forEach { maker ->
            assertTrue(maker.id, maker.baseUrls.isNotEmpty())
            maker.baseUrls.forEach { assertEquals(it, Addresses.check(it, localServers = false)) }
            assertTrue(maker.id, maker.keyPage!!.startsWith("https://"))
            assertTrue(maker.id, maker.recommended.isNotEmpty())
            assertEquals(maker.id, maker.family == ApiFamily.ChatCompletions, maker.chat != null)
        }

        assertTrue(Makers.openAiCompatible.customAddress)
        assertEquals(Makers.openAiCompatible, Makers.all.last())
        assertNull(Makers.find("a-newer-maker"))
        assertEquals(Makers.kimi, Makers.find("kimi"))
    }

    @Test
    fun `Gemini's free tier is said, and its search is off until its suggestions can be shown`() {
        assertEquals(DataUse.FreeTierReviewed, Makers.gemini.dataUse)
        assertEquals(WebSearch.None, Makers.gemini.webSearch)
        assertEquals(listOf(DataUse.OwnTerms), Makers.all.filterNot { it == Makers.gemini }.map { it.dataUse }.distinct())
    }

    @Test
    fun `an address is kept without its trailing slash, its host in lower case and its default port dropped`() {
        assertEquals("https://api.example.com/v1", Addresses.check("  https://API.Example.com:443/v1/  ", localServers = false))
        assertEquals("https://ai.example.com:8443/openai/v1", Addresses.check("https://ai.example.com:8443/openai/v1", localServers = false))
    }

    @Test
    fun `plain HTTP, a user or password, a query, a fragment, or anything that isn't an address is refused`() {
        refused("http://api.example.com/v1")
        refused("https://me:secret@api.example.com/v1")
        refused("https://api.example.com/v1?key=sk-123")
        refused("https://api.example.com/v1#fragment")
        refused("ftp://api.example.com")
        refused("api.example.com")
        refused("")
    }

    @Test
    fun `debug builds alone reach a fake maker on the computer over plain HTTP, and nothing else`() {
        assertEquals("http://10.0.2.2:8080/v1", Addresses.check("http://10.0.2.2:8080/v1", localServers = true))
        assertEquals("http://localhost:8080/v1", Addresses.check("http://localhost:8080/v1", localServers = true))
        refused("http://192.168.1.20:8080/v1", localServers = true)
        refused("http://api.example.com/v1", localServers = true)

        refused("http://10.0.2.2:8080/v1")
        refused("http://localhost:8080/v1")
        refused("http://127.0.0.1:8080/v1")
    }

    @Test
    fun `a key shows only its maker's prefix and its last four characters, however it's printed`() {
        val key = Secret.of("  sk-ant-api03-ABCDEFGHIJKLMNOPQRSTUVWXYZa1b2\n")!!

        assertEquals("sk-ant-api03-…a1b2", key.shown())
        assertEquals("sk-ant-api03-…a1b2", key.toString())
        assertEquals("key sk-ant-api03-…a1b2", "key $key")
        assertEquals("[sk-ant-api03-…a1b2]", listOf(key).toString())
        assertEquals("AIza…wxyz", Secret.of("AIzaSyD-0123456789abcdefghijklmnopqrstuvwxyz")!!.shown())
        assertEquals("…", Secret.of("short-key")!!.shown())
        assertEquals("…7890", Secret.of("abcdef1234567890")!!.shown())
    }

    @Test
    fun `what can't be a key is refused before any header could quote it`() {
        assertNull(Secret.of(""))
        assertNull(Secret.of("   "))
        assertNull(Secret.of("sk-abc def"))
        assertNull(Secret.of("sk-abc\ndef"))
        assertNull(Secret.of("sk-abcñdef"))
        assertNotNull(Secret.of("sk-abc_def-123.456"))
    }

    @Test
    fun `Moonshot's schemas lose what MFJS lacks, and keep a property called title`() {
        val schema = Json.parseToJsonElement(
            """{"type":"object","title":"Input","properties":{"title":{"type":"string","format":"date","title":"Title"},"count":{"type":"integer","exclusiveMinimum":0}},"${'$'}comment":"x"}""",
        ).jsonObject

        assertEquals(
            Json.parseToJsonElement("""{"type":"object","properties":{"title":{"type":"string"},"count":{"type":"integer"}}}"""),
            Schemas.forDialect(schema, SchemaDialect.Moonshot),
        )
    }

    @Test
    fun `Gemini's schemas keep its subset, with const and oneOf in words it takes`() {
        val schema = Json.parseToJsonElement(
            """{"type":"object","${'$'}schema":"https://json-schema.org/draft/2020-12/schema","properties":{"kind":{"const":"idea"},"at":{"oneOf":[{"type":"string","pattern":"^a"},{"type":"null"}]},"tags":{"type":"array","items":{"type":"string","default":"x"},"uniqueItems":true}},"required":["kind"],"additionalProperties":false}""",
        ).jsonObject

        assertEquals(
            Json.parseToJsonElement(
                """{"type":"object","properties":{"kind":{"enum":["idea"]},"at":{"anyOf":[{"type":"string"},{"type":"null"}]},"tags":{"type":"array","items":{"type":"string"}}},"required":["kind"],"additionalProperties":false}""",
            ),
            Schemas.forDialect(schema, SchemaDialect.Gemini),
        )
        assertEquals(schema, Schemas.forDialect(schema, SchemaDialect.Full))
    }

    @Test
    fun `server-sent events, names, data on several lines, comments, line breaks of either kind, and one the stream ends in`() {
        val reader = ServerSentEventReader()
        val lines = listOf(": OPENROUTER PROCESSING", "event: message_start", "data: {\"a\":", "data:1}", "id: 7", "", "", "data: second", "retry: 10", "", "data: [DONE]")
        val events = lines.mapNotNull(reader::line) + listOfNotNull(reader.end())

        assertEquals(listOf("message_start", null, null), events.map { it.event })
        assertEquals(listOf("{\"a\":\n1}", "second", "[DONE]"), events.map { it.data })
    }
}
