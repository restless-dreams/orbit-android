package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** How many pieces the long answers come in, a character each. */
private const val PIECES = 50_000

/**
 * What putting a piece of an answer together may allocate, on average: a
 * few kilobytes for reading its event (2 to 4 measured), never a copy of
 * all that came before it, which for [PIECES] pieces is 25 kilobytes each
 * at the least.
 */
private const val BYTES_A_PIECE = 10_000L

/** Over the limit for an answer, a line of a stream or an event ([ANSWER_BYTES], [EVENT_CHARACTERS]): 9 MiB. */
private const val TOO_MUCH = 9 * 1024 * 1024

/**
 * Answers as they stream: Gemini's thinking counted in the turn's tokens
 * and budget, Chat Completions ended at `[DONE]` though the server holds
 * the connection, a long answer put together without copying all of it
 * for each piece, and a server that sends without end refused.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamingBoundsTest {
    private val root: File = Files.createTempDirectory("orbit-streaming").toFile()
    private val maker = FakeMaker()
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        maker.close()
        root.deleteRecursively()
    }

    private fun session(client: MakerClient, connection: Connection, tools: List<AssistantTool> = emptyList(), scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), store: ConversationStore = ConversationStore(File(root, "assistant"))): AssistantSession {
        scopes += scope

        return AssistantSession(
            scope = scope,
            makers = FakeMakers(connection, client),
            tools = ToolSet { _, _ -> tools },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { everything },
            store = store,
            privateMaps = FakePrivateMaps(),
        )
    }

    private fun request(tools: List<ToolDefinition> = emptyList()) = TurnRequest("model-1", "", listOf(user("Hi")), tools)

    /** What `work` allocates on this thread. */
    private fun allocated(work: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        work()
        return threads.currentThreadAllocatedBytes - before
    }

    private fun assertLinear(what: String, bytes: Long) {
        println("$what: ${bytes / PIECES} bytes a piece")
        assertTrue("$what allocated ${bytes / PIECES} bytes a piece", bytes / PIECES < BYTES_A_PIECE)
    }

    @Test
    fun `Gemini's thinking counts in its output, as its total does`() {
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Done\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":7,\"candidatesTokenCount\":11,\"thoughtsTokenCount\":13,\"toolUsePromptTokenCount\":5,\"totalTokenCount\":36}}\n\n")
        val usage = events(GeminiClient(maker.http).turn(maker.connection(Makers.gemini), maker.key(), request())).finished().usage!!

        assertEquals(Usage(input = 12, output = 24, reasoning = 13), usage)
        assertEquals(36L, usage.total)
    }

    @Test
    fun `a Gemini turn past its budget by its thinking alone asks before its next request`() = runBlocking {
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"id\":\"call-1\",\"name\":\"read_map\",\"args\":{}}}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":249000,\"candidatesTokenCount\":500,\"thoughtsTokenCount\":2000,\"totalTokenCount\":251500}}\n\n")
        maker.stream("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Done\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":5,\"totalTokenCount\":15}}\n\n")
        val session = session(GeminiClient(maker.http), maker.connection(Makers.gemini, "gemini-4-hydrogen"), listOf(FakeTool("read_map")))
        val id = session.begin("trip")
        session.send(id, "Read it", where = onTrip)

        val seen = withTimeout(10_000) { session.state.first { it.running[id]?.question != null || (id !in it.running && it.conversations[id]?.turns?.lastOrNull()?.end != null) } }

        assertEquals(Question("", Approval.GoOn(251_500)), seen.running[id]?.question)
        assertEquals(1, maker.server.requestCount)
    }

    @Test
    fun `a Chat Completions answer ends at DONE, closing the connection, though the server holds it open`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        val executor = Executors.newSingleThreadExecutor { work -> Thread(work, "held-open").apply { isDaemon = true } }
        val closed = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.executor = executor

        server.createContext("/v1/chat/completions") { exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)

            try {
                val output = exchange.responseBody
                output.write("data: {\"choices\":[{\"delta\":{\"content\":\"Done\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray())
                output.flush()

                // Held open, with keep-alives, until the client closes it.
                while (!release.await(20, TimeUnit.MILLISECONDS)) {
                    output.write(": still here\n\n".toByteArray())
                    output.flush()
                }
            } catch (_: IOException) {
                closed.countDown()
            } finally {
                exchange.close()
            }
        }

        server.start()
        val baseUrl = "http://localhost:${server.address.port}/v1"
        val http = MakerHttp(makerHttpClient(localServers = true), localServers = true)
        val connection = Connection.new(Makers.openAiCompatible, "model-1", baseUrl)

        try {
            val events = withTimeout(5_000) { ChatCompletionsClient(http).turn(connection, Secret.of(FAKE_KEY)!!.forAddress(baseUrl), request()).toList() }

            assertEquals("Done", events.finished().message.text)
            assertTrue("The connection is still open", closed.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            server.stop(0)
            executor.shutdownNow()
            http.forgetConnections()
        }
    }

    /** What `client`'s turn finishes with, the stream `body` gave, which may allocate only so much a piece. */
    private fun linear(what: String, client: MakerClient, on: Maker, body: String, tools: List<ToolDefinition> = emptyList()): TurnEvent.Finished {
        maker.stream(body)
        var finished: TurnEvent.Finished? = null
        assertLinear(what, allocated { finished = events(client.turn(maker.connection(on), maker.key(), request(tools))).finished() })
        return finished!!
    }

    @Test
    fun `Claude's words come together without copying all of them for each piece`() {
        val finished = linear(
            "Claude's words",
            AnthropicClient(maker.http),
            Makers.anthropic,
            "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n" +
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"a\"}}\n\n".repeat(PIECES) +
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":2}}\n\n" +
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
        )

        assertEquals("a".repeat(PIECES), finished.message.text)
    }

    @Test
    fun `Gemini's words come together without copying all of them for each piece`() {
        val body = "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"a\"}]}}]}\n\n".repeat(PIECES) + "data: {\"candidates\":[{\"finishReason\":\"STOP\"}]}\n\n"
        val finished = linear("Gemini's words", GeminiClient(maker.http), Makers.gemini, body)

        assertEquals("a".repeat(PIECES), finished.message.text)
    }

    @Test
    fun `a call's arguments come together without copying all of them for each piece`() {
        val finished = linear(
            "A call's arguments",
            ChatCompletionsClient(maker.http),
            Makers.openAiCompatible,
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c\",\"function\":{\"name\":\"read_map\",\"arguments\":\"{\\\"map\\\":\\\"\"}}]}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"a\"}}]}}]}\n\n".repeat(PIECES) +
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n",
            listOf(FakeMaker.readMap),
        )

        assertEquals("{\"map\":\"${"a".repeat(PIECES)}\"}", finished.message.toolCalls.single().arguments)
    }

    @Test
    fun `Mistral's thinking and OpenRouter's reasoning come together without copying all of them for each piece`() {
        val done = "data: {\"choices\":[{\"delta\":{\"content\":\"Done\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        val thinking = "data: {\"choices\":[{\"delta\":{\"content\":[{\"type\":\"thinking\",\"thinking\":[{\"type\":\"text\",\"text\":\"a\"}]}]}}]}\n\n".repeat(PIECES) + done
        val mistral = linear("Mistral's thinking", ChatCompletionsClient(maker.http), Makers.mistral, thinking)
        assertTrue(mistral.message.kept!!.raw.toString().contains("a".repeat(PIECES)))

        val details = "data: {\"choices\":[{\"delta\":{\"reasoning_details\":[{\"type\":\"reasoning.text\",\"index\":0,\"text\":\"a\"}]}}]}\n\n".repeat(PIECES) + done
        val openRouter = linear("OpenRouter's reasoning", ChatCompletionsClient(maker.http), Makers.openRouter, details)
        assertTrue(openRouter.message.kept!!.raw.toString().contains("a".repeat(PIECES)))
    }

    @Test
    fun `the session puts a long answer together without copying all of it for each piece`() = runTest {
        val scripted = ScriptedMaker()
        val session = session(scripted, testConnection, scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler)))
        val answer = "a".repeat(PIECES)

        scripted.then {
            flow {
                repeat(PIECES) { emit(TurnEvent.Text("a")) }
                emit(ScriptedMaker.finished(ChatMessage.Assistant(answer), StopReason.Done))
            }
        }

        val id = session.begin("trip")
        session.send(id, "Tell me", where = onTrip)

        assertLinear("The session", allocated { advanceUntilIdle() })
        assertEquals(ChatMessage.Assistant(answer), session.state.value.conversations.getValue(id).turns.single().messages.single())
    }

    @Test
    fun `the panel is shown what came now and then, all that came meanwhile at once, and what came last soon after`() = runTest {
        val scripted = ScriptedMaker()
        val session = session(scripted, testConnection, scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler)))
        val streamed = CompletableDeferred<Unit>()

        // A piece every 10 ms for a second.
        scripted.then {
            flow {
                repeat(100) {
                    emit(TurnEvent.Text("a"))
                    delay(10)
                }

                streamed.complete(Unit)
                awaitCancellation()
            }
        }

        val shown = mutableListOf<String>()
        val id = session.begin("trip")
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { session.state.collect { state -> state.running[id]?.answer?.takeIf { it != shown.lastOrNull() }?.let { shown += it } } }
        session.send(id, "Tell me", where = onTrip)
        streamed.await()
        advanceUntilIdle()

        assertEquals("a".repeat(100), shown.last())
        assertTrue("Shown ${shown.size} times", shown.size <= 1 + 1_000 / SHOWN_EVERY_MILLIS.toInt() + 2)
        session.stop(id)
    }

    @Test
    fun `a list of models past its limit is refused before Orbit reads more`() {
        maker.json("{\"data\":[{\"id\":\"model-1\",\"name\":\"${"a".repeat(TOO_MUCH)}\"}]}")

        try {
            runBlocking { ChatCompletionsClient(maker.http).models(maker.connection(Makers.openAiCompatible), maker.key()) }
            fail("It read the whole list")
        } catch (failure: AssistantFailure) {
            assertEquals(AssistantError.AnswerTooLarge, failure.error)
        }
    }

    @Test
    fun `a line of a stream, or an event, past its limit ends the answer as too large, and one well within it doesn't`() {
        val client = ChatCompletionsClient(maker.http)
        val connection = maker.connection(Makers.openAiCompatible)

        maker.stream("data: {\"choices\":[{\"delta\":{\"content\":\"${"a".repeat(TOO_MUCH)}\"}}]}\n\n")
        assertEquals(AssistantError.AnswerTooLarge, (events(client.turn(connection, maker.key(), request())).last() as TurnEvent.Failed).error)

        maker.stream("data: {\"choices\":[{\"delta\":{\"content\":\"\n" + "data: ${"a".repeat(1024 * 1024)}\n".repeat(9) + "data: \"}}]}\n\n")
        assertEquals(AssistantError.AnswerTooLarge, (events(client.turn(connection, maker.key(), request())).last() as TurnEvent.Failed).error)

        maker.stream("data: {\"choices\":[{\"delta\":{\"content\":\"${"a".repeat(1024 * 1024)}\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
        assertEquals(1024 * 1024, events(client.turn(connection, maker.key(), request())).finished().message.text.length)
    }
}
