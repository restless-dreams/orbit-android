package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.pdf
import com.hyuchia.orbit.assistant.FakeMaker.Companion.picture
import com.hyuchia.orbit.assistant.FakeMaker.Companion.readMap
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ResponsesClientTest {
    private val maker = FakeMaker()
    private val client = ResponsesClient(maker.http)
    private val key = maker.key()

    @After
    fun stop() = maker.close()

    private fun turn(on: Maker, vararg messages: ChatMessage, tools: List<ToolDefinition> = emptyList(), webSearch: Boolean = false, cacheKey: String? = null) =
        events(client.turn(maker.connection(on, "gpt-6.2-sol"), key, TurnRequest("gpt-6.2-sol", "You are Orbit's assistant.", messages.toList(), tools, webSearch, cacheKey = cacheKey)))

    @Test
    fun `text streams as it comes, with its usage`() {
        maker.recorded("responses/text.sse")
        val events = turn(Makers.openAi, user("Hi"))
        val finished = events.finished()

        assertEquals("Hello, Ana!", events.text())
        assertEquals("Hello, Ana!", finished.message.text)
        assertEquals(StopReason.Done, finished.stop)
        assertEquals(Usage(input = 36, output = 87, cachedInput = 12, reasoning = 40), finished.usage)
        assertEquals("Bearer $FAKE_KEY", maker.take().getHeader("Authorization"))
    }

    @Test
    fun `nothing is kept on the maker's servers, and the request has the text, a picture, a PDF, tools and web search`() {
        maker.recorded("responses/text.sse")
        turn(Makers.openAi, user("What's in these?", picture, pdf), tools = listOf(readMap), webSearch = true, cacheKey = "conversation-1")
        val body = maker.takeJson()

        assertEquals("false", body["store"]!!.jsonPrimitive.content)
        assertNull(body["previous_response_id"])
        assertEquals("conversation-1", body["prompt_cache_key"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""["reasoning.encrypted_content"]"""), body["include"])
        listOf("temperature", "top_p", "instructions").forEach { assertNull(it, body[it]) }

        val input = body["input"]!!.jsonArray.map { it.jsonObject }
        assertEquals(Json.parseToJsonElement("""{"role":"developer","content":"You are Orbit's assistant."}"""), input[0])
        assertEquals(
            Json.parseToJsonElement(
                """{"role":"user","content":[
                    {"type":"input_image","image_url":"data:image/png;base64,AQID","detail":"auto"},
                    {"type":"input_file","filename":"itinerary.pdf","file_data":"data:application/pdf;base64,BAUG"},
                    {"type":"input_text","text":"What's in these?"}]}""",
            ),
            input[1],
        )

        val tools = body["tools"]!!.jsonArray.map { it.jsonObject }
        assertEquals(Json.parseToJsonElement("""{"type":"function","name":"read_map","description":"Reads the map.","parameters":${readMap.inputSchema},"strict":false}"""), tools[0])
        assertEquals(Json.parseToJsonElement("""{"type":"web_search","user_location":{"type":"approximate"}}"""), tools[1])
    }

    @Test
    fun `two calls come with their reasoning, which goes back before them exactly as it came, ids included`() {
        maker.recorded("responses/tools.sse")
        val events = turn(Makers.openAi, user("Compare"), tools = listOf(readMap))
        val finished = events.finished()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals(listOf("call_A", "call_B"), events.filterIsInstance<TurnEvent.ToolCallStarted>().map { it.id })
        assertEquals(listOf("trip", "budget"), finished.message.toolCalls.map { it.input!!["map"]!!.jsonPrimitive.content })

        // The reasoning item says it began, so the panel counts the seconds, then its summary streams.
        assertEquals(listOf(TurnEvent.Thinking(""), TurnEvent.Thinking("Reading both maps.")), events.filterIsInstance<TurnEvent.Thinking>())

        maker.take()
        maker.recorded("responses/text.sse")
        val results = ChatMessage.ToolResults(listOf(ToolResult("call_A", "read_map", "# Trip", listOf(picture)), ToolResult("call_B", "read_map", "No such map", isError = true)))
        turn(Makers.openAi, user("Compare"), finished.message, results, tools = listOf(readMap))
        val input = maker.takeJson()["input"]!!.jsonArray.map { it.jsonObject }

        assertEquals(listOf("reasoning", "function_call", "function_call", "function_call_output", "function_call_output"), input.drop(2).map { it["type"]!!.jsonPrimitive.content })
        assertEquals(Json.parseToJsonElement("""{"id":"rs_1","type":"reasoning","summary":[{"type":"summary_text","text":"Reading both maps."}],"encrypted_content":"gAAAAABencrypted-one"}"""), input[2])
        assertEquals(Json.parseToJsonElement("""{"id":"fc_1","type":"function_call","status":"completed","call_id":"call_A","name":"read_map","arguments":"{\"map\":\"trip\"}"}"""), input[3])
        assertEquals(
            Json.parseToJsonElement("""{"type":"function_call_output","call_id":"call_A","output":[{"type":"input_text","text":"# Trip"},{"type":"input_image","image_url":"data:image/png;base64,AQID","detail":"auto"}]}"""),
            input[5],
        )
        assertEquals(Json.parseToJsonElement("""{"type":"function_call_output","call_id":"call_B","output":"Error: No such map"}"""), input[6])
    }

    @Test
    fun `xAI's calls and encrypted reasoning that come only with the completed response are read, and its system prompt is a system message`() {
        maker.recorded("responses/xai-tools.sse")
        val events = turn(Makers.xAi, user("Read my trip"), tools = listOf(readMap), webSearch = true)
        val finished = events.finished()
        val body = maker.takeJson()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals("call_x1", events.filterIsInstance<TurnEvent.ToolCallReady>().single().call.id)
        assertEquals(listOf("reasoning", "function_call"), finished.message.kept!!.raw.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals("system", body["input"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("false", body["store"]!!.jsonPrimitive.content)
        // xAI searches from wherever it is: no location to send.
        assertEquals(Json.parseToJsonElement("""{"type":"web_search"}"""), body["tools"]!!.jsonArray[1])
    }

    @Test
    fun `a PDF to xAI, which doesn't read them, is said in words`() {
        maker.recorded("responses/text.sse")
        turn(Makers.xAi, user("Read this", pdf))
        val content = maker.takeJson()["input"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray

        assertEquals("[“itinerary.pdf” (application/pdf) wasn't sent: this AI can't read it]", content[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `its web search is a step, and the answer keeps its citations`() {
        maker.recorded("responses/search.sse")
        val events = turn(Makers.openAi, user("Oaxaca?"), webSearch = true)

        assertEquals(listOf(TurnEvent.SearchedWeb("Oaxaca in November")), events.filterIsInstance<TurnEvent.SearchedWeb>())
        assertEquals(listOf(Citation("https://example.org/oaxaca", "Día de Muertos in Oaxaca")), events.finished().message.citations)
    }

    @Test
    fun `a failed response fails the turn`() {
        maker.recorded("responses/failed.sse")
        assertEquals(AssistantError.ServerError(500), (turn(Makers.openAi, user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `the models list leaves out the models that aren't for talking`() {
        maker.json("""{"object":"list","data":[{"id":"gpt-6.2-sol","object":"model"},{"id":"text-embedding-3-large"},{"id":"gpt-image-2"},{"id":"gpt-6-luna"}]}""")
        val models = kotlinx.coroutines.runBlocking { client.models(maker.connection(Makers.openAi), key) }

        assertEquals(listOf("gpt-6.2-sol", "gpt-6-luna"), models.map { it.id })
        assertFalse(maker.take().requestUrl.toString().contains(FAKE_KEY))
    }
}
