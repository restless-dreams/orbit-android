package com.hyuchia.orbit.assistant

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The beginnings makers give their keys, longest first: shown before the "…" so people can tell keys apart. */
private val PREFIXES = listOf("sk-ant-api03-", "sk-ant-", "sk-or-v1-", "sk-proj-", "sk-", "xai-", "gsk_", "AIza")

/** Keys shorter than this show no last characters: four would be too much of them. */
private const val SHOWS_ENDING_FROM = 16

/** How much of a key a model's id or name may not hold: a server that lists it gives the key back. */
private const val KEY_PIECE = 16

/**
 * An API key, in memory only while a turn or a key's check needs it
 * (`AssistantKeys.use`). However it's printed, logged, interpolated or put
 * in an exception, it shows only its maker's prefix and last four
 * characters (`sk-ant-…a1b2`); [reveal] is for the header that carries it,
 * and for encrypting it. Not a data class: no generated `toString`, `copy`
 * or `componentN` can carry the text further.
 *
 * A key is held to the address it belongs to ([forAddress]): the makers'
 * client sends it nowhere else (`MakerHttp`), and one held to none goes
 * nowhere at all.
 */
class Secret private constructor(private val text: String, internal val address: HttpUrl? = null) {
    /** The key itself: only for the request header it goes in ([MakerClient]) and for encrypting it ([AssistantKeys.save]). */
    fun reveal(): String = text

    /** The key as it may be shown, once saved: `sk-…a1b2`. */
    fun shown(): String {
        val prefix = PREFIXES.firstOrNull { text.startsWith(it) && text.length > it.length + 4 }.orEmpty()
        val ending = if (text.length >= SHOWS_ENDING_FROM) text.takeLast(4) else ""
        return "$prefix…$ending"
    }

    override fun toString(): String = shown()

    /**
     * Whether `text` holds this key, or any [KEY_PIECE] characters of it in
     * a row: a model's id or name a server listed for the key it was sent,
     * which the settings mustn't keep. Keys shorter than that (a local
     * server's `no-key`) are words a model's name may well have.
     */
    internal fun heldIn(text: String): Boolean =
        this.text.length >= KEY_PIECE && (0..this.text.length - KEY_PIECE).any { start -> text.contains(this.text.substring(start, start + KEY_PIECE)) }

    /**
     * The key, held to `baseUrl` (a connection's, as [Addresses.check]
     * keeps it): requests go with it only under that scheme, host, port
     * and path. A key held already stays held where it was, so a key
     * opened for one connection can never be sent to another's server;
     * only [AssistantKeys.use] and [AssistantConnections.check] hold keys.
     */
    internal fun forAddress(baseUrl: String): Secret = if (address != null) this else Secret(text, baseUrl.toHttpUrlOrNull())

    /** Whether the key may go with a request to `url`: under its address's scheme, host, port and path. */
    internal fun goesTo(url: HttpUrl): Boolean {
        val held = address ?: return false
        val path = held.encodedPath.trimEnd('/')
        return url.scheme == held.scheme && url.host == held.host && url.port == held.port && (url.encodedPath == path || url.encodedPath.startsWith("$path/"))
    }

    override fun equals(other: Any?): Boolean = other is Secret && other.text == text

    override fun hashCode(): Int = text.hashCode()

    companion object {
        /**
         * A key as pasted: without the spaces and line breaks around it, or
         * null when what's left can't be one, as it couldn't go in a header:
         * empty, or with a space, a control character or anything outside
         * printable ASCII inside. Such a key is refused here, before an HTTP
         * library's own check could quote it in an exception's message.
         */
        fun of(pasted: String): Secret? {
            val key = pasted.trim()

            if (key.isEmpty() || key.any { it.code !in 0x21..0x7E }) {
                return null
            }

            return Secret(key)
        }
    }
}
