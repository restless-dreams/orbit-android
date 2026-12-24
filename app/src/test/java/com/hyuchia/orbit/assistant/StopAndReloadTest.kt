package com.hyuchia.orbit.assistant

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A conversation stopped in the middle of an answer, in the middle of its
 * tools, or cut short by Android closing Orbit, goes to each API family
 * again as it takes it: every call answered, the turns in order. Each
 * family's own client, against a fake maker with recorded streams.
 */
class StopAndReloadTest {
    private val root: File = Files.createTempDirectory("orbit-stops").toFile()
    private val maker = FakeMaker()
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        maker.close()
        root.deleteRecursively()
    }

    /**
     * One family: its maker, its recorded answer with tools and its plain
     * one, what its next request must hold, and the signed reasoning of its
     * answer with tools, which must go back with it.
     */
    private class Family(val maker: Maker, val model: String, val tools: String, val text: String, val check: (JsonObject) -> Unit, val signed: String)

    private val families = listOf(
        Family(Makers.anthropic, "claude-opus-5-5", FakeMaker.resource("anthropic/tools.sse"), FakeMaker.resource("anthropic/text.sse"), ::anthropicTakesIt, "sig-one"),
        Family(Makers.openAi, "gpt-6.2", FakeMaker.resource("responses/tools.sse"), FakeMaker.resource("responses/text.sse"), ::responsesTakesIt, "gAAAAABencrypted-one"),
        Family(Makers.mistral, "mistral-large-4", FakeMaker.resource("chat/mistral-thinking.sse"), MISTRAL_TEXT, ::chatTakesIt, "mistral-sig"),
        Family(Makers.gemini, "gemini-4-hydrogen", FakeMaker.resource("gemini/tools.sse"), FakeMaker.resource("gemini/text.sse"), ::geminiTakesIt, "gemini-signature-one"),
    )

    private fun session(folder: File, connection: Connection, tools: List<AssistantTool>, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)): AssistantSession {
        scopes += scope

        return AssistantSession(
            scope = scope,
            makers = FakeMakers(connection, MakerClients(maker.http).of(connection)),
            tools = ToolSet { _, _ -> tools },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { everything },
            store = ConversationStore(folder),
            privateMaps = FakePrivateMaps(),
        )
    }

    private fun AssistantSession.ended(id: String): Turn = runBlocking {
        withTimeout(10_000) { state.first { id !in it.running && it.conversations[id]?.turns?.lastOrNull()?.end != null } }.conversations.getValue(id).turns.last()
    }

    /** The family's next request after a turn stopped while the read_map call it made was reading: and, from what was kept as it read, after Orbit was closed then. */
    private fun stoppedInItsTools(family: Family, reloaded: Boolean): JsonObject = runBlocking {
        val connection = maker.connection(family.maker, family.model)
        val folder = File(root, "${family.maker.id}-$reloaded/assistant")
        val snapshot = File(root, "${family.maker.id}-$reloaded/snapshot")
        val reading = CompletableDeferred<Unit>()

        val read = FakeTool("read_map") { _, _ ->
            // What Android would leave, closing Orbit now: the answer with its calls, and no result yet.
            folder.copyRecursively(snapshot)
            reading.complete(Unit)
            awaitCancellation()
        }

        val running = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = session(folder, connection, listOf(read), running)
        maker.stream(family.tools)
        val id = first.begin("trip")
        first.send(id, "Read both maps", where = onTrip)
        withTimeout(10_000) { reading.await() }
        maker.take()

        val session = if (reloaded) {
            // Orbit closed: nothing of that run writes after this.
            running.coroutineContext.job.cancelAndJoin()
            folder.deleteRecursively()
            snapshot.copyRecursively(folder)
            session(folder, connection, listOf(read)).also { it.open("trip", id) }
        } else {
            first.stop(id)
            assertEquals(TurnEnd.Stopped, first.ended(id).end)
            first
        }

        maker.stream(family.text)
        assertTrue(session.send(id, "Go on", where = onTrip))
        assertEquals(TurnEnd.Answered, session.ended(id).end)

        // Its answer's reasoning goes back as it came, read back from the conversation's file too, the model it came from with it.
        maker.takeJson().also(family.check).also { assertTrue("${family.maker.id}: $it", it.toString().contains(family.signed)) }
    }

    @Test
    fun `the makers' connections are closed while a question waits, and once the turn ends`() = runBlocking {
        val connection = maker.connection(Makers.mistral, "mistral-large-4")
        val clients = MakerClients(maker.http)
        val closing = CopyOnWriteArrayList<Job>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val read = FakeTool("read_map", asks = { Approval.ChangeOtherMap("trip", "Trip") })

        val session = AssistantSession(
            scope = scope,
            makers = FakeMakers(connection, clients.of(connection), onDropped = { closing += clients.forgetConnections() }),
            tools = ToolSet { _, _ -> listOf(read) },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { everything },
            store = ConversationStore(File(root, "assistant")),
            privateMaps = FakePrivateMaps(),
        )

        maker.stream(FakeMaker.resource("chat/mistral-thinking.sse"))
        maker.stream(MISTRAL_TEXT)
        val id = session.begin(null)
        session.send(id, "Read my trip", where = Where(TurnPlace(null, null, null)))
        withTimeout(10_000) { session.state.first { it.running[id]?.question != null } }
        closing.joinAll()
        assertEquals(0, maker.http.connections)

        session.answer(id, yes = true)
        assertEquals(TurnEnd.Answered, session.ended(id).end)
        closing.joinAll()
        assertEquals(0, maker.http.connections)
    }

    @Test
    fun `a turn stopped in its tools goes to each family again as it takes it`() {
        families.forEach { family -> stoppedInItsTools(family, reloaded = false) }
    }

    @Test
    fun `a turn cut short as Orbit closed goes to each family again as it takes it`() {
        families.forEach { family -> stoppedInItsTools(family, reloaded = true) }
    }

    @Test
    fun `a turn stopped as its answer streamed goes to each family again as it takes it`() = runBlocking {
        val scripted = ScriptedMaker()
        val streaming = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val session = AssistantSession(scope, FakeMakers(client = scripted), ToolSet { _, _ -> emptyList() }, ToolInstructions { _, _ -> "" }, { BeforeChange(it, null, Revision("")) }, { everything }, ConversationStore(File(root, "assistant")), FakePrivateMaps())
        scripted.hangs("Half an ans", streaming)
        val id = session.begin("trip")
        session.send(id, "Tell me", where = onTrip)
        withTimeout(10_000) { streaming.await() }
        session.stop(id)
        session.ended(id)
        val next = session.state.value.conversations.getValue(id).forTheAi() + ChatMessage.User("Go on")

        families.forEach { family ->
            val connection = maker.connection(family.maker, family.model)
            val request = TurnRequest(family.model, "You are the assistant in Orbit.", next, listOf(FakeMaker.readMap))

            val body = when (family.maker.family) {
                ApiFamily.AnthropicMessages -> AnthropicClient(maker.http).body(connection, request)
                ApiFamily.OpenAiResponses -> ResponsesClient(maker.http).body(connection, request)
                ApiFamily.ChatCompletions -> ChatCompletionsClient(maker.http).body(connection, request)
                ApiFamily.GeminiGenerateContent -> GeminiClient(maker.http).body(connection, request)
            }

            family.check(body)
        }
    }

    private companion object {
        const val MISTRAL_TEXT = "data: {\"id\":\"m2\",\"object\":\"chat.completion.chunk\",\"model\":\"mistral-large-4\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Done.\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"

        fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun JsonObject.list(name: String): List<JsonObject> = (this[name] as? JsonArray).orEmpty().map { it.jsonObject }

        /** Claude's: user and assistant in turn, each assistant's tool_use answered by the user message after it, its results first. */
        fun anthropicTakesIt(body: JsonObject) {
            val messages = body.list("messages")
            assertEquals(messages.indices.map { if (it % 2 == 0) "user" else "assistant" }, messages.map { it.text("role") })

            messages.forEachIndexed { index, message ->
                val content = (message["content"] as? JsonArray)?.map { it.jsonObject }.orEmpty()
                val calls = content.filter { it.text("type") == "tool_use" }.map { it.text("id") }
                val results = messages.getOrNull(index + 1)?.let { next -> (next["content"] as? JsonArray)?.map { it.jsonObject } }.orEmpty()
                assertEquals(calls, results.take(calls.size).filter { it.text("type") == "tool_result" }.map { it.text("tool_use_id") })
            }
        }

        /** The Responses API's: each function_call answered by its output before the next message of the person's. */
        fun responsesTakesIt(body: JsonObject) {
            val items = body.list("input")

            items.forEachIndexed { index, item ->
                if (item.text("type") == "function_call") {
                    val until = items.drop(index + 1).takeWhile { it.text("role") != "user" }
                    assertTrue(item.toString(), until.any { it.text("type") == "function_call_output" && it.text("call_id") == item.text("call_id") })
                }
            }

            assertEquals("user", items.last().text("role"))
        }

        /** Chat Completions': each tool call answered by a tool message, and never the person's message right after a tool's (Mistral refuses it). */
        fun chatTakesIt(body: JsonObject) {
            val messages = body.list("messages")

            messages.forEachIndexed { index, message ->
                val calls = message.list("tool_calls").map { it.text("id") }
                val answered = messages.drop(index + 1).takeWhile { it.text("role") == "tool" }.map { it.text("tool_call_id") }
                assertEquals(calls, answered.take(calls.size))

                if (message.text("role") == "tool") {
                    assertTrue(messages.getOrNull(index + 1).toString(), messages.getOrNull(index + 1)?.text("role") in setOf("tool", "assistant"))
                }
            }

            assertEquals("user", messages.last().text("role"))
        }

        /** Gemini's: user and model in turn, each model's calls answered, as many, by the user content after it. */
        fun geminiTakesIt(body: JsonObject) {
            val contents = body.list("contents")
            assertEquals(contents.indices.map { if (it % 2 == 0) "user" else "model" }, contents.map { it.text("role") })

            contents.forEachIndexed { index, content ->
                val calls = content.list("parts").count { "functionCall" in it }

                if (calls > 0) {
                    assertEquals(calls, contents.getOrNull(index + 1)?.list("parts").orEmpty().count { "functionResponse" in it })
                }
            }
        }
    }
}
