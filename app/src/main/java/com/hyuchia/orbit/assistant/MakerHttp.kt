package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Tries after the first, for a status the maker says to try again after. */
private const val RETRIES = 3

/** A wait the maker asks for that's longer than this isn't waited out: the person is told when to try again. */
private const val LONGEST_WAIT_MILLIS = 20_000L

/** What's read of an error's body: its message is near the start. */
private const val ERROR_BYTES = 64L * 1024

/** What's kept of a maker's message. */
private const val MESSAGE_CHARACTERS = 300

/**
 * The most a maker's JSON answer (a list of models) or one line of its
 * stream may be: far more than any of them sends, and refused
 * ([AssistantError.AnswerTooLarge]) before more is read, so a server that
 * sends without end can't fill the phone's memory.
 */
internal const val ANSWER_BYTES = 8L * 1024 * 1024

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

/** Statuses that are worth trying again: a timeout, too many requests, a server's failure, Anthropic's "overloaded". */
private val RETRIED = setOf(408, 429, 500, 502, 503, 504, 529)

/** How a maker takes its key: `Authorization: Bearer`, wherever it does, or Gemini's own header. */
enum class KeyHeader { Bearer, GoogleApiKey }

/** A request whose key belongs to another address: it never leaves. */
class KeyForAnotherAddressException : IOException("The key belongs to another address")

/**
 * Lets a request with a key leave only for the address the key is held to
 * ([Secret.forAddress]): checked before anything connects, so a key opened
 * for one connection never reaches another's server.
 */
private object HoldKeyToItsAddress : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = request.tag(Secret::class.java)

        if (key != null && !key.goesTo(request.url)) {
            throw KeyForAnotherAddressException()
        }

        return chain.proceed(request)
    }
}

/**
 * Puts the key in its header as the request goes onto the network, from
 * the request's [Secret] tag. Requests are built without it, since
 * OkHttp's `Request.toString()` prints every header; and as a network
 * interceptor's, the request with the key stays inside OkHttp: the
 * response the code gets back holds the one without it
 * (`Response.request`), and nothing here reads the network's own.
 */
private object PutKey : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = request.tag(Secret::class.java) ?: return chain.proceed(request)

        // Held here too, on the network, whatever follows the first request.
        if (!key.goesTo(request.url)) {
            throw KeyForAnotherAddressException()
        }

        val keyed = when (request.tag(KeyHeader::class.java) ?: KeyHeader.Bearer) {
            KeyHeader.Bearer -> request.newBuilder().header("Authorization", "Bearer ${key.reveal()}")
            KeyHeader.GoogleApiKey -> request.newBuilder().header("x-goog-api-key", key.reveal())
        }

        return chain.proceed(keyed.build())
    }
}

/**
 * The makers' HTTP client: HTTPS only, through the phone's own certificate
 * authorities (no network security config adds any, nor pins), with no
 * redirects followed (OkHttp keeps `x-goog-api-key` on a redirect to
 * another host: a redirect is an error naming where it pointed), no
 * cookies, no cache and no logging. A key goes only to the address it's
 * held to ([HoldKeyToItsAddress]), put in as the request goes onto the
 * network ([PutKey]). Plain HTTP exists only in debug builds, to
 * [LOCAL_TEST_HOSTS].
 */
fun makerHttpClient(localServers: Boolean = BuildConfig.DEBUG): OkHttpClient = OkHttpClient.Builder()
    .addInterceptor(HoldKeyToItsAddress)
    .addNetworkInterceptor(PutKey)
    .followRedirects(false)
    .followSslRedirects(false)
    .connectionSpecs(if (localServers) listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT) else listOf(ConnectionSpec.MODERN_TLS))
    .connectTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(120, TimeUnit.SECONDS)
    // Between two reads: a model thinking, or a maker's server-side search, can be quiet for a while (xAI asks for 15
    // minutes); Stop ends it at once.
    .readTimeout(900, TimeUnit.SECONDS)
    .build()

/** What a failed response means, and whether to try again (after `waitMillis`, when the maker said). */
private class Failed(val error: AssistantError, val retry: Boolean, val waitMillis: Long?)

/**
 * Requests to a maker's API, for the clients of the four families: JSON
 * in, JSON or server-sent events out, with the key only in the headers
 * [PutKey] adds. A status the maker says to try again after is tried
 * again up to three times, only before the answer starts, waiting as its
 * `retry-after` (or Gemini's `RetryInfo`) says or 1, 2 and 4 seconds, and
 * never more than 20 seconds a wait or 30 in all; then, as every other
 * failure, it's an [AssistantFailure]. Cancelling a stream or a key's
 * check closes its connection at once.
 */
class MakerHttp(
    private val client: OkHttpClient = makerHttpClient(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
    internal val localServers: Boolean = BuildConfig.DEBUG,
) {
    internal val json = Json { ignoreUnknownKeys = true }

    /** Where sockets are closed: never the caller's thread, which may be the main one, where Android refuses network (a TLS close writes). */
    private val closing = CoroutineScope(SupervisorJob() + io)

    /**
     * Closes the makers' idle connections: an HTTP/2 connection keeps the
     * headers it sent, the key's among them, in its header compression's
     * table while it's pooled (5 minutes, by OkHttp's default), so the
     * connections go whenever a turn lets go of its key. Not after each
     * request: a turn's 40 calls would each pay for a new TLS handshake.
     * From any thread, the main one too: they're closed on the IO
     * dispatcher, and this returns at once, with the job that closes them.
     */
    fun forgetConnections(): Job = closing.launch { client.connectionPool.evictAll() }

    /** How many connections the pool keeps, idle or in use: for the tests. */
    internal val connections: Int get() = client.connectionPool.connectionCount()

    /** `segments` under `baseUrl`, which is checked again ([Addresses.check]), with `query`. */
    fun url(baseUrl: String, segments: List<String>, query: Map<String, String> = emptyMap()): HttpUrl {
        val base = Addresses.check(baseUrl, localServers).toHttpUrlOrNull() ?: throw AssistantFailure(AssistantError.NotHttps)
        val builder = base.newBuilder()
        segments.forEach { builder.addPathSegment(it) }
        query.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        return builder.build()
    }

    /** GETs `url` as JSON, with `key` in its `header`, in at most a minute. `notFound` is what a 404 means: no model list, here. */
    suspend fun getJson(
        url: HttpUrl,
        headers: Headers,
        key: Secret,
        header: KeyHeader = KeyHeader.Bearer,
        notFound: AssistantError = AssistantError.NoModelList,
    ): JsonElement {
        val request = request(url, headers, key, header).header("Accept", "application/json").get().build()

        return opened(request, key, notFound, CHECK_SECONDS) { response ->
            if (response.isHtml()) {
                throw AssistantFailure(AssistantError.NotTheApi)
            }

            val text = try {
                response.body?.source()?.let { source ->
                    if (source.request(ANSWER_BYTES + 1)) {
                        throw AssistantFailure(AssistantError.AnswerTooLarge)
                    }

                    source.readUtf8()
                }.orEmpty()
            } catch (failed: IOException) {
                // Stopped, the call was cancelled: that's not a lost connection.
                currentCoroutineContext().ensureActive()
                throw AssistantFailure(AssistantError.ConnectionLost)
            }

            runCatching { json.parseToJsonElement(text) }.getOrNull() ?: throw AssistantFailure(AssistantError.NotTheApi)
        }
    }

    /**
     * POSTs `body` and reads the answer's server-sent events as they come.
     * The flow fails with an [AssistantFailure]; its collector stopping
     * cancels the request, closing the connection there and then. A JSON
     * answer instead of a stream is the maker's error, or, without one, a
     * server that isn't the API.
     */
    fun events(url: HttpUrl, headers: Headers, body: JsonElement, key: Secret, model: String, header: KeyHeader = KeyHeader.Bearer): Flow<ServerSentEvent> = channelFlow {
        val request = request(url, headers, key, header)
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()

        opened(request, key, AssistantError.ModelNotFound(model), callSeconds = 0) { response ->
            if (response.isHtml()) {
                throw AssistantFailure(AssistantError.NotTheApi)
            }

            if (response.isJson()) {
                val text = runCatching { response.peekBody(ERROR_BYTES).string() }.getOrDefault("")
                val error = runCatching { json.parseToJsonElement(text) }.getOrNull()?.let(::messageOf)
                throw AssistantFailure(if (error != null) classify(response, text, key, AssistantError.ModelNotFound(model)).error else AssistantError.NotTheApi)
            }

            val source = response.body?.source() ?: throw AssistantFailure(AssistantError.NotTheApi)
            val reader = ServerSentEventReader()

            try {
                while (true) {
                    val line = source.lineOf(ANSWER_BYTES) ?: break
                    reader.line(line)?.let { send(it) }
                }

                reader.end()?.let { send(it) }
            } catch (failed: IOException) {
                if (!isActive) {
                    throw CancellationException("Stopped")
                }

                throw AssistantFailure(AssistantError.ConnectionLost)
            }
        }
    }

    /**
     * Opens `request`, tried again as [MakerHttp] says, and runs `read` on
     * its response on the IO dispatcher. Cancelling the coroutine cancels
     * the call at once, which ends a read that's waiting for the server,
     * and the response is always closed; it never leaves here. A failure
     * is an [AssistantFailure]. `callSeconds` limits the whole call; 0
     * leaves a stream to Stop.
     */
    private suspend fun <T> opened(request: Request, key: Secret, notFound: AssistantError, callSeconds: Long, read: suspend (Response) -> T): T = coroutineScope {
        var attempt = 0
        var waited = 0L

        while (true) {
            val call = client.newCall(request)

            if (callSeconds > 0) {
                call.timeout().timeout(callSeconds, TimeUnit.SECONDS)
            }

            // Stopping takes effect at once: cancelling the call ends a read that's waiting for the server.
            val stopping = launch {
                try {
                    awaitCancellation()
                } finally {
                    cancelOffThisThread(call)
                }
            }

            try {
                val response = try {
                    call.await()
                } catch (failed: IOException) {
                    throw AssistantFailure(connectionError(failed))
                }

                val failed = try {
                    withContext(io) {
                        if (response.isSuccessful) {
                            return@withContext null
                        }

                        val body = runCatching { response.peekBody(ERROR_BYTES).string() }.getOrDefault("")
                        classify(response, body, key, notFound)
                    } ?: return@coroutineScope withContext(io) { read(response) }
                } finally {
                    // A response closed before it was read whole closes its connection: a socket's close, so never on the caller's thread.
                    withContext(NonCancellable + io) { response.close() }
                }

                val wait = failed.waitMillis ?: (1000L shl attempt)

                if (!failed.retry || attempt >= RETRIES || wait > LONGEST_WAIT_MILLIS || waited + wait > LONGEST_WAITING_MILLIS) {
                    throw AssistantFailure(failed.error)
                }

                waited += wait
                sleep(wait)
                attempt += 1
            } finally {
                stopping.cancel()
            }
        }

        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun classify(response: Response, body: String, key: Secret, notFound: AssistantError): Failed {
        val status = response.code

        if (status in 300..399) {
            val host = response.header("Location")?.let { response.request.url.resolve(it)?.host }
            return Failed(AssistantError.Redirected(host?.let { masked(it, key) }), retry = false, waitMillis = null)
        }

        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val message = parsed?.let(::messageOf)?.let { masked(it, key) }
        val words = body.lowercase()
        val waitMillis = retryAfter(response, parsed)
        val shouldRetry = response.header("x-should-retry")?.lowercase() != "false"
        // When the reply is a JSON error with its own code (OpenRouter's, Gemini's), that's the status it means.
        val meant = if (status == 200) ((parsed as? JsonObject)?.obj("error")?.long("code")?.toInt()?.takeIf { it in 400..599 } ?: 400) else status

        val outOfCredits = OUT_OF_CREDITS.any { it in words }
        val badKey = "api_key_invalid" in words || "api key not valid" in words || "invalid api key" in words || "invalid_api_key" in words
        val errorType = (parsed as? JsonObject)?.obj("error")?.string("type")
        // Anthropic's refusal of a key that spans workspaces names the header it needs.
        val needsWorkspace = "anthropic-workspace-id" in words && errorType in setOf("invalid_request_error", "authentication_error", "permission_error")

        val error = when {
            // A catalog maker's own address answering a refusal with a web page: a block in front of it (a region's, say), not a wrong address.
            response.isHtml() && (meant == 401 || meant == 403) && atAMakersOwnAddress(response.request.url) -> AssistantError.Refused(meant, null)
            // A web page where the API should be (a wrong address, a proxy's login): but makers' own overloaded pages are Busy.
            response.isHtml() && meant in 400..499 && meant != 429 -> AssistantError.NotTheApi
            needsWorkspace -> AssistantError.WorkspaceNeeded(message)
            meant == 401 || meant == 403 || (meant == 400 && badKey) -> AssistantError.KeyRefused(message)
            meant == 402 || outOfCredits -> AssistantError.OutOfCredits(message)
            meant == 404 -> notFound
            meant == 413 -> AssistantError.TooLarge
            meant == 429 -> AssistantError.RateLimited(waitMillis?.let { (it + 999) / 1000 })
            meant == 503 || meant == 529 -> AssistantError.Busy(waitMillis?.let { (it + 999) / 1000 })
            meant >= 500 -> AssistantError.ServerError(meant)
            notFound is AssistantError.ModelNotFound && ("model_not_found" in words || ("model" in words && "not found" in words) || "does not exist" in words) -> notFound
            response.isHtml() -> AssistantError.NotTheApi
            else -> AssistantError.Refused(meant, message)
        }

        return Failed(error, retry = status in RETRIED && !outOfCredits && shouldRetry, waitMillis = waitMillis)
    }

    /** How long the maker asks to wait: `retry-after-ms` (OpenAI's), `retry-after` in seconds or as a date, or Gemini's `RetryInfo` in the body. */
    private fun retryAfter(response: Response, body: JsonElement?): Long? {
        response.header("retry-after-ms")?.trim()?.toDoubleOrNull()?.let { return it.toLong().coerceAtLeast(0) }
        val value = response.header("retry-after")?.trim()

        if (value != null) {
            value.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceAtLeast(0) }
            return runCatching { (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now()).coerceAtLeast(0) }.getOrNull()
        }

        val details = ((body as? JsonObject)?.obj("error") ?: (body as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.obj("error") })?.array("details")
        val delay = details?.firstNotNullOfOrNull { (it as? JsonObject)?.string("retryDelay") } ?: return null
        return delay.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000).toLong().coerceAtLeast(0) }
    }

    /** Whether `url` is under one of the catalog's makers' own addresses, which Orbit knows answer as their API. */
    internal fun atAMakersOwnAddress(url: HttpUrl): Boolean = Makers.all.any { maker -> maker.baseUrls.any { url.toString().startsWith("$it/") } }

    internal fun connectionError(failed: IOException): AssistantError = when {
        failed is KeyForAnotherAddressException -> AssistantError.KeyForAnotherAddress
        failed is UnknownServiceException -> AssistantError.NotHttps
        failed is SSLPeerUnverifiedException || failed.causes().any { it is CertificateException } -> AssistantError.Untrusted
        failed is UnknownHostException || failed is ConnectException || failed is NoRouteToHostException -> AssistantError.NoConnection
        failed is SSLException -> AssistantError.NoConnection
        // A server that couldn't be reached in time: as unreachable as one that refused.
        failed is SocketTimeoutException && failed.message.orEmpty().contains("connect", ignoreCase = true) -> AssistantError.NoConnection
        // A call cut short by its own time limit (a key's check), or a server gone quiet: it answered too slowly.
        failed is InterruptedIOException -> AssistantError.ConnectionLost
        else -> AssistantError.NoConnection
    }

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(cause) { it.cause }.take(10)

    /** A request to `url` with `key` as its tag, which [PutKey] puts in its `header` as it goes onto the network: never in the request's own headers. */
    internal fun request(url: HttpUrl, headers: Headers, key: Secret, header: KeyHeader): Request.Builder =
        Request.Builder().url(url).headers(headers).tag(Secret::class.java, key).tag(KeyHeader::class.java, header)

    private fun Response.isHtml(): Boolean = header("Content-Type")?.lowercase()?.startsWith("text/html") == true

    /**
     * The next line, without its line break (`\n` or `\r\n`), or null at
     * the end; one longer than `most` bytes is refused
     * ([AssistantError.AnswerTooLarge]) once that much of it has come.
     */
    private fun BufferedSource.lineOf(most: Long): String? {
        val end = indexOf('\n'.code.toByte(), 0, most + 1)

        if (end >= 0) {
            val line = readUtf8(end)
            skip(1)
            return line.removeSuffix("\r")
        }

        if (request(most + 1)) {
            throw AssistantFailure(AssistantError.AnswerTooLarge)
        }

        return if (exhausted()) null else readUtf8()
    }

    private fun Response.isJson(): Boolean = header("Content-Type")?.lowercase()?.let { "json" in it && "event-stream" !in it } == true

    internal companion object {
        /** A key's check gets a minute in all; a stream's turn goes on until it ends or Stop. */
        private const val CHECK_SECONDS = 60L

        /** All the waits of one request together. */
        private const val LONGEST_WAITING_MILLIS = 30_000L

        /** What the makers say when the account has no credit, quota or balance left: never worth trying again. */
        private val OUT_OF_CREDITS = listOf("insufficient_quota", "credit balance", "insufficient balance", "exceeded_current_quota", "account balance is insufficient", "usage limits")

        /** A maker's message in its error's JSON, in whichever of the makers' shapes it comes. */
        fun messageOf(body: JsonElement): String? {
            val first = (body as? JsonArray)?.firstOrNull() ?: body
            val fields = first as? JsonObject ?: return null
            val error = fields["error"]

            return (error as? JsonObject)?.text("message")
                ?: (error as? JsonPrimitive)?.contentOrNull
                ?: fields.text("message")
                ?: fields.text("detail")
        }

        /**
         * `message`, cut short, with `key`'s text, its first and last eight
         * characters past its maker's prefix, in any case, replaced by its
         * shown form: some servers quote the key they were sent, whole, in
         * part or lower-cased.
         */
        fun masked(message: String, key: Secret): String {
            val text = key.reveal()
            val shown = key.shown()
            var masked = message.replace(text, shown, ignoreCase = true)

            if (text.length > 8) {
                masked = masked.replace(text.takeLast(8), shown, ignoreCase = true)
            }

            if (text.length > 16) {
                masked = masked.replace(text.removePrefix(shown.substringBefore('…')).take(8), shown, ignoreCase = true)
            }

            return masked.take(MESSAGE_CHARACTERS)
        }

        private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}

/**
 * Cancels `call` on the IO dispatcher, at once but never on this thread:
 * cancelling closes its socket, and the thread that stops a turn may be the
 * main one, where Android refuses network.
 */
internal fun cancelOffThisThread(call: Call) {
    Dispatchers.IO.asExecutor().execute { call.cancel() }
}

/** The call's response, or its failure; cancelling the coroutine cancels the call, off the canceller's thread. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancelOffThisThread(this) }

    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }
        },
    )
}
