package com.hyuchia.orbit.assistant

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The most a page, or a picture, may come to: past it, the rest isn't read. */
internal const val PAGE_BYTES = 2L * 1024 * 1024

/** The most a picture from the web may come to. */
internal const val PICTURE_BYTES = 15L * 1024 * 1024

/** How long a page has, all told, from asking to its last byte. */
private const val PAGE_SECONDS = 20L

/** How many redirects a page may go through. */
private const val REDIRECTS = 5

/**
 * Whether an address is on the public internet, where the assistant may
 * read the web: never this phone, the local network, a carrier's own
 * network, or addresses kept for documentation, tests or multicast, in
 * IPv4 or IPv6 (an IPv6 address that carries an IPv4 one is judged by it).
 */
internal object PublicAddresses {
    fun isPublic(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> publicV4(address.address)
        is Inet6Address -> publicV6(address.address)
        else -> false
    }

    private fun publicV4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff

        return when {
            a == 0 || a == 10 || a == 127 -> false
            a == 100 && b in 64..127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 0 && (c == 0 || c == 2) -> false
            a == 192 && b == 88 && c == 99 -> false
            a == 192 && b == 168 -> false
            a == 198 && (b == 18 || b == 19) -> false
            a == 198 && b == 51 && c == 100 -> false
            a == 203 && b == 0 && c == 113 -> false
            a >= 224 -> false
            else -> true
        }
    }

    private fun publicV6(bytes: ByteArray): Boolean {
        val words = (0 until 8).map { ((bytes[it * 2].toInt() and 0xff) shl 8) or (bytes[it * 2 + 1].toInt() and 0xff) }
        val v4 = bytes.copyOfRange(12, 16)

        return when {
            words.all { it == 0 } -> false
            words.take(7).all { it == 0 } && words[7] == 1 -> false
            // An IPv4 address, mapped (::ffff:a.b.c.d), compatible (::a.b.c.d), or translated by NAT64 (64:ff9b::a.b.c.d).
            words.take(5).all { it == 0 } && (words[5] == 0xffff || words[5] == 0) -> publicV4(v4)
            words[0] == 0x64 && words[1] == 0xff9b && words.subList(2, 6).all { it == 0 } -> publicV4(v4)
            // 6to4 carries one in its second and third words.
            words[0] == 0x2002 -> publicV4(bytes.copyOfRange(2, 6))
            words[0] == 0x0100 && words.subList(1, 4).all { it == 0 } -> false
            words[0] == 0x2001 && words[1] == 0x0db8 -> false
            words[0] == 0x2001 && words[1] < 0x0200 -> false
            words[0] and 0xfe00 == 0xfc00 -> false
            words[0] and 0xffc0 == 0xfe80 -> false
            words[0] and 0xffc0 == 0xfec0 -> false
            words[0] and 0xff00 == 0xff00 -> false
            else -> true
        }
    }
}

/** What a page fetched came to: its address once its redirects were followed, what it is, and its bytes, cut at the limit when it went on (`cut`). */
internal class FetchedPage(val url: HttpUrl, val mediaType: String, val charset: Charset?, val bytes: ByteArray, val cut: Boolean)

/** Why a page couldn't be read, in words for the AI. */
internal class PageRefused(message: String) : IOException(message)

/**
 * Reads pages and pictures from the public internet for the assistant:
 * HTTPS only (an http address is read over HTTPS, and never as plain text), never to this phone or the local network, checked
 * for every address a name resolves to and every redirect (whose address
 * is resolved again and checked again), straight, never through a proxy,
 * which would resolve the name itself; without cookies, a cache or any
 * credentials; within [PAGE_SECONDS] and a size limit. The name is resolved
 * once, and the connection made only to the addresses that passed, so a
 * name that answers otherwise the second time can't reach the network.
 */
class WebPages internal constructor(
    dns: Dns = Dns.SYSTEM,
    private val isPublic: (InetAddress) -> Boolean = PublicAddresses::isPublic,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val language: () -> Locale = { Locale.getDefault() },
    private val userAgent: String = "Orbit (Android; an app for maps of ideas)",

    /** How long a page has, all told. */
    private val seconds: Long = PAGE_SECONDS,

    /** What the client trusts, for tests' own certificates: the phone's own authorities otherwise. */
    private val tls: (OkHttpClient.Builder) -> Unit = {},
) {
    private val publicDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = try {
                dns.lookup(hostname)
            } catch (unknown: UnknownHostException) {
                throw UnknownHostException("No server has the name $hostname.")
            }

            return all.filter(isPublic).ifEmpty { throw UnknownHostException(NOT_PUBLIC) }
        }
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .dns(publicDns)
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(seconds, TimeUnit.SECONDS)
            .also(tls)
            .build()
    }

    /**
     * The page at `address`, following its redirects, as long as it's of a
     * type `accepts` takes; at most as many bytes of it as `limit` gives
     * its type, decided once the server has said what it is. Throws [PageRefused]
     * with why, in words for the AI.
     */
    internal suspend fun fetch(address: String, accepts: (String) -> Boolean, limit: (String) -> Long): FetchedPage = withContext(io) {
        val given = address.toHttpUrlOrNull() ?: throw PageRefused("Orbit reads only HTTPS pages on the web.")
        // An http address is read over HTTPS, never as plain text: anyone on the network could read or change that.
        var url = secure(given)
        var upgraded = !given.isHttps
        // All told, redirects included: each request has only what's left of it.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)

        repeat(REDIRECTS + 1) {
            checkHost(url)

            // Orbit's own rule, before OkHttp's or Android's: nothing goes as plain text.
            if (!url.isHttps) {
                throw PageRefused(onlyHttps(url.host))
            }

            val request = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept-Language", language().toLanguageTag()).get().build()

            val left = deadline - System.nanoTime()

            if (left <= 0) {
                throw PageRefused("The page took longer than $seconds seconds, so it wasn't read.")
            }

            val response = try {
                client.newCall(request).apply { timeout().timeout(left, TimeUnit.NANOSECONDS) }.await()
            } catch (refused: PageRefused) {
                throw refused
            } catch (unknown: UnknownHostException) {
                throw PageRefused(unknown.message ?: "No server has that name.")
            } catch (late: InterruptedIOException) {
                // A server that speaks only plain text may never answer a secure connection at all.
                throw PageRefused(if (upgraded) onlyHttps(url.host) else "The page took longer than $seconds seconds, so it wasn't read.")
            } catch (failed: IOException) {
                // Never tried again as plain text: Orbit reads only HTTPS.
                throw PageRefused(if (upgraded) onlyHttps(url.host) else "The page couldn't be reached securely (${failed.javaClass.simpleName}).")
            }

            response.use {
                if (response.isRedirect) {
                    val location = response.header("Location") ?: throw PageRefused("The page sent Orbit elsewhere without saying where.")
                    val next = url.resolve(location) ?: throw PageRefused("The page sent Orbit to an address that isn't a web page's.")
                    upgraded = upgraded || !next.isHttps
                    url = secure(next)
                    return@repeat
                }

                if (!response.isSuccessful) {
                    throw PageRefused("The server answered ${response.code}${response.message.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()}.")
                }

                val type = response.body?.contentType()
                val mediaType = type?.let { "${it.type}/${it.subtype}".lowercase(Locale.ROOT) } ?: "application/octet-stream"

                if (!accepts(mediaType)) {
                    throw PageRefused("That address holds $mediaType, which this doesn't read.")
                }

                val (bytes, cut) = try {
                    response.body?.byteStream()?.use { read(it, limit(mediaType)) } ?: (ByteArray(0) to false)
                } catch (late: InterruptedIOException) {
                    throw PageRefused("The page took longer than $seconds seconds, so it wasn't read.")
                } catch (failed: IOException) {
                    throw PageRefused("The page stopped coming partway (${failed.javaClass.simpleName}).")
                }

                return@withContext FetchedPage(response.request.url, mediaType, type?.charset(), bytes, cut)
            }
        }

        throw PageRefused("The page sent Orbit elsewhere more than $REDIRECTS times.")
    }

    /** `url` over HTTPS: an http address's default port becomes HTTPS's, another port stays as it is. */
    private fun secure(url: HttpUrl): HttpUrl = if (url.isHttps) url else url.newBuilder().scheme("https").build()

    private fun onlyHttps(host: String) = "Orbit reads only HTTPS pages, and $host didn't answer over HTTPS, so it wasn't read."

    /** Refuses an address written as numbers that isn't public; a name is checked as it's resolved. */
    private fun checkHost(url: HttpUrl) {
        val host = url.host

        if (host.contains(':') || host.all { it.isDigit() || it == '.' }) {
            val address = try {
                InetAddress.getByName(host)
            } catch (unknown: UnknownHostException) {
                throw PageRefused("That address isn't one Orbit can read.")
            }

            if (!isPublic(address)) {
                throw PageRefused(NOT_PUBLIC)
            }
        }
    }

    /** Reads `input` to `limit` bytes at most: what came, and whether there was more. */
    private fun read(input: InputStream, limit: Long): Pair<ByteArray, Boolean> {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)

        while (true) {
            val count = input.read(buffer)

            if (count < 0) {
                return output.toByteArray() to false
            }

            val room = (limit - output.size()).toInt()

            if (count > room) {
                output.write(buffer, 0, room)
                return output.toByteArray() to true
            }

            output.write(buffer, 0, count)
        }
    }

    private companion object {
        const val BUFFER = 16 * 1024
        const val NOT_PUBLIC = "That address is on this phone or its local network, which the assistant never reads: only the public internet."
    }
}
