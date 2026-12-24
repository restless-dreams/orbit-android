package com.hyuchia.orbit.assistant

import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The test's own server, on this computer: the only address these tests let count as public. */
private val SERVER = InetAddress.getByName("127.0.0.1")

/** The tests' servers' certificate, for the names they answer as, which the tests' client trusts. */
internal val TEST_CERTIFICATE: HeldCertificate = HeldCertificate.Builder().addSubjectAlternativeName("public.example").addSubjectAlternativeName("both.example").addSubjectAlternativeName("localhost").build()

/** A server that speaks HTTPS only, as the web the assistant reads does. */
internal fun httpsServer(): MockWebServer = MockWebServer().also { it.useHttps(HandshakeCertificates.Builder().heldCertificate(TEST_CERTIFICATE).build().sslSocketFactory(), false) }

/** The tests' client trusting [TEST_CERTIFICATE]. */
internal val TRUSTING: (OkHttpClient.Builder) -> Unit = { builder ->
    val trusted = HandshakeCertificates.Builder().addTrustedCertificate(TEST_CERTIFICATE.certificate).build()
    builder.sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager)
}

/**
 * Reading the web for the assistant: only the public internet, after every
 * redirect too, without cookies, within its size and time. The tests' server
 * runs on this computer, so they let its one address count as public, and
 * hold everything else to Orbit's rule.
 */
class WebPagesTest {
    private val server = httpsServer().also { it.start(SERVER, 0) }

    /** Names as the tests resolve them: `public.example` to the tests' server, `inside.example` to the local network. */
    private val names = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = when (hostname) {
            "public.example" -> listOf(SERVER)
            "inside.example" -> listOf(InetAddress.getByName("192.168.1.20"))
            "both.example" -> listOf(InetAddress.getByName("10.0.0.7"), SERVER)
            else -> Dns.SYSTEM.lookup(hostname)
        }
    }

    private val web = WebPages(dns = names, isPublic = { it == SERVER || PublicAddresses.isPublic(it) }, seconds = 2, tls = TRUSTING)

    @After
    fun cleanUp() {
        server.shutdown()
    }

    private fun address(path: String, host: String = "public.example"): String = "https://$host:${server.port}$path"

    private fun page(body: String, type: String = "text/html; charset=utf-8") = MockResponse().setHeader("Content-Type", type).setBody(body)

    private fun refusal(address: String, accepts: (String) -> Boolean = { true }, limit: (String) -> Long = { PAGE_BYTES }): String = runBlocking {
        try {
            web.fetch(address, accepts, limit)
            fail("$address was read")
            ""
        } catch (refused: PageRefused) {
            refused.message.orEmpty()
        }
    }

    @Test
    fun `a page on the public internet is read, without cookies or credentials`() = runBlocking {
        server.enqueue(page("<p>One</p>").setHeader("Set-Cookie", "session=abc"))
        server.enqueue(page("<p>Two</p>"))

        val first = web.fetch(address("/one"), { true }, { PAGE_BYTES })
        web.fetch(address("/two"), { true }, { PAGE_BYTES })

        assertEquals("<p>One</p>", first.bytes.decodeToString())
        assertEquals("text/html", first.mediaType)
        assertFalse(first.cut)
        server.takeRequest()
        val second = server.takeRequest()
        assertNull(second.getHeader("Cookie"))
        assertNull(second.getHeader("Authorization"))
    }

    @Test
    fun `addresses on this phone or the local network are never asked, by number or by name`() {
        for (address in listOf("http://127.0.0.2:${server.port}/", "http://[::1]:${server.port}/", "http://192.168.1.1/", "http://10.0.0.1/", "http://169.254.169.254/latest", "http://2130706434/", address("/", "inside.example"))) {
            assertTrue(address, refusal(address).contains("never reads"))
        }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a name that resolves to the local network too reaches only its public address`() = runBlocking {
        server.enqueue(page("<p>Here</p>"))
        assertEquals("<p>Here</p>", web.fetch(address("/", "both.example"), { true }, { PAGE_BYTES }).bytes.decodeToString())
    }

    @Test
    fun `a redirect is followed only to the public internet, and only over http or https`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", address("/secret", "inside.example")))
        assertTrue(refusal(address("/start")).contains("never reads"))

        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "http://127.0.0.2:${server.port}/secret"))
        assertTrue(refusal(address("/start")).contains("never reads"))

        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "file:///data/data/com.hyuchia.orbit/files/maps"))
        assertTrue(refusal(address("/start")).contains("isn't a web page's"))

        // Each redirect was asked for; nothing after it.
        assertEquals(3, server.requestCount)
        assertTrue((1..3).all { server.takeRequest().path == "/start" })

        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/next"))
        server.enqueue(page("<p>Next</p>"))
        val followed = web.fetch(address("/start"), { true }, { PAGE_BYTES })
        assertEquals(address("/next").toHttpUrl(), followed.url)
    }

    @Test
    fun `an http address is read over HTTPS, its redirects too, and never as plain text`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://public.example:${server.port}/next"))
        server.enqueue(page("<p>Secure</p>"))

        // The address as the conversation has it, with the port the tests' server has: read over TLS.
        val read = web.fetch("http://public.example:${server.port}/start", { true }, { PAGE_BYTES })
        assertEquals("<p>Secure</p>", read.bytes.decodeToString())
        assertEquals("https", read.url.scheme)
        assertTrue((1..2).all { server.takeRequest().handshake != null })

        // A server that speaks only plain text is never read: Orbit doesn't fall back to it. What reaches the server is a
        // TLS handshake (a record of type 0x16), never a request in plain text; a server reading it as HTTP would count
        // it as a request whenever the handshake's random bytes hold a line break, so the first byte is what's checked.
        ServerSocket(0, 1, SERVER).use { plain ->
            plain.soTimeout = 5_000

            val firstBytes = Executors.newSingleThreadExecutor().let { reader ->
                try {
                    reader.submit<List<Int>> {
                        plain.accept().use { connection ->
                            generateSequence { connection.getInputStream().read() }.takeWhile { it >= 0 }.take(1).toList()
                        }
                    }
                } finally {
                    reader.shutdown()
                }
            }

            val refused = refusal("http://public.example:${plain.localPort}/")

            assertTrue(refused, refused.startsWith("Orbit reads only HTTPS pages, and public.example didn't answer over HTTPS"))
            assertEquals(listOf(0x16), firstBytes.get(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `a page's time holds across its redirects, each answering in time`() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/two").setHeadersDelay(900, TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/three").setHeadersDelay(900, TimeUnit.MILLISECONDS))
        server.enqueue(page("<p>Late</p>").setHeadersDelay(900, TimeUnit.MILLISECONDS))
        val started = System.nanoTime()

        assertTrue(refusal(address("/one")).contains("longer than 2 seconds"))
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(2_600))
    }

    @Test
    fun `a page that keeps redirecting is let go`() {
        repeat(8) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/again")) }
        assertTrue(refusal(address("/")).contains("more than"))
    }

    @Test
    fun `a page is read to its limit, its type checked, and given up after its time`() = runBlocking {
        server.enqueue(page("x".repeat(5_000), "text/plain"))
        val cut = web.fetch(address("/long"), { true }, { 1_000 })
        assertTrue(cut.cut)
        assertEquals(1_000, cut.bytes.size)

        server.enqueue(MockResponse().setHeader("Content-Type", "application/zip").setBody(Buffer().write(ByteArray(10))))
        assertTrue(refusal(address("/zip"), accepts = { it.startsWith("text/") }).contains("application/zip"))

        server.enqueue(page("<p>Slow</p>").setBodyDelay(5, TimeUnit.SECONDS))
        assertTrue(refusal(address("/slow")).contains("longer than"))

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(refusal(address("/gone")).contains("404"))
    }

    @Test
    fun `public addresses are told from this phone's, the local network's and the reserved ones`() {
        fun public(text: String) = PublicAddresses.isPublic(InetAddress.getByName(text))

        for (address in listOf("93.184.216.34", "1.1.1.1", "8.8.8.8", "2606:4700:4700::1111", "2001:4860:4860::8888", "::ffff:93.184.216.34", "2002:5db8:d822::1")) {
            assertTrue(address, public(address))
        }

        val private = listOf(
            "0.0.0.0", "10.1.2.3", "100.64.0.1", "127.0.0.1", "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.0.0.8", "192.0.2.1",
            "192.168.0.1", "198.18.0.1", "198.51.100.1", "203.0.113.9", "224.0.0.1", "240.0.0.1", "255.255.255.255",
            "::", "::1", "::ffff:10.0.0.1", "::ffff:127.0.0.1", "64:ff9b::a00:1", "2002:c0a8:101::1", "fc00::1", "fd12::1", "fe80::1", "fec0::1", "ff02::1", "2001:db8::1", "100::1",
        )

        for (address in private) {
            assertFalse(address, public(address))
        }
    }

    @Test
    fun `a page's text is read in its own charset when the server doesn't say`() {
        val latin = "<meta charset=\"iso-8859-1\"><p>Año</p>".toByteArray(Charsets.ISO_8859_1)
        assertEquals("<meta charset=\"iso-8859-1\"><p>Año</p>", PageText.decode(latin, null))
        assertArrayEquals("Año".toByteArray(), PageText.decode("Año".toByteArray(), null).toByteArray())
    }
}
