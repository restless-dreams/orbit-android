package com.hyuchia.orbit.assistant

/** The most one event's data may hold: far more than any maker's, and refused ([AssistantError.AnswerTooLarge]) past it. */
internal const val EVENT_CHARACTERS = 8 * 1024 * 1024

/** One server-sent event: its name, when it has one (Anthropic's do), and its data, its lines joined by line breaks. */
class ServerSentEvent(val event: String?, val data: String) {
    override fun toString(): String = "ServerSentEvent(${event ?: "message"}, ${data.length} characters)"
}

/**
 * Reads server-sent events a line at a time, as the HTML standard says: a
 * blank line ends an event; `event:` names it; each `data:` adds a line to
 * its data; lines starting with `:` are comments (OpenRouter's and
 * DeepSeek's keep-alives, llama.cpp's pings); `id:`, `retry:` and fields
 * of no known name are skipped. An event the stream ends without a blank
 * line after is still read ([end]): some servers end that way. An event
 * whose data comes to more than `most` characters is refused as it does
 * ([AssistantError.AnswerTooLarge]).
 */
internal class ServerSentEventReader(private val most: Int = EVENT_CHARACTERS) {
    private var event: String? = null
    private val data = StringBuilder()
    private var hasData = false

    /** Takes one line, without its line break; the event it ends, if it does. */
    fun line(line: String): ServerSentEvent? {
        if (line.isEmpty()) {
            return dispatch()
        }

        if (line.startsWith(":")) {
            return null
        }

        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")

        when (field) {
            "event" -> event = value

            "data" -> {
                if (data.length + value.length + 1 > most) {
                    throw AssistantFailure(AssistantError.AnswerTooLarge)
                }

                if (hasData) {
                    data.append('\n')
                }

                data.append(value)
                hasData = true
            }
        }

        return null
    }

    /** The event the stream ended in the middle of, if any. */
    fun end(): ServerSentEvent? = dispatch()

    private fun dispatch(): ServerSentEvent? {
        val dispatched = if (hasData) ServerSentEvent(event, data.toString()) else null
        event = null
        data.setLength(0)
        hasData = false
        return dispatched
    }
}
