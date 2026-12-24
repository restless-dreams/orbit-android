package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers

/** The reasoning fields servers put on an answer, each a string that grows as it streams: DeepSeek's, Kimi's, Groq's. */
private val REASONING_FIELDS = listOf("reasoning_content", "reasoning")

/** In `reasoning_details` entries, the fields that grow as they stream. */
private val GROWING_DETAILS = setOf("text", "summary", "data")

/**
 * The Chat Completions API, as Mistral, DeepSeek, Kimi, OpenRouter and any
 * OpenAI-compatible server speak it, with each one's quirks
 * ([ChatQuirks]). An answer goes back as the message it streamed in,
 * folded together: its text (or Mistral's thinking and text chunks), its
 * calls, and whatever reasoning came with it, `reasoning_content`
 * (DeepSeek's and Kimi's, which they require back when tools are on),
 * `reasoning`, or OpenRouter's `reasoning_details`.
 */
class ChatCompletionsClient(private val http: MakerHttp) : MakerClient {
    override suspend fun models(connection: Connection, key: Secret): List<ModelChoice> {
        val answer = http.getJson(http.url(connection.baseUrl, listOf("models")), Headers.headersOf(), key) as? JsonObject
        val models = answer?.array("data") ?: throw AssistantFailure(AssistantError.NotTheApi)

        return models.mapNotNull { model ->
            val fields = model as? JsonObject ?: return@mapNotNull null
            val id = fields.string("id") ?: return@mapNotNull null
            val modalities = (fields.obj("architecture")?.array("input_modalities") ?: fields.array("input_modalities"))?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val parameters = fields.array("supported_parameters")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val capabilities = fields.obj("capabilities")

            // Models that say they take no tools can't be the assistant: OpenRouter's say so in their parameters, Mistral's in their capabilities.
            if ((parameters != null && "tools" !in parameters) || capabilities?.boolean("function_calling") == false) {
                return@mapNotNull null
            }

            ModelChoice(
                id = id,
                name = fields.string("name") ?: id,
                pictures = modalities?.contains("image") ?: capabilities?.boolean("vision") ?: fields.boolean("supports_image_in"),
                // OpenRouter reads PDFs for any model, parsing them first for those that can't: what a model reads itself says nothing there.
                pdfs = modalities?.contains("file")?.takeUnless { connection.makerId == Makers.openRouter.id },
                created = fields.long("created"),
            )
        }
    }

    override fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent> = streamed(key, Reader(connection, request.model)) {
        http.events(http.url(connection.baseUrl, listOf("chat", "completions")), Headers.headersOf(), body(connection, request), key, request.model)
    }

    internal fun body(connection: Connection, request: TurnRequest): JsonObject {
        val maker = connection.maker ?: Makers.openAiCompatible
        val quirks = maker.chat ?: ChatQuirks()
        val search = request.webSearch && maker.webSearch == WebSearch.OpenRouterServerTool

        return buildJsonObject {
            put("model", request.model)
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            // Kimi has deprecated max_tokens for max_completion_tokens; the others take max_tokens.
            request.maxOutputTokens?.let { put(if (maker.id == Makers.kimi.id) "max_completion_tokens" else "max_tokens", it) }

            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", request.system)
                }

                prepared(request.messages, connection, request.model).forEach { message -> messages(message, maker, quirks).forEach { add(it) } }
            }

            if (request.tools.isNotEmpty() || search) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("type", "function")

                            putJsonObject("function") {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", Schemas.forDialect(tool.inputSchema, quirks.schema))
                            }
                        }
                    }

                    if (search) {
                        addJsonObject { put("type", "openrouter:web_search") }
                    }
                }

                // OpenRouter: fail rather than reach a provider that would drop the tools without a word.
                if (quirks.requireTools) {
                    putJsonObject("provider") { put("require_parameters", true) }
                }

                if (request.toolChoice == ToolChoice.None) {
                    put("tool_choice", "none")
                }
            }
        }
    }

    private fun messages(message: ChatMessage, maker: Maker, quirks: ChatQuirks): List<JsonObject> = when (message) {
        is ChatMessage.User -> listOf(
            buildJsonObject {
                put("role", "user")

                if (message.attachments.isEmpty()) {
                    put("content", message.text)
                } else {
                    put("content", JsonArray(listOfNotNull(message.text.takeIf { it.isNotBlank() }?.let(::text)) + parts(message.attachments, maker, quirks)))
                }
            },
        )

        is ChatMessage.Assistant -> listOf(
            (message.kept?.raw as? JsonObject) ?: buildJsonObject {
                put("role", "assistant")
                put("content", message.text)
            },
        )

        is ChatMessage.ToolResults -> toolMessages(message.results, maker, quirks)
    }

    /** One tool message for each result; their pictures where the maker takes them ([ToolPictures]). */
    private fun toolMessages(results: List<ToolResult>, maker: Maker, quirks: ChatQuirks): List<JsonObject> {
        val later = mutableListOf<Attachment>()

        val messages = results.map { result ->
            val text = if (result.isError) "Error: ${result.text}" else result.text
            val placement = if (result.attachments.isEmpty()) null else quirks.toolPictures

            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", result.callId)

                // Mistral's guide names the function on its result; Groq refuses names on messages.
                if (maker.id == Makers.mistral.id) {
                    put("name", result.name)
                }

                when (placement) {
                    null -> put("content", text)
                    ToolPictures.InToolMessage -> put("content", JsonArray(listOf(text(text)) + parts(result.attachments, maker, quirks)))

                    ToolPictures.AfterToolResults -> {
                        later += result.attachments
                        put("content", "$text\n\n[What it gave back to look at follows: ${result.attachments.joinToString { "“${it.name}”" }}]")
                    }

                    ToolPictures.NotSent -> put("content", (listOf(text) + result.attachments.map(::notSent)).joinToString("\n\n"))
                }
            }
        }

        if (later.isEmpty()) {
            return messages
        }

        return messages + buildJsonObject {
            put("role", "user")
            put("content", JsonArray(listOf(text("What the tools gave back to look at:")) + parts(later, maker, quirks)))
        }
    }

    private fun parts(attachments: List<Attachment>, maker: Maker, quirks: ChatQuirks): List<JsonObject> = attachments.map { attachment ->
        when {
            attachment.isPdf && quirks.pdfs == ChatPdfs.FilePart -> buildJsonObject {
                put("type", "file")

                putJsonObject("file") {
                    put("filename", attachment.name)
                    put("file_data", attachment.dataUrl())
                }
            }

            attachment.isPdf && quirks.pdfs == ChatPdfs.DocumentUrl -> buildJsonObject {
                put("type", "document_url")
                put("document_url", attachment.dataUrl())
                put("document_name", attachment.name)
            }

            attachment.isPicture && maker.pictures && attachment.mediaType in maker.pictureTypes -> buildJsonObject {
                put("type", "image_url")
                putJsonObject("image_url") { put("url", attachment.dataUrl()) }
            }

            else -> text(notSent(attachment))
        }
    }

    private fun text(text: String): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", text)
    }

    /** Folds the stream's deltas into the answer's message. */
    private inner class Reader(private val connection: Connection, private val model: String) : StreamReader {
        private val text = StringBuilder()

        /** Mistral's thinking chunks, when its content comes as a list: each sent back with its signature, and its text as it grew ([thought]). */
        private val thinking = mutableListOf<JsonObject>()

        /** By chunk: the text of Mistral's thinking, as its chunks add to it. */
        private val thought = mutableMapOf<Int, StringBuilder>()

        private val reasoning = mutableMapOf<String, StringBuilder>()
        private val details = sortedMapOf<Int, JsonObject>()

        /** By detail: the fields of OpenRouter's reasoning details that grow, as they do. */
        private val grownDetails = mutableMapOf<Int, MutableMap<String, StringBuilder>>()

        /** By index: each call's id, name and type, its arguments apart ([arguments]) until the call is made whole ([whole]). */
        private val calls = sortedMapOf<Int, JsonObject>()

        /** By call: its arguments, as their pieces come. */
        private val arguments = mutableMapOf<Int, StringBuilder>()

        private val started = mutableSetOf<Int>()
        private val citations = mutableListOf<Citation>()
        private var finishReason: String? = null
        private var done = false
        private var released = false
        private var usage: Usage? = null

        /** The model that answered, as the chunks name it: OpenRouter's Auto Router picks one for each request. */
        private var served: String? = null

        /** `[DONE]` came: the answer is over, though the server holds the connection open. */
        override val over: Boolean get() = done

        override fun read(event: ServerSentEvent): List<TurnEvent> {
            if (event.data.trim() == "[DONE]") {
                done = true
                return emptyList()
            }

            val chunk = event.json()
            chunk.obj("error")?.let { throw AssistantFailure(errorOf(it)) }
            chunk.string("model")?.takeIf { it.isNotBlank() }?.let { served = it }
            chunk.obj("usage")?.let(::count)
            val choice = chunk.array("choices")?.firstOrNull() as? JsonObject ?: return emptyList()
            val events = mutableListOf<TurnEvent>()
            choice.obj("delta")?.let { events += delta(it) }
            choice.obj("usage")?.let(::count)

            choice.string("finish_reason")?.let { reason ->
                if (finishReason == null) {
                    finishReason = reason
                }

                if (reason == "error") {
                    throw AssistantFailure(errorOf(chunk.obj("error") ?: choice.obj("error")))
                }

                events += release()
            }

            return events
        }

        private fun delta(delta: JsonObject): List<TurnEvent> {
            val events = mutableListOf<TurnEvent>()

            when (val content = delta["content"]) {
                is JsonPrimitive -> content.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
                    text.append(it)
                    events += TurnEvent.Text(it)
                }

                is JsonArray -> content.forEach { chunk -> events += chunk(chunk as? JsonObject ?: return@forEach) }
                else -> Unit
            }

            REASONING_FIELDS.forEach { field ->
                delta.string(field)?.takeIf { it.isNotEmpty() }?.let {
                    reasoning.getOrPut(field) { StringBuilder() }.append(it)
                    // Raw reasoning, never a summary meant for people: it goes back to the maker, never on screen.
                    events += TurnEvent.Thinking(it, summary = false)
                }
            }

            delta.array("reasoning_details")?.forEach { entry -> detail(entry as? JsonObject ?: return@forEach) }

            // OpenRouter's search cites its pages as annotations, which it asks to be shown.
            delta.array("annotations")?.forEach { annotation ->
                val cited = (annotation as? JsonObject)?.obj("url_citation") ?: return@forEach
                cited.string("url")?.let { citations += Citation(it, cited.string("title")) }
            }

            delta.array("tool_calls")?.forEachIndexed { position, call -> events += call(call as? JsonObject ?: return@forEachIndexed, position) }
            return events
        }

        /** One of Mistral's content chunks: thinking, which grows until it's closed, or text. */
        private fun chunk(chunk: JsonObject): List<TurnEvent> = when (chunk.string("type")) {
            "thinking" -> {
                val more = chunk.array("thinking").orEmpty().joinToString("") { (it as? JsonObject)?.string("text").orEmpty() }
                val last = thinking.lastOrNull()

                if (last != null && last.boolean("closed") != true) {
                    thinking[thinking.lastIndex] = JsonObject(last + chunk.without("thinking"))
                    thought.getValue(thinking.lastIndex).append(more)
                } else {
                    thinking += chunk.with("thinking", JsonArray(emptyList()))
                    thought[thinking.lastIndex] = StringBuilder(more)
                }

                // Begun, though it says nothing yet: the panel counts the seconds.
                listOf(TurnEvent.Thinking(more, summary = false))
            }

            "text" -> {
                val more = chunk.string("text").orEmpty()
                text.append(more)
                if (more.isEmpty()) emptyList() else listOf(TurnEvent.Text(more))
            }

            else -> emptyList()
        }

        /** OpenRouter's reasoning details: the entries of one index grow, their other fields as they last came. */
        private fun detail(entry: JsonObject) {
            val index = entry.long("index")?.toInt() ?: details.size
            val before = details[index]

            details[index] = if (before == null) entry else JsonObject(before + entry.filterValues { it !is JsonNull })

            GROWING_DETAILS.forEach { field ->
                entry.string(field)?.let { more -> grownDetails.getOrPut(index) { mutableMapOf() }.getOrPut(field) { StringBuilder() }.append(more) }
            }
        }

        /** Detail `index`, its growing fields as they grew. */
        private fun grownDetail(index: Int): JsonObject {
            val grown = grownDetails[index] ?: return details.getValue(index)
            return JsonObject(details.getValue(index) + grown.mapValues { (_, text) -> JsonPrimitive(text.toString()) })
        }

        /**
         * A piece of a tool call, matched by its index; its id and name come
         * once, its arguments in pieces. A server that gives no index
         * (OpenAI's spec does) starts a call with each new id, and goes on
         * with the last call otherwise.
         */
        private fun call(piece: JsonObject, position: Int): List<TurnEvent> {
            val id = piece.string("id")

            val index = piece.long("index")?.toInt() ?: when {
                id != null -> calls.entries.firstOrNull { it.value.string("id") == id }?.key ?: (calls.keys.maxOrNull()?.plus(1) ?: position)
                else -> calls.keys.maxOrNull() ?: position
            }

            val before = calls[index] ?: JsonObject(emptyMap())
            val function = before.obj("function") ?: JsonObject(emptyMap())
            val more = piece.obj("function")
            val name = function.string("name") ?: more?.string("name")
            arguments.getOrPut(index) { StringBuilder() }.append(more?.string("arguments").orEmpty())

            calls[index] = JsonObject(
                piece.filterValues { it !is JsonNull } + before + mapOf(
                    "type" to JsonPrimitive("function"),
                    "function" to JsonObject(listOfNotNull(name?.let { "name" to JsonPrimitive(it) }).toMap()),
                ) - "index",
            )

            if (index !in started && name != null) {
                started += index
                return listOf(TurnEvent.ToolCallStarted(calls[index]?.string("id") ?: "call_$index", name))
            }

            return emptyList()
        }

        /** The calls, complete once the answer has ended, each with an id (some servers give none). */
        private fun release(): List<TurnEvent> {
            if (released) {
                return emptyList()
            }

            released = true

            return calls.keys.map { index ->
                val fields = calls.getValue(index)
                val id = fields.string("id") ?: "call_$index"
                calls[index] = fields.with("id", JsonPrimitive(id))
                TurnEvent.ToolCallReady(toolCall(whole(index)))
            }
        }

        /** Call `index`, with its arguments. */
        private fun whole(index: Int): JsonObject {
            val fields = calls.getValue(index)
            val function = fields.obj("function") ?: JsonObject(emptyMap())
            return fields.with("function", function.with("arguments", JsonPrimitive(arguments[index]?.toString().orEmpty())))
        }

        private fun toolCall(fields: JsonObject): ToolCall {
            val arguments = fields.obj("function")?.string("arguments").orEmpty()
            return ToolCall(fields.string("id").orEmpty(), fields.obj("function")?.string("name").orEmpty(), inputOf(arguments), arguments)
        }

        private fun count(fields: JsonObject) {
            usage = Usage(
                input = fields.long("prompt_tokens") ?: 0,
                output = fields.long("completion_tokens") ?: 0,
                cachedInput = fields.obj("prompt_tokens_details")?.long("cached_tokens") ?: fields.long("prompt_cache_hit_tokens") ?: 0,
                reasoning = fields.obj("completion_tokens_details")?.long("reasoning_tokens") ?: 0,
            )
        }

        override fun finish(): List<TurnEvent> {
            if (finishReason == null && !done) {
                return listOf(TurnEvent.Failed(AssistantError.ConnectionLost, partial()))
            }

            val events = release()

            val stop = when {
                finishReason == "length" -> StopReason.MaxTokens
                finishReason == "content_filter" || finishReason == "sensitive" -> StopReason.Refused
                finishReason == "model_context_window_exceeded" -> StopReason.ContextFull
                finishReason == "insufficient_system_resource" -> return events + TurnEvent.Failed(AssistantError.Busy(null), partial())
                calls.isNotEmpty() -> StopReason.ToolCalls
                else -> StopReason.Done
            }

            return events + TurnEvent.Finished(answer(), stop, usage)
        }

        override fun partial(): ChatMessage.Assistant? = answer().takeIf { it.text.isNotEmpty() || it.toolCalls.isNotEmpty() }

        private fun answer(): ChatMessage.Assistant {
            val raw = buildJsonObject {
                put("role", "assistant")

                when {
                    thinking.isNotEmpty() -> {
                        val thoughts = thinking.mapIndexed { index, chunk -> chunk.with("thinking", JsonArray(listOf(text(thought[index]?.toString().orEmpty())))) }
                        put("content", JsonArray(thoughts + listOfNotNull(text.takeIf { it.isNotEmpty() }?.let { text(it.toString()) })))
                    }

                    text.isEmpty() && calls.isNotEmpty() -> put("content", JsonNull)
                    else -> put("content", text.toString())
                }

                reasoning.forEach { (field, value) -> put(field, value.toString()) }

                if (details.isNotEmpty()) {
                    put("reasoning_details", JsonArray(details.keys.map(::grownDetail)))
                }

                if (calls.isNotEmpty()) {
                    put("tool_calls", JsonArray(calls.keys.map(::whole)))
                }
            }

            // OpenRouter's reasoning goes back only to the model that made it: the one that answered, which the Auto Router chose.
            val keptFor = if (connection.makerId == Makers.openRouter.id) served ?: model else model
            return ChatMessage.Assistant(text.toString(), calls.keys.map { toolCall(whole(it)) }, Kept(connection.makerId, connection.baseUrl, raw, keptFor), citations.distinct())
        }
    }

    private fun errorOf(error: JsonObject?): AssistantError {
        val message = error?.string("message")

        return when (error?.get("code")?.let { (it as? JsonPrimitive)?.contentOrNull }) {
            "429", "rate_limit_exceeded" -> AssistantError.RateLimited(null)
            "402", "insufficient_quota" -> AssistantError.OutOfCredits(message)
            "401", "403", "invalid_api_key" -> AssistantError.KeyRefused(message)
            "502", "503", "529" -> AssistantError.Busy(null)
            "500", "504" -> AssistantError.ServerError(500)
            else -> AssistantError.Refused(null, message)
        }
    }
}
