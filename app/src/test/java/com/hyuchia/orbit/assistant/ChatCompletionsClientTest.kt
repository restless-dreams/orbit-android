package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.pdf
import com.hyuchia.orbit.assistant.FakeMaker.Companion.picture
import com.hyuchia.orbit.assistant.FakeMaker.Companion.readMap
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCompletionsClientTest {
    private val maker = FakeMaker()
    private val client = ChatCompletionsClient(maker.http)
    private val key = maker.key()

    @After
    fun stop() = maker.close()

    private fun turn(on: Maker, vararg messages: ChatMessage, tools: List<ToolDefinition> = emptyList(), webSearch: Boolean = false) =
        events(client.turn(maker.connection(on), key, TurnRequest("model-1", "You are Orbit's assistant.", messages.toList(), tools, webSearch)))

    private fun next(on: Maker, vararg messages: ChatMessage, tools: List<ToolDefinition> = listOf(readMap)): List<JsonObject> {
        maker.take()
        maker.recorded("chat/no-ids.sse")
        turn(on, *messages, tools = tools)
        return maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }
    }

    @Test
    fun `DeepSeek's two calls stream by index, and its reasoning_content goes back, as tools require`() {
        maker.recorded("chat/deepseek-tools.sse")
        val events = turn(Makers.deepSeek, user("Compare"), tools = listOf(readMap))
        val finished = events.finished()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals(listOf("call_00_kw66qNnNto11bSfJVIdlV5Oo", "call_01_xyz"), events.filterIsInstance<TurnEvent.ToolCallStarted>().map { it.id })
        assertEquals(listOf("trip", "budget"), events.filterIsInstance<TurnEvent.ToolCallReady>().map { it.call.input!!["map"]!!.jsonPrimitive.content })
        assertEquals("Both maps are needed.", events.filterIsInstance<TurnEvent.Thinking>().joinToString("") { it.text })
        // Raw reasoning, notes to itself: never a summary meant for people, so it's never shown.
        assertTrue(events.filterIsInstance<TurnEvent.Thinking>().isNotEmpty() && events.filterIsInstance<TurnEvent.Thinking>().none { it.summary })
        assertEquals(Usage(input = 120, output = 40, cachedInput = 64, reasoning = 20), finished.usage)

        val messages = next(Makers.deepSeek, user("Compare"), finished.message, ChatMessage.ToolResults(listOf(ToolResult("call_00_kw66qNnNto11bSfJVIdlV5Oo", "read_map", "# Trip", listOf(picture)), ToolResult("call_01_xyz", "read_map", "# Budget"))))
        assertEquals(
            Json.parseToJsonElement(
                """{"role":"assistant","content":null,"reasoning_content":"Both maps are needed.","tool_calls":[
                    {"id":"call_00_kw66qNnNto11bSfJVIdlV5Oo","type":"function","function":{"name":"read_map","arguments":"{\"map\":\"trip\"}"}},
                    {"id":"call_01_xyz","type":"function","function":{"name":"read_map","arguments":"{\"map\":\"budget\"}"}}]}""",
            ),
            messages[2],
        )
        // DeepSeek takes pictures in a tool's own message.
        assertEquals(
            Json.parseToJsonElement("""{"role":"tool","tool_call_id":"call_00_kw66qNnNto11bSfJVIdlV5Oo","content":[{"type":"text","text":"# Trip"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AQID"}}]}"""),
            messages[3],
        )
        assertEquals("tool", messages[4]["role"]!!.jsonPrimitive.content)
        assertEquals(5, messages.size)
    }

    @Test
    fun `a conversation past the model's context is a full one, in OpenAI's words, DeepSeek's or Kimi's`() {
        for (message in listOf(
            "This model's maximum context length is 131072 tokens. However, you requested 140000 tokens. Please reduce the length of the messages.",
            "Invalid request: Your request exceeded model token limit: 262144",
        )) {
            maker.json("""{"error":{"message":"$message","type":"invalid_request_error","code":"context_length_exceeded"}}""", status = 400)
            assertEquals(message, AssistantError.ContextFull, (turn(Makers.deepSeek, user("Hi")).last() as TurnEvent.Failed).error)
        }
    }

    @Test
    fun `Mistral's thinking says it began though its first chunk is empty, so the panel counts its seconds`() {
        maker.stream(FakeMaker.resource("chat/mistral-thinking.sse").replace("""{"type":"text","text":"The person wants"}""", """{"type":"text","text":""}"""))
        val thinking = turn(Makers.mistral, user("Read it"), tools = listOf(readMap)).filterIsInstance<TurnEvent.Thinking>()

        assertEquals(TurnEvent.Thinking("", summary = false), thinking.first())
        assertEquals(" the map.", thinking.joinToString("") { it.text })
    }

    @Test
    fun `Mistral's thinking chunks go back with their signature, its results name their function, and pictures from tools aren't sent`() {
        maker.recorded("chat/mistral-thinking.sse")
        val events = turn(Makers.mistral, user("Read it"), tools = listOf(readMap))
        val finished = events.finished()

        assertEquals("Reading it now.", finished.message.text)
        assertEquals("The person wants the map.", events.filterIsInstance<TurnEvent.Thinking>().joinToString("") { it.text })
        assertTrue(events.filterIsInstance<TurnEvent.Thinking>().none { it.summary })
        assertEquals("D681PevKs", finished.message.toolCalls.single().id)

        val messages = next(Makers.mistral, user("Read it"), finished.message, ChatMessage.ToolResults(listOf(ToolResult("D681PevKs", "read_map", "# Trip", listOf(picture)))))
        assertEquals(
            Json.parseToJsonElement(
                """[{"type":"thinking","thinking":[{"type":"text","text":"The person wants the map."}],"signature":"mistral-sig","closed":true},{"type":"text","text":"Reading it now."}]""",
            ),
            messages[2]["content"],
        )
        assertEquals("read_map", messages[3]["name"]!!.jsonPrimitive.content)
        assertEquals("# Trip\n\n[“sunset.png” (image/png) wasn't sent: this AI can't read it]", messages[3]["content"]!!.jsonPrimitive.content)
        // Nothing of the person's right after a tool's message: Mistral refuses that.
        assertEquals(4, messages.size)
    }

    @Test
    fun `OpenRouter's reasoning details grow by index and go back unmodified, with its citations, search and provider rule`() {
        maker.recorded("chat/openrouter.sse")
        val events = turn(Makers.openRouter, user("Oaxaca?", pdf), tools = listOf(readMap), webSearch = true)
        val finished = events.finished()
        val body = maker.takeJson()

        assertEquals(StopReason.Done, finished.stop)
        assertEquals("Día de Muertos.", finished.message.text)
        assertEquals(listOf(Citation("https://example.org/oaxaca", "Día de Muertos in Oaxaca")), finished.message.citations)
        assertEquals(
            Json.parseToJsonElement("""[{"type":"reasoning.text","text":"Looking it up.","format":"anthropic-claude-v1","index":0,"signature":"or-sig"}]"""),
            (finished.message.kept!!.raw as JsonObject)["reasoning_details"],
        )
        assertEquals(Json.parseToJsonElement("""{"type":"openrouter:web_search"}"""), body["tools"]!!.jsonArray[1])
        assertEquals(Json.parseToJsonElement("""{"require_parameters":true}"""), body["provider"])
        assertEquals(
            Json.parseToJsonElement("""{"type":"file","file":{"filename":"itinerary.pdf","file_data":"data:application/pdf;base64,BAUG"}}"""),
            body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray[1],
        )
    }

    @Test
    fun `Kimi gets schemas without what MFJS lacks, and pictures from tools after the tools' messages`() {
        maker.recorded("chat/no-ids.sse")
        turn(Makers.kimi, user("Read it"), tools = listOf(readMap))
        val body = maker.takeJson()

        assertEquals(
            Json.parseToJsonElement("""{"type":"object","properties":{"map":{"type":"string"}}}"""),
            body["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["parameters"],
        )
        assertEquals(Json.parseToJsonElement("""{"include_usage":true}"""), body["stream_options"])

        val answer = ChatMessage.Assistant("", listOf(ToolCall("read_map_0_1", "read_map", JsonObject(emptyMap()), "{}")), Kept(Makers.kimi.id, maker.baseUrl, Json.parseToJsonElement("""{"role":"assistant","content":null,"reasoning_content":"r","tool_calls":[{"id":"read_map_0_1","type":"function","function":{"name":"read_map","arguments":"{}"}}]}"""), "model-1"))
        maker.recorded("chat/no-ids.sse")
        turn(Makers.kimi, user("Read it"), answer, ChatMessage.ToolResults(listOf(ToolResult("read_map_0_1", "read_map", "# Trip", listOf(picture)))), tools = listOf(readMap))
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        assertEquals("r", messages[2]["reasoning_content"]!!.jsonPrimitive.content)
        assertNull(messages[3]["name"])
        assertEquals("user", messages[4]["role"]!!.jsonPrimitive.content)
        assertEquals("data:image/png;base64,AQID", messages[4]["content"]!!.jsonArray[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a call without an id gets one, and a stream that ends with DONE but no finish reason still ends`() {
        maker.recorded("chat/no-ids.sse")
        val finished = turn(Makers.openAiCompatible, user("Read it"), tools = listOf(readMap)).finished()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals("call_0", finished.message.toolCalls.single().id)
        assertEquals("call_0", ((finished.message.kept!!.raw as JsonObject)["tool_calls"]!!.jsonArray[0].jsonObject["id"])!!.jsonPrimitive.content)
    }

    @Test
    fun `an error in the stream fails the turn, keeping what came as partial`() {
        maker.recorded("chat/error.sse")
        val failed = turn(Makers.openRouter, user("Hi")).last() as TurnEvent.Failed

        assertEquals(AssistantError.Busy(null), failed.error)
        assertEquals("Part", failed.partial!!.text)
    }

    @Test
    fun `a stream that stops before it ends is a lost connection`() {
        maker.stream("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Part\"}}]}\n\n")
        assertEquals(AssistantError.ConnectionLost, (turn(Makers.deepSeek, user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `the request has the text and a picture, the key as a bearer token, and goes to the maker's own path`() {
        maker.recorded("chat/no-ids.sse")
        turn(Makers.deepSeek, user("What's this?", picture))
        val request = maker.take()
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject

        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer $FAKE_KEY", request.getHeader("Authorization"))
        assertEquals(Json.parseToJsonElement("""{"role":"system","content":"You are Orbit's assistant."}"""), body["messages"]!!.jsonArray[0])
        assertEquals(
            Json.parseToJsonElement("""{"role":"user","content":[{"type":"text","text":"What's this?"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AQID"}}]}"""),
            body["messages"]!!.jsonArray[1],
        )
        listOf("tools", "temperature", "top_p", "provider").forEach { assertNull(it, body[it]) }
    }

    @Test
    fun `models that say they take no tools are left out, and the rest say what they read`() {
        val listed = """{"data":[
            {"id":"anthropic/claude-sonnet-5-5","name":"Claude Sonnet 5.5","architecture":{"input_modalities":["text","image","file"]},"supported_parameters":["tools","tool_choice"]},
            {"id":"some/text-only","supported_parameters":["temperature"]},
            {"id":"some/text-model","architecture":{"input_modalities":["text"]},"supported_parameters":["tools"]},
            {"id":"mistral-large-4","capabilities":{"function_calling":true,"vision":true}},
            {"id":"kimi-k3","supports_image_in":true}]}"""
        maker.json(listed)
        val models = kotlinx.coroutines.runBlocking { client.models(maker.connection(Makers.openAiCompatible), key) }

        assertEquals(
            listOf(
                ModelChoice("anthropic/claude-sonnet-5-5", "Claude Sonnet 5.5", pictures = true, pdfs = true),
                ModelChoice("some/text-model", "some/text-model", pictures = false, pdfs = false),
                ModelChoice("mistral-large-4", "mistral-large-4", pictures = true),
                ModelChoice("kimi-k3", "kimi-k3", pictures = true),
            ),
            models,
        )

        // OpenRouter reads PDFs for any model, parsing them for those that can't: its list's word on them is left out, so a model chosen keeps them.
        maker.json(listed)
        val openRouter = kotlinx.coroutines.runBlocking { client.models(maker.connection(Makers.openRouter), key) }.associateBy { it.id }
        assertEquals(ModelChoice("some/text-model", "some/text-model", pictures = false), openRouter["some/text-model"])
        assertEquals(ListedModel("some/text-model", pictures = false), openRouter.getValue("some/text-model").listed())
        assertEquals(true, openRouter.getValue("anthropic/claude-sonnet-5-5").pictures)
    }

    @Test
    fun `calls a server sends without an index are told apart by their ids, and OpenRouter's second finish reason makes no second call`() {
        maker.stream(
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"id\":\"a\",\"function\":{\"name\":\"read_map\",\"arguments\":\"{\\\"map\\\":\\\"trip\\\"}\"}}]}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"id\":\"b\",\"function\":{\"name\":\"read_map\",\"arguments\":\"{\\\"map\\\":\\\"budget\\\"}\"}}]}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}\n\ndata: [DONE]\n\n",
        )
        val events = turn(Makers.openRouter, user("Compare"), tools = listOf(readMap))

        assertEquals(listOf("a", "b"), events.filterIsInstance<TurnEvent.ToolCallReady>().map { it.call.id })
        assertEquals(listOf("trip", "budget"), events.finished().message.toolCalls.map { it.input!!["map"]!!.jsonPrimitive.content })
    }

    @Test
    fun `Kimi's room for the answer is max_completion_tokens, the others' max_tokens`() {
        val request = TurnRequest("model-1", "", listOf(user("Hi")), emptyList(), maxOutputTokens = 16_000)

        assertEquals(16000, client.body(maker.connection(Makers.kimi), request)["max_completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertNull(client.body(maker.connection(Makers.kimi), request)["max_tokens"])
        assertEquals(16000, client.body(maker.connection(Makers.deepSeek), request)["max_tokens"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `OpenRouter's reasoning is kept for the model that answered, which its Auto Router picked`() {
        maker.recorded("chat/openrouter.sse")
        val finished = events(ChatCompletionsClient(maker.http).turn(maker.connection(Makers.openRouter, "openrouter/auto"), maker.key(), TurnRequest("openrouter/auto", "", listOf(user("Hi")), listOf(readMap)))).finished()

        assertEquals("anthropic/claude-sonnet-5-5", finished.message.kept?.model)
    }
}
