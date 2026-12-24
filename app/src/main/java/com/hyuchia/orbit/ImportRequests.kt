package com.hyuchia.orbit

import android.net.Uri
import androidx.core.net.toUri
import com.hyuchia.orbit.data.DroppedClipItem
import com.hyuchia.orbit.data.ImportResult
import com.hyuchia.orbit.data.writeAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException

/**
 * Imports other apps asked of Orbit, and those started from Open a file or
 * a drop on the list of maps, each kept on disk, in Orbit's own files, from
 * before it starts until what it brought has been said, so a screen Android
 * brings back after stopping Orbit midway knows what it was waiting for:
 * it's imported again, or what it brought is shown, never both
 * ([Intake.resumeImports]), and a message about it that was on screen
 * comes back. The files are read again with the permission the screen
 * Android brings back still holds; a new screen, whose task was closed,
 * holds none, and lets them go. Nothing here goes into backups.
 *
 * Fields are only added, each with a default meaning what records without
 * it mean, and what a newer version wrote in a record stays as this one
 * writes it; earlier versions read none of the fields after `made`, and
 * forget a done record that made no map.
 */
class ImportRequests(private val folder: File) {
    /** An import, by its id: what it was asked to read, and once it's done, the map it made and what it came to. */
    @Serializable
    data class Request(
        /** What it reads: [FILE], [TEXT], [FILES] or [DROP], or [SAID] for something to say alone. */
        val kind: String,

        val addresses: List<String> = emptyList(),
        val text: String? = null,
        val subject: String? = null,

        /** It's done: what it brought was said, or waits for a screen to say it. */
        val done: Boolean = false,

        /** The map it made, which opens. */
        val map: String? = null,

        /** The maps it made so far, in order, each as soon as it was there: run again, it makes only the rest. */
        val made: List<String> = emptyList(),

        /** What it came to, once it's done ([Outcome]): said again by a screen Android brings back. */
        val outcome: Outcome? = null,

        /** A screen took what it came to, its map opened: one Android brings back says only what's left to say. */
        val shown: Boolean = false,

        /** For [DROP], what was let go, item by item. */
        val items: List<DroppedClipItem> = emptyList(),

        /** For [DROP], the type the drag said all of its items are, when it said one. */
        val type: String? = null,

        /** For [DROP], the maps each of its files made, by the file's place among them. */
        val madeFor: Map<String, List<String>> = emptyMap(),
    ) {
        val uris: List<Uri> get() = addresses.map { it.toUri() }
    }

    /**
     * What an import came to, as [ImportResult] says it, kept so it can be
     * said again: a map with its notes, maps from a zip or a workbook, or why
     * it failed. Another version of a map here is kept as a question instead
     * ([com.hyuchia.orbit.data.WaitingArrivals]).
     */
    @Serializable
    data class Outcome(
        /** [IMPORTED], [MANY] or [FAILED]; one this version doesn't know says nothing. */
        val kind: String,

        val map: String? = null,
        val title: String? = null,
        val notes: List<String> = emptyList(),
        val added: Int = 0,
        val alreadyHere: Int = 0,
        val privateAlreadyHere: Int = 0,
        val filledIn: Int = 0,
        val privateFilledIn: Int = 0,
        val pastRoom: Int = 0,
        val privatePastRoom: Int = 0,
        val stopped: String? = null,
        val reason: String? = null,
    ) {
        /** What it says, or null for a kind this version doesn't know. */
        fun result(): ImportResult? = when (kind) {
            IMPORTED -> map?.let { ImportResult.Imported(it, title.orEmpty(), notes) }
            MANY -> ImportResult.ImportedMany(added, alreadyHere, notes, privateAlreadyHere, filledIn, privateFilledIn, pastRoom, privatePastRoom, stopped)
            FAILED -> ImportResult.Failed(reason.orEmpty())
            else -> null
        }

        companion object {
            const val IMPORTED = "imported"
            const val MANY = "many"
            const val FAILED = "failed"

            /** What `result` came to, to keep: null for questions alone, which are kept as questions. */
            fun of(result: ImportResult): Outcome? = when (result) {
                is ImportResult.Imported -> Outcome(IMPORTED, map = result.id, title = result.title, notes = result.notes)
                is ImportResult.ImportedMany -> Outcome(
                    MANY,
                    notes = result.notes,
                    added = result.added,
                    alreadyHere = result.alreadyHere,
                    privateAlreadyHere = result.privateAlreadyHere,
                    filledIn = result.filledIn,
                    privateFilledIn = result.privateFilledIn,
                    pastRoom = result.pastRoom,
                    privatePastRoom = result.privatePastRoom,
                    stopped = result.stopped,
                )
                is ImportResult.Failed -> Outcome(FAILED, reason = result.reason)
                is ImportResult.AlreadyHere -> null
                is ImportResult.SeveralFiles -> result.summary?.let(::of)
            }
        }
    }

    /** Keeps `request`, import `id`, before it starts; false when it can't be kept, as on a full storage: it's imported all the same. */
    fun start(id: String, request: Request): Boolean = write(id, request)

    /** Import `id` made `maps`, which it keeps, so run again it doesn't make them again: a workbook's sheets, all at once. */
    @Synchronized
    fun made(id: String, maps: List<String>) {
        read(id)?.let { write(id, it.copy(made = it.made + maps)) }
    }

    /** The `index`th file of drop `id` made `maps` ([made] for each of its files). */
    @Synchronized
    fun madeFor(id: String, index: Int, maps: List<String>) {
        read(id)?.let { write(id, it.copy(madeFor = it.madeFor + (index.toString() to it.madeFor[index.toString()].orEmpty() + maps))) }
    }

    /** A map import `id` made went to the trash after all: run again, it isn't counted as made. */
    @Synchronized
    fun unmade(id: String, map: String) {
        read(id)?.let { write(id, it.copy(made = it.made - map)) }
    }

    /** Import `id` is done, and made `map`, if it made one, coming to `outcome`. */
    @Synchronized
    fun finish(id: String, map: String?, outcome: Outcome? = null) {
        read(id)?.let { write(id, it.copy(done = true, map = map, outcome = outcome)) }
    }

    /** A screen took what import `id` came to: one Android brings back doesn't open its map again. */
    @Synchronized
    fun shown(id: String) {
        read(id)?.takeUnless { it.shown }?.let { write(id, it.copy(shown = true)) }
    }

    /** Import `id` as it's kept, or null once it isn't. */
    fun read(id: String): Request? {
        val file = fileOf(id) ?: return null

        return try {
            JSON.decodeFromString(Request.serializer(), file.readText())
        } catch (unreadable: IOException) {
            null
        } catch (unreadable: SerializationException) {
            null
        } catch (unreadable: IllegalArgumentException) {
            null
        }
    }

    /** A screen took what import `id` brought: nothing will ask for it again. */
    fun forget(id: String) {
        fileOf(id)?.delete()
    }

    /** Lets go of every import but those `kept` lists: no screen will ask for them again. */
    fun forgetAllBut(kept: Set<String>) {
        folder.listFiles { file -> file.name.endsWith(SUFFIX) && file.name.removeSuffix(SUFFIX) !in kept }.orEmpty().forEach { it.delete() }
    }

    /** Writes `request` as import `id`, keeping what a newer version wrote in its record that this one doesn't know. */
    private fun write(id: String, request: Request): Boolean = try {
        folder.mkdirs()
        val file = File(folder, id + SUFFIX)
        val before = fileOf(id)?.let { runCatching { JSON.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }.orEmpty()
        val now = JSON.encodeToJsonElement(Request.serializer(), request).jsonObject
        writeAtomically(file, JSON.encodeToString(JsonObject.serializer(), JsonObject(before + now)))
        true
    } catch (failed: IOException) {
        Logs.warn("ImportRequests", "Couldn't keep an import", failed)
        false
    }

    private fun fileOf(id: String): File? = File(folder, id + SUFFIX).takeIf { id.isNotEmpty() && '/' !in id && !id.startsWith(".") && it.isFile }

    companion object {
        /** A file opened with Orbit, or shared to it on its own, or chosen with Open a file. */
        const val FILE = "file"

        /** Text shared to Orbit, with its subject, for a new map. */
        const val TEXT = "text"

        /** Files shared to Orbit for a new map, while no map was open to take them. */
        const val FILES = "files"

        /** Map files and text let go on the list of maps ([items]). */
        const val DROP = "drop"

        /** Nothing to read: only what it came to, to say ([outcome]). */
        const val SAID = "said"

        private const val SUFFIX = ".json"

        // Defaults are written too: a field put back to its default goes over what the record had (see write).
        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
