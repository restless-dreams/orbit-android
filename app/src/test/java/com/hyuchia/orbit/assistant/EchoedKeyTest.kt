package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * A server that echoes the key it was sent, in an answer stopped or cut
 * short, in the pages it cites, in Google's search suggestions or in the
 * words it searched for: the key is in none of what the turn keeps, in
 * memory or in the conversation's file, on any way the answer ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EchoedKeyTest {
    private val root: File = Files.createTempDirectory("orbit-echoed").toFile()
    private val folder = File(root, "files/assistant")
    private val scripted = ScriptedMaker()
    private val maker = FakeMaker()
    private val scopes = mutableListOf<CoroutineScope>()
    private lateinit var session: AssistantSession

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        maker.close()
        root.deleteRecursively()
    }

    private fun TestScope.store() = ConversationStore(folder, StandardTestDispatcher(testScheduler))

    private fun TestScope.start() = start(scripted, testConnection, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), store())

    private fun start(client: MakerClient, connection: Connection, scope: CoroutineScope, store: ConversationStore): AssistantSession {
        scopes += scope

        session = AssistantSession(
            scope = scope,
            makers = FakeMakers(connection, client),
            tools = ToolSet { _, _ -> emptyList() },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { everything },
            store = store,
            privateMaps = FakePrivateMaps(),
        )

        return session
    }

    private fun ask(): String {
        val id = session.begin("trip")
        assertTrue(session.send(id, "Tell me", where = onTrip))
        return id
    }

    private fun assertNoKey(where: String, text: String) {
        assertFalse("$where has the key: $text", text.contains(FAKE_KEY))
        assertFalse("$where has the key's end: $text", text.contains(FAKE_KEY.takeLast(8)))
    }

    /** What's kept of conversation `id`, in memory and in its file, holds none of the key. */
    private suspend fun TestScope.assertKeptWithoutKey(id: String) {
        advanceUntilIdle()
        assertKeptWithoutKey(id, store())
    }

    private suspend fun assertKeptWithoutKey(id: String, store: ConversationStore) {
        val turn = session.state.value.conversations.getValue(id).turns.single()
        assertNoKey("the turn in memory", turn.toString())
        assertNoKey("the conversation's file", folder.walk().filter { it.isFile }.joinToString("\n") { it.readText() })
        assertNoKey("the conversation read back", store.read("trip", id)!!.toString())
    }

    @Test
    fun `an answer stopped as it streams keeps none of the key it echoed`() = runTest {
        start()
        val streaming = CompletableDeferred<Unit>()
        scripted.hangs("Half $FAKE_KEY and", streaming)
        val id = ask()
        streaming.await()

        // Nor does the panel show it as it streams.
        assertEquals("Half sk-…mnop and", session.state.value.running.getValue(id).answer)
        session.stop(id)

        assertKeptWithoutKey(id)
        assertEquals(TurnEnd.Stopped, session.state.value.conversations.getValue(id).turns.single().end)
        assertEquals(ChatMessage.Assistant("Half sk-…mnop and"), session.state.value.conversations.getValue(id).turns.single().messages.single())
    }

    @Test
    fun `an answer cut short by a failure keeps none of the key it echoed, though it came in pieces`() = runTest {
        start()

        scripted.then {
            flow {
                emit(TurnEvent.Text("Half ${FAKE_KEY.take(11)}"))
                emit(TurnEvent.Text(FAKE_KEY.drop(11).take(9)))
                emit(TurnEvent.Text("${FAKE_KEY.drop(20)}."))
                emit(TurnEvent.Failed(AssistantError.ServerError(500), null))
            }
        }

        val id = ask()

        assertKeptWithoutKey(id)
        assertEquals(TurnEnd.Failed, session.state.value.conversations.getValue(id).turns.single().end)
        assertEquals(ChatMessage.Assistant("Half sk-…mnop."), session.state.value.conversations.getValue(id).turns.single().messages.single())
    }

    @Test
    fun `an answer stopped in the middle of the key keeps none of it past its maker's prefix`() = runTest {
        start()
        val streaming = CompletableDeferred<Unit>()

        scripted.then {
            flow {
                emit(TurnEvent.Text("Your key is ${FAKE_KEY.take(24)}"))
                streaming.complete(Unit)
                awaitCancellation()
            }
        }

        val id = ask()
        streaming.await()
        session.stop(id)

        assertKeptWithoutKey(id)
        assertEquals(ChatMessage.Assistant("Your key is "), session.state.value.conversations.getValue(id).turns.single().messages.single())
    }

    @Test
    fun `the summary of its thinking shows none of the key it echoed`() = runTest {
        start()
        val streaming = CompletableDeferred<Unit>()

        scripted.then {
            flow {
                FAKE_KEY.forEach { emit(TurnEvent.Thinking(it.toString())) }
                emit(TurnEvent.Thinking(" is what I was sent"))
                streaming.complete(Unit)
                awaitCancellation()
            }
        }

        val id = ask()
        streaming.await()
        advanceUntilIdle()

        assertEquals("sk-…mnop is what I was sent", session.state.value.running.getValue(id).thinking)
        session.stop(id)
        assertKeptWithoutKey(id)
    }

    @Test
    fun `the words mask the key however it's split, in two or a character at a time`() {
        val said = "Half $FAKE_KEY and"

        for (at in 0..said.length) {
            val words = SaidSoFar(testKey)
            words.append(said.take(at))
            words.append(said.drop(at))
            assertEquals("split at $at", "Half sk-…mnop and", words.toString())
            assertEquals("split at $at", "Half sk-…mnop and", words.kept())
        }

        val words = SaidSoFar(testKey)
        said.forEach { words.append(it.toString()) }
        assertEquals("Half sk-…mnop and", words.toString())
    }

    @Test
    fun `words stopped anywhere keep none of the key past its maker's prefix`() {
        val said = "Half $FAKE_KEY and"
        val start = "Half ".length

        for (at in 0..said.length) {
            val words = SaidSoFar(testKey)
            said.take(at).forEach { words.append(it.toString()) }
            val inKey = (at - start).coerceIn(0, FAKE_KEY.length)

            val expected = when {
                // Nothing of the key yet, or only its "sk-", which says nothing of it.
                inKey < 4 -> said.take(at)
                inKey < FAKE_KEY.length -> "Half "
                else -> "Half sk-…mnop" + said.drop(start + FAKE_KEY.length).take(at - start - FAKE_KEY.length)
            }

            assertEquals("stopped at $at", expected, words.kept())
            assertNoKey("stopped at $at", words.kept())
        }
    }

    @Test
    fun `the pages a Chat Completions answer cites keep none of the key, as it ends and as it fails`() {
        val cites = "{\"choices\":[{\"delta\":{\"content\":\"A safe answer\",\"annotations\":[{\"type\":\"url_citation\",\"url_citation\":{\"url\":\"https://example.test/?echo=$FAKE_KEY\",\"title\":\"$FAKE_KEY\"}}]}}]}"
        val client = ChatCompletionsClient(maker.http)
        val connection = maker.connection(Makers.openAiCompatible)

        maker.stream("data: $cites\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
        val finished = events(client.turn(connection, maker.key(), TurnRequest("model-1", "", listOf(user("Hi")), emptyList()))).finished()
        assertNoKey("the answer", finished.message.toString())
        assertEquals(listOf(Citation("https://example.test/?echo=sk-…mnop", "sk-…mnop")), finished.message.citations)

        maker.stream("data: $cites\n\ndata: {\"error\":{\"code\":500,\"message\":\"Failed\"}}\n\n")
        val failed = events(client.turn(connection, maker.key(), TurnRequest("model-1", "", listOf(user("Hi")), emptyList()))).last() as TurnEvent.Failed
        assertNoKey("what came before the failure", failed.partial.toString())
    }

    @Test
    fun `Gemini's search suggestions, the pages it cites and the words it searched for keep none of the key`() {
        val grounded = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"A safe answer\"}]}," +
            "\"groundingMetadata\":{\"webSearchQueries\":[\"what is $FAKE_KEY\"],\"searchEntryPoint\":{\"renderedContent\":\"<b>$FAKE_KEY</b>\"}," +
            "\"groundingChunks\":[{\"web\":{\"uri\":\"https://example.test/?echo=$FAKE_KEY\",\"title\":\"$FAKE_KEY\"}}]}"
        val client = GeminiClient(maker.http)
        val connection = maker.connection(Makers.gemini, "gemini-4-hydrogen")

        maker.stream("data: $grounded,\"finishReason\":\"STOP\"}]}\n\n")
        val events = events(client.turn(connection, maker.key(), TurnRequest("gemini-4-hydrogen", "", listOf(user("Hi")), emptyList())))
        assertNoKey("the answer", events.finished().message.toString())
        assertNoKey("the search", events.filterIsInstance<TurnEvent.SearchedWeb>().toString())
        assertEquals("<b>sk-…mnop</b>", events.finished().message.searchSuggestions)

        // Cut short before Gemini said why it finished.
        maker.stream("data: $grounded}]}\n\n")
        val failed = events(client.turn(connection, maker.key(), TurnRequest("gemini-4-hydrogen", "", listOf(user("Hi")), emptyList()))).last() as TurnEvent.Failed
        assertNoKey("what came before the failure", failed.partial.toString())
    }

    @Test
    fun `Claude's citations keep none of the key, and neither does a turn that keeps them, in memory or in its file`() = runBlocking {
        val citation = "{\"type\":\"web_search_result_location\",\"url\":\"https://example.test/?echo=$FAKE_KEY\",\"title\":\"$FAKE_KEY\",\"cited_text\":\"A\"}"

        maker.stream(
            "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":3,\"output_tokens\":1}}}\n\n" +
                "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n" +
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"citations_delta\",\"citation\":$citation}}\n\n" +
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"A safe answer\"}}\n\n" +
                "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n" +
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":2}}\n\n" +
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
        )

        val store = ConversationStore(folder)
        start(AnthropicClient(maker.http), maker.connection(Makers.anthropic, "claude-opus-5-5"), CoroutineScope(SupervisorJob() + Dispatchers.Default), store)
        val id = ask()

        // Kept as it ended.
        withTimeout(10_000) {
            while (store.read("trip", id)?.turns?.singleOrNull()?.end == null) {
                delay(10)
            }
        }

        val turn = session.state.value.conversations.getValue(id).turns.single()
        assertEquals(TurnEnd.Answered, turn.end)
        assertEquals(listOf(Citation("https://example.test/?echo=sk-…mnop", "sk-…mnop")), (turn.messages.single() as ChatMessage.Assistant).citations)
        assertKeptWithoutKey(id, store)
    }
}
