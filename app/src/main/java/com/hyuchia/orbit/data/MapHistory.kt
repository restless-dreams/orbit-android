package com.hyuchia.orbit.data

import com.hyuchia.orbit.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Earlier versions of a map: in `history/<map>/` (and in a map's own folder before layout 2, see [StorageLayout]). */
const val HISTORY_DIRECTORY = "history"

/** A version kept as the file came in from elsewhere, before Orbit wrote it: `<time>.original.md`. */
internal const val ORIGINAL_SUFFIX = ".original.md"

/**
 * Why each version in a map's history was kept, by its file's name, beside
 * the versions (see [VersionReason]). Every release lists only the versions'
 * own files (`VERSION_NAME`) and thins out only those, so older ones never
 * see it, and leave it be.
 */
internal const val REASONS_FILE = "reasons.json"

/** A version's file name in a history: its time, and whether it's an original. */
internal val VERSION_NAME = Regex("""(\d+)(\.original)?\.md""")

/**
 * Each map's history: its earlier versions in `history/<map>/`, kept as it
 * changes and thinned out as they age, with why each was kept, and the
 * files maps came in as, kept as they came.
 */
internal class MapHistory(store: MapStore) : MapPart(store) {
    /**
     * The map's earlier versions, the newest first, with why each was kept
     * where that's known. Listed from the files' names, without reading them,
     * so a long history lists at once: what each holds is read when it's
     * shown ([readVersion]), and one that can't be read says so then.
     */
    suspend fun versions(id: String): List<MapVersion> = withContext(Dispatchers.IO) {
        val reasons = reasons(id)

        versionFiles(id).sortedByDescending { it.first }.map { (time, file) ->
            MapVersion(time, original = file.name.endsWith(ORIGINAL_SUFFIX), reason = reasons[file.name])
        }
    }

    /** The map's text as it was at `time`, if that version is still kept and can be read. */
    suspend fun readVersion(id: String, time: Long): String? = withContext(Dispatchers.IO) {
        val file = versionFiles(id).firstOrNull { it.first == time }?.second ?: return@withContext null

        try {
            file.readTextSafely()
        } catch (unreadable: IOException) {
            null
        }
    }

    /**
     * Keeps `text` in the map's history without making it the map: a version
     * no write took (one made before the map changed elsewhere), so it's
     * never lost. False when it isn't kept: the map isn't here, its storage
     * is only a newer Orbit's to change, or it's full or gone, which the log
     * says. Whoever has the text then still holds its only copy.
     */
    suspend fun keepAside(id: String, text: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            mayWrite && File(folder(id), MAP_FILE).isFile && keepAsideLocked(id, text)
        }
    }

    /**
     * Keeps the map as it is now in its history, as an earlier version (the
     * one kept at `restoring`) is about to replace it. Storage that's full or
     * gone leaves it out, which the log says: the screen's undo still has it.
     */
    suspend fun keepCurrentVersion(id: String, restoring: Long? = null): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                File(folder(id), MAP_FILE).takeIf { it.isFile && mayWrite }?.let { keepVersionText(id, it.readTextSafely(), reason = VersionReason.Restoring(restoring)) }
            } catch (failed: IOException) {
                Logs.warn("MapRepository", "Couldn't keep the map before a version replaced it", failed)
            }

            Unit
        }
    }

    /**
     * Keeps `text` set aside, as the newest version of the history in the
     * folder `history`, one of its own: a map's in the trash. It's named by
     * the clock, after any version there, and not thinned out.
     */
    fun keepAsideIn(history: File, text: String) {
        val now = freeTime(history.list().orEmpty().mapNotNull { VERSION_NAME.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }.toSet())
        writeAtomically(File(history, "$now.md"), text)
        recordReason(history, "$now.md", VersionReason.Aside)
    }

    /** Keeps `text` in the map's history, set aside; false when storage that's full or gone left it out, which the log says. */
    fun keepAsideLocked(id: String, text: String): Boolean = try {
        keepVersionText(id, text, reason = VersionReason.Aside)
        true
    } catch (failed: IOException) {
        Logs.warn("MapRepository", "Couldn't keep a text set aside", failed)
        false
    }

    /** The map's kept versions, with when each was the map: files with a version's name, and nothing else that happens to have one. */
    fun versionFiles(id: String): List<Pair<Long, File>> = versionFilesOrNull(id).orEmpty()

    /**
     * The map's kept versions, as [versionFiles] lists them, or null when its
     * history may be there but can't be listed now: what its versions point
     * at isn't known then, so nothing is deleted by it. Only a history that's
     * surely not there has none.
     */
    fun versionFilesOrNull(id: String): List<Pair<Long, File>>? {
        val history = File(historyDirectory, id)
        val files = history.listFiles() ?: return if (Files.notExists(history.toPath())) emptyList() else null

        return files.mapNotNull { file ->
            VERSION_NAME.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { file.isFile }?.let { it to file }
        }
    }

    /** When each kept version was the map, originals left out: they're never thinned, and don't count as checkpoints. */
    fun versionTimes(id: String): List<Long> =
        versionFiles(id).filterNot { it.second.name.endsWith(ORIGINAL_SUFFIX) }.map { it.first }

    /**
     * Keeps `text` in the map's history for `reason`, unless it's `unless`
     * (the text about to replace it) or the same as the latest version, one
     * that can't be read counting as another text; then thins the history
     * out as it ages (see [versionsToKeep]). The latest version being
     * `text` already, a big change's reason is its own from then on, so
     * thinning keeps it as one, and the history says why. Returns the file
     * of the version that holds `text` now, by name: the one kept, or the
     * latest; none for `unless`.
     */
    fun keepVersionText(id: String, text: String, unless: String? = null, reason: VersionReason): String? {
        val history = File(historyDirectory, id)
        val times = versionTimes(id)
        val latest = times.maxOrNull()?.let { File(history, "$it.md") }

        if (text == unless) {
            return null
        }

        // A latest version that can't be read may not be this text: this one is kept all the same, rather than lost.
        val latestText = try {
            latest?.takeIf { it.isFile }?.readTextSafely()
        } catch (unreadable: IOException) {
            null
        }

        if (latest != null && latestText == text) {
            if (isBigChange(reason)) {
                keptBeforeBigChange(history, latest.name, reason)
            }

            return latest.name
        }

        // Named by the clock, never after a version a wrong clock dated ahead of it, which would date every version after it ahead too,
        // nor at the time of any file kept, an original included: a version is known by its time.
        val now = freeTime(versionFiles(id).map { it.first }.toSet())
        writeAtomically(File(history, "$now.md"), text)
        recordReason(history, "$now.md", reason)

        // A clock that's wrong would age the versions wrongly: they wait for it to be right before any is thinned out.
        if (clockTrusted()) {
            val bigChanges = reasons(id).filterValues(::isBigChange).keys.mapNotNull { VERSION_NAME.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }.toSet()
            val kept = versionsToKeep(versionTimes(id), clock(), preferred = bigChanges)
            versionTimes(id).filterNot { it in kept }.forEach { File(history, "$it.md").delete() }
        }

        return "$now.md"
    }

    /** Keeps a file as it came in, for good: Orbit may write it its own way later. `name` is its file's, when it had one. */
    fun keepOriginal(id: String, text: String, name: String?) {
        val history = File(historyDirectory, id)
        val file = File(history, "${freeTime(versionFiles(id).map { it.first }.toSet())}$ORIGINAL_SUFFIX")
        writeAtomically(file, text)
        recordReason(history, file.name, VersionReason.CameIn(name))
    }

    /** Now, by the clock, or the first millisecond after it that none of `times` has: each version's time is its own. */
    private fun freeTime(times: Set<Long>): Long {
        var now = clock()

        while (now in times) {
            now += 1
        }

        return now
    }

    /** The entries of the history's reasons file, by version file; none when it isn't there or can't be read. */
    fun reasonEntries(history: File): JsonObject {
        val file = File(history, REASONS_FILE)

        if (!file.isFile) {
            return JsonObject(emptyMap())
        }

        val whole = runCatching { mapsJson.parseToJsonElement(file.readTextSafely()) as? JsonObject }.getOrNull()
        return whole?.get("versions") as? JsonObject ?: JsonObject(emptyMap())
    }

    /**
     * Records why the version in the file `name` was kept, with what a newer
     * Orbit wrote `beside` an earlier reason for it, as [recordReasons] does.
     */
    fun recordReason(history: File, name: String, reason: VersionReason, beside: JsonObject? = null) =
        recordReasons(history, mapOf(name to JsonObject(beside.orEmpty() + reason.toJson())))

    /**
     * Records why the versions in the files `entries` names were kept, each
     * entry as it's given, so one a newer version wrote, as a zip of every
     * map brings it, keeps what this version doesn't know. Entries for
     * versions that are gone (thinned out, here or by an older release) go
     * with them, judged by the files' times, so a newer Orbit's own versions
     * keep theirs; anything else in the file stays as it was.
     */
    fun recordReasons(history: File, entries: Map<String, JsonElement>) {
        val file = File(history, REASONS_FILE)
        val whole = runCatching { mapsJson.parseToJsonElement(file.readTextSafely()) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val times = history.list().orEmpty().map { it.substringBefore('.') }.toSet()
        val kept = reasonEntries(history).filterKeys { it.substringBefore('.') in times } + entries
        writeAtomically(file, JsonObject(whole + ("versions" to JsonObject(kept))).toString())
    }

    /**
     * Says the version in the file `name` was kept before a big change,
     * `reason`, when it was kept for another reason or none. One kept before
     * a big change keeps its own reason, and one whose reason a newer Orbit
     * wrote, which this one can't read, keeps that; whatever else a newer
     * Orbit wrote beside a reason stays.
     */
    private fun keptBeforeBigChange(history: File, name: String, reason: VersionReason) {
        val entry = reasonEntries(history)[name]
        val known = (entry as? JsonObject)?.let(VersionReason::read)

        if (entry == null || known != null && !isBigChange(known)) {
            recordReason(history, name, reason, beside = entry as? JsonObject)
        }
    }

    /** Whether a version was kept before a big change, which thinning keeps over the others of its stretch: the map as it was before it may be wanted back. */
    private fun isBigChange(reason: VersionReason): Boolean =
        reason is VersionReason.Removing || reason is VersionReason.Split || reason is VersionReason.Restoring || reason == VersionReason.Text ||
            reason is VersionReason.FromDevice || reason is VersionReason.FromFile || reason == VersionReason.FromFolder || reason == VersionReason.Assistant

    /** Why each of the map's kept versions was kept, by its file's name; none for versions from before reasons were kept. */
    private fun reasons(id: String): Map<String, VersionReason> =
        reasonEntries(File(historyDirectory, id)).mapNotNull { (name, entry) -> (entry as? JsonObject)?.let(VersionReason::read)?.let { name to it } }.toMap()
}
