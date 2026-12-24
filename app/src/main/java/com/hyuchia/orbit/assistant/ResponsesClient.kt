package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers

/** Models in a list that aren't for conversations: pictures, sound, video, embeddings and the like. */
private val NOT_FOR_TALKING = listOf("embedding", "tts", "whisper", "dall-e", "moderation", "image", "audio", "realtime", "transcribe", "sora", "video", "imagine")

/**
 * The Responses API, as OpenAI and xAI speak it, kept stateless
 * (`store: false`): the whole conversation goes each time, and the
 * makers keep none of it. Reasoning comes back as encrypted items
 * (`include: reasoning.encrypted_content`), and an answer's output items
 * go back exactly as they came, ids included, in their order, the
 * reasoning beside the calls it led to, as its [Kept] record: as OpenAI's
 * own example of keeping reasoning without stored responses does.
 */
class ResponsesClient(private val http: MakerHttp) : MakerClient {
    override suspend fun models(connection: Connection, key: Secret): List<ModelChoice> {
        val answer = http.getJson(http.url(connection.baseUrl, listOf("models")), Headers.headersOf(), key) as? JsonObject
        val models = answer?.array("data") ?: throw AssistantFailure(AssistantError.NotTheApi)

        return models.mapNotNull { model ->
            val fields = model as? JsonObject ?: return@mapNotNull null
            val id = fields.string("id")?.takeIf { id -> NOT_FOR_TALKING.none { it in id } } ?: return@mapNotNull null
            ModelChoice(id, id, created = fields.long("created"))
        }
    }

    override fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent> = streamed(key, Reader(connection, request.model)) {
        http.events(http.url(connection.baseUrl, listOf("responses")), Headers.headersOf(), body(connection, request), key, request.model)
    }

    internal fun body(connection: Connection, request: TurnRequest): JsonObject {
        val maker = connection.maker ?: Makers.openAi
        val search = request.webSearch && maker.webSearch == WebSearch.ResponsesTool

        return buildJsonObject {
            put("model", request.model)
            put("stream", true)
            // Nothing kept on the maker's servers: the conversation goes again each time, never as `previous_response_id`.
            put("store", false)
            request.cacheKey?.let { put("prompt_cache_key", it) }

            putJsonArray("include") { add("reasoning.encrypted_content") }

            request.maxOutputTokens?.let { put("max_output_tokens", it) }

            putJsonArray("input") {
                // OpenAI asks for the steady instructions as the first developer message, which its cache keeps; xAI takes a system one.
                addJsonObject {
                    put("role", if (maker.id == Makers.xAi.id) "system" else "developer")
                    put("content", request.system)
                }

                prepared(request.messages, connection, request.model).forEach { message -> items(message, maker).forEach { add(it) } }
            }

            if (request.tools.isNotEmpty() || search) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("type", "function")
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.inputSchema)
                            // As declared: strict mode would rewrite the schema, making optional fields required.
                            put("strict", false)
                        }
                    }

                    if (search) {
                        addJsonObject {
                            put("type", "web_search")

                            // Without a location, OpenAI searches as if from the United States.
                            if (maker.id == Makers.openAi.id) {
                                putJsonObject("user_location") { put("type", "approximate") }
                            }
                        }
                    }
                }

                if (request.toolChoice == ToolChoice.None) {
                    put("tool_choice", "none")
                }
            }
        }
    }

    private fun items(message: ChatMessage, maker: Maker): List<JsonElement> = when (message) {
        is ChatMessage.User -> listOf(
            buildJsonObject {
                put("role", "user")
                put("content", JsonArray(parts(message.attachments, maker) + listOfNotNull(message.text.takeIf { it.isNotBlank() }?.let(::inputText))))
            },
        )

        is ChatMessage.Assistant -> (message.kept?.raw as? JsonArray)?.toList()
            ?: listOf(
                buildJsonObject {
                    put("role", "assistant")
                    put("content", message.text)
                },
            )

        is ChatMessage.ToolResults -> message.results.map { result ->
            buildJsonObject {
                put("type", "function_call_output")
                put("call_id", result.callId)
                val text = if (result.isError) "Error: ${result.text}" else result.text

                if (result.attachments.isEmpty()) {
                    put("output", text)
                } else {
                    put("output", JsonArray(listOf(inputText(text)) + parts(result.attachments, maker)))
                }
            }
        }
    }

    private fun parts(attachments: List<Attachment>, maker: Maker): List<JsonObject> = attachments.map { attachment ->
        when {
            attachment.isPdf && maker.pdfs -> buildJsonObject {
                put("type", "input_file")
                put("filename", attachment.name)
                put("file_data", attachment.dataUrl())
            }

            attachment.mediaType in maker.pictureTypes -> buildJsonObject {
                put("type", "input_image")
                put("image_url", attachment.dataUrl())
                put("detail", "auto")
            }

            else -> inputText(notSent(attachment))
        }
    }

    private fun inputText(text: String): JsonObject = buildJsonObject {
        put("type", "input_text")
        put("text", text)
    }

    private inner class Reader(private val connection: Connection, private val model: String) : StreamReader {
        private val items = sortedMapOf<Int, JsonObject>()
        private val text = StringBuilder()
        private val calls = mutableListOf<ToolCall>()
        private var ended: StopReason? = null
        private var usage: Usage? = null

        override fun read(event: ServerSentEvent): List<TurnEvent> {
            if (event.data == "[DONE]") {
                return emptyList()
            }

            val data = event.json()
            val index = data.long("output_index")?.toInt() ?: -1

            return when (data.string("type")) {
                "response.output_item.added" -> {
                    val item = data.obj("item")

                    when (item?.string("type")) {
                        "function_call" -> listOf(TurnEvent.ToolCallStarted(item.string("call_id").orEmpty(), item.string("name").orEmpty()))

                        // It began to reason, which the panel counts the seconds of until a summary comes, if one does.
                        "reasoning" -> listOf(TurnEvent.Thinking(""))
                        else -> emptyList()
                    }
                }

                "response.output_text.delta" -> {
                    val more = data.string("delta").orEmpty()
                    text.append(more)
                    listOf(TurnEvent.Text(more))
                }

                "response.reasoning_summary_text.delta" -> listOf(TurnEvent.Thinking(data.string("delta").orEmpty()))
                "response.output_item.done" -> done(index, data.obj("item") ?: return emptyList())

                "response.completed" -> {
                    val events = end(data.obj("response"))
                    ended = if (calls.isEmpty()) StopReason.Done else StopReason.ToolCalls
                    events
                }

                "response.incomplete" -> {
                    val response = data.obj("response")
                    val events = end(response)
                    ended = if (response?.obj("incomplete_details")?.string("reason") == "content_filter") StopReason.Refused else StopReason.MaxTokens
                    events
                }

                "response.failed" -> throw AssistantFailure(errorOf(data.obj("response")?.obj("error")))
                "error" -> throw AssistantFailure(errorOf(data.obj("error") ?: data))
                else -> emptyList()
            }
        }

        private fun done(index: Int, item: JsonObject): List<TurnEvent> {
            items[index] = item

            return when (item.string("type")) {
                "function_call" -> {
                    val arguments = item.string("arguments").orEmpty()
                    val call = ToolCall(item.string("call_id").orEmpty(), item.string("name").orEmpty(), inputOf(arguments), arguments)
                    calls += call
                    listOf(TurnEvent.ToolCallReady(call))
                }

                "web_search_call" -> {
                    val action = item.obj("action")
                    listOf(TurnEvent.SearchedWeb(action?.string("query") ?: action?.array("queries")?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }))
                }

                else -> emptyList()
            }
        }

        /**
         * The whole response, at its end: its output items (xAI's carry
         * their encrypted reasoning only here), and the calls among them no
         * `output_item.done` event brought, and its usage.
         */
        private fun end(response: JsonObject?): List<TurnEvent> {
            val events = mutableListOf<TurnEvent>()

            response?.array("output")?.takeIf { it.isNotEmpty() }?.let { output ->
                items.clear()

                output.forEachIndexed { index, item ->
                    val fields = item as? JsonObject ?: return@forEachIndexed

                    if (fields.string("type") == "function_call" && calls.none { it.id == fields.string("call_id") }) {
                        events += done(index, fields)
                    } else {
                        items[index] = fields
                    }
                }
            }

            response?.obj("usage")?.let { fields ->
                usage = Usage(
                    input = fields.long("input_tokens") ?: 0,
                    output = fields.long("output_tokens") ?: 0,
                    cachedInput = fields.obj("input_tokens_details")?.long("cached_tokens") ?: 0,
                    reasoning = fields.obj("output_tokens_details")?.long("reasoning_tokens") ?: 0,
                )
            }

            return events
        }

        override fun finish(): List<TurnEvent> {
            val stop = ended ?: return listOf(TurnEvent.Failed(AssistantError.ConnectionLost, partial()))
            val refused = items.values.any { item -> item.array("content")?.any { (it as? JsonObject)?.string("type") == "refusal" } == true }
            return listOf(TurnEvent.Finished(answer(), if (refused) StopReason.Refused else stop, usage))
        }

        override fun partial(): ChatMessage.Assistant? = answer().takeIf { it.text.isNotEmpty() || it.toolCalls.isNotEmpty() }

        private fun answer(): ChatMessage.Assistant {
            val written = items.values.filter { it.string("type") == "message" }
                .flatMap { it.array("content").orEmpty() }
                .mapNotNull { part -> (part as? JsonObject)?.takeIf { it.string("type") == "output_text" }?.string("text") }
                .joinToString("")

            val annotations = items.values.filter { it.string("type") == "message" }
                .flatMap { it.array("content").orEmpty() }
                .flatMap { (it as? JsonObject)?.array("annotations").orEmpty() }

            return ChatMessage.Assistant(
                text = written.ifEmpty { text.toString() },
                toolCalls = calls.toList(),
                kept = Kept(connection.makerId, connection.baseUrl, JsonArray(items.values.toList()), model),
                citations = annotations.mapNotNull { annotation ->
                    val fields = (annotation as? JsonObject)?.takeIf { it.string("type") == "url_citation" } ?: return@mapNotNull null
                    fields.string("url")?.let { Citation(it, fields.string("title")) }
                }.distinct(),
            )
        }
    }

    private fun errorOf(error: JsonObject?): AssistantError {
        val message = error?.string("message")

        return when (error?.string("code")) {
            "rate_limit_exceeded" -> AssistantError.RateLimited(null)
            "insufficient_quota" -> AssistantError.OutOfCredits(message)
            "server_error", "vector_store_timeout" -> AssistantError.ServerError(500)
            "invalid_api_key" -> AssistantError.KeyRefused(message)
            else -> AssistantError.Refused(null, message)
        }
    }
}
