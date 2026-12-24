package com.hyuchia.orbit.data

import com.hyuchia.orbit.Logs
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.UUID

/** How a publication's entry's file ends: it's named for its import, or at random. */
private const val ENTRY_TYPE = ".json"

/**
 * The maps that show up together, each first filled whole in a hidden
 * folder beside the maps (`.new-…`), as [MapStore.settleAll] and
 * [MapStore.settle] fill them: one entry each in `folder`, written whole
 * before the first of them is given its name, so Orbit stopping between
 * names leaves an entry that says which are still to come, and the next
 * start gives them theirs (all of them: none is half filled by then). An
 * entry made for an import (its `key`, the import's id) stays once they're
 * all there, saying which maps that import made, so an import Orbit runs
 * again after stopping, before it kept them, takes them rather than making
 * them twice; it goes once [forget] says so, or after `kept`.
 *
 * `folder` is beside the maps' folder, never in it, so no version of
 * Orbit, before this one or since, takes an entry for a map, nor backs it
 * up, nor carries it anywhere: every release backs up only the maps'
 * folder and the settings, and lists, exports and shares only the maps'
 * own folders there. One a release before this one leaves behind changes
 * nothing for it: those releases delete the hidden folders as they start,
 * as ever.
 */
internal class Publications(private val folder: File, private val maps: File, private val clock: () -> Long) {
    /** A map still filled in hidden folder `staging` (by its name in the maps' folder), to be given `id`'s name. */
    @Serializable
    data class Staged(val staging: String, val id: String)

    /** The maps that show up together, in order, for the import `key` if any; `published` once every one has its name. */
    @Serializable
    data class Entry(val key: String? = null, val maps: List<Staged>, val published: Boolean = false, val at: Long = 0)

    /** A publication begun: its entry's file, and what it says. */
    class Begun internal constructor(internal val file: File, internal val entry: Entry)

    /**
     * Notes that `staged`, every one of them filled whole, are about to be
     * given their names, for the import `key` if any. Throws an
     * [IOException] when it can't be noted: then nothing is published.
     */
    fun begin(key: String?, staged: List<Staged>): Begun {
        val entry = Entry(key, staged, at = clock())
        val file = File(folder, (key ?: UUID.randomUUID().toString()) + ENTRY_TYPE)
        folder.mkdirs()
        writeAtomically(file, mapsJson.encodeToString(Entry.serializer(), entry))
        return Begun(file, entry)
    }

    /** Every map `begun` named has its name: what an import's entry says stays, for [published]; any other goes. */
    fun published(begun: Begun) {
        if (begun.entry.key == null) {
            drop(begun)
            return
        }

        try {
            writeAtomically(begun.file, mapsJson.encodeToString(Entry.serializer(), begun.entry.copy(published = true)))
        } catch (failed: IOException) {
            // Not kept, the import's maps are all there all the same: Orbit stopping before it keeps them makes them again.
            Logs.warn("OrbitMaps", "Which maps an import made couldn't be kept", failed)
        }
    }

    /** The maps `begun` named were taken back, none left with its name: nothing's left to give one. */
    fun drop(begun: Begun) {
        begun.file.delete()
    }

    /**
     * Gives every map an entry still names its name, where Orbit stopped
     * before it did: each whose hidden folder is still there, under the
     * name it was to have. Called as the maps are first read, before
     * anything else may change them. Returns the hidden folders still
     * named, which aren't leftovers to delete: none, unless a name was
     * taken or couldn't be given, when they wait for the next start.
     */
    fun finish(): Set<String> {
        val waiting = mutableSetOf<String>()

        for (file in entries()) {
            val entry = read(file) ?: continue

            if (entry.published) {
                continue
            }

            val left = entry.maps.filterNot { staged ->
                val staging = File(maps, staged.staging)
                val named = File(maps, staged.id)
                !staging.isDirectory || (!named.exists() && staging.renameTo(named))
            }

            if (left.isEmpty()) {
                if (entry.key == null) {
                    file.delete()
                } else {
                    runCatching { writeAtomically(file, mapsJson.encodeToString(Entry.serializer(), entry.copy(published = true))) }
                }
            } else {
                Logs.warn("OrbitMaps", "Maps that were to show up together couldn't all be given their names")
                left.mapTo(waiting) { it.staging }
            }
        }

        return waiting
    }

    /** The maps the import `key` made, in order, once all of them were there; null when no entry says so. */
    fun published(key: String): List<String>? =
        File(folder, key + ENTRY_TYPE).takeIf { it.isFile }?.let(::read)?.takeIf { it.published && it.key == key }?.maps?.map { it.id }

    /** The import `key` keeps what it made itself now, or is gone: its entry goes. */
    fun forget(key: String) {
        File(folder, key + ENTRY_TYPE).delete()
    }

    /** Entries of publications done for longer than `kept`, which no import Orbit runs again asks about anymore, go. */
    fun forgetDone(kept: Long) {
        val before = clock() - kept

        for (file in entries()) {
            val entry = read(file)

            if (entry == null || (entry.published && entry.at < before)) {
                file.delete()
            }
        }
    }

    private fun entries(): List<File> = folder.listFiles { file -> file.isFile && file.name.endsWith(ENTRY_TYPE) }.orEmpty().sortedBy { it.name }

    /** An entry as its file keeps it; null for one that can't be read, damaged, whose maps' hidden folders go as leftovers do. */
    private fun read(file: File): Entry? = try {
        mapsJson.decodeFromString(Entry.serializer(), file.readText())
    } catch (unreadable: Exception) {
        null
    }
}
