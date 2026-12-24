package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.readMap
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import com.hyuchia.orbit.data.CrashLog
import com.hyuchia.orbit.data.backupFiles
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Headers
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * A fake key, wherever it mustn't be: an error's text, an exception's
 * message, a crash report, a request's or response's text, the turn's
 * events and what's kept of them, the log, the settings and a backup.
 * (Conversations' files are the next merge request's, with their own
 * test.)
 */
class KeyLeakTest {
    private val root: File = Files.createTempDirectory("orbit-leaks").toFile()
    private val maker = FakeMaker()

    @After
    fun cleanUp() {
        maker.close()
        root.deleteRecursively()
    }

    private fun assertNoKey(where: String, text: String, key: String = FAKE_KEY) {
        assertFalse("$where has the key: $text", text.contains(key, ignoreCase = true))
        assertFalse("$where has the key's end: $text", text.contains(key.takeLast(8), ignoreCase = true))
    }

    /** Each family's client, with the key it takes and the stream of an error inside the answer that quotes it. */
    private val families = listOf(
        Triple(Makers.anthropic, FAKE_KEY, "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Bad key $FAKE_KEY\"}}\n\n"),
        Triple(Makers.openAi, FAKE_KEY, "data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"invalid_prompt\",\"message\":\"Bad key $FAKE_KEY\"}}}\n\n"),
        Triple(Makers.openAiCompatible, FAKE_KEY, "data: {\"error\":{\"code\":400,\"message\":\"Bad key $FAKE_KEY\"}}\n\n"),
        Triple(Makers.gemini, FAKE_GOOGLE_KEY, "data: {\"error\":{\"code\":400,\"message\":\"Bad key $FAKE_GOOGLE_KEY\",\"status\":\"INVALID_ARGUMENT\"}}\n\n"),
    )

    private fun clientFor(family: ApiFamily) = MakerClients(maker.http).of(family)

    @Test
    fun `no error, exception or event of a turn has the key, in any family, even when the maker quotes it`() {
        for ((on, text, inStream) in families) {
            val key = maker.key(text)
            val client = clientFor(on.family)
            val connection = maker.connection(on)
            val quoting = """{"error":{"message":"Bad key $text","type":"invalid_request_error","code":"$text"}}"""

            for (status in listOf(400, 401, 402, 403, 404, 413, 422)) {
                maker.json(quoting, status)
                val events = events(client.turn(connection, key, TurnRequest("model-1", "", listOf(user("Hi")), listOf(readMap))))
                assertTrue("${on.id} $status", events.last() is TurnEvent.Failed)
                assertNoKey("${on.id}: a $status's events", events.toString(), text)
            }

            maker.stream(inStream)
            val events = events(client.turn(connection, key, TurnRequest("model-1", "", listOf(user("Hi")), listOf(readMap))))
            assertTrue(on.id, events.last() is TurnEvent.Failed)
            assertNoKey("${on.id}: an error in the stream", events.toString(), text)

            maker.json(quoting, 401)

            try {
                runBlocking { client.models(connection, key) }
                fail("${on.id}: the check took a refused key")
            } catch (failure: AssistantFailure) {
                assertNoKey("${on.id}: the failure's message", failure.message.orEmpty(), text)
                assertNoKey("${on.id}: the failure", failure.toString(), text)
                assertNoKey("${on.id}: its error", failure.error.toString(), text)
            }
        }
    }

    @Test
    fun `an answer that quotes the key is kept without it`() {
        maker.stream(
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"You sent $FAKE_KEY\",\"tool_calls\":[{\"index\":0,\"id\":\"c\",\"function\":{\"name\":\"read_map\",\"arguments\":\"{\\\"map\\\":\\\"$FAKE_KEY\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n",
        )
        val finished = events(clientFor(ApiFamily.ChatCompletions).turn(maker.connection(Makers.openAiCompatible), maker.key(), TurnRequest("model-1", "", listOf(user("Hi")), listOf(readMap)))).finished()

        assertNoKey("the kept answer", finished.message.toString())
        assertNoKey("its record", finished.message.kept!!.raw.toString())
        assertEquals("You sent sk-…mnop", finished.message.text)
    }

    @Test
    fun `neither the request the code builds nor the response it gets back has the key, for either header`() {
        for (header in KeyHeader.entries) {
            val key = maker.key()
            maker.json("{}", 401)
            val request = maker.http.request(maker.server.url("/v1/models"), Headers.headersOf(), key, header).get().build()
            val call = makerHttpClient().newCall(request)
            val response = call.execute()

            assertNoKey("$header: the request", request.toString())
            assertNoKey("$header: the call's request", call.request().toString())
            assertNoKey("$header: the response", response.toString())
            assertNoKey("$header: the response's request", response.request.toString())
            assertNoKey("$header: the response's request's headers", response.request.headers.toString())
            response.close()

            // It did go, in its header.
            val sent = maker.take()
            assertEquals(if (header == KeyHeader.Bearer) "Bearer $FAKE_KEY" else FAKE_KEY, sent.getHeader(if (header == KeyHeader.Bearer) "Authorization" else "x-goog-api-key"))
        }
    }

    @Test
    fun `no code reads the request a response went with, but for its address, nor the response off the network`() {
        val sources = File("src/main/java/com/hyuchia/orbit/assistant").listFiles().orEmpty().filter { it.extension == "kt" }

        sources.forEach { file ->
            val text = file.readText()
            assertFalse(file.name, text.contains("networkResponse") || text.contains("priorResponse"))
            assertEquals(file.name, emptyList<String>(), Regex("""\.request\.(?!url\b)\w+""").findAll(text).map { it.value }.toList())
        }
    }

    @Test
    fun `only the key's header, its sealing and its masking see its text`() {
        val allowed = setOf("Secret.kt", "MakerHttp.kt", "AssistantKeys.kt", "Streaming.kt")
        val callers = File("src/main/java").walkTopDown()
            .filter { it.extension == "kt" }
            .filter { file -> file.readText().let { (it.contains("package com.hyuchia.orbit.assistant") || it.contains("import com.hyuchia.orbit.assistant.Secret")) && it.contains(".reveal()") } }
            .map { it.name }
            .toSet()

        assertEquals(allowed, callers + "Secret.kt")
    }

    @Test
    fun `only the key's opening and the check hold a key to an address`() {
        val callers = File("src/main/java").walkTopDown()
            .filter { it.extension == "kt" }
            .filter { file -> Regex("""\.forAddress\(""").containsMatchIn(file.readText()) }
            .map { it.name }
            .toSet()

        assertEquals(setOf("AssistantKeys.kt", "AssistantConnections.kt"), callers)
    }

    @Test
    fun `a crash's long message is masked in moments, as the app crashes`() {
        val long = "Couldn't read " + "a.b+c/d=".repeat(5_000) + " nor " + "x".repeat(40_000) + " with $FAKE_KEY"
        val started = System.nanoTime()
        val masked = CrashLog.maskMessage(long, emptyList())

        assertTrue(System.nanoTime() - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(1))
        assertTrue(masked, masked.startsWith("Couldn't read"))
        assertNoKey("a long message", masked)
    }

    @Test
    fun `a crash report masks anything shaped like a key, never needing the key`() {
        val log = CrashLog(File(root, "crashes"), "Orbit")
        val reports = listOf(
            IllegalArgumentException("Unexpected char 0x0a at 5 in x-api-key value: $FAKE_KEY"),
            IllegalStateException("Couldn't use AIzaSyD-0123456789abcdefghijklmnop"),
            IOException("token=gsk_0123456789abcdef, xai-0123456789abcdefghij and a long one ABCDEFGHIJKLMNOPQRSTUVWX12"),
            IllegalStateException("Bad key 0123456789abcdef0123456789abcdef.AbCdEfGhIjKlMnOp and ABSKQmVkcm9ja0FQSUtleS1+abcDEF/ghiJKL=mnoPQR+stuVWX/yz012="),
        ).map { log.record("main", it).readText() }

        reports.forEach { assertNoKey("a crash report", it) }
        assertFalse(reports[1].contains("AIzaSyD"))
        assertFalse(reports[2].contains("gsk_0123"))
        assertFalse(reports[2].contains("xai-0123"))
        assertFalse(reports[2].contains("ABCDEFGHIJKLMNOPQRSTUVWX12"))
        assertFalse(reports[3].contains("AbCdEfGhIjKlMnOp"))
        assertFalse(reports[3].contains("ghiJKL"))
        // Words and short names stay: the report still says what happened.
        assertTrue(reports[0].contains("Unexpected char 0x0a at 5 in x-api-key value: …"))
        assertTrue(reports[2].contains("and a long one …"))
    }

    @Test
    fun `the assistant's code logs only what went wrong, in words of its own, never a key`() {
        val sources = File("src/main/java/com/hyuchia/orbit/assistant").listFiles().orEmpty().filter { it.extension == "kt" }
        val calls = sources.flatMap { file -> Regex("""\bLogs?\.[a-z]+\((.*)\)""").findAll(file.readText()).map { file.name to it.groupValues[1] } }

        assertTrue(sources.isNotEmpty())

        calls.forEach { (file, arguments) ->
            // A tag, then a message of its own words and at most the kind of what failed, or a call that didn't work in Orbit's own words (failedCall).
            assertTrue("$file: $arguments", Regex("""TAG, "[^"$]*(\$\{failed\.javaClass\.simpleName\}|\$\{known\})?"""").matches(arguments))
        }

        sources.forEach { file -> assertFalse(file.name, Regex("""println\(|printStackTrace\(""").containsMatchIn(file.readText())) }
    }

    @Test
    fun `a call that didn't work is logged in Orbit's own words, never what the AI gave, nor a name it made up`() {
        val schema = Json.parseToJsonElement("""{"type":"object","properties":{"node_id":{"type":"string"},"outline":{"type":"string"}}}""").jsonObject
        val addNodes = ToolDefinition("add_nodes", "Add ideas.", schema, readOnly = false, destructive = false)
        val input = """{"node_id":"$FAKE_KEY","outline":"- Swim at Hierve el Agua","$FAKE_KEY":"x"}"""
        val call = ToolCall("c1", "add_nodes", Json.parseToJsonElement(input).jsonObject, input)

        val line = failedCall(call, addNodes, StepFailure.NoSuchIdea, null)
        val thrown = failedCall(ToolCall("c2", FAKE_KEY, null, "{"), null, null, IllegalStateException(FAKE_KEY))

        assertEquals("add_nodes, NoSuchIdea; fields: node_id, outline, 1 other", line)
        assertTrue(thrown, thrown.startsWith("a tool Orbit didn't offer, for a reason Orbit doesn't know (java.lang.IllegalStateException, at "))
        listOf(line, thrown).forEach { assertNoKey("the log", it) }
        assertFalse(line.contains("Hierve"))
    }

    @Test
    fun `backups take only maps, settings, history, trash and the folder's deletions, never the keys beside them, nor conversations`() {
        val files = File(root, "files")
        listOf(
            "maps/trip/map.md" to "# Trip",
            "datastore/settings.preferences_pb" to "settings",
            "history/trip/1.md" to "# Trip",
            "trash/old/map.md" to "# Old",
            "folder-deletions.json" to "[]",
            "assistant/trip.json" to "a conversation",
            "crashes/crash-1.txt" to "a crash",
        ).forEach { (path, text) -> File(files, path).apply { parentFile!!.mkdirs() }.writeText(text) }
        File(root, "no_backup/assistant/keys/2f9c4a5e-0000-4000-8000-000000000001.key").apply { parentFile!!.mkdirs() }.writeText(FAKE_KEY)

        for (newPhone in listOf(false, true)) {
            val chosen = backupFiles(files, Long.MAX_VALUE, newPhone).filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }

            assertTrue(chosen.contains("files/maps/trip/map.md"))
            assertEquals(newPhone, chosen.contains("files/history/trip/1.md"))
            chosen.forEach { path -> assertTrue(path, listOf("files/maps/", "files/datastore/", "files/history/", "files/trash/", "files/folder-deletions.json").any { path.startsWith(it) }) }
            chosen.forEach { path -> assertNoKey(path, File(root, path).readText()) }
        }
    }

    @Test
    fun `a redirect's error names only the host it pointed to`() {
        maker.server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "https://elsewhere.example/steal?key=$FAKE_KEY"))
        val events = events(ChatCompletionsClient(maker.http).turn(maker.connection(Makers.openAiCompatible), maker.key(), TurnRequest("model-1", "", listOf(user("Hi")), emptyList())))

        assertEquals(AssistantError.Redirected("elsewhere.example"), (events.last() as TurnEvent.Failed).error)
        assertNoKey("the redirect's events", events.toString())
    }
}
