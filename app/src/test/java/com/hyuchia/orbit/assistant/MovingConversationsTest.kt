package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.readMap
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Conversations as they move between makers and models, and the answers they must never send back. */
class MovingConversationsTest {
    private val maker = FakeMaker()
    private val key = maker.key()

    @After
    fun stop() = maker.close()

    /** What Claude answered, with a tool call and its result: another maker's, to DeepSeek and Kimi. */
    private val fromClaude = listOf(
        user("Read my trip"),
        ChatMessage.Assistant("Let me look.", listOf(ToolCall("toolu_1", "read_map", JsonObject(emptyMap()), "{}")), Kept(Makers.anthropic.id, "https://api.anthropic.com/v1", JsonArray(emptyList()), "claude-opus-5-5")),
        ChatMessage.ToolResults(listOf(ToolResult("toolu_1", "read_map", "# Trip"))),
        ChatMessage.Assistant("It's a trip to Oaxaca.", kept = Kept(Makers.anthropic.id, "https://api.anthropic.com/v1", JsonArray(emptyList()), "claude-opus-5-5")),
        user("And the budget?"),
    )

    /**
     * DeepSeek as its docs describe it, with tools on: every assistant
     * message must carry its reasoning_content, or it's a 400.
     */
    private fun deepSeekLike() {
        maker.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                val withoutReasoning = body["messages"]!!.jsonArray.map { it.jsonObject }.filter { it["role"]!!.jsonPrimitive.content == "assistant" && it["reasoning_content"] == null }

                if (body["tools"] != null && withoutReasoning.isNotEmpty()) {
                    return MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
                        .setBody("""{"error":{"message":"The reasoning_content in the thinking mode must be passed back to the API.","type":"invalid_request_error"}}""")
                }

                return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(FakeMaker.resource("chat/deepseek-tools.sse"))
            }
        }
    }

    private fun turn(on: Maker, messages: List<ChatMessage>, model: String = "model-1") =
        events(MakerClients(maker.http).of(on.family).turn(maker.connection(on, model), key, TurnRequest(model, "", messages, listOf(readMap))))

    @Test
    fun `DeepSeek refuses another maker's answers as assistant turns, so they go on the person's side, and it takes them`() {
        deepSeekLike()
        val refused = events(
            ChatCompletionsClient(maker.http).turn(
                maker.connection(Makers.openAiCompatible),
                key,
                TurnRequest("model-1", "", listOf(user("Hi"), ChatMessage.Assistant("Hello from Claude."), user("And?")), listOf(readMap)),
            ),
        ).last() as TurnEvent.Failed
        assertEquals(AssistantError.Refused(400, "The reasoning_content in the thinking mode must be passed back to the API."), refused.error)
        maker.take()

        val finished = turn(Makers.deepSeek, fromClaude).finished()
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        // Each its own message on the person's side, so where the other AI's words end is plain, and the person's own question is theirs.
        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals(listOf("system", "user", "user", "user", "user", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(
            listOf(
                "Read my trip",
                "[What another AI answered earlier:]\n\nLet me look.\n\n[Called read_map with {}]\n\n[The end of what it answered.]",
                "[read_map gave back: # Trip]",
                "[What another AI answered earlier:]\n\nIt's a trip to Oaxaca.\n\n[The end of what it answered.]",
                "And the budget?",
            ),
            messages.drop(1).map { it["content"]!!.jsonPrimitive.content },
        )

        // Its own answer next turn goes back as it came, reasoning_content and all, and it takes that too.
        turn(Makers.deepSeek, fromClaude + finished.message + ChatMessage.ToolResults(finished.message.toolCalls.map { ToolResult(it.id, it.name, "# Budget") }))
        val next = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals("Both maps are needed.", next.first { it["role"]!!.jsonPrimitive.content == "assistant" }["reasoning_content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `Kimi, which requires its reasoning back too, gets another maker's answers on the person's side`() {
        maker.recorded("chat/no-ids.sse")
        turn(Makers.kimi, fromClaude)
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        assertEquals(listOf("system", "user", "user", "user", "user", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
    }

    @Test
    fun `a picture from before a move to DeepSeek stays with the message it came with`() {
        val earlier = listOf(user("What's in this?", FakeMaker.picture)) + fromClaude.drop(1).dropLast(1) + user("Now this one?")
        maker.recorded("chat/no-ids.sse")
        turn(Makers.deepSeek, earlier)
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        val first = messages[1]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("text", "image_url"), first.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("What's in this?", first[0]["text"]!!.jsonPrimitive.content)
        assertEquals("Now this one?", messages.last()["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `other makers take another's answers as assistant turns, written out`() {
        maker.recorded("chat/no-ids.sse")
        turn(Makers.mistral, fromClaude)
        val messages = maker.takeJson()["messages"]!!.jsonArray.map { it.jsonObject }

        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals("Let me look.\n\n[Called read_map with {}]", messages[2]["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `Claude's thinking goes back across Claude's models, as Anthropic asks`() {
        val raw = Json.parseToJsonElement("""[{"type":"thinking","thinking":"","signature":"sig"},{"type":"text","text":"Hi"}]""")
        val answer = ChatMessage.Assistant("Hi", kept = Kept(Makers.anthropic.id, maker.baseUrl, raw, "claude-sonnet-5-5"))

        maker.recorded("anthropic/text.sse")
        turn(Makers.anthropic, listOf(user("Hi"), answer, user("And?")), model = "claude-opus-5-5")
        assertEquals(raw, maker.takeJson()["messages"]!!.jsonArray[1].jsonObject["content"])
    }

    @Test
    fun `an answer's reasoning goes back to its own model alone, and to another as text`() {
        val raw = Json.parseToJsonElement("""{"role":"assistant","content":"Hi","reasoning_details":[{"type":"reasoning.encrypted","data":"opaque","index":0}]}""")
        val answer = ChatMessage.Assistant("Hi", kept = Kept(Makers.openRouter.id, maker.baseUrl, raw, "anthropic/claude-sonnet-5-5"))

        maker.recorded("chat/no-ids.sse")
        turn(Makers.openRouter, listOf(user("Hi"), answer, user("And?")), model = "anthropic/claude-sonnet-5-5")
        assertEquals(raw, maker.takeJson()["messages"]!!.jsonArray[2])

        maker.recorded("chat/no-ids.sse")
        turn(Makers.openRouter, listOf(user("Hi"), answer, user("And?")), model = "google/gemini-4-hydrogen")
        assertEquals(Json.parseToJsonElement("""{"role":"assistant","content":"Hi"}"""), maker.takeJson()["messages"]!!.jsonArray[2])
    }

    @Test
    fun `an empty answer is never sent back, in any family`() {
        val empties = mapOf(
            Makers.anthropic to Json.parseToJsonElement("""[{"type":"thinking","thinking":"","signature":"s"},{"type":"text","text":""}]"""),
            Makers.openAi to Json.parseToJsonElement("""[{"id":"rs_1","type":"reasoning","summary":[],"encrypted_content":"e"}]"""),
            Makers.deepSeek to Json.parseToJsonElement("""{"role":"assistant","content":"","reasoning_content":"thought"}"""),
            Makers.gemini to Json.parseToJsonElement("""{"role":"model","parts":[]}"""),
        )

        for ((on, raw) in empties) {
            maker.stream("data: {}\n\n")
            val empty = ChatMessage.Assistant("", kept = Kept(on.id, maker.baseUrl, raw, "model-1"))
            turn(on, listOf(user("Hi"), empty, user("And?")))
            val body = maker.takeJson()
            val sent = (body["messages"] ?: body["input"] ?: body["contents"])!!.jsonArray

            assertTrue(on.id, sent.none { message -> (message as? JsonObject)?.get("role")?.jsonPrimitive?.content in setOf("assistant", "model") || (message as? JsonObject)?.get("type")?.jsonPrimitive?.content == "reasoning" })
        }

        assertTrue(isEmpty(Json.parseToJsonElement("""{"role":"model","parts":[{"text":"","thoughtSignature":"s"}]}"""), ApiFamily.GeminiGenerateContent))
        assertTrue(!isEmpty(Json.parseToJsonElement("""[{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{}}]"""), ApiFamily.AnthropicMessages))
    }

    @Test
    fun `tools stay offered while calls are off, in each family's own words`() {
        fun body(on: Maker): JsonObject {
            val request = TurnRequest("model-1", "", listOf(user("Hi")), listOf(readMap), toolChoice = ToolChoice.None)
            val connection = maker.connection(on)

            return when (on.family) {
                ApiFamily.AnthropicMessages -> AnthropicClient(maker.http).body(connection, request)
                ApiFamily.OpenAiResponses -> ResponsesClient(maker.http).body(connection, request)
                ApiFamily.ChatCompletions -> ChatCompletionsClient(maker.http).body(connection, request)
                ApiFamily.GeminiGenerateContent -> GeminiClient(maker.http).body(connection, request)
            }
        }

        assertEquals(Json.parseToJsonElement("""{"type":"none"}"""), body(Makers.anthropic)["tool_choice"])
        assertEquals("none", body(Makers.openAi)["tool_choice"]!!.jsonPrimitive.content)
        assertEquals("none", body(Makers.deepSeek)["tool_choice"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"functionCallingConfig":{"mode":"NONE"}}"""), body(Makers.gemini)["toolConfig"])
        Makers.all.forEach { assertTrue(it.id, body(it).toString().contains("read_map")) }
        assertNull(ChatCompletionsClient(maker.http).body(maker.connection(Makers.deepSeek), TurnRequest("model-1", "", listOf(user("Hi")), listOf(readMap)))["tool_choice"])
    }
}
