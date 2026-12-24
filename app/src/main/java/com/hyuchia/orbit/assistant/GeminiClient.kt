package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers

/** The pictures Gemini takes in a function's response. */
private val TOOL_PICTURES = setOf("image/png", "image/jpeg", "image/webp", "application/pdf")

/** Finish reasons that mean Gemini declined to answer. */
private val DECLINED = setOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "LANGUAGE")

/** Finish reasons that mean the answer went wrong, and is said so. */
private val WENT_WRONG = setOf("MALFORMED_FUNCTION_CALL", "UNEXPECTED_TOOL_CALL", "TOO_MANY_TOOL_CALLS", "MISSING_THOUGHT_SIGNATURE")

/**
 * Gemini's `streamGenerateContent`, with the key in `x-goog-api-key`,
 * never in the address. Gemini 3 and 4 sign their reasoning: a
 * `thoughtSignature` rides on the part it came with (the first call of
 * each step, or a text part), and the answer's parts go back exactly as
 * they came as its [Kept] record, never merged or split where a
 * signature is. Tool schemas are written in Gemini's subset of JSON
 * Schema ([SchemaDialect.Gemini]).
 */
class GeminiClient(private val http: MakerHttp) : MakerClient {
    override suspend fun models(connection: Connection, key: Secret): List<ModelChoice> {
        val answer = http.getJson(http.url(connection.baseUrl, listOf("models"), mapOf("pageSize" to "1000")), Headers.headersOf(), key, KeyHeader.GoogleApiKey) as? JsonObject
        val models = answer?.array("models") ?: throw AssistantFailure(AssistantError.NotTheApi)

        return models.mapNotNull { model ->
            val fields = model as? JsonObject ?: return@mapNotNull null
            val methods = fields.array("supportedGenerationMethods")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val id = fields.string("name")?.removePrefix("models/")?.takeIf { "generateContent" in methods } ?: return@mapNotNull null
            ModelChoice(id, fields.string("displayName") ?: id)
        }
    }

    override fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent> = streamed(key, Reader(connection, request.model)) {
        val url = http.url(connection.baseUrl, listOf("models", "${request.model}:streamGenerateContent"), mapOf("alt" to "sse"))
        http.events(url, Headers.headersOf(), body(connection, request), key, request.model, KeyHeader.GoogleApiKey)
    }

    /** `maker` is the catalog's, but for tests of Google's search, which stays off until the panel shows its suggestions. */
    internal fun body(connection: Connection, request: TurnRequest, maker: Maker = connection.maker ?: Makers.gemini): JsonObject {
        val search = request.webSearch && maker.webSearch == WebSearch.GoogleSearch
        var callIds = emptySet<String>()

        return buildJsonObject {
            // Paid projects store requests by default: nothing kept on Google's servers, the conversation sent again each time.
            put("store", false)

            putJsonObject("systemInstruction") {
                putJsonArray("parts") { addJsonObject { put("text", request.system) } }
            }

            putJsonArray("contents") {
                prepared(request.messages, connection, request.model).forEach { message ->
                    when (message) {
                        is ChatMessage.User -> add(
                            buildJsonObject {
                                put("role", "user")
                                put("parts", JsonArray(parts(message.attachments, maker) + listOfNotNull(message.text.takeIf { it.isNotBlank() }?.let(::text))))
                            },
                        )

                        is ChatMessage.Assistant -> {
                            val raw = message.kept?.raw as? JsonObject
                            // Calls Gemini gave an id get it back on their results; those it gave none, don't.
                            callIds = raw?.array("parts").orEmpty().mapNotNull { (it as? JsonObject)?.obj("functionCall")?.string("id") }.toSet()

                            add(
                                raw ?: buildJsonObject {
                                    put("role", "model")
                                    putJsonArray("parts") { add(text(message.text)) }
                                },
                            )
                        }

                        is ChatMessage.ToolResults -> add(
                            buildJsonObject {
                                put("role", "user")
                                // All of a step's results together, after all of its calls, each with what it gave back to look at.
                                put("parts", JsonArray(message.results.map { response(it, callIds) }))
                            },
                        )
                    }
                }
            }

            if (request.tools.isNotEmpty() || search) {
                putJsonArray("tools") {
                    if (request.tools.isNotEmpty()) {
                        addJsonObject {
                            putJsonArray("functionDeclarations") {
                                request.tools.forEach { tool ->
                                    addJsonObject {
                                        put("name", tool.name)
                                        put("description", tool.description)
                                        put("parametersJsonSchema", Schemas.forDialect(tool.inputSchema, SchemaDialect.Gemini))
                                    }
                                }
                            }
                        }
                    }

                    if (search) {
                        addJsonObject { putJsonObject("googleSearch") {} }
                    }
                }

                // Google's search beside Orbit's own tools needs the first; its calls and results then come in the answer's parts.
                // The tools stay as they were when calls are off, as for the other makers.
                val searchBesideTools = search && request.tools.isNotEmpty()
                val noCalls = request.toolChoice == ToolChoice.None && request.tools.isNotEmpty()

                if (searchBesideTools || noCalls) {
                    putJsonObject("toolConfig") {
                        if (searchBesideTools) {
                            put("includeServerSideToolInvocations", true)
                        }

                        if (noCalls) {
                            putJsonObject("functionCallingConfig") { put("mode", "NONE") }
                        }
                    }
                }
            }

            request.maxOutputTokens?.let { tokens -> putJsonObject("generationConfig") { put("maxOutputTokens", tokens) } }
        }
    }

    /**
     * A call's result, with the pictures it gave back nested in it
     * (`functionResponse.parts`), as Gemini documents multimodal function
     * responses: PNG, JPEG and WebP only, any other said in words.
     */
    private fun response(result: ToolResult, callIds: Set<String>): JsonObject = buildJsonObject {
        val (pictures, others) = result.attachments.partition { it.mediaType in TOOL_PICTURES }
        val text = (listOf(result.text) + others.map(::notSent)).joinToString("\n\n")

        putJsonObject("functionResponse") {
            if (result.callId in callIds) {
                put("id", result.callId)
            }

            put("name", result.name)
            putJsonObject("response") { put(if (result.isError) "error" else "result", text) }

            if (pictures.isNotEmpty()) {
                putJsonArray("parts") {
                    pictures.forEach { picture ->
                        addJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", picture.mediaType)
                                put("data", picture.base64())
                            }
                        }
                    }
                }
            }
        }
    }

    private fun parts(attachments: List<Attachment>, maker: Maker): List<JsonObject> = attachments.map { attachment ->
        if ((attachment.isPdf && maker.pdfs) || attachment.mediaType in maker.pictureTypes) {
            buildJsonObject {
                putJsonObject("inlineData") {
                    put("mimeType", attachment.mediaType)
                    put("data", attachment.base64())
                }
            }
        } else {
            text(notSent(attachment))
        }
    }

    private fun text(text: String): JsonObject = buildJsonObject { put("text", text) }

    private inner class Reader(private val connection: Connection, private val model: String) : StreamReader {
        private val parts = mutableListOf<JsonObject>()

        /** By part: the text of a part of plain text and those that joined it. */
        private val joined = mutableMapOf<Int, StringBuilder>()

        private val calls = mutableListOf<ToolCall>()
        private val searched = mutableSetOf<String>()
        private val citations = mutableListOf<Citation>()
        private var suggestions: String? = null
        private var finishReason: String? = null
        private var usage: Usage? = null

        override fun read(event: ServerSentEvent): List<TurnEvent> {
            val data = event.json()
            data.obj("error")?.let { throw AssistantFailure(errorOf(it)) }
            data.obj("usageMetadata")?.let(::count)
            val events = mutableListOf<TurnEvent>()

            data.obj("promptFeedback")?.string("blockReason")?.let { finishReason = "SAFETY" }
            val candidate = data.array("candidates")?.firstOrNull() as? JsonObject ?: return events
            candidate.obj("content")?.array("parts")?.forEach { part -> events += part(part as? JsonObject ?: return@forEach) }

            val grounding = candidate.obj("groundingMetadata")
            grounding?.obj("searchEntryPoint")?.string("renderedContent")?.let { suggestions = it }

            grounding?.array("groundingChunks")?.forEach { chunk ->
                val web = (chunk as? JsonObject)?.obj("web") ?: return@forEach
                web.string("uri")?.let { citations += Citation(it, web.string("title")) }
            }

            grounding?.array("webSearchQueries")?.forEach { query ->
                val words = (query as? JsonPrimitive)?.contentOrNull ?: return@forEach

                if (searched.add(words)) {
                    events += TurnEvent.SearchedWeb(words)
                }
            }

            candidate.string("finishReason")?.let { finishReason = it }
            return events
        }

        private fun part(part: JsonObject): List<TurnEvent> {
            keep(part)
            val call = part.obj("functionCall")

            if (call != null) {
                val input = call.obj("args") ?: JsonObject(emptyMap())
                val toolCall = ToolCall(call.string("id") ?: "gemini_call_${calls.size}", call.string("name").orEmpty(), input, input.toString())
                calls += toolCall
                return listOf(TurnEvent.ToolCallStarted(toolCall.id, toolCall.name), TurnEvent.ToolCallReady(toolCall))
            }

            // A thought, though its text may be empty: the panel counts the seconds.
            if (part.boolean("thought") == true) {
                return listOf(TurnEvent.Thinking(part.string("text").orEmpty()))
            }

            val text = part.string("text")?.takeIf { it.isNotEmpty() } ?: return emptyList()
            return listOf(TurnEvent.Text(text))
        }

        /**
         * Keeps `part` for the answer: plain text joins the text before it
         * (in [joined], put in the part as the answer is made), but never a
         * part that carries a signature.
         */
        private fun keep(part: JsonObject) {
            val last = parts.lastOrNull()

            fun plainText(it: JsonObject) = it.keys.all { key -> key == "text" || key == "thought" } && it.string("text") != null

            if (last != null && plainText(last) && plainText(part) && last.boolean("thought") == part.boolean("thought")) {
                joined.getOrPut(parts.lastIndex) { StringBuilder(last.string("text")) }.append(part.string("text"))
            } else {
                parts += part
            }
        }

        /** The answer's parts, each plain text with what joined it. */
        private fun kept(): List<JsonObject> = parts.mapIndexed { index, part -> joined[index]?.let { part.with("text", JsonPrimitive(it.toString())) } ?: part }

        /**
         * Usage as the other families count it: Gemini counts its thinking
         * and what its own tools (its search) put in apart from its answer
         * and its prompt, though it bills them as those, and its total adds
         * them up.
         */
        private fun count(fields: JsonObject) {
            val thoughts = fields.long("thoughtsTokenCount") ?: 0

            usage = Usage(
                input = (fields.long("promptTokenCount") ?: 0) + (fields.long("toolUsePromptTokenCount") ?: 0),
                output = (fields.long("candidatesTokenCount") ?: 0) + thoughts,
                cachedInput = fields.long("cachedContentTokenCount") ?: 0,
                reasoning = thoughts,
            )
        }

        override fun finish(): List<TurnEvent> {
            val reason = finishReason ?: return listOf(TurnEvent.Failed(AssistantError.ConnectionLost, partial()))

            if (reason in WENT_WRONG) {
                return listOf(TurnEvent.Failed(AssistantError.Refused(null, reason), partial()))
            }

            val stop = when {
                reason in DECLINED -> StopReason.Refused
                reason == "MAX_TOKENS" || reason == "CONTINUATION" -> StopReason.MaxTokens
                calls.isNotEmpty() -> StopReason.ToolCalls
                else -> StopReason.Done
            }

            return listOf(TurnEvent.Finished(answer(), stop, usage))
        }

        override fun partial(): ChatMessage.Assistant? = answer().takeIf { it.text.isNotEmpty() || it.toolCalls.isNotEmpty() }

        private fun answer(): ChatMessage.Assistant {
            val parts = kept()
            val text = parts.filter { it.boolean("thought") != true }.mapNotNull { it.string("text") }.joinToString("")

            val raw = buildJsonObject {
                put("role", "model")
                put("parts", JsonArray(parts))
            }

            return ChatMessage.Assistant(text, calls.toList(), Kept(connection.makerId, connection.baseUrl, raw, model), citations.distinct(), suggestions)
        }
    }

    /** An error inside the stream, by its code, as the HTTP errors are. */
    private fun errorOf(error: JsonObject): AssistantError {
        val message = error.string("message")

        return when (error.long("code")?.toInt()) {
            429 -> AssistantError.RateLimited(null)
            503 -> AssistantError.Busy(null)
            500, 504 -> AssistantError.ServerError(error.long("code")!!.toInt())
            401, 403 -> AssistantError.KeyRefused(message)
            else -> AssistantError.Refused(error.long("code")?.toInt(), message)
        }
    }
}
