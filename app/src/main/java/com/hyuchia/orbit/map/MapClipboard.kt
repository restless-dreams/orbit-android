package com.hyuchia.orbit.map

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.text.Html
import com.hyuchia.orbit.Logs

/** What the clipboard holds that a map can take, as far as its description says. */
enum class Pasteable { Ideas, Picture }

/** What was copied, read when someone pastes it. */
sealed interface Clip {
    data class Picture(val uri: Uri) : Clip

    /** Text to paste as ideas. `sourceMap` is the map an idea copied in Orbit came from, whose pictures its text points to. */
    data class Ideas(val text: String, val sourceMap: String?) : Clip
}

/** The clipboard as a map's screen uses it ([MapClipboard]): a test's map has one of its own. */
interface IdeasClipboard {
    val resolver: ContentResolver

    /** What pasting would add, or null when there's nothing a map can take. */
    fun pasteable(): Pasteable?

    /** What was copied, for pasting it now. */
    fun read(): Clip?

    /** Copies an idea, from map `mapId`: false when it's too much for the clipboard to hold. */
    fun copy(label: String, text: String, markdown: String, mapId: String, sensitive: Boolean): Boolean
}

/**
 * The clipboard, for copying ideas and pasting text and pictures onto maps.
 *
 * Android tells people when an app reads what they copied, so Orbit only
 * reads it when they paste; to decide whether to offer pasting, it looks at
 * the clip's description, which Android doesn't count as reading it.
 * Ideas copied in Orbit carry their orbit-md and their map in the clip's
 * item, beside the plain outline other apps paste: pasted in Orbit they
 * come back whole. Not in the description, which any app on screen could
 * read without Android saying so.
 */
class MapClipboard(context: Context) : IdeasClipboard {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    override val resolver: ContentResolver = context.contentResolver

    /** What pasting would add, or null when there's nothing a map can take. */
    override fun pasteable(): Pasteable? {
        val description = manager?.primaryClipDescription ?: return null
        val types = (0 until description.mimeTypeCount).map { description.getMimeType(it) }

        return when {
            types.any { it.startsWith("image/") } -> Pasteable.Picture
            types.any { it.startsWith("text/") } -> Pasteable.Ideas
            else -> null
        }
    }

    /** What was copied, for pasting it now. */
    override fun read(): Clip? {
        val clip = manager?.primaryClip ?: return null

        if (clip.itemCount == 0) {
            return null
        }

        val item = clip.getItemAt(0)
        val uri = item.uri

        if (uri != null && isPicture(uri, clip.description)) {
            return Clip.Picture(uri)
        }

        val copied = try {
            // Orbit 0.2.0 put them in the description's extras.
            val extras = item.intent?.extras ?: clip.description.extras?.let(::Bundle)
            extras?.getString(EXTRA_MARKDOWN)?.let { markdown -> Clip.Ideas(markdown, extras.getString(EXTRA_MAP)) }
        } catch (unreadable: RuntimeException) {
            // Another app's clip can carry anything in its item: what Orbit can't read there, it leaves.
            null
        }

        if (copied != null) {
            return copied
        }

        // Text as text: a file's address, or what a file holds, isn't an idea.
        val text = item.text?.toString() ?: item.htmlText?.let { html -> Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString() }
        return text?.takeIf { it.isNotBlank() }?.let { Clip.Ideas(it, sourceMap = null) }
    }

    private fun isPicture(uri: Uri, description: ClipDescription): Boolean {
        // Another app's provider answers for its clip's type: one that refuses, or breaks, leaves the clip's own description to say.
        val type = try {
            resolver.getType(uri)
        } catch (unanswered: RuntimeException) {
            null
        }

        // Any of the types the clip says it has, as offering to paste looks at them all: a picture may come after its text, or
        // a clip may say none.
        return type?.startsWith("image/") ?: description.hasMimeType("image/*")
    }

    /**
     * Copies an idea: `text`, an outline other apps paste, and `markdown`,
     * the idea as Orbit pastes it, from map `mapId`. A `sensitive` one, from
     * a private map, is marked so: Android doesn't show it as it's copied,
     * and keyboards keep it out of their clipboard history. False when it's
     * too much for the clipboard to hold.
     */
    override fun copy(label: String, text: String, markdown: String, mapId: String, sensitive: Boolean): Boolean {
        val orbit = Intent().putExtra(EXTRA_MARKDOWN, markdown).putExtra(EXTRA_MAP, mapId)
        val clip = ClipData(label, arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN), ClipData.Item(text, orbit, null))
        return put(clip, sensitive, markdown.length + text.length)
    }

    /** Copies `text` as it is, such as a whole map in a format, marked `sensitive` as [copy] marks it. False when it's too much. */
    fun copyText(label: String, text: String, sensitive: Boolean): Boolean = put(ClipData.newPlainText(label, text), sensitive, text.length)

    private fun put(clip: ClipData, sensitive: Boolean, characters: Int): Boolean {
        val manager = manager ?: return false

        if (sensitive) {
            clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        }

        return try {
            manager.setPrimaryClip(clip)
            true
        } catch (tooBig: RuntimeException) {
            // The clipboard crosses processes: a clip past its transaction's size doesn't get there.
            Logs.warn("MapClipboard", "Couldn't copy $characters characters", tooBig)
            false
        }
    }

    private companion object {
        const val EXTRA_MARKDOWN = "com.hyuchia.orbit.markdown"
        const val EXTRA_MAP = "com.hyuchia.orbit.map"

        /** `ClipDescription.EXTRA_IS_SENSITIVE`, which Android 13 and later read; earlier ones leave it. */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
