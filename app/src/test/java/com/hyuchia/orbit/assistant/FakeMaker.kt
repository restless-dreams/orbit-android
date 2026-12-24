package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.Closeable
import java.util.concurrent.TimeUnit

/** A key no maker ever issued, to look for wherever it mustn't be. */
const val FAKE_KEY = "sk-test-FAKEKEY0123456789abcdefghijklmnop"

/** Another, with Gemini's beginning. */
const val FAKE_GOOGLE_KEY = "AIzaFAKEKEY0123456789abcdefghijklmnopq"

/**
 * A fake AI maker on the test's own machine (MockWebServer, over the plain
 * HTTP debug builds allow to localhost alone): it answers with recorded
 * streams, hand-written from the makers' documented examples, and keeps
 * each request to look at. Never the network.
 */
class FakeMaker : Closeable {
    val server = MockWebServer().apply { start() }
    val waits = mutableListOf<Long>()
    val http = MakerHttp(sleep = { waits += it })
    val baseUrl: String = server.url("/v1").toString().trimEnd('/')

    fun connection(maker: Maker, model: String = "model-1"): Connection = Connection("2f9c4a5e-0000-4000-8000-000000000001", maker.id, model, baseUrl)

    /** A key held to this fake maker's address, as one opened for its connection is. */
    fun key(text: String = FAKE_KEY): Secret = Secret.of(text)!!.forAddress(baseUrl)

    /** Answers the next request with `body`, as server-sent events. */
    fun stream(body: String, status: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "text/event-stream").setBody(body))
    }

    /** Answers the next request with the recorded stream `assistant/<name>`. */
    fun recorded(name: String) = stream(resource(name))

    fun json(body: String, status: Int = 200, vararg headers: Pair<String, String>) {
        val response = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
        headers.forEach { (name, value) -> response.setHeader(name, value) }
        server.enqueue(response)
    }

    fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("No request came")

    /** The next request's JSON body. */
    fun takeJson(): JsonObject = Json.parseToJsonElement(take().body.readUtf8()).jsonObject

    override fun close() {
        server.shutdown()
    }

    companion object {
        fun resource(name: String): String = FakeMaker::class.java.getResource("/assistant/$name")?.readText() ?: error("No recorded stream $name")

        /** Every event a turn streams, within a few seconds. */
        fun events(flow: kotlinx.coroutines.flow.Flow<TurnEvent>): List<TurnEvent> = runBlocking { withTimeout(10_000) { flow.toList() } }

        fun user(text: String, vararg attachments: Attachment) = ChatMessage.User(text, attachments.toList())

        /** A tool, as Orbit's map tools declare them. */
        val readMap = ToolDefinition(
            name = "read_map",
            description = "Reads the map.",
            inputSchema = Json.parseToJsonElement("""{"type":"object","properties":{"map":{"type":"string","title":"Map","format":"uuid"}}}""").jsonObject,
            readOnly = true,
            destructive = false,
        )

        val picture = Attachment("sunset.png", "image/png", byteArrayOf(1, 2, 3))
        val pdf = Attachment("itinerary.pdf", "application/pdf", byteArrayOf(4, 5, 6))
    }
}

/** The last event of a turn: how it ended. */
fun List<TurnEvent>.finished(): TurnEvent.Finished = last() as? TurnEvent.Finished ?: error("The turn didn't finish: ${last()}")

fun List<TurnEvent>.text(): String = filterIsInstance<TurnEvent.Text>().joinToString("") { it.text }
