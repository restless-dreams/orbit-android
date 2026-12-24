package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.pdf
import com.hyuchia.orbit.assistant.FakeMaker.Companion.picture
import com.hyuchia.orbit.assistant.FakeMaker.Companion.readMap
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AnthropicClientTest {
    private val maker = FakeMaker()
    private val client = AnthropicClient(maker.http)
    private val connection = maker.connection(Makers.anthropic, "claude-opus-5-5")
    private val key = maker.key()

    @After
    fun stop() = maker.close()

    private fun turn(vararg messages: ChatMessage, tools: List<ToolDefinition> = emptyList(), webSearch: Boolean = false) =
        events(client.turn(connection, key, TurnRequest("claude-opus-5-5", "You are Orbit's assistant.", messages.toList(), tools, webSearch)))

    @Test
    fun `text streams as it comes, and the answer keeps its signed thinking block`() {
        maker.recorded("anthropic/text.sse")
        val events = turn(user("Hi"))
        val finished = events.finished()

        assertEquals("Hello, Ana!", events.text())
        assertEquals(StopReason.Done, finished.stop)
        assertEquals("Hello, Ana!", finished.message.text)
        // All of the input, as the other families count it: 25 new, 10 from the cache.
        assertEquals(Usage(input = 35, output = 15, cachedInput = 10), finished.usage)
        val raw = finished.message.kept!!.raw.jsonArray
        assertEquals(listOf("thinking", "text"), raw.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals("EqQBCgIYAhIM1gbcDa9GJwZA2b3hGgxBdjrkzLoky3dl1pkiMOYds", raw[0].jsonObject["signature"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the key goes as a bearer token with the version, and nothing else carries it`() {
        maker.recorded("anthropic/text.sse")
        turn(user("Hi"))
        val request = maker.take()

        assertEquals("/v1/messages", request.path)
        assertEquals("Bearer $FAKE_KEY", request.getHeader("Authorization"))
        assertEquals("2026-10-21", request.getHeader("anthropic-version"))
        assertNull(request.getHeader("x-api-key"))
        assertNull(request.getHeader("anthropic-workspace-id"))
        assertFalse(request.body.readUtf8().contains(FAKE_KEY))
    }

    @Test
    fun `a key that spans workspaces sends its connection's workspace, and a refusal about it says so`() {
        maker.json("""{"type":"error","error":{"type":"invalid_request_error","message":"This key spans several workspaces: set anthropic-workspace-id."}}""", status = 400)
        val withWorkspace = connection.copy(workspace = "wrkspc_01")
        val events = events(client.turn(withWorkspace, key, TurnRequest("claude-opus-5-5", "", listOf(user("Hi")), emptyList())))

        assertEquals("wrkspc_01", maker.take().getHeader("anthropic-workspace-id"))
        assertTrue((events.last() as TurnEvent.Failed).error is AssistantError.WorkspaceNeeded)
    }

    @Test
    fun `a workspace's spending limit is no credit left, not a workspace to name`() {
        maker.json("""{"type":"error","error":{"type":"invalid_request_error","message":"You have reached your specified workspace API usage limits. You will regain access on 2026-12-01."}}""", status = 400)
        val error = (turn(user("Hi")).last() as TurnEvent.Failed).error

        assertTrue(error.toString(), error is AssistantError.OutOfCredits)
    }

    @Test
    fun `Claude's other endings are said, a refusal, a pause, no room left`() {
        for ((reason, stop) in listOf("refusal" to StopReason.Refused, "pause_turn" to StopReason.Paused, "max_tokens" to StopReason.MaxTokens)) {
            maker.stream(FakeMaker.resource("anthropic/text.sse").replace("\"end_turn\"", "\"$reason\""))
            assertEquals(reason, stop, turn(user("Hi")).finished().stop)
        }
    }

    @Test
    fun `tool calls come with their streamed arguments, two at once, and both thinking blocks go back unchanged`() {
        maker.recorded("anthropic/tools.sse")
        val events = turn(user("Compare my trip and my budget"), tools = listOf(readMap))
        val finished = events.finished()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals(listOf("toolu_01A", "toolu_01B"), events.filterIsInstance<TurnEvent.ToolCallStarted>().map { it.id })
        val calls = events.filterIsInstance<TurnEvent.ToolCallReady>().map { it.call }
        assertEquals(listOf("trip", "budget"), calls.map { it.input!!["map"]!!.jsonPrimitive.content })
        assertEquals(calls, finished.message.toolCalls)

        // Each thinking block says it began, the redacted one too, so the panel counts the seconds; the summary comes as it streams.
        assertEquals(listOf(TurnEvent.Thinking(""), TurnEvent.Thinking("I'll read the map first."), TurnEvent.Thinking("")), events.filterIsInstance<TurnEvent.Thinking>())

        // The next request: the answer exactly as it came, then every result in one message, results first.
        maker.recorded("anthropic/text.sse")
        maker.take()
        val results = ChatMessage.ToolResults(listOf(ToolResult("toolu_01A", "read_map", "# Trip"), ToolResult("toolu_01B", "read_map", "No such map", isError = true)))
        turn(user("Compare my trip and my budget"), finished.message, results, tools = listOf(readMap))
        val messages = maker.takeJson()["messages"]!!.jsonArray

        assertEquals(finished.message.kept!!.raw, messages[1].jsonObject["content"])
        val answer = messages[1].jsonObject["content"]!!.jsonArray
        assertEquals(listOf("thinking", "redacted_thinking", "text", "tool_use", "tool_use"), answer.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals("sig-one", answer[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("EmwKAhgBEgy3va3pzix/LafPsn4aDFIT2Xlxh0L5L8rLVyIwxtE3rAFBa8cr3qpP", answer[1].jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"map":"trip"}"""), answer[3].jsonObject["input"])
        val resultBlocks = messages[2].jsonObject["content"]!!.jsonArray
        assertEquals(listOf("toolu_01A", "toolu_01B"), resultBlocks.map { it.jsonObject["tool_use_id"]!!.jsonPrimitive.content })
        assertEquals("true", resultBlocks[1].jsonObject["is_error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the request has the text, a picture, a PDF, the tools and web search, cache points, no sampling, and asks for thinking's summary`() {
        maker.recorded("anthropic/text.sse")
        turn(user("What's in these?", picture, pdf), tools = listOf(readMap), webSearch = true)
        val body = maker.takeJson()

        assertEquals("claude-opus-5-5", body["model"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        assertEquals(32000, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        listOf("temperature", "top_p", "top_k").forEach { assertNull(it, body[it]) }
        assertEquals(Json.parseToJsonElement("""{"type":"adaptive","display":"summarized"}"""), body["thinking"])

        val system = body["system"]!!.jsonArray.single().jsonObject
        assertEquals("You are Orbit's assistant.", system["text"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", system["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val content = body["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("document", "image", "text"), content.map { it["type"]!!.jsonPrimitive.content })
        assertEquals(Json.parseToJsonElement("""{"type":"base64","media_type":"application/pdf","data":"BAUG"}"""), content[0]["source"])
        assertEquals(Json.parseToJsonElement("""{"type":"base64","media_type":"image/png","data":"AQID"}"""), content[1]["source"])
        assertEquals("ephemeral", content[2]["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val tools = body["tools"]!!.jsonArray.map { it.jsonObject }
        assertEquals(readMap.inputSchema, tools[0]["input_schema"])
        assertEquals("ephemeral", tools[0]["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"type":"web_search_20250305","name":"web_search","max_uses":5}"""), tools[1])
    }

    @Test
    fun `its web search is a step, and the answer keeps its citations and the search's blocks`() {
        maker.recorded("anthropic/search.sse")
        val events = turn(user("Oaxaca in November?"), webSearch = true)
        val finished = events.finished()

        assertEquals(listOf(TurnEvent.SearchedWeb("Oaxaca in November")), events.filterIsInstance<TurnEvent.SearchedWeb>())
        assertEquals(listOf(Citation("https://example.org/oaxaca", "Día de Muertos in Oaxaca")), finished.message.citations)
        val raw = finished.message.kept!!.raw.jsonArray
        assertEquals(listOf("server_tool_use", "web_search_tool_result", "text"), raw.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals("EqgfCioIARgBIiQ3YTAwMjY1Mi1", raw[1].jsonObject["content"]!!.jsonArray[0].jsonObject["encrypted_content"]!!.jsonPrimitive.content)
        assertEquals(1, raw[2].jsonObject["citations"]!!.jsonArray.size)
    }

    @Test
    fun `an error in the stream fails the turn, keeping what came as partial`() {
        maker.recorded("anthropic/overloaded.sse")
        val failed = turn(user("Hi")).last() as TurnEvent.Failed

        assertEquals(AssistantError.Busy(null), failed.error)
        assertEquals("Half an ans", failed.partial!!.text)
    }

    @Test
    fun `a stream that ends before the answer did is a lost connection`() {
        maker.recorded("anthropic/cut-short.sse")
        assertEquals(AssistantError.ConnectionLost, (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `another maker's answers go as text, and their tool results as the person's message`() {
        maker.recorded("anthropic/text.sse")
        val elsewhere = ChatMessage.Assistant(
            "Let me look.",
            listOf(ToolCall("call_A", "read_map", JsonObject(emptyMap()), "{}")),
            Kept(Makers.openAi.id, "https://api.openai.com/v1", JsonArray(emptyList())),
        )
        turn(user("Hi"), elsewhere, ChatMessage.ToolResults(listOf(ToolResult("call_A", "read_map", "# Trip"))), user("And?"))
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        assertEquals(listOf("user", "assistant", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals("Let me look.\n\n[Called read_map with {}]", messages[1]["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("[read_map gave back: # Trip]\n\nAnd?", messages[2]["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the models list says what each reads`() {
        maker.json(
            """{"data":[{"id":"claude-opus-5-5","type":"model","display_name":"Claude Opus 5.5","capabilities":{"image_input":{"supported":true},"pdf_input":{"supported":true},"server_tools":{"web_search":{"supported":true}}}},{"id":"claude-haiku-4-5-20251001","display_name":"Claude Haiku 4.5"}],"has_more":false}""",
        )
        val models = kotlinx.coroutines.runBlocking { client.models(connection, key) }

        assertEquals(ModelChoice("claude-opus-5-5", "Claude Opus 5.5", pictures = true, pdfs = true, webSearch = true), models[0])
        assertEquals(ModelChoice("claude-haiku-4-5-20251001", "Claude Haiku 4.5"), models[1])
        assertEquals("/v1/models?limit=1000", maker.take().path)
    }

    @Test
    fun `Claude's own models list gives each its name, its date, and whether it takes adaptive thinking`() {
        maker.json(FakeMaker.resource("anthropic/models.json"))
        val models = kotlinx.coroutines.runBlocking { client.models(connection, key) }.associateBy { it.id }

        assertEquals(14, models.size)
        val fable = models.getValue("claude-fable-5-2")
        assertEquals("Claude Fable 5.2", fable.name)
        assertEquals(true, fable.adaptiveThinking)
        assertEquals(Instant.parse("2026-11-09T18:30:00Z").epochSecond, fable.created)
        assertEquals(true, models.getValue("claude-opus-4-6").adaptiveThinking)

        // Claude Haiku 4.5 and Opus 4.5 refuse adaptive thinking: they're never asked for it.
        assertEquals(false, models.getValue("claude-haiku-4-5-20251001").adaptiveThinking)
        assertEquals(false, models.getValue("claude-opus-4-5-20251101").adaptiveThinking)

        // A connection keeps what it reads with the rest, so Claude Haiku 4.5, chosen from more models, takes pictures and PDFs.
        val haiku = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, pictures = true, pdfs = true)
        assertEquals(haiku, models.getValue("claude-haiku-4-5-20251001").listed())
        assertTrue(Connection.new(Makers.anthropic, haiku.id, Makers.anthropic.baseUrls.first(), listed = haiku).reads("image/jpeg"))
    }

    @Test
    fun `more models come newest first, after the three Orbit recommends`() {
        maker.json(FakeMaker.resource("anthropic/models.json"))
        val models = newestFirst(kotlinx.coroutines.runBlocking { client.models(connection, key) }, Makers.anthropic)

        assertEquals(
            listOf(
                "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5",
                "claude-fable-5-2", "claude-fable-5-1", "claude-opus-5", "claude-sonnet-5", "claude-fable-5",
                "claude-opus-4-8", "claude-opus-4-7", "claude-sonnet-4-6", "claude-opus-4-6", "claude-opus-4-5-20251101", "claude-haiku-4-5-20251001",
            ),
            models.map { it.id },
        )
    }

    @Test
    fun `thinking's summary is asked of a model only where its maker says it takes adaptive thinking`() {
        fun thinking(connection: Connection, model: String = connection.model) =
            AnthropicClient(maker.http).body(connection, TurnRequest(model, "", listOf(user("Hi")), emptyList()))["thinking"]

        val summarized = Json.parseToJsonElement("""{"type":"adaptive","display":"summarized"}""")
        val claude = maker.connection(Makers.anthropic, "claude-fable-5-2")

        // Chosen from "more models", as its maker listed it.
        assertEquals(summarized, thinking(claude.copy(listed = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true))))

        // One Orbit recommends, picked with the chip, as the connection's own model is another.
        assertEquals(summarized, thinking(claude.copy(listed = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true)), "claude-sonnet-5-5"))

        // Claude Haiku 4.5 would refuse the request with it.
        assertNull(thinking(maker.connection(Makers.anthropic, "claude-haiku-4-5-20251001").copy(listed = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false))))

        // Typed in, or listed for another model: Orbit doesn't know, so it asks nothing.
        assertNull(thinking(claude))
        assertNull(thinking(claude.copy(listed = ListedModel("claude-opus-4-8", "Claude Opus 4.8", adaptiveThinking = true))))
    }

    @Test
    fun `a summarized thinking shows as it streams, and its input is counted as the answer begins`() {
        maker.stream(
            FakeMaker.resource("anthropic/text.sse").replace(
                """"delta":{"type":"thinking_delta","thinking":""}""",
                """"delta":{"type":"thinking_delta","thinking":"Greeting Ana back."}""",
            ),
        )
        val events = turn(user("Hi"))

        assertEquals(listOf(TurnEvent.Thinking(""), TurnEvent.Thinking("Greeting Ana back.")), events.filterIsInstance<TurnEvent.Thinking>())

        // message_start's input, the cache's included, before any of the answer.
        assertEquals(TurnEvent.Counted(Usage(input = 35, output = 1, cachedInput = 10)), events.first())
        assertEquals("Hello, Ana!", events.finished().message.text)
    }

    @Test
    fun `a conversation too long for Claude is a full one, refused at once or in the stream, not a refusal to try again`() {
        maker.json("""{"type":"error","error":{"type":"invalid_request_error","message":"prompt is too long: 1048576 tokens > 1000000 maximum"}}""", status = 400)
        assertEquals(AssistantError.ContextFull, (turn(user("Hi")).last() as TurnEvent.Failed).error)

        maker.stream(
            """
            event: error
            data: {"type":"error","error":{"type":"invalid_request_error","message":"prompt is too long: 1048576 tokens > 1000000 maximum"}}

            """.trimIndent(),
        )
        assertEquals(AssistantError.ContextFull, (turn(user("Hi")).last() as TurnEvent.Failed).error)

        // A request Claude refuses for another reason stays a refusal, its words kept.
        maker.json("""{"type":"error","error":{"type":"invalid_request_error","message":"messages.0.content.1: Could not process image"}}""", status = 400)
        assertEquals(AssistantError.Refused(400, "messages.0.content.1: Could not process image"), (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a thinking block's refused signature is told apart from other refusals, and its history can go without thinking`() {
        val bound = "messages.69.content.0: Invalid `signature` in `thinking` block. The block is bound to a different conversation. Remove the block, or set `thinking.block_binding.prefix_mismatch_behavior` to drop_block."
        maker.json("""{"type":"error","error":{"type":"invalid_request_error","message":"$bound"}}""", status = 400)
        val error = (turn(user("Hi")).last() as TurnEvent.Failed).error

        assertTrue(error.toString(), refusedThinking(error))
        assertTrue(refusedThinking(AssistantError.Refused(400, "messages.3.content.0: Invalid `signature` in `thinking` block")))
        assertFalse(refusedThinking(AssistantError.Refused(400, "prompt is too long: 1000001 tokens > 1000000 maximum")))
        assertFalse(refusedThinking(AssistantError.KeyRefused("Invalid signature in thinking block")))
        assertTrue(refusedThinking(AssistantError.Refused(400, "messages.1.content.0.data: Invalid `data` in `redacted_thinking` block")))

        val raw = Json.parseToJsonElement(
            """[{"type":"thinking","thinking":"","signature":"s"},{"type":"redacted_thinking","data":"d"},{"type":"text","text":"Let me look."},{"type":"tool_use","id":"toolu_1","name":"read_map","input":{}}]""",
        )
        assertEquals(listOf("text", "tool_use"), withoutThinking(raw).jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content })
    }

    @Test
    fun `an empty text block before a thinking block goes back as it came, since the signature covers it`() {
        val raw = Json.parseToJsonElement(
            """[{"type":"text","text":""},{"type":"thinking","thinking":"","signature":"sig"},{"type":"tool_use","id":"toolu_1","name":"read_map","input":{}},{"type":"text","text":""}]""",
        ) as JsonArray
        val answer = ChatMessage.Assistant("", listOf(ToolCall("toolu_1", "read_map", JsonObject(emptyMap()), "{}")), Kept(Makers.anthropic.id, maker.baseUrl, raw, "model-1"))
        val body = AnthropicClient(maker.http).body(maker.connection(Makers.anthropic), TurnRequest("model-1", "", listOf(user("Hi"), answer), listOf(readMap)))

        assertEquals(JsonArray(raw.dropLast(1)), body["messages"]!!.jsonArray[1].jsonObject["content"])
    }
}
