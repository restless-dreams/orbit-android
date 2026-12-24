package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.FakeMaker.Companion.events
import com.hyuchia.orbit.assistant.FakeMaker.Companion.user
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** The test certificate's keystore's password: a throwaway certificate for localhost, for these tests alone. */
private const val TEST_TLS_PASSWORD = "orbit-test-only"

/**
 * Android refuses network on the main thread, and closing a TLS socket
 * writes its close_notify, so the makers' client never closes a socket on
 * the thread that asks it to, which may be the main one: forgetting its
 * connections as a turn or a key's check lets go of the key, or stopping a
 * call. Against an HTTPS fake maker, with sockets that note the thread
 * they're closed on.
 */
class OffTheCallersThreadTest {
    private val closedOn = CopyOnWriteArrayList<String>()
    private val closed = CountDownLatch(1)
    private val tls = testTls()
    private val server = MockWebServer().apply {
        useHttps(tls.first.socketFactory, false)
        start()
    }

    private val baseUrl = server.url("/v1").toString().trimEnd('/')
    private val client = makerHttpClient(localServers = true).newBuilder().socketFactory(NotingSockets(closedOn, closed)).sslSocketFactory(tls.first.socketFactory, tls.second).build()
    private val http = MakerHttp(client)
    private val connection = Connection("2f9c4a5e-0000-4000-8000-0000000000e1", Makers.openAiCompatible.id, "model-1", baseUrl)
    private val key = Secret.of(FAKE_KEY)!!.forAddress(baseUrl)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun stop() {
        scopes.forEach { it.cancel() }
        server.shutdown()
    }

    /** Runs `block` on a thread of its own, as the main thread would, and says its name. */
    private fun asTheMainThread(block: () -> Unit): String = thread(name = "orbit-main") { block() }.also { it.join() }.name

    private fun request() = TurnRequest("model-1", "", listOf(user("Hi")), emptyList())

    @Test
    fun `forgetting the connections closes them off the caller's thread`() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
        assertEquals(StopReason.Done, events(ChatCompletionsClient(http).turn(connection, key, request())).finished().stop)
        assertEquals(1, http.connections)

        var closing: Job? = null
        val caller = asTheMainThread { closing = http.forgetConnections() }
        closing!!.join()

        assertEquals(0, http.connections)
        assertTrue(closedOn.isNotEmpty())
        assertFalse(closedOn.toString(), caller in closedOn)
    }

    @Test
    fun `stopping a call that waits for its answer cancels it off the caller's thread`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        // Over HTTP/1.1, where cancelling closes the call's socket; over HTTP/2 it resets its stream, from OkHttp's own writer.
        val http = MakerHttp(client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build())
        val turn = scope.launch { ChatCompletionsClient(http).turn(connection, key, request()).collect {} }
        server.takeRequest(5, TimeUnit.SECONDS) ?: error("No request came")

        val caller = asTheMainThread { turn.cancel() }
        turn.join()

        assertTrue("The call was never cancelled", closed.await(5, TimeUnit.SECONDS))
        assertFalse(closedOn.toString(), caller in closedOn)
    }

    /** Sockets that note the thread each is closed on: a TLS socket's close closes its own on the same thread. */
    private class NotingSockets(private val closedOn: MutableList<String>, private val closed: CountDownLatch) : SocketFactory() {
        private fun noting(): Socket = object : Socket() {
            override fun close() {
                closedOn += Thread.currentThread().name
                closed.countDown()
                super.close()
            }
        }

        override fun createSocket(): Socket = noting()

        override fun createSocket(host: String?, port: Int): Socket = noting().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = createSocket(host, port)

        override fun createSocket(host: InetAddress?, port: Int): Socket = noting().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = createSocket(address, port)
    }

    private companion object {
        /** TLS for localhost, from the test certificate: the server's and the client's, which trusts only it. */
        fun testTls(): Pair<SSLContext, X509TrustManager> {
            val store = KeyStore.getInstance("PKCS12")
            OffTheCallersThreadTest::class.java.getResourceAsStream("/assistant/tls/localhost.p12")!!.use { store.load(it, TEST_TLS_PASSWORD.toCharArray()) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, TEST_TLS_PASSWORD.toCharArray()) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) }
            return context to trust.trustManagers.filterIsInstance<X509TrustManager>().single()
        }
    }
}
