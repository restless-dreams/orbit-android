package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers
import java.time.Instant

/** The API version Orbit speaks: 2026-10-21, which refuses `temperature`, `top_p` and `top_k`, so none is ever sent. */
private const val VERSION = "2026-10-21"

/** Room for an answer when the turn doesn't say: thinking counts toward it. */
private const val MAX_TOKENS = 32_000

/** Searches Claude may run in one answer. */
private const val SEARCHES = 5

/** The blocks of Claude's reasoning in an answer, each signed. */
private val THINKING_BLOCKS = setOf("thinking", "redacted_thinking")

/**
 * Anthropic's Messages API. Claude thinks by default on its 5.x models,
 * and a model that takes adaptive thinking is asked to show a summary of
 * it (`display: summarized`), which streams as its thinking; one that
 * doesn't, as Claude Haiku 4.5, or one Orbit knows nothing of, is asked
 * nothing, since it would refuse the request. The thinking blocks (signed)
 * and redacted ones come back in the answer's content, which goes back
 * unchanged, in order, as the answer's [Kept] record. The system prompt
 * and tools stay the same for a conversation, since a thinking block's
 * signature covers them; `thinking` itself is outside what it covers.
 */
class AnthropicClient(private val http: MakerHttp) : MakerClient {
    override suspend fun models(connection: Connection, key: Secret): List<ModelChoice> {
        val answer = http.getJson(http.url(connection.baseUrl, listOf("models"), mapOf("limit" to "1000")), headers(connection), key) as? JsonObject

        val models = answer?.array("data") ?: throw AssistantFailure(AssistantError.NotTheApi)

        return models.mapNotNull { model ->
            val fields = model as? JsonObject ?: return@mapNotNull null
            val capabilities = fields.obj("capabilities")

            fun supported(vararg path: String): Boolean? {
                var at: JsonObject? = capabilities
                path.forEach { at = at?.obj(it) }
                return at?.boolean("supported")
            }

            ModelChoice(
                id = fields.string("id") ?: return@mapNotNull null,
                name = fields.string("display_name") ?: fields.string("id")!!,
                pictures = supported("image_input"),
                pdfs = supported("pdf_input"),
                webSearch = supported("server_tools", "web_search"),
                adaptiveThinking = supported("thinking", "types", "adaptive"),
                created = fields.string("created_at")?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() },
            )
        }
    }

    override fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent> = streamed(key, Reader(connection, request.model)) {
        http.events(http.url(connection.baseUrl, listOf("messages")), headers(connection), body(connection, request), key, request.model)
    }

    /** The version, and the workspace a key that spans several needs; the key itself goes as `Authorization: Bearer` ([MakerHttp]). */
    private fun headers(connection: Connection): Headers {
        val builder = Headers.Builder().add("anthropic-version", VERSION)
        connection.workspace.takeIf { it.isNotBlank() }?.let { builder.add("anthropic-workspace-id", it.trim()) }
        return builder.build()
    }

    internal fun body(connection: Connection, request: TurnRequest): JsonObject {
        val maker = connection.maker ?: Makers.anthropic
        val messages = prepared(request.messages, connection, request.model).map { message(it, maker) }.toMutableList()
        cacheLastBlock(messages)

        return buildJsonObject {
            put("model", request.model)
            put("max_tokens", request.maxOutputTokens ?: MAX_TOKENS)
            put("stream", true)

            // Its summary, for the panel to show as it thinks: otherwise Claude 5's thinking comes back empty.
            if (connection.adaptiveThinking(request.model) == true) {
                putJsonObject("thinking") {
                    put("type", "adaptive")
                    put("display", "summarized")
                }
            }

            putJsonArray("system") {
                addJsonObject {
                    put("type", "text")
                    put("text", request.system)
                    putJsonObject("cache_control") { put("type", "ephemeral") }
                }
            }

            put("messages", JsonArray(messages))

            if (request.tools.isNotEmpty() || (request.webSearch && maker.webSearch == WebSearch.AnthropicServerTool)) {
                putJsonArray("tools") {
                    request.tools.forEachIndexed { index, tool ->
                        addJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", tool.inputSchema)

                            // The tools, then the system prompt, then the conversation: each a point Anthropic's cache can start again from.
                            if (index == request.tools.lastIndex) {
                                putJsonObject("cache_control") { put("type", "ephemeral") }
                            }
                        }
                    }

                    if (request.webSearch && maker.webSearch == WebSearch.AnthropicServerTool) {
                        addJsonObject {
                            put("type", "web_search_20250305")
                            put("name", "web_search")
                            put("max_uses", SEARCHES)
                        }
                    }
                }

                // The tools stay as they were, which Claude's signed thinking covers: only calling them is off.
                if (request.toolChoice == ToolChoice.None) {
                    putJsonObject("tool_choice") { put("type", "none") }
                }
            }
        }
    }

    private fun message(message: ChatMessage, maker: Maker): JsonObject = when (message) {
        is ChatMessage.User -> buildJsonObject {
            put("role", "user")
            put("content", JsonArray(attachments(message.attachments, maker) + listOfNotNull(message.text.takeIf { it.isNotBlank() }?.let(::text))))
        }

        // Its own answer, as it came: thinking, text, calls and searches, unchanged and in order; only a text block left empty goes, as Claude
        // refuses one, and only after the answer's last thinking block, since its signature covers what comes before it.
        is ChatMessage.Assistant -> buildJsonObject {
            put("role", "assistant")
            val blocks = (message.kept?.raw as? JsonArray)?.map { it as? JsonObject }
            val lastThinking = blocks?.indexOfLast { it?.string("type") in THINKING_BLOCKS } ?: -1

            val raw = (message.kept?.raw as? JsonArray)?.filterIndexed { index, block ->
                index < lastThinking || (block as? JsonObject)?.let { it.string("type") == "text" && it.string("text").isNullOrEmpty() } != true
            }

            put("content", raw?.let(::JsonArray) ?: JsonArray(listOf(text(message.text))))
        }

        // Every result in one message, before anything else in it.
        is ChatMessage.ToolResults -> buildJsonObject {
            put("role", "user")

            putJsonArray("content") {
                message.results.forEach { result ->
                    addJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", result.callId)
                        put("content", JsonArray(listOf(text(result.text.ifBlank { "Done." })) + attachments(result.attachments, maker)))

                        if (result.isError) {
                            put("is_error", true)
                        }
                    }
                }
            }
        }
    }

    /** Documents first, then pictures, as Claude reads them best; a file it can't take is said in words. */
    private fun attachments(attachments: List<Attachment>, maker: Maker): List<JsonObject> = attachments.sortedBy { if (it.isPdf) 0 else 1 }.map { attachment ->
        when {
            attachment.isPdf -> buildJsonObject {
                put("type", "document")

                putJsonObject("source") {
                    put("type", "base64")
                    put("media_type", attachment.mediaType)
                    put("data", attachment.base64())
                }

                put("title", attachment.name)
            }

            attachment.mediaType in maker.pictureTypes -> buildJsonObject {
                put("type", "image")

                putJsonObject("source") {
                    put("type", "base64")
                    put("media_type", attachment.mediaType)
                    put("data", attachment.base64())
                }
            }

            else -> text(notSent(attachment))
        }
    }

    private fun text(text: String): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", text)
    }

    /** Marks the conversation so far for Anthropic's cache: each step of a turn sends it all again. */
    private fun cacheLastBlock(messages: MutableList<JsonObject>) {
        val last = messages.lastOrNull()?.takeIf { it.string("role") == "user" } ?: return
        val content = last.array("content")?.takeIf { it.isNotEmpty() } ?: return
        val marked = (content.last() as JsonObject).with("cache_control", buildJsonObject { put("type", "ephemeral") })
        messages[messages.lastIndex] = last.with("content", JsonArray(content.dropLast(1) + marked))
    }

    /** Folds the stream's deltas into the answer's blocks, as Anthropic's own libraries do. */
    private inner class Reader(private val connection: Connection, private val model: String) : StreamReader {
        private val blocks = sortedMapOf<Int, JsonObject>()

        /** By block: its text and thinking as their deltas add to them, put in the block as the answer is made ([kept]). */
        private val grown = mutableMapOf<Int, MutableMap<String, StringBuilder>>()

        /** By block: the pages its text cites, as their deltas add them. */
        private val cited = mutableMapOf<Int, MutableList<JsonElement>>()

        private val arguments = mutableMapOf<Int, StringBuilder>()
        private val calls = mutableListOf<ToolCall>()
        private var stopReason: String? = null
        private var stopped = false
        private var usage = Usage()

        override fun read(event: ServerSentEvent): List<TurnEvent> {
            val data = event.json()
            val index = data.long("index")?.toInt() ?: -1

            return when (data.string("type")) {
                // Its input, counted before the answer comes: a request stopped early says what it took.
                "message_start" -> {
                    val counted = data.obj("message")?.obj("usage")?.takeIf { it.long("input_tokens") != null } ?: return emptyList()
                    count(counted)
                    listOf(TurnEvent.Counted(usage))
                }

                "content_block_start" -> {
                    val block = data.obj("content_block") ?: return emptyList()
                    val type = block.string("type")
                    blocks[index] = block
                    grown.remove(index)
                    cited.remove(index)

                    if (type == "tool_use" || type == "server_tool_use") {
                        arguments[index] = StringBuilder()
                    }

                    when (type) {
                        "tool_use" -> listOf(TurnEvent.ToolCallStarted(block.string("id").orEmpty(), block.string("name").orEmpty()))

                        // It began to think, which the panel counts the seconds of, though no summary comes, or it's redacted.
                        in THINKING_BLOCKS -> listOf(TurnEvent.Thinking(""))
                        else -> emptyList()
                    }
                }

                "content_block_delta" -> delta(index, data.obj("delta") ?: return emptyList())
                "content_block_stop" -> stop(index)

                "message_delta" -> {
                    data.obj("delta")?.string("stop_reason")?.let { stopReason = it }
                    data.obj("usage")?.let(::count)
                    emptyList()
                }

                "message_stop" -> {
                    stopped = true
                    emptyList()
                }

                "error" -> throw AssistantFailure(errorOf(data.obj("error")))

                // ping, and kinds of events newer than this client: nothing to do.
                else -> emptyList()
            }
        }

        private fun delta(index: Int, delta: JsonObject): List<TurnEvent> {
            val block = blocks[index] ?: return emptyList()

            fun append(field: String, more: String) {
                grown.getOrPut(index) { mutableMapOf() }.getOrPut(field) { StringBuilder(block.string(field).orEmpty()) }.append(more)
            }

            return when (delta.string("type")) {
                "text_delta" -> {
                    val more = delta.string("text").orEmpty()
                    append("text", more)
                    listOf(TurnEvent.Text(more))
                }

                "thinking_delta" -> {
                    val more = delta.string("thinking").orEmpty()
                    append("thinking", more)
                    if (more.isEmpty()) emptyList() else listOf(TurnEvent.Thinking(more))
                }

                "signature_delta" -> {
                    blocks[index] = block.with("signature", JsonPrimitive(delta.string("signature").orEmpty()))
                    emptyList()
                }

                "input_json_delta" -> {
                    arguments.getOrPut(index) { StringBuilder() }.append(delta.string("partial_json").orEmpty())
                    emptyList()
                }

                "citations_delta" -> {
                    val citation = delta["citation"] ?: return emptyList()
                    cited.getOrPut(index) { block.array("citations").orEmpty().toMutableList() } += citation
                    emptyList()
                }

                else -> emptyList()
            }
        }

        private fun stop(index: Int): List<TurnEvent> {
            val block = blocks[index] ?: return emptyList()
            val text = arguments.remove(index)?.toString() ?: return emptyList()
            val input = inputOf(text)
            // The block goes back with its input as an object, as Claude made it; arguments that aren't one go back empty.
            blocks[index] = block.with("input", input ?: JsonObject(emptyMap()))

            return when (block.string("type")) {
                "tool_use" -> {
                    val call = ToolCall(block.string("id").orEmpty(), block.string("name").orEmpty(), input, text)
                    calls += call
                    listOf(TurnEvent.ToolCallReady(call))
                }

                "server_tool_use" -> if (block.string("name") == "web_search") listOf(TurnEvent.SearchedWeb(input?.string("query"))) else emptyList()
                else -> emptyList()
            }
        }

        /** Usage as the other families count it: `input` is all of it, what came from the cache and what went into it included. */
        private fun count(fields: JsonObject) {
            val uncached = fields.long("input_tokens")

            usage = Usage(
                input = if (uncached == null) usage.input else uncached + (fields.long("cache_read_input_tokens") ?: 0) + (fields.long("cache_creation_input_tokens") ?: 0),
                output = fields.long("output_tokens") ?: usage.output,
                cachedInput = fields.long("cache_read_input_tokens") ?: usage.cachedInput,
            )
        }

        override fun finish(): List<TurnEvent> {
            if (!stopped) {
                return listOf(TurnEvent.Failed(AssistantError.ConnectionLost, partial()))
            }

            val stop = when (stopReason) {
                "tool_use" -> StopReason.ToolCalls
                "max_tokens" -> StopReason.MaxTokens
                "refusal" -> StopReason.Refused
                "pause_turn" -> StopReason.Paused
                "model_context_window_exceeded" -> StopReason.ContextFull
                else -> StopReason.Done
            }

            return listOf(TurnEvent.Finished(answer(), stop, usage))
        }

        override fun partial(): ChatMessage.Assistant? = answer().takeIf { it.text.isNotEmpty() || it.toolCalls.isNotEmpty() }

        /** The answer's blocks, each with what its deltas added. */
        private fun kept(): List<JsonObject> = blocks.map { (index, block) ->
            val fields = grown[index].orEmpty().mapValues { (_, text) -> JsonPrimitive(text.toString()) } + cited[index]?.let { mapOf("citations" to JsonArray(it.toList())) }.orEmpty()
            if (fields.isEmpty()) block else JsonObject(block + fields)
        }

        private fun answer(): ChatMessage.Assistant {
            val blocks = kept()
            val texts = blocks.filter { it.string("type") == "text" }

            return ChatMessage.Assistant(
                text = texts.joinToString("") { it.string("text").orEmpty() },
                toolCalls = calls.toList(),
                kept = Kept(connection.makerId, connection.baseUrl, JsonArray(blocks), model),
                // Anthropic asks that the sources of what it found on the web be shown.
                citations = texts.flatMap { it.array("citations").orEmpty() }.mapNotNull { citation ->
                    val fields = citation as? JsonObject ?: return@mapNotNull null
                    fields.string("url")?.let { Citation(it, fields.string("title")) }
                }.distinct(),
            )
        }
    }

    private fun errorOf(error: JsonObject?): AssistantError {
        val message = error?.string("message")

        // A key that spans workspaces is refused naming the header it needs.
        if (message.orEmpty().contains("anthropic-workspace-id")) {
            return AssistantError.WorkspaceNeeded(message)
        }

        return when (error?.string("type")) {
            "overloaded_error" -> AssistantError.Busy(null)
            "rate_limit_error" -> AssistantError.RateLimited(null)
            "authentication_error", "permission_error" -> AssistantError.KeyRefused(message)
            "billing_error" -> AssistantError.OutOfCredits(message)
            "request_too_large" -> AssistantError.TooLarge
            "api_error" -> AssistantError.ServerError(500)
            else -> AssistantError.Refused(null, message)
        }
    }
}

/**
 * Whether Claude refused a request for a thinking block in its history: its
 * signature ("Invalid `signature` in `thinking` block", bound to another
 * conversation or not), or a redacted one's data. The same history would be
 * refused again, every time; sent again once without its thinking
 * ([withoutThinking]), it goes.
 */
internal fun refusedThinking(error: AssistantError): Boolean {
    val message = (error as? AssistantError.Refused)?.message?.lowercase() ?: return false
    return "thinking" in message && ("signature" in message || "redacted_thinking" in message)
}

/**
 * Claude's answer as `raw` keeps it, without its thinking and redacted
 * thinking blocks: its text, calls and searches stay, as Anthropic's
 * recovery from a refused signature has it. Anything else stays as it is.
 */
internal fun withoutThinking(raw: JsonElement): JsonElement {
    val blocks = raw as? JsonArray ?: return raw
    return JsonArray(blocks.filterNot { (it as? JsonObject)?.string("type") in THINKING_BLOCKS })
}
