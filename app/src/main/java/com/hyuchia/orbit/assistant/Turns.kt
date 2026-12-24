package com.hyuchia.orbit.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A turn as the AI is asked it: the whole conversation so far, each time, since Orbit keeps none of it on the makers' servers. */
data class TurnRequest(
    val model: String,

    /** What Orbit is and the rules, the same for the whole conversation (Anthropic's and OpenAI's caches, and Claude's signatures, need it unchanged). */
    val system: String,

    val messages: List<ChatMessage>,
    val tools: List<ToolDefinition>,

    /** Whether the maker may search the web itself, where it can ([Maker.webSearch]). */
    val webSearch: Boolean = false,

    /** The most the answer may take, thinking included; null for the maker's own limit. */
    val maxOutputTokens: Int? = null,

    /** The conversation's id, which OpenAI's and xAI's caches group its requests by (`prompt_cache_key`): never anything of the person's. */
    val cacheKey: String? = null,

    /**
     * Whether the AI may call the tools it's offered. [tools] and
     * [webSearch] stay the same for a whole conversation (Claude's
     * thinking signatures cover them, and OpenAI drops reasoning when they
     * change): to stop calls, as after the 40th, ask with [ToolChoice.None].
     */
    val toolChoice: ToolChoice = ToolChoice.Auto,
)

/** Whether a turn's tools may be called. */
enum class ToolChoice {
    /** As the AI sees fit. */
    Auto,

    /** Not at all: the tools are still offered, unchanged, but the AI must answer without them. */
    None,
}

/** A message in a conversation. */
sealed interface ChatMessage {
    /** What the person wrote, with the files and pictures they added ([Attachment]: PDFs, and pictures already cleaned and sized). */
    /**
     * What the person asked: its words, the files as they go to the AI
     * (pictures drawn again, text cut to what an AI takes), and the
     * person's own files as they added them (`originals`), which never go
     * to the AI: what a tool puts on an idea.
     */
    data class User(val text: String, val attachments: List<Attachment> = emptyList(), val originals: List<Attachment> = emptyList()) : ChatMessage {
        /**
         * The person's own files, each by the name its copy for the AI went
         * by, paired by that name ([Attachment.sentAs]), never by place: one
         * whose pair is gone has none. One kept before files went by names
         * Orbit gives them goes by its own, which its copy had then.
         */
        val added: List<AddedFile> get() = originals.map { own -> AddedFile(own.sentAs ?: own.name, own) }

        /** The person's own file `copy` went to the AI for, by the name they pair by: null when it isn't kept. */
        fun ownOf(copy: Attachment): Attachment? = originals.firstOrNull { it.sentAs == copy.name }
    }

    /**
     * An answer: its text and the tools it called, and [kept], the
     * maker's own record of it, which goes back to that maker exactly as
     * it came, with its reasoning; to another maker, only the text and
     * the calls go, as text.
     */
    data class Assistant(
        val text: String,
        val toolCalls: List<ToolCall> = emptyList(),
        val kept: Kept? = null,

        /** The web pages the answer drew on, which the makers ask to be shown with it. */
        val citations: List<Citation> = emptyList(),

        /** Google's Search Suggestions, as HTML and CSS, which its terms say must be shown with an answer its search grounded. */
        val searchSuggestions: String? = null,
    ) : ChatMessage

    /** What the tools the previous answer called gave back, one for each call, in its order. */
    data class ToolResults(val results: List<ToolResult>) : ChatMessage
}

/** The makers whose own APIs take an answer's record from another of their models, dropping what that model can't read themselves. */
private val ACROSS_MODELS = setOf("anthropic", "openai")

/**
 * An answer as its maker gave it: `raw` is in that maker's own shape
 * (Claude's content blocks, the Responses API's output items, a Chat
 * Completions message, Gemini's content), reasoning and signatures
 * included. It goes back only to the same maker, at the same address; and
 * for the same model, but to Anthropic and OpenAI, which ask that it go
 * back across their models (Claude's thinking blocks a model can't read are
 * dropped by the API, unbilled; OpenAI drops another model's reasoning
 * itself). Anywhere else it's dropped, and the answer goes as text.
 */
data class Kept(val makerId: String, val baseUrl: String, val raw: JsonElement, val model: String = "") {
    fun isFor(connection: Connection, model: String): Boolean =
        connection.makerId == makerId && connection.baseUrl == baseUrl && (model == this.model || makerId in ACROSS_MODELS)
}

/** A web page an answer drew on. */
data class Citation(val url: String, val title: String?)

/** A tool the AI called: `input` is null when its arguments weren't a JSON object, which the loop answers with an error. */
data class ToolCall(val id: String, val name: String, val input: JsonObject?, val arguments: String)

/** What a call gave back: text, and pictures or documents to show the AI. */
data class ToolResult(
    val callId: String,
    val name: String,
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val isError: Boolean = false,
)

/** How an answer ended. */
enum class StopReason {
    /** It answered. */
    Done,

    /** It called tools: run them and send their results. */
    ToolCalls,

    /** It ran out of room ([TurnRequest.maxOutputTokens]). */
    MaxTokens,

    /** The maker declined to answer (a refusal, or its safety filter): drop the partial answer. */
    Refused,

    /** Claude paused a long server-side search: send the conversation again, with this answer and no new message. */
    Paused,

    /** The conversation no longer fits the model. */
    ContextFull,
}

/**
 * The tokens a turn used, as the maker counts them; `estimated` when some
 * of them are Orbit's estimate instead, for a request stopped before its
 * maker said what it used ([estimatedUsage]): the turn's line says "about",
 * and so does anything that adds turns' tokens together.
 */
data class Usage(val input: Long = 0, val output: Long = 0, val cachedInput: Long = 0, val reasoning: Long = 0, val estimated: Boolean = false)

/** What streams back as the AI answers. */
sealed interface TurnEvent {
    /** More of the answer's text. */
    data class Text(val text: String) : TurnEvent

    /**
     * More of its thinking: a summary written for people, as Claude, OpenAI
     * and Gemini give one (`summary`), or else the model's raw reasoning, as
     * Chat Completions makers send it (DeepSeek's and Kimi's
     * `reasoning_content`, Mistral's thinking), which reads like notes to
     * itself and is never shown: the panel says only that it's thinking, and
     * for how long.
     */
    data class Thinking(val text: String, val summary: Boolean = true) : TurnEvent

    /** A tool call has begun: its arguments are still coming. */
    data class ToolCallStarted(val id: String, val name: String) : TurnEvent

    /** A tool call is complete, ready to run once the answer has ended. */
    data class ToolCallReady(val call: ToolCall) : TurnEvent

    /** The maker searched the web itself: a step in the conversation ([StepKind.SearchedWeb]). */
    data class SearchedWeb(val query: String?) : TurnEvent

    /**
     * What the request takes, as its maker counted it before the answer
     * came (Claude's `message_start`: all of its input, the cache's
     * included): a request stopped before its end counts this, and
     * estimates only what came back ([estimatedUsage]).
     */
    data class Counted(val usage: Usage) : TurnEvent

    /** The answer ended: `message` goes into the conversation as it is (unless it was [StopReason.Refused]). */
    data class Finished(val message: ChatMessage.Assistant, val stop: StopReason, val usage: Usage?) : TurnEvent

    /** It failed: `partial` is what came before, which isn't kept in the conversation as an answer. */
    data class Failed(val error: AssistantError, val partial: ChatMessage.Assistant?) : TurnEvent
}

/** One of the four API families' clients: every call takes the key, which it puts only in its request's headers. */
interface MakerClient {
    /** The models `key` can use at `connection`'s address: a key's check. Fails with an [AssistantFailure]. */
    suspend fun models(connection: Connection, key: Secret): List<ModelChoice>

    /** Asks for an answer, as it streams: the flow ends with [TurnEvent.Finished] or [TurnEvent.Failed], and stopping it closes the connection. */
    fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent>
}

/** A model a key can use, with what it reads besides text, where the maker says (null where it doesn't). */
data class ModelChoice(
    val id: String,
    val name: String,
    val pictures: Boolean? = null,
    val pdfs: Boolean? = null,
    val webSearch: Boolean? = null,

    /** Whether it takes Claude's adaptive thinking, which can be asked to show a summary (`capabilities.thinking.types.adaptive`). */
    val adaptiveThinking: Boolean? = null,

    /** When its maker made it, in seconds since 1970, where the maker says: "more models" lists the newest first. */
    val created: Long? = null,
) {
    /** What a connection keeps of it once it's chosen, so it goes by its maker's name and is sent what it takes: nothing when the maker said nothing of it. */
    fun listed(): ListedModel? = ListedModel(id, name.takeIf { it != id }.orEmpty(), adaptiveThinking, pictures, pdfs)
        .takeIf { it.name.isNotEmpty() || it.adaptiveThinking != null || it.pictures != null || it.pdfs != null }
}
