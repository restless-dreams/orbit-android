package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Base64

/**
 * The conversation as `connection`'s maker can take it, for `model`. Its
 * own answers ([Kept.isFor]: this maker, at this address, from this
 * model) go back as they came, with their reasoning, and the tool results
 * after them stay tool results. Answers from another maker or model go as
 * plain text, their calls written out and the results of those calls as a
 * message of the person's: each maker checks tool calls against its own
 * reasoning and ids (DeepSeek refuses calls it didn't make, Mistral ids of
 * another shape, Gemini calls without its signatures), so another's would
 * be refused. To DeepSeek and Kimi, which refuse any answer without its
 * `reasoning_content` while tools are on, those answers go on the
 * person's side, as what another AI said, each a message of its own that
 * says where it ends, so the person's own messages stay theirs, each with
 * its own pictures beside it. An answer with nothing in it (Gemini can end
 * a step with no parts) is left out: every maker refuses an empty message.
 * For the others, messages of the person's next to each other become one.
 */
internal fun prepared(messages: List<ChatMessage>, connection: Connection, model: String): List<ChatMessage> {
    val maker = connection.maker
    val othersOnThePersonsSide = maker?.reasoning == ReasoningCarry.ReasoningContent
    val result = mutableListOf<ChatMessage>()
    var answerKept = false

    fun add(message: ChatMessage) {
        val last = result.lastOrNull()

        if (message is ChatMessage.User && last is ChatMessage.User && !othersOnThePersonsSide) {
            result[result.lastIndex] = ChatMessage.User(listOf(last.text, message.text).filter { it.isNotBlank() }.joinToString("\n\n"), last.attachments + message.attachments)
        } else {
            result += message
        }
    }

    for (message in messages) {
        when (message) {
            is ChatMessage.User -> add(message)

            is ChatMessage.Assistant -> {
                val own = message.kept?.takeIf { it.isFor(connection, model) }
                answerKept = own != null && !isEmpty(own.raw, maker?.family)

                when {
                    answerKept -> add(message)
                    own != null || (message.toolCalls.isEmpty() && message.text.isBlank()) -> Unit
                    othersOnThePersonsSide -> add(ChatMessage.User("[What another AI answered earlier:]\n\n${writtenOut(message)}\n\n[The end of what it answered.]"))
                    else -> add(ChatMessage.Assistant(writtenOut(message)))
                }
            }

            is ChatMessage.ToolResults -> {
                if (answerKept) {
                    add(message)
                } else {
                    add(ChatMessage.User(message.results.joinToString("\n\n") { "[${it.name} gave back${if (it.isError) " an error" else ""}: ${it.text}]" }, message.results.flatMap { it.attachments }))
                }
            }
        }
    }

    return result
}

/** Whether an answer's own record has nothing a maker would take back: no text, call, search or other content, only reasoning or nothing. */
internal fun isEmpty(raw: JsonElement, family: ApiFamily?): Boolean = when (family) {
    ApiFamily.AnthropicMessages -> (raw as? JsonArray).orEmpty().none { block ->
        val fields = block as? JsonObject
        val type = fields?.string("type")
        type != null && type != "thinking" && type != "redacted_thinking" && !(type == "text" && fields.string("text").isNullOrEmpty())
    }

    ApiFamily.OpenAiResponses -> (raw as? JsonArray).orEmpty().all { (it as? JsonObject)?.string("type") == "reasoning" }

    ApiFamily.ChatCompletions -> {
        val fields = raw as? JsonObject
        val content = fields?.get("content")

        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.joinToString("") { (it as? JsonObject)?.takeIf { chunk -> chunk.string("type") == "text" }?.string("text").orEmpty() }
            else -> ""
        }

        text.isBlank() && fields?.array("tool_calls").isNullOrEmpty()
    }

    ApiFamily.GeminiGenerateContent -> (raw as? JsonObject)?.array("parts").orEmpty().none { part ->
        val fields = part as? JsonObject ?: return@none false
        val content = fields.keys - setOf("text", "thought", "thoughtSignature", "thought_signature")
        content.isNotEmpty() || (fields.boolean("thought") != true && !fields.string("text").isNullOrEmpty())
    }

    null -> true
}

/** An answer from another maker, as text: what it said, then each tool it called. */
private fun writtenOut(answer: ChatMessage.Assistant): String =
    (listOf(answer.text).filter { it.isNotBlank() } + answer.toolCalls.map { "[Called ${it.name} with ${it.input ?: it.arguments}]" }).joinToString("\n\n")

/** The attachment's bytes in base64, as every maker takes them inline. */
internal fun Attachment.base64(): String = Base64.getEncoder().encodeToString(bytes)

/** The attachment as a data URL, as OpenAI's and the Chat Completions makers' parts take it. */
internal fun Attachment.dataUrl(): String = "data:$mediaType;base64,${base64()}"

internal val Attachment.isPicture: Boolean get() = mediaType.startsWith("image/")

internal val Attachment.isPdf: Boolean get() = mediaType == "application/pdf"

/** Whether `attachment` is text, which goes to the AI as words: a text, markdown, CSV or JSON file. */
internal val Attachment.isText: Boolean get() = mediaType.startsWith("text/") || mediaType == "application/json"

/**
 * What goes in place of a file a maker doesn't take as a file: a text file's
 * words, as text, which every AI reads; for any other, the AI is told it
 * wasn't sent, and can say so.
 */
internal fun notSent(attachment: Attachment): String {
    if (attachment.isText) {
        val text = attachment.bytes.decodeToString()

        if ('\uFFFD' !in text) {
            return "[The file “${attachment.name}”:]\n\n$text\n\n[The end of “${attachment.name}”.]"
        }
    }

    return "[“${attachment.name}” (${attachment.mediaType}) wasn't sent: this AI can't read it]"
}
