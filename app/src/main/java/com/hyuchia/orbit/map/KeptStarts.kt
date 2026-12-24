package com.hyuchia.orbit.map

import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.data.writeAtomically
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** The ending of a kept question's file. */
private const val QUESTION_ENDING = ".txt"

/** The ending of the file beside it with its map's revision as New map made it. */
private const val MADE_ENDING = ".made"

/** A question New map kept for a map's panel to ask: its words, and the map's revision as New map made it, when that was known. */
class KeptStart(val text: String, val made: Revision?)

/**
 * New map's questions for the assistant, each kept on this device beside
 * the conversations (in `folder`, which nothing that leaves the device
 * takes) from the moment its map is made until its panel asks it: one that
 * never was, as when Orbit stopped right after the map was made, is offered
 * again in the map's field. One goes with its map, once that's deleted for
 * good ([forget]). A map's id names its file by its hash, so any id is a safe
 * file name; the file holds the id on its first line, then the question.
 * The map's revision as New map made it is in a file of its own beside it
 * (`.made`), the id first too, so a version before this one reads the
 * question as it always did, and lists the map once.
 */
class KeptStarts(private val folder: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
    /** Keeps `text`, the question for new map `mapId`, which New map made at revision `made`. */
    suspend fun keep(mapId: String, text: String, made: Revision? = null) = withContext(io) {
        folder.mkdirs()
        writeAtomically(fileOf(mapId), "$mapId\n$text".toByteArray(Charsets.UTF_8))

        if (made == null) {
            fileOf(mapId, MADE_ENDING).delete()
        } else {
            writeAtomically(fileOf(mapId, MADE_ENDING), "$mapId\n${made.hash}".toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * The question kept for map `mapId`, null when none is: it stays kept
     * until it's asked and kept with its conversation, so Orbit stopping
     * before then, or a question that couldn't go, loses nothing ([forget]).
     */
    suspend fun read(mapId: String): KeptStart? = withContext(io) {
        val file = fileOf(mapId)
        val made = fileOf(mapId, MADE_ENDING)
        val text = file.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }?.substringAfter('\n')
        val revision = made.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }?.substringAfter('\n', "")?.trim()?.takeIf { it.isNotEmpty() }
        text?.let { KeptStart(it, revision?.let(::Revision)) }
    }

    /** Lets the questions of maps `mapIds` go: asked and kept with their conversations, or their maps deleted for good. */
    suspend fun forget(vararg mapIds: String) {
        forget(mapIds.toSet())
    }

    suspend fun forget(mapIds: Set<String>) {
        withContext(io) {
            mapIds.forEach { id ->
                fileOf(id).delete()
                fileOf(id, MADE_ENDING).delete()
            }
        }
    }

    /** The maps that have a question kept, for those deleted while Orbit was away to be let go. */
    suspend fun mapIds(): Set<String> = withContext(io) {
        folder.listFiles { file -> file.isFile }.orEmpty().mapNotNull { file -> runCatching { file.useLines { it.firstOrNull() } }.getOrNull()?.takeIf { it.isNotBlank() } }.toSet()
    }

    private fun fileOf(mapId: String, ending: String = QUESTION_ENDING): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(mapId.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(folder, hash.take(32) + ending)
    }
}
