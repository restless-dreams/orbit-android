package com.hyuchia.orbit

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest

/**
 * Whether the intent a screen is made with is one it hasn't handled yet: each intent Orbit is handed is handled
 * once. Android makes a screen again with the intent it first started with, after a new language or once it stopped
 * Orbit's process and the screen comes back from Recents, and that intent was handled then: it isn't again. A screen
 * made with saved state and an intent other than the one that state says was handled has a new one, which is.
 *
 * The saved state keeps the intent's identity ([identity]), a hash: nothing an intent carries, a map's id or this
 * install's mark among them, is kept there as it is.
 *
 * Two intents with the same contents have the same identity: a second one exactly like the one a screen started
 * with, handed to a screen made with that screen's saved state, counts as handled. Android hands Orbit's main
 * screen, `singleTask`, every intent after its first through `onNewIntent`, even once it's made again in a new
 * process, so that doesn't happen there; a screen that's handed new intents through `onCreate` needs an identity of
 * each delivery of its own.
 */
internal object DeliveredIntents {
    private const val HANDLED = "com.hyuchia.orbit.handled-intent"

    /** Whether `intent` is new to a screen made with `saved`: always without saved state, or saved state that says nothing of it. */
    fun isNew(intent: Intent?, saved: Bundle?): Boolean {
        val handled = saved?.getString(HANDLED) ?: return true
        val identity = identity(intent) ?: return true
        return identity != handled
    }

    /** Keeps in `state` that the screen handled `intent`, the one it was made with. */
    fun handled(intent: Intent?, state: Bundle) {
        identity(intent)?.let { state.putString(HANDLED, it) }
    }

    /**
     * What tells `intent` apart from any other: its action, data, type, component, identifier, categories and extras,
     * hashed. Not its flags, which Android changes as it hands the same intent again (from Recents, say). An extra that
     * can't be read, of a class Orbit doesn't have, counts by its name; null when the extras can't be read at all, so
     * the intent counts as never handled rather than stopping Orbit.
     */
    fun identity(intent: Intent?): String? {
        intent ?: return null

        val described = try {
            buildString {
                append("action=").append(intent.action)
                append(";data=").append(intent.dataString)
                append(";type=").append(intent.type)
                append(";component=").append(intent.component?.flattenToShortString())
                append(";package=").append(intent.`package`)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    append(";identifier=").append(intent.identifier)
                }

                append(";categories=").append(intent.categories?.sorted())
                append(";extras=").append(intent.extras?.let(::describe))
            }
        } catch (unreadable: RuntimeException) {
            // Extras another app wrote that can't be read at all: BadParcelableException, or what its class threw.
            return null
        }

        val hash = MessageDigest.getInstance("SHA-256").digest(described.toByteArray())
        return hash.joinToString("") { "%02x".format(it) }
    }

    /** A bundle's keys and values, in the keys' order. */
    private fun describe(bundle: Bundle): String = bundle.keySet().sorted().joinToString(",", "{", "}") { key ->
        val value = try {
            @Suppress("DEPRECATION")
            describe(bundle.get(key))
        } catch (unreadable: RuntimeException) {
            "?"
        }

        "$key=$value"
    }

    /**
     * A value as it reads in any process: objects whose own words would differ from one to the next, as most
     * Parcelables' do, by their class alone.
     */
    private fun describe(value: Any?): String = when (value) {
        null -> "null"
        is CharSequence -> "\"$value\""
        is Number, is Boolean, is Char -> "${value::class.java.simpleName}:$value"
        is Uri -> "uri:$value"
        is Bundle -> describe(value)
        is Intent -> "intent:${identity(value)}"
        is IntArray -> value.contentToString()
        is LongArray -> value.contentToString()
        is ByteArray -> value.contentToString()
        is ShortArray -> value.contentToString()
        is FloatArray -> value.contentToString()
        is DoubleArray -> value.contentToString()
        is BooleanArray -> value.contentToString()
        is CharArray -> value.contentToString()
        is Array<*> -> value.joinToString(",", "[", "]") { describe(it) }
        is Iterable<*> -> value.joinToString(",", "[", "]") { describe(it) }
        else -> value::class.java.name
    }
}
