package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit

class MakerHttpTest {
    private val maker = FakeMaker()
    private val key = maker.key()
    private val chat = ChatCompletionsClient(maker.http)
    private val connection = maker.connection(Makers.openAiCompatible)

    @After
    fun stop() = maker.close()

    private fun failure(block: suspend () -> Unit): AssistantError = runBlocking {
        try {
            block()
            fail("It didn't fail")
            error("")
        } catch (failure: AssistantFailure) {
            failure.error
        }
    }

    private fun models() = failure { chat.models(connection, key) }

    private fun turn() = events(chat.turn(connection, key, TurnRequest("model-1", "", listOf(user("Hi")), emptyList())))

    @Test
    fun `a redirect is never followed, it's an error naming where it pointed, and the key went nowhere else`() {
        maker.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example/v1/models"))

        assertEquals(AssistantError.Redirected("elsewhere.example"), models())
        assertEquals(1, maker.server.requestCount)
    }

    @Test
    fun `too many requests are tried again as retry-after says, at most three times`() {
        repeat(4) { maker.json("""{"error":{"message":"Slow down"}}""", 429, "retry-after" to "2") }

        assertEquals(AssistantError.RateLimited(2), models())
        assertEquals(4, maker.server.requestCount)
        assertEquals(listOf(2000L, 2000L, 2000L), maker.waits)
    }

    @Test
    fun `an overloaded server is tried again after 1, 2 and 4 seconds, and an answer after that goes on`() {
        repeat(2) { maker.json("""{"error":{"message":"Overloaded"}}""", 529) }
        maker.recorded("chat/no-ids.sse")

        assertEquals(StopReason.ToolCalls, turn().finished().stop)
        assertEquals(listOf(1000L, 2000L), maker.waits)
    }

    @Test
    fun `a wait longer than twenty seconds isn't waited out, and the turn says when to try again`() {
        maker.json("""{"error":{"message":"Slow down"}}""", 429, "retry-after-ms" to "90000")

        assertEquals(AssistantError.RateLimited(90), (turn().last() as TurnEvent.Failed).error)
        assertEquals(emptyList<Long>(), maker.waits)
    }

    @Test
    fun `no credits left isn't tried again`() {
        maker.json("""{"error":{"message":"You exceeded your current quota","type":"insufficient_quota","code":"insufficient_quota"}}""", 429)

        assertEquals(AssistantError.OutOfCredits("You exceeded your current quota"), models())
        assertEquals(1, maker.server.requestCount)
    }

    @Test
    fun `a refused key says so, with the maker's words, and the key it quoted masked whole and in part`() {
        maker.json("""{"error":{"message":"Incorrect API key provided: $FAKE_KEY. Yours ends in ${FAKE_KEY.takeLast(8)}."}}""", 401)
        val error = models() as AssistantError.KeyRefused

        assertEquals("Incorrect API key provided: sk-…mnop. Yours ends in sk-…mnop.", error.message)
        assertFalse(error.toString().contains(FAKE_KEY.takeLast(8)))
    }

    @Test
    fun `a web page where the API should be isn't the API, nor is JSON of another shape`() {
        maker.server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>Welcome to nginx</html>"))
        assertEquals(AssistantError.NotTheApi, models())

        maker.json("""{"hello":"world"}""")
        assertEquals(AssistantError.NotTheApi, models())

        maker.server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>Welcome to nginx</html>"))
        assertEquals(AssistantError.NotTheApi, (turn().last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a server without a model list says so, and a turn's 404 is a model it doesn't have`() {
        maker.json("""{"error":"not found"}""", 404)
        assertEquals(AssistantError.NoModelList, models())

        maker.json("""{"error":{"message":"The model does not exist"}}""", 404)
        assertEquals(AssistantError.ModelNotFound("model-1"), (turn().last() as TurnEvent.Failed).error)
    }

    @Test
    fun `a server that can't be reached is no connection, and one that drops mid-answer is a lost connection`() {
        maker.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertEquals(AssistantError.NoConnection, models())

        maker.server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Part\"}}]}\n\n" + "x".repeat(10_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertEquals(AssistantError.ConnectionLost, (turn().last() as TurnEvent.Failed).error)
    }

    @Test
    fun `stopping a stream closes its connection at once`() {
        // The first event, then the rest 64 bytes a second, for a minute and a half.
        maker.server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Part\"}}]}\n\n" + ": waiting\n".repeat(600))
                .throttleBody(64, 1, TimeUnit.SECONDS),
        )
        val started = System.nanoTime()

        runBlocking { withTimeout(5_000) { chat.turn(connection, key, TurnRequest("model-1", "", listOf(user("Hi")), emptyList())).first() } }

        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
    }

    @Test
    fun `the key goes only in its header, as the request leaves, never in the request's own text or address`() {
        val http = MakerHttp()
        val request = http.request(maker.server.url("/v1/models"), Headers.headersOf(), key, KeyHeader.Bearer).build()

        assertFalse(request.toString().contains(FAKE_KEY))
        assertFalse(request.headers.toString().contains(FAKE_KEY))
        assertFalse(makerHttpClient().newCall(request).request().toString().contains(FAKE_KEY))
        assertTrue(request.toString().contains("sk-…mnop"))

        maker.json("""{"data":[]}""")
        runBlocking { chat.models(connection, key) }
        val sent = maker.take()
        assertEquals("Bearer $FAKE_KEY", sent.getHeader("Authorization"))
        assertFalse(sent.requestUrl.toString().contains(FAKE_KEY))
    }

    @Test
    fun `release builds' client refuses plain HTTP even to the computer's own address`() {
        val request = Request.Builder().url(maker.server.url("/v1/models")).build()

        try {
            makerHttpClient(localServers = false).newCall(request).execute()
            fail("Plain HTTP went through")
        } catch (refused: UnknownServiceException) {
            assertTrue(refused.message.orEmpty().contains("CLEARTEXT"))
        }

        assertEquals(0, maker.server.requestCount)
        val release = ChatCompletionsClient(MakerHttp(makerHttpClient(localServers = false), localServers = false))
        assertEquals(AssistantError.NotHttps, failure { release.models(connection, key) })
    }

    @Test
    fun `a key opened for one connection never goes to another's server`() {
        val elsewhere = FakeMaker()

        try {
            // Key A, held to this fake maker, with connection B's server.
            val turn = events(chat.turn(elsewhere.connection(Makers.openAiCompatible), key, TurnRequest("model-1", "", listOf(user("Hi")), emptyList())))
            assertEquals(AssistantError.KeyForAnotherAddress, (turn.last() as TurnEvent.Failed).error)
            assertEquals(AssistantError.KeyForAnotherAddress, failure { chat.models(elsewhere.connection(Makers.openAiCompatible), key) })
            // A key held to no address goes nowhere.
            assertEquals(AssistantError.KeyForAnotherAddress, failure { chat.models(connection, Secret.of(FAKE_KEY)!!) })
            assertEquals(0, elsewhere.server.requestCount)
            assertEquals(0, maker.server.requestCount)
        } finally {
            elsewhere.close()
        }
    }

    @Test
    fun `a key goes under its address's path alone, on its scheme, host and port`() {
        val held = Secret.of(FAKE_KEY)!!.forAddress("https://api.example.com/v1")

        assertTrue(held.goesTo(okhttp3.HttpUrl.Builder().scheme("https").host("api.example.com").addPathSegments("v1/models").build()))
        assertFalse(held.goesTo(okhttp3.HttpUrl.Builder().scheme("https").host("api.example.com").addPathSegments("v10/models").build()))
        assertFalse(held.goesTo(okhttp3.HttpUrl.Builder().scheme("https").host("api.example.com").port(8443).addPathSegments("v1/models").build()))
        assertFalse(held.goesTo(okhttp3.HttpUrl.Builder().scheme("http").host("api.example.com").addPathSegments("v1/models").build()))
        assertFalse(held.goesTo(okhttp3.HttpUrl.Builder().scheme("https").host("evil.example").addPathSegments("v1/models").build()))
    }

    @Test
    fun `a web page at a wrong address reads as a wrong address, not a missing model`() {
        maker.server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html").setBody("<html>404 Not Found</html>"))
        assertEquals(AssistantError.NotTheApi, models())

        maker.server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html").setBody("<html>404 Not Found</html>"))
        assertEquals(AssistantError.NotTheApi, (turn().last() as TurnEvent.Failed).error)
    }

    @Test
    fun `an account with no balance left is out of credit, and isn't tried again`() {
        maker.json("""{"error":{"type":"exceeded_current_quota_error","message":"Your account is not active, or account balance is insufficient or the account has been disabled"}}""", 429)

        assertTrue(models() is AssistantError.OutOfCredits)
        assertEquals(1, maker.server.requestCount)
        assertEquals(emptyList<Long>(), maker.waits)
    }

    @Test
    fun `JSON where a stream should be is the maker's error, or with no error a server that isn't the API`() {
        maker.json("""{"error":{"code":402,"message":"Insufficient credits"}}""")
        assertTrue((turn().last() as TurnEvent.Failed).error is AssistantError.OutOfCredits)

        maker.json("""{"id":"x","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"Hi"},"finish_reason":"stop"}]}""")
        assertEquals(AssistantError.NotTheApi, (turn().last() as TurnEvent.Failed).error)
    }

    @Test
    fun `stopping a key's check closes its connection at once`() {
        maker.server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"data\":[" + " ".repeat(6_000) + "]}").throttleBody(64, 1, TimeUnit.SECONDS))
        val started = System.nanoTime()

        runBlocking { kotlinx.coroutines.withTimeoutOrNull(1_000) { chat.models(connection, key) } }

        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(4))
    }

    @Test
    fun `a maker that says not to try again isn't tried again, and a date or Gemini's retry delay is waited out`() {
        maker.server.enqueue(MockResponse().setResponseCode(503).setHeader("x-should-retry", "false").setBody("{}"))
        assertEquals(AssistantError.Busy(null), models())
        assertEquals(1, maker.server.requestCount)

        val inAWhile = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(3).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        maker.json("""{"error":{"message":"Slow down"}}""", 429, "retry-after" to inAWhile)
        maker.json("""{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"7s"}]}}""", 429)
        maker.json("""{"data":[]}""")
        runBlocking { chat.models(connection, key) }

        assertTrue(maker.waits[0] in 1_000L..3_000L)
        assertEquals(7_000L, maker.waits[1])
    }

    @Test
    fun `all of a request's waits together come to thirty seconds at most`() {
        repeat(4) { maker.json("""{"error":{"message":"Slow down"}}""", 429, "retry-after" to "15") }

        assertEquals(AssistantError.RateLimited(15), models())
        assertEquals(listOf(15_000L, 15_000L), maker.waits)
    }

    @Test
    fun `a key held to one address stays held there, so one opened for one connection never goes to another's server`() {
        val elsewhere = FakeMaker()

        try {
            // The review's reproduction: a key opened for A, held again to B, as a later fix might try.
            val reheld = key.forAddress(elsewhere.baseUrl)

            assertEquals(AssistantError.KeyForAnotherAddress, failure { chat.models(elsewhere.connection(Makers.openAiCompatible), reheld) })
            assertFalse(reheld.goesTo(elsewhere.server.url("/v1/models")))
            assertEquals(0, elsewhere.server.requestCount)
        } finally {
            elsewhere.close()
        }
    }

    @Test
    fun `a short key's last eight characters are masked too`() {
        val short = Secret.of("local-0123abcd")!!

        assertEquals("Bad key …: …", MakerHttp.masked("Bad key local-0123abcd: 0123abcd", short))
    }

    @Test
    fun `a server that can't be reached in time is no connection, and one gone quiet is a lost connection`() {
        val http = MakerHttp()

        assertEquals(AssistantError.NoConnection, http.connectionError(SocketTimeoutException("Connect timed out")))
        assertEquals(AssistantError.NoConnection, http.connectionError(SocketTimeoutException("failed to connect to /10.255.255.1 (port 443) after 15000ms")))
        assertEquals(AssistantError.ConnectionLost, http.connectionError(SocketTimeoutException("timeout")))
        assertEquals(AssistantError.ConnectionLost, http.connectionError(InterruptedIOException("timeout")))
    }

    @Test
    fun `a web page refusing at a maker's own address is a block, not a wrong address`() {
        val http = MakerHttp()

        assertTrue(http.atAMakersOwnAddress("https://api.anthropic.com/v1/messages".toHttpUrl()))
        assertTrue(http.atAMakersOwnAddress("https://openrouter.ai/api/v1/chat/completions".toHttpUrl()))
        assertFalse(http.atAMakersOwnAddress("https://ai.example.com/v1/chat/completions".toHttpUrl()))
        assertFalse(http.atAMakersOwnAddress("https://api.anthropic.com.example.com/v1/messages".toHttpUrl()))
    }

    @Test
    fun `the makers' connections close when asked, as a turn lets go of its key`() {
        maker.stream("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
        events(ChatCompletionsClient(maker.http).turn(maker.connection(Makers.openAiCompatible), maker.key(), TurnRequest("model-1", "", listOf(user("Hi")), emptyList())))

        // Kept for the next request, the key's header in its state, until it's told to go.
        assertEquals(1, maker.http.connections)
        runBlocking { maker.http.forgetConnections().join() }
        assertEquals(0, maker.http.connections)
    }
}
