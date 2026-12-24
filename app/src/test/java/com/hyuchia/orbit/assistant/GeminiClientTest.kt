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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GeminiClientTest {
    private val maker = FakeMaker()
    private val client = GeminiClient(maker.http)
    private val connection = maker.connection(Makers.gemini, "gemini-4-hydrogen")
    private val key = maker.key(FAKE_GOOGLE_KEY)

    @After
    fun stop() = maker.close()

    private fun turn(vararg messages: ChatMessage, tools: List<ToolDefinition> = emptyList()) =
        events(client.turn(connection, key, TurnRequest("gemini-4-hydrogen", "You are Orbit's assistant.", messages.toList(), tools)))

    @Test
    fun `the key goes in its header, never the address, and nothing is kept on Google's servers`() {
        maker.recorded("gemini/text.sse")
        turn(user("Hi"))
        val request = maker.take()
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject

        assertEquals("/v1/models/gemini-4-hydrogen:streamGenerateContent?alt=sse", request.path)
        assertEquals(FAKE_GOOGLE_KEY, request.getHeader("x-goog-api-key"))
        assertNull(request.getHeader("Authorization"))
        assertFalse(request.requestUrl.toString().contains(FAKE_GOOGLE_KEY))
        assertEquals("false", body["store"]!!.jsonPrimitive.content)
        assertNull(body["previous_interaction_id"])
        assertEquals(Json.parseToJsonElement("""{"parts":[{"text":"You are Orbit's assistant."}]}"""), body["systemInstruction"])
    }

    @Test
    fun `an input past Gemini's limit is a conversation too long for it`() {
        maker.json("""{"error":{"code":400,"message":"The input token count (1050000) exceeds the maximum number of tokens allowed (1048576).","status":"INVALID_ARGUMENT"}}""", status = 400)

        assertEquals(AssistantError.ContextFull, (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a thought with no words yet still says it's thinking, so the panel counts its seconds`() {
        maker.stream(FakeMaker.resource("gemini/tools.sse").replace("""{"text":"Reading both maps","thought":true}""", """{"text":"","thought":true}"""))

        assertEquals(listOf(TurnEvent.Thinking("")), turn(user("Compare"), tools = listOf(readMap)).filterIsInstance<TurnEvent.Thinking>())
    }

    @Test
    fun `text joins up, but the part with the signature stays its own`() {
        maker.recorded("gemini/text.sse")
        val finished = turn(user("Hi")).finished()

        assertEquals("Hello, Ana!", finished.message.text)
        assertEquals(StopReason.Done, finished.stop)
        assertEquals(
            Json.parseToJsonElement("""{"role":"model","parts":[{"text":"Hello, Ana!"},{"text":"","thoughtSignature":"gemini-text-signature"}]}"""),
            finished.message.kept!!.raw,
        )
    }

    @Test
    fun `two calls at once go back with the first one's signature, their results after both, with their ids and pictures nested in them`() {
        maker.recorded("gemini/tools.sse")
        val events = turn(user("Compare"), tools = listOf(readMap))
        val finished = events.finished()

        assertEquals(StopReason.ToolCalls, finished.stop)
        assertEquals(listOf("fc-1", "fc-2"), events.filterIsInstance<TurnEvent.ToolCallReady>().map { it.call.id })
        assertEquals(listOf(TurnEvent.Thinking("Reading both maps")), events.filterIsInstance<TurnEvent.Thinking>())
        assertEquals("", finished.message.text)
        assertEquals(Usage(input = 100, output = 50, reasoning = 30), finished.usage)

        maker.take()
        maker.recorded("gemini/text.sse")
        val results = ChatMessage.ToolResults(listOf(ToolResult("fc-1", "read_map", "# Trip", listOf(picture)), ToolResult("fc-2", "read_map", "No such map", isError = true)))
        turn(user("Compare"), finished.message, results, tools = listOf(readMap))
        val contents = maker.takeJson()["contents"]!!.jsonArray.map { it.jsonObject }

        assertEquals(finished.message.kept!!.raw, contents[1])
        assertEquals("gemini-signature-one", contents[1]["parts"]!!.jsonArray[1].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)
        assertNull(contents[1]["parts"]!!.jsonArray[2].jsonObject["thoughtSignature"])
        assertEquals(
            Json.parseToJsonElement(
                """{"role":"user","parts":[
                    {"functionResponse":{"id":"fc-1","name":"read_map","response":{"result":"# Trip"},"parts":[{"inlineData":{"mimeType":"image/png","data":"AQID"}}]}},
                    {"functionResponse":{"id":"fc-2","name":"read_map","response":{"error":"No such map"}}}]}""",
            ),
            contents[2],
        )
    }

    @Test
    fun `a call Gemini gave no id gets one here, but its result goes back without it`() {
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"name\":\"read_map\",\"args\":{}}}]},\"finishReason\":\"STOP\"}]}\n\n")
        val finished = turn(user("Read it"), tools = listOf(readMap)).finished()

        maker.take()
        maker.recorded("gemini/text.sse")
        turn(user("Read it"), finished.message, ChatMessage.ToolResults(listOf(ToolResult(finished.message.toolCalls.single().id, "read_map", "# Trip"))), tools = listOf(readMap))
        val response = maker.takeJson()["contents"]!!.jsonArray[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject

        assertEquals("gemini_call_0", finished.message.toolCalls.single().id)
        assertNull(response["id"])
    }

    @Test
    fun `the request has the text, a picture, a PDF and the tools in Gemini's schema`() {
        maker.recorded("gemini/text.sse")
        turn(user("What's in these?", picture, pdf), tools = listOf(readMap))
        val body = maker.takeJson()

        assertEquals(
            Json.parseToJsonElement(
                """{"role":"user","parts":[{"inlineData":{"mimeType":"image/png","data":"AQID"}},{"inlineData":{"mimeType":"application/pdf","data":"BAUG"}},{"text":"What's in these?"}]}""",
            ),
            body["contents"]!!.jsonArray[0],
        )
        assertEquals(
            Json.parseToJsonElement(
                """[{"functionDeclarations":[{"name":"read_map","description":"Reads the map.","parametersJsonSchema":{"type":"object","properties":{"map":{"type":"string","title":"Map","format":"uuid"}}}}]}]""",
            ),
            body["tools"],
        )
        listOf("toolConfig", "generationConfig").forEach { assertNull(it, body[it]) }
    }

    @Test
    fun `Google's own search stays off, and when it's on it goes beside the tools, with its suggestions and sources kept`() {
        maker.recorded("gemini/search.sse")
        val request = TurnRequest("gemini-4-hydrogen", "", listOf(user("Oaxaca?")), listOf(readMap), webSearch = true)

        assertNull(client.body(connection, request)["tools"]!!.jsonArray.firstOrNull { (it as JsonObject).containsKey("googleSearch") })
        val searching = client.body(connection, request, Makers.gemini.copy(webSearch = WebSearch.GoogleSearch))
        assertEquals(Json.parseToJsonElement("""{"googleSearch":{}}"""), searching["tools"]!!.jsonArray[1])
        assertEquals(Json.parseToJsonElement("""{"includeServerSideToolInvocations":true}"""), searching["toolConfig"])

        val events = events(client.turn(connection, key, request))
        val message = events.finished().message
        assertEquals(listOf(TurnEvent.SearchedWeb("Oaxaca in November")), events.filterIsInstance<TurnEvent.SearchedWeb>())
        assertEquals("<div class=\"chips\">Oaxaca in November</div>", message.searchSuggestions)
        assertEquals(listOf(Citation("https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc", "example.org")), message.citations)
    }

    @Test
    fun `a call Gemini couldn't make fails the turn`() {
        maker.recorded("gemini/malformed.sse")
        assertEquals(AssistantError.Refused(null, "MALFORMED_FUNCTION_CALL"), (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a key Gemini doesn't take, which it answers with a 400, is a refused key`() {
        maker.json("""{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""", status = 400)
        assertEquals(AssistantError.KeyRefused("API key not valid. Please pass a valid API key."), (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `the models list is the ones that answer`() {
        maker.json("""{"models":[{"name":"models/gemini-4-hydrogen","displayName":"Gemini 4 Hydrogen","supportedGenerationMethods":["generateContent","countTokens"]},{"name":"models/embedding-2","supportedGenerationMethods":["embedContent"]}]}""")
        val models = kotlinx.coroutines.runBlocking { client.models(connection, key) }
        val request = maker.take()

        assertEquals(listOf(ModelChoice("gemini-4-hydrogen", "Gemini 4 Hydrogen")), models)
        assertEquals("/v1/models?pageSize=1000", request.path)
        assertEquals(FAKE_GOOGLE_KEY, request.getHeader("x-goog-api-key"))
    }

    @Test
    fun `an error inside the stream is named by its code, and a picture type Gemini's tools don't take is said in words`() {
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Half\"}]}}]}\n\ndata: {\"error\":{\"code\":503,\"message\":\"The model is overloaded.\",\"status\":\"UNAVAILABLE\"}}\n\n")
        assertEquals(AssistantError.Busy(null), (turn(user("Hi")).last() as TurnEvent.Failed).error)

        val heic = Attachment("photo.heic", "image/heic", byteArrayOf(9))
        val body = client.body(connection, TurnRequest("gemini-4-hydrogen", "", listOf(user("Hi"), ChatMessage.Assistant("", listOf(ToolCall("fc-1", "read_map", JsonObject(emptyMap()), "{}")), Kept(Makers.gemini.id, maker.baseUrl, Json.parseToJsonElement("""{"role":"model","parts":[{"functionCall":{"id":"fc-1","name":"read_map","args":{}}}]}"""), "gemini-4-hydrogen")), ChatMessage.ToolResults(listOf(ToolResult("fc-1", "read_map", "# Trip", listOf(heic))))), listOf(readMap)))
        val response = body["contents"]!!.jsonArray[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject

        assertNull(response["parts"])
        assertEquals("# Trip\n\n[“photo.heic” (image/heic) wasn't sent: this AI can't read it]", response["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a step that declines or runs out of room says so, and one that ends without its finish reason is a lost connection`() {
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"No\"}]},\"finishReason\":\"SAFETY\"}]}\n\n")
        assertEquals(StopReason.Refused, turn(user("Hi")).finished().stop)

        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Lo\"}]},\"finishReason\":\"MAX_TOKENS\"}]}\n\n")
        assertEquals(StopReason.MaxTokens, turn(user("Hi")).finished().stop)

        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Half\"}]}}]}\n\n")
        assertEquals(AssistantError.ConnectionLost, (turn(user("Hi")).last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a PDF a tool gives back goes in Gemini's function response, as its pictures do`() {
        val pdf = Attachment("plan.pdf", "application/pdf", "%PDF".toByteArray())
        val body = client.body(connection, TurnRequest("gemini-4-hydrogen", "", listOf(user("Hi"), ChatMessage.Assistant("", listOf(ToolCall("fc-1", "look_at", JsonObject(emptyMap()), "{}")), Kept(Makers.gemini.id, maker.baseUrl, Json.parseToJsonElement("""{"role":"model","parts":[{"functionCall":{"id":"fc-1","name":"look_at","args":{}}}]}"""), "gemini-4-hydrogen")), ChatMessage.ToolResults(listOf(ToolResult("fc-1", "look_at", "Here is it.", listOf(pdf))))), listOf(readMap)))
        val part = body["contents"]!!.jsonArray[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject["parts"]!!.jsonArray.single().jsonObject

        assertEquals("application/pdf", part["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
    }
}
