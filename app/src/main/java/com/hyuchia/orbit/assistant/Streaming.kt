package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** How much of a key's beginning an answer cut short may end in and keep: less than this says nothing of it. */
private const val KEPT_PIECE = 4

/** Reads one family's stream of events into [TurnEvent]s, keeping what the answer will be. */
internal interface StreamReader {
    /** The events `event` makes; an [AssistantFailure] for an error in the stream. */
    fun read(event: ServerSentEvent): List<TurnEvent>

    /** How the stream ended: last, [TurnEvent.Finished], or [TurnEvent.Failed] when it stopped before the answer did. */
    fun finish(): List<TurnEvent>

    /** What came before a failure. */
    fun partial(): ChatMessage.Assistant?

    /**
     * Whether the stream has said it's over (Chat Completions' `[DONE]`):
     * nothing more is read, and the connection closes, though the server
     * holds it open.
     */
    val over: Boolean get() = false
}

/**
 * A turn's events: `events` read by `reader`, ending in [TurnEvent.Finished]
 * or [TurnEvent.Failed], never in an exception but cancellation. A refusal
 * that says the conversation no longer fits the model, in an error response
 * or in the stream, fails as [AssistantError.ContextFull]. The stream ends
 * where its reader says it's over, though the server holds the connection
 * open. What the turn keeps of it, the answer at its end, what came before
 * a failure, and a web search's words, has `key` masked.
 */
internal fun streamed(
    key: Secret,
    reader: StreamReader,
    refine: (AssistantError) -> AssistantError = { it },
    events: () -> Flow<ServerSentEvent>,
): Flow<TurnEvent> = flow {
    try {
        events()
            .transformWhile { event ->
                reader.read(event).forEach { emit(it.masked(key)) }
                !reader.over
            }
            .collect { emit(it) }

        reader.finish().forEach { emit(it.masked(key)) }
    } catch (failure: AssistantFailure) {
        val error = refine(failure.error).let { if (tooLongFor(it)) AssistantError.ContextFull else it }
        emit(TurnEvent.Failed(error.masked(key), reader.partial()?.masked(key)))
    }
}

/**
 * The event with `key` masked in what a turn keeps of it. Text comes in
 * pieces a key can be split between, so the session masks the answer it
 * puts together ([SaidSoFar]).
 */
private fun TurnEvent.masked(key: Secret): TurnEvent = when (this) {
    is TurnEvent.Finished -> copy(message = message.masked(key))
    is TurnEvent.Failed -> copy(error = error.masked(key), partial = partial?.masked(key))
    is TurnEvent.SearchedWeb -> copy(query = query?.withoutKey(key))
    else -> this
}

/**
 * The answer with `key`'s text masked wherever it is, as conversations
 * keep it: a server that echoed the key it got would otherwise write it
 * into the conversation's file, its words, calls, record, the pages it
 * cites and Google's search suggestions alike. A record whose JSON had it
 * is read again from the masked text.
 */
private fun ChatMessage.Assistant.masked(key: Secret): ChatMessage.Assistant {
    val text = key.reveal()

    fun has(it: String?) = it?.contains(text) == true

    val holds = has(this.text) || has(kept?.raw?.toString()) || toolCalls.any { has(it.arguments) } ||
        citations.any { has(it.url) || has(it.title) } || has(searchSuggestions)

    if (!holds) {
        return this
    }

    return copy(
        text = this.text.withoutKey(key),
        toolCalls = toolCalls.map { call -> call.copy(arguments = call.arguments.withoutKey(key), input = call.input?.let { streamJson.parseToJsonElement(it.toString().withoutKey(key)) as? JsonObject }) },
        kept = kept?.let { record -> record.copy(raw = streamJson.parseToJsonElement(record.raw.toString().withoutKey(key))) },
        citations = citations.map { Citation(it.url.withoutKey(key), it.title?.withoutKey(key)) }.distinct(),
        searchSuggestions = searchSuggestions?.withoutKey(key),
    )
}

/**
 * An answer's words as they stream, put together without copying them
 * all for each piece, with `key` masked as soon as the whole of it has
 * come: a server that echoed the key would otherwise show it, and keep
 * it in an answer stopped or cut short. Each piece is searched only where
 * the key could end in it.
 */
internal class SaidSoFar(private val key: Secret) {
    private val text = StringBuilder()

    val length: Int get() = text.length

    fun append(more: String) {
        val whole = key.reveal()
        var from = (text.length - whole.length + 1).coerceAtLeast(0)
        text.append(more)

        while (true) {
            val at = text.indexOf(whole, from)

            if (at < 0) {
                break
            }

            val shown = key.shown()
            text.replace(at, at + whole.length, shown)
            from = at + shown.length
        }
    }

    /** The words so far, as the panel shows them. */
    override fun toString(): String = text.toString()

    /**
     * The words to keep, as an answer stopped or cut short: without the
     * key's beginning at their end, should it have stopped in the middle
     * of the key, beyond its maker's prefix (`sk-`), which says nothing of
     * it.
     */
    fun kept(): String {
        val whole = key.reveal()
        val shortest = maxOf(key.shown().substringBefore('…').length + 1, KEPT_PIECE)
        val cut = (minOf(whole.length - 1, text.length) downTo shortest).firstOrNull { length -> (0 until length).all { text[text.length - length + it] == whole[it] } } ?: 0
        return text.substring(0, text.length - cut)
    }
}

internal val streamJson = Json { ignoreUnknownKeys = true }

/** An event's data as a JSON object; anything else isn't the API. */
internal fun ServerSentEvent.json(): JsonObject = runCatching { streamJson.parseToJsonElement(data) as? JsonObject }.getOrNull()
    ?: throw AssistantFailure(AssistantError.NotTheApi)

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.boolean(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

/** `arguments` as a tool call's input: null unless it's a JSON object; empty arguments are an empty object. */
internal fun inputOf(arguments: String): JsonObject? =
    if (arguments.isBlank()) JsonObject(emptyMap()) else runCatching { streamJson.parseToJsonElement(arguments) as? JsonObject }.getOrNull()

/** `element`'s fields, with `name` set to `value`. */
internal fun JsonObject.with(name: String, value: JsonElement): JsonObject = JsonObject(this + (name to value))

/** `element`'s fields without `names`. */
internal fun JsonObject.without(vararg names: String): JsonObject = JsonObject(this - names.toSet())

/** The text with `key`'s whole text replaced by its shown form. */
private fun String.withoutKey(key: Secret): String = replace(key.reveal(), key.shown())
