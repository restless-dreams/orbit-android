package com.hyuchia.orbit.assistant

/**
 * What went wrong talking to an AI, typed so the screens word it in each
 * of the app's languages. A maker's own message, where there is one, is
 * its words, cut short and with any key in it masked: never a request's
 * headers or address.
 */
sealed interface AssistantError {
    /** The connection has no key on this phone (a phone restored from a backup): "Add the key again". */
    data object KeyMissing : AssistantError

    /**
     * The key is gone: the phone's Keystore lost its own key (the screen
     * lock was removed, say), or the file isn't this connection's, or was
     * sealed for another address. "Add the key again".
     */
    data object KeyGone : AssistantError

    /** The phone's Keystore couldn't keep a key: nothing was saved. */
    data object CantKeepKey : AssistantError

    /** A connection's change, as a new address with its key, couldn't be saved: nothing changed, its old address and key stay. */
    data object CantSaveChange : AssistantError

    /** A connection's new address was saved, but its new key couldn't take the old one's place: neither is on this phone. "Add the key again". */
    data object KeyLostInMove : AssistantError

    /** Disconnecting deleted the key, but the connection couldn't be taken out of the settings: trying again finishes it. */
    data object CantDisconnect : AssistantError

    /** The connection has no model chosen (one an earlier version kept was shaped like a key, and went): "Choose a model". */
    data object NoModel : AssistantError

    /** Keys open only while the phone is unlocked: "Unlock your phone to go on". Nothing was deleted. */
    data object PhoneLocked : AssistantError

    /** The maker refused the key (401, 403, or Gemini's invalid key). */
    data class KeyRefused(val message: String?) : AssistantError

    /** An Anthropic key that spans several workspaces needs the workspace's id ([Connection.workspace]). */
    data class WorkspaceNeeded(val message: String?) : AssistantError

    /** The key's account has no credits or quota left. */
    data class OutOfCredits(val message: String?) : AssistantError

    /** Too many requests: try again after `retryAfterSeconds`, when the maker said. */
    data class RateLimited(val retryAfterSeconds: Long?) : AssistantError

    /** The maker is overloaded or briefly down, even after Orbit tried again. */
    data class Busy(val retryAfterSeconds: Long?) : AssistantError

    /** The maker has no such model, or not for this key. */
    data class ModelNotFound(val model: String) : AssistantError

    /** The maker refused the request, saying why in `message`: a request too long for the model, say. */
    data class Refused(val status: Int?, val message: String?) : AssistantError

    /** The request was too large for the maker (413): too many or too large files. */
    data object TooLarge : AssistantError

    /**
     * The conversation no longer fits the model, as its maker said in its
     * refusal ([tooLongFor]): the turn ends as a full conversation does,
     * with a new one to start, since sending it again can only fail again.
     */
    data object ContextFull : AssistantError

    /** The maker failed (a 5xx other than overloaded). */
    data class ServerError(val status: Int) : AssistantError

    /** No connection: no network, or the server can't be reached. */
    data object NoConnection : AssistantError

    /** The connection dropped or stalled in the middle of an answer. */
    data object ConnectionLost : AssistantError

    /** The server answered with something other than the API it should be: a web page, or JSON of another shape. */
    data object NotTheApi : AssistantError

    /** The server sent more at once than Orbit reads: an answer, a list of models, or a piece of a stream, far past what any maker sends. */
    data object AnswerTooLarge : AssistantError

    /** The server's certificate isn't one the phone trusts. */
    data object Untrusted : AssistantError

    /** The server answered with a redirect, which Orbit never follows: it pointed to `host`. */
    data class Redirected(val host: String?) : AssistantError

    /** The address isn't one Orbit sends keys to: it must start with `https://` and hold no name, password, query or fragment. */
    data object NotHttps : AssistantError

    /** The server lists no models (404): its models can be typed in instead. */
    data object NoModelList : AssistantError

    /** A key went with a request to an address other than its connection's: it was never sent. A bug, not the person's doing. */
    data object KeyForAnotherAddress : AssistantError

    /** What was typed in a connection's name, model or workspace looks like an API key: it belongs in the key's field, which keeps it safe. */
    data object LooksLikeAKey : AssistantError

    /** An Anthropic workspace id starts with `wrkspc_` and holds only letters and digits. */
    data object NotAWorkspace : AssistantError

    /** No AI is connected for the assistant: "Connect an AI" (Settings → Assistant). */
    data object NotConnected : AssistantError

    /** The turn's map is private, and private maps are off for the assistant (Settings → Assistant) or locked: nothing was sent. */
    data object PrivateMapsOff : AssistantError

    /** Something went wrong in Orbit itself: the turn ended, every call answered, and "Try again" goes on. */
    data object Unexpected : AssistantError
}

/**
 * What the makers say when a conversation no longer fits the model, in
 * lower case: Claude's "prompt is too long", OpenAI's code and the "maximum
 * context length" it shares with DeepSeek, OpenRouter, Mistral and most
 * servers, Grok's "maximum prompt length", Gemini's input token count past
 * its maximum, and Kimi's model token limit.
 */
private val TOO_LONG = listOf(
    "prompt is too long",
    "context_length_exceeded",
    "maximum context length",
    "maximum prompt length",
    "exceeds the maximum number of tokens allowed",
    "exceeded model token limit",
)

/** Whether `error` is a maker's refusal that says the conversation no longer fits the model ([AssistantError.ContextFull]). */
internal fun tooLongFor(error: AssistantError): Boolean {
    val message = (error as? AssistantError.Refused)?.message?.lowercase() ?: return false
    return TOO_LONG.any { it in message }
}

/** An [AssistantError] as an exception: its message is only the error's kind, so it carries nothing of the request. */
class AssistantFailure(val error: AssistantError) : Exception(error::class.simpleName)

/** The error with `key` masked in its maker's message, should the maker have quoted it. */
internal fun AssistantError.masked(key: Secret): AssistantError {
    fun mask(message: String?): String? = message?.let { MakerHttp.masked(it, key) }

    return when (this) {
        is AssistantError.KeyRefused -> copy(message = mask(message))
        is AssistantError.WorkspaceNeeded -> copy(message = mask(message))
        is AssistantError.OutOfCredits -> copy(message = mask(message))
        is AssistantError.Refused -> copy(message = mask(message))
        is AssistantError.Redirected -> copy(host = mask(host))
        else -> this
    }
}
