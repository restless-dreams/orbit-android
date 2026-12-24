package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.OnDevice.PAGE_WAIT
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The model the fake answers as: no maker has one by this name. */
internal const val FAKE_MODEL = "orbit-device-test-model"

/** A key made up for the fake, shaped as Anthropic's are, which no maker ever issued: nothing of it is in the model's name, which Orbit would refuse as a key. */
internal const val FAKE_KEY = "sk-ant-api03-made-up-for-the-checks-on-a-phone-0000"

/**
 * Anthropic's Messages API as a fake on the phone itself, at 127.0.0.1, which a debug build lets a connection reach
 * over plain HTTP (`Addresses.fake`): Orbit's own client talks to it as to Anthropic's servers. Each request Orbit
 * sends waits in [next] for the test, which streams the answer's events as it chooses, a piece at a time, and hears
 * Orbit hang up. Nothing here leaves the phone, and no key is real.
 */
internal class FakeMaker : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<Exchange>()

    /** Why the last request the fake couldn't read wasn't readable. */
    @Volatile
    private var unreadable: Throwable? = null

    /** The address a connection to the fake keeps, as Anthropic's `https://api.anthropic.com/v1`. */
    val baseUrl: String = "http://127.0.0.1:${server.localPort}/v1"

    init {
        thread(name = "FakeMaker", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (closed: IOException) {
                    break
                }

                // A request the fake can't read fails the test that waits for it, saying why.
                runCatching { requests.put(Exchange(socket)) }.onFailure { failure ->
                    unreadable = failure
                    socket.close()
                }
            }
        }
    }

    /** The next request Orbit sends, once it comes, with the stream's headers already sent back. */
    fun next(timeout: Duration = PAGE_WAIT): Exchange =
        requests.poll(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            ?: throw AssertionError("Waited ${timeout.inWholeSeconds} seconds for Orbit to ask the AI", unreadable)

    /** Whether Orbit sent anything more, beyond what the test answered. */
    fun asked(): Boolean = requests.isNotEmpty()

    override fun close() {
        server.close()
        generateSequence { requests.poll() }.forEach { it.close() }
    }

    /** One request Orbit sent, and the answer the test streams back as Anthropic's API does. */
    internal class Exchange(private val socket: Socket) : Closeable {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = socket.getOutputStream()
        private var index = 0
        private var open: String? = null

        /** The request's line: `POST /v1/messages HTTP/1.1`. */
        val line: String

        /** The request's headers, their names in lowercase. */
        val headers: Map<String, String>

        /** What Orbit asked, as it sent it. */
        val body: JSONObject

        init {
            val head = generateSequence { readLine(input) }.takeWhile { it.isNotEmpty() }.toList()
            line = head.first()
            headers = head.drop(1).associate { header -> header.substringBefore(':').trim().lowercase() to header.substringAfter(':').trim() }
            val length = headers.getValue("content-length").toInt()
            val bytes = ByteArray(length)
            var read = 0

            while (read < length) {
                val count = input.read(bytes, read, length - read)

                if (count == -1) {
                    throw IOException("Orbit hung up before its request was whole")
                }

                read += count
            }

            body = JSONObject(String(bytes, Charsets.UTF_8))
            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n")
            event("message_start", JSONObject().put("type", "message_start").put("message", JSONObject().put("id", "msg_fake").put("type", "message").put("role", "assistant").put("model", FAKE_MODEL).put("content", JSONArray()).put("usage", usage(120, 1))))
        }

        /** Streams `text` as the answer's words, in the block of text going on, or a new one. */
        fun say(text: String) {
            if (open != "text") {
                endBlock()
                event("content_block_start", JSONObject().put("type", "content_block_start").put("index", index).put("content_block", JSONObject().put("type", "text").put("text", "")))
                open = "text"
            }

            event("content_block_delta", JSONObject().put("type", "content_block_delta").put("index", index).put("delta", JSONObject().put("type", "text_delta").put("text", text)))
        }

        /** Streams a call of the tool `name`, with `input`, its id `id`. */
        fun call(id: String, name: String, input: JSONObject) {
            endBlock()
            event("content_block_start", JSONObject().put("type", "content_block_start").put("index", index).put("content_block", JSONObject().put("type", "tool_use").put("id", id).put("name", name).put("input", JSONObject())))
            event("content_block_delta", JSONObject().put("type", "content_block_delta").put("index", index).put("delta", JSONObject().put("type", "input_json_delta").put("partial_json", input.toString())))
            open = "tool_use"
            endBlock()
        }

        /** Ends the answer, as `reason` (`end_turn`, `tool_use`), and the connection with it. */
        fun finish(reason: String) {
            endBlock()
            event("message_delta", JSONObject().put("type", "message_delta").put("delta", JSONObject().put("stop_reason", reason).put("stop_sequence", JSONObject.NULL)).put("usage", JSONObject().put("output_tokens", 40)))
            event("message_stop", JSONObject().put("type", "message_stop"))
            close()
        }

        /** Waits until Orbit hangs up, as it does when its turn stops: whether it did within `timeout`. */
        fun hungUp(timeout: Duration = 30.seconds): Boolean {
            socket.soTimeout = timeout.inWholeMilliseconds.toInt()

            return try {
                input.read() == -1
            } catch (waited: SocketTimeoutException) {
                false
            } catch (closed: IOException) {
                true
            }
        }

        /** The text of what the request sent back for the tool call `id`, if it did. */
        fun toolResult(id: String): String? {
            val messages = body.getJSONArray("messages")

            for (message in 0 until messages.length()) {
                val content = messages.getJSONObject(message).opt("content") as? JSONArray ?: continue

                for (part in 0 until content.length()) {
                    val block = content.getJSONObject(part)

                    if (block.optString("type") == "tool_result" && block.optString("tool_use_id") == id) {
                        return block.get("content").toString()
                    }
                }
            }

            return null
        }

        override fun close() {
            socket.close()
        }

        private fun endBlock() {
            if (open != null) {
                event("content_block_stop", JSONObject().put("type", "content_block_stop").put("index", index))
                index += 1
                open = null
            }
        }

        private fun usage(input: Int, output: Int): JSONObject = JSONObject().put("input_tokens", input).put("output_tokens", output)

        private fun event(name: String, data: JSONObject) {
            write("event: $name\ndata: $data\n\n")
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
