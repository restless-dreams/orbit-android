package com.hyuchia.orbit.journeys

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The one model the fake AI lists, and answers as: no maker has one by this name. */
const val FAKE_MODEL = "orbit-journey-model"

/**
 * An AI on the phone itself, as a server of a person's own that speaks OpenAI's Chat Completions: at 127.0.0.1, in
 * the journeys' process, so it goes on as Android stops Orbit's and starts it again. Only Orbit's debug builds reach
 * it, over plain HTTP; a release build refuses any address that isn't https://. It lists [FAKE_MODEL], and each
 * question Orbit sends waits in [next] for the journey, which answers it as it chooses, or holds it. Nothing here
 * leaves the phone, and closing it closes every connection Orbit made to it.
 */
class FakeAi : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<Request>()

    /** Every connection Orbit made to the fake, read or still being read, answered, held or waiting. */
    private val connections = ConcurrentLinkedQueue<Socket>()

    /** How many connections Orbit made: a request still being read counts here before it's whole. */
    private val accepted = AtomicInteger()

    /** How many of its requests were answered at once (the list of models) or handed to the journey ([next]). */
    private val handled = AtomicInteger()

    /** Why the last request the fake couldn't read wasn't readable. */
    @Volatile
    private var unreadable: Throwable? = null

    /** Its address, as a person types it in Settings: the address a server's guide gives, ending in /v1. */
    val address: String = "http://127.0.0.1:${server.localPort}/v1"

    init {
        thread(name = "FakeAi", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (closed: IOException) {
                    break
                }

                connections += socket
                accepted.incrementAndGet()

                // A request the fake can't read fails the journey that waits for it, saying why.
                try {
                    answer(Request(socket))
                } catch (failure: Exception) {
                    unreadable = failure
                    socket.close()
                }
            }
        }
    }

    /** The list of models, at once, as a server answers Check the key; a question waits for the journey. */
    private fun answer(request: Request) {
        when (request.line) {
            "GET /v1/models HTTP/1.1" -> {
                request.json(JSONObject().put("object", "list").put("data", JSONArray().put(JSONObject().put("id", FAKE_MODEL).put("object", "model"))))
                handled.incrementAndGet()
            }

            "POST /v1/chat/completions HTTP/1.1" -> requests.put(request.also { it.streams() })
            else -> throw IOException("Orbit asked for what an OpenAI-compatible server doesn't have: ${request.line}")
        }
    }

    /** The next question Orbit sends, once it comes, with the stream's headers already sent back. */
    fun next(timeout: Long = Phone.PATIENCE): Request {
        val request = requests.poll(timeout, TimeUnit.MILLISECONDS) ?: throw AssertionError("Waited ${timeout / 1_000} seconds for Orbit to ask the AI", unreadable)
        handled.incrementAndGet()
        return request
    }

    /**
     * Whether Orbit asked anything more than the journey took: a question waiting in [next], or a connection whose
     * request is still being read, or couldn't be.
     */
    fun asked(): Boolean = accepted.get() > handled.get()

    override fun close() {
        server.close()
        generateSequence { connections.poll() }.forEach { it.close() }
    }

    /** One request Orbit sent, and the answer the journey streams back as Chat Completions does. */
    class Request(private val socket: Socket) : Closeable {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = socket.getOutputStream()

        /** The request's line: `POST /v1/chat/completions HTTP/1.1`. */
        val line: String

        /** Its headers, their names in lowercase. */
        val headers: Map<String, String>

        /** What Orbit asked, as it sent it; empty for a request without a body. */
        val body: JSONObject

        init {
            val head = generateSequence { readLine(input) }.takeWhile { it.isNotEmpty() }.toList()
            line = head.firstOrNull() ?: throw IOException("Orbit hung up before it asked anything")
            headers = head.drop(1).associate { header -> header.substringBefore(':').trim().lowercase() to header.substringAfter(':').trim() }
            val length = headers["content-length"]?.toInt() ?: 0
            val bytes = ByteArray(length)
            var read = 0

            while (read < length) {
                val count = input.read(bytes, read, length - read)

                if (count == -1) {
                    throw IOException("Orbit hung up before its request was whole")
                }

                read += count
            }

            body = if (length == 0) JSONObject() else JSONObject(String(bytes, Charsets.UTF_8))
        }

        /** The messages Orbit sent, in order. */
        val messages: List<JSONObject> get() = body.getJSONArray("messages").let { messages -> (0 until messages.length()).map(messages::getJSONObject) }

        /** The text of each thing the person asked, in order, with where and when Orbit says it was asked. */
        val questions: List<String> get() = messages.filter { it.getString("role") == "user" }.map { it.optString("content") }

        /** The last of them: what the person asks now. */
        val question: String get() = questions.last()

        /** The tool calls of Orbit's messages from the AI, each by its id, as many times as Orbit sent them. */
        val calls: List<String>
            get() = messages.flatMap { message ->
                val calls = message.optJSONArray("tool_calls") ?: return@flatMap emptyList()
                (0 until calls.length()).map { calls.getJSONObject(it).getString("id") }
            }

        /** What Orbit sent back for the tool call `id`, each time it did. */
        fun results(id: String): List<String> = messages.filter { it.getString("role") == "tool" && it.optString("tool_call_id") == id }.map { it.optString("content") }

        /** Answers with `json`, whole, and ends the connection. */
        fun json(json: JSONObject) {
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
            output.write(bytes)
            output.flush()
            close()
        }

        /** Begins the answer's stream, which [say], [call] and [finish] go on with. */
        fun streams() {
            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n")
        }

        /** Streams `text` as the answer's words. */
        fun say(text: String) {
            chunk(JSONObject().put("role", "assistant").put("content", text))
        }

        /** Streams a call of the tool `name`, with `arguments`, its id `id`. */
        fun call(id: String, name: String, arguments: JSONObject) {
            val function = JSONObject().put("name", name).put("arguments", arguments.toString())
            chunk(JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", id).put("type", "function").put("function", function))))
        }

        /** Ends the answer, as `reason` (`stop`, `tool_calls`), and the connection with it. */
        fun finish(reason: String) {
            chunk(JSONObject(), reason, JSONObject().put("prompt_tokens", 120).put("completion_tokens", 40))
            write("data: [DONE]\n\n")
            close()
        }

        override fun close() {
            socket.close()
        }

        private fun chunk(delta: JSONObject, finish: String? = null, usage: JSONObject? = null) {
            val choice = JSONObject().put("index", 0).put("delta", delta).put("finish_reason", finish ?: JSONObject.NULL)
            val chunk = JSONObject().put("id", "journey").put("object", "chat.completion.chunk").put("model", FAKE_MODEL).put("choices", JSONArray().put(choice)).put("usage", usage ?: JSONObject.NULL)
            write("data: $chunk\n\n")
        }

        private fun write(text: String) {
            output.write(text.toByteArray(Charsets.UTF_8))
            output.flush()
        }

        private companion object {
            /** A line of the request's head, without its line break; null at its end. */
            fun readLine(input: InputStream): String? {
                val line = StringBuilder()

                while (true) {
                    val byte = input.read()

                    if (byte == -1) {
                        return line.takeIf { it.isNotEmpty() }?.toString()
                    }

                    if (byte == '\n'.code) {
                        return line.toString().trimEnd('\r')
                    }

                    line.append(byte.toChar())
                }
            }
        }
    }
}
