package com.hyuchia.orbit

import android.content.ContentResolver
import android.net.Uri
import androidx.core.net.toUri
import com.hyuchia.orbit.data.MEDIA_FILE_LIMIT
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.fromProvider
import com.hyuchia.orbit.data.nameAndSize
import com.hyuchia.orbit.data.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/** How long a share waits for its map to take it: a week, then it goes, with the copies of its files. */
internal const val SHARE_LIFETIME_MILLISECONDS = 7L * 24 * 60 * 60 * 1000

/** Room a copy of a shared file leaves free on the storage. */
private const val SHARE_ROOM_LEFT_FREE = 64L * 1024 * 1024

/**
 * Files shared to Orbit for map `mapId`, open as they came, or `text`
 * shared to an idea with no file: they join its idea in focus, the files
 * among its files, the text as ideas under it. Each share is one of its own
 * (`id`), even two alike, says when it came (`at`), and how many times its
 * map's page stopped as it was added (`tries`).
 */
data class SharedFiles(
    val mapId: String,
    val uris: List<Uri>,
    val text: String? = null,
    val id: String = UUID.randomUUID().toString(),
    val at: Long = System.currentTimeMillis(),
    val tries: Int = 0,
)

/**
 * Files and text shared to Orbit for maps that are open ([SharedFiles]),
 * each waiting until its map's screen has the map ready and unlocked to
 * take it, however soon it came: before the screen began to listen, as
 * Android brings Orbit back with a share, while the map's page is still
 * loading, or while it's locked. Each is taken by one screen at a time.
 *
 * With `records`, each is kept on disk from the moment it's offered until
 * the map's file holds it ([settled]), so one Android stopped Orbit before
 * is taken by the map's next screen, even one opened later, in a new run of
 * Orbit, or unlocked days later; one its screen let go of untaken waits
 * for the next ([release]). One a week old goes, and so does one whose map
 * went ([start]). As Orbit goes to the background, the files of each still
 * waiting are copied beside its record ([keepFiles]): another app lends
 * its files only as long as the screen it shared them to is there.
 */
class PendingShares(
    private val records: ShareRecords? = null,
    private val scope: CoroutineScope? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val pending = MutableStateFlow<List<SharedFiles>>(emptyList())
    private val offered = MutableStateFlow(0L)

    /** Shares a screen took and its map's file doesn't hold yet, by id. */
    private val taken = mutableMapOf<String, SharedFiles>()

    /** The records' work, one step at a time, in the order asked: a share is never forgotten before it's kept. */
    private val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Copying shares' files, which can take a while, one at a time, beside the records' work: a share offered meanwhile is kept at once. */
    private val copying = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope?.launch(Dispatchers.IO) { run(work) }
        scope?.launch(Dispatchers.IO) { run(copying) }
    }

    /** What waits, oldest first. */
    val waiting: StateFlow<List<SharedFiles>> = pending.asStateFlow()

    /**
     * How many shares were ever offered, which changes with each, even one
     * like a share taken a moment before, and with each a screen let go of:
     * a screen that hears it takes what waits for its map, however the
     * changes of [waiting] reached it.
     */
    val offers: StateFlow<Long> = offered.asStateFlow()

    /** `shared` waits for its map, kept on disk first. */
    fun offer(shared: SharedFiles) {
        records?.let { records -> disk { records.keep(shared) } }
        pending.update { it + shared }
        offered.update { it + 1 }
    }

    /** What waits for map `id`, oldest first, which its screen takes: no other one does, until it's [settled] or let go. One a week old goes instead. */
    fun take(id: String): List<SharedFiles> {
        var mine = emptyList<SharedFiles>()

        pending.update { list ->
            mine = list.filter { it.mapId == id }
            list.filterNot { it.mapId == id }
        }

        val (old, fresh) = mine.partition(::expired)
        old.forEach { forget(it.id) }

        synchronized(taken) {
            fresh.forEach { taken[it.id] = it }
        }

        return fresh
    }

    /** Share `id` is in its map's file, or never will be, as one its map refused, which was said: it goes, and its files. */
    fun settled(id: String) {
        synchronized(taken) {
            taken.remove(id)
        }

        forget(id)
    }

    /**
     * The screen that took shares `ids` went before its map's file held them,
     * or couldn't add them now: they wait for its next screen, or with
     * `offer` false, for that screen to take shares again, not at once. With
     * `lost`, the map's page stopped as they were added: that's counted, in
     * their records too ([SharedFiles.tries]).
     */
    fun release(ids: Collection<String>, offer: Boolean = true, lost: Boolean = false) {
        val back = synchronized(taken) { ids.mapNotNull { taken.remove(it) } }.map { if (lost) it.copy(tries = it.tries + 1) else it }

        if (back.isEmpty()) {
            return
        }

        if (lost) {
            records?.let { records -> back.forEach { shared -> disk { records.tried(shared.id, shared.tries) } } }
        }

        pending.update { list -> (back + list).sortedBy { it.at } }

        if (offer) {
            offered.update { it + 1 }
        }
    }

    /**
     * Reads back the shares an earlier run of Orbit kept, once `maps` are
     * read: those a week old, or whose map isn't among them, go, and the
     * others wait for their maps. From then on, one whose map goes, deleted
     * or to the trash, goes too.
     */
    fun start(maps: StateFlow<List<MapSummary>?>) {
        val records = records ?: return
        val scope = scope ?: return
        val read = CompletableDeferred<List<SharedFiles>>()

        disk {
            try {
                val (old, fresh) = records.readAll(clock()).partition(::expired)
                old.forEach { records.forget(it.id) }
                read.complete(fresh)
            } finally {
                // None could be read: none waits.
                read.complete(emptyList())
            }
        }

        scope.launch {
            val kept = read.await()
            var first = true

            maps.filterNotNull().collect { summaries ->
                val there = summaries.mapTo(HashSet()) { it.id }

                if (first) {
                    first = false
                    val (mine, gone) = kept.partition { it.mapId in there }
                    gone.forEach { forget(it.id) }

                    // Offered meanwhile, in this run, a share is already here.
                    val known = synchronized(taken) { taken.keys.toSet() } + pending.value.map { it.id }
                    val back = mine.filterNot { it.id in known }

                    if (back.isNotEmpty()) {
                        pending.update { list -> (back + list).sortedBy { it.at } }
                        offered.update { it + 1 }
                    }
                }

                var goneNow = emptyList<SharedFiles>()

                pending.update { list ->
                    goneNow = list.filter { it.mapId !in there }
                    list.filter { it.mapId in there }
                }

                goneNow.forEach { forget(it.id) }
            }
        }
    }

    /**
     * Copies the files of each share still waiting, or taken and not in its
     * map yet, beside its record, while `resolver` can still read them: the
     * share then waits with those copies, which go with it.
     */
    fun keepFiles(resolver: ContentResolver) {
        val records = records ?: return

        disk {
            val shares = (pending.value + synchronized(taken) { taken.values.toList() }).filter { it.uris.isNotEmpty() && !records.hasCopies(it.id) }

            copying.trySend {
                for (shared in shares) {
                    val copies = records.copyFiles(shared, resolver) ?: continue

                    disk {
                        // Taken meanwhile, it keeps the files it has; one forgotten meanwhile, its copies go with it.
                        if (records.keepCopies(shared, copies)) {
                            pending.update { list -> list.map { if (it.id == shared.id) it.copy(uris = copies) else it } }
                        }
                    }
                }
            }
        }
    }

    /** Once the disk's work asked for so far is done, the copies' and what they kept too: for tests. */
    internal suspend fun idle() {
        done(work)
        done(copying)
        done(work)
    }

    private suspend fun done(steps: Channel<suspend () -> Unit>) {
        val done = CompletableDeferred<Unit>()
        steps.trySend { done.complete(Unit) }
        done.await()
    }

    /** Runs `steps` one after another: one that fails is said, and the next still runs. */
    private suspend fun run(steps: Channel<suspend () -> Unit>) {
        for (step in steps) {
            try {
                step()
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (failed: Exception) {
                Logs.warn(TAG, "Couldn't keep a share", failed)
            }
        }
    }

    private fun expired(shared: SharedFiles): Boolean = records != null && clock() - shared.at > SHARE_LIFETIME_MILLISECONDS

    private fun forget(id: String) {
        records?.let { records -> disk { records.forget(id) } }
    }

    /** Asks the records' work for `step`, after what's asked already: internal for tests. */
    internal fun disk(step: suspend () -> Unit) {
        work.trySend(step)
    }

    private companion object {
        const val TAG = "PendingShares"
    }
}

/**
 * Shares kept on disk ([PendingShares]), in Orbit's own files, never in a
 * backup: `<id>.json` for each, its map, when it came, its text or its
 * files' addresses, how many times a page stopped as it was added ([tried]),
 * and `<id>/` with the copies of its files once they're kept ([copyFiles]). What a newer version adds to a record stays when this
 * one writes it; one this version can't read stays until it's a week old.
 */
class ShareRecords(private val folder: File) {
    /** Keeps `shared`. */
    fun keep(shared: SharedFiles) {
        write(shared.id, record(shared))
    }

    /** Share `id` was tried `tries` times on a page that stopped as it was added, unless it went meanwhile. */
    fun tried(id: String, tries: Int) {
        read(id)?.let { write(id, JsonObject(it + (TRIES to JsonPrimitive(tries)))) }
    }

    /** Whether share `id`'s files are copied beside it. */
    fun hasCopies(id: String): Boolean = read(id)?.get(COPIED)?.jsonPrimitive?.booleanOrNull == true

    /**
     * Copies `shared`'s files beside its record, giving their addresses
     * instead of the ones it came with, for [keepCopies]: null when it went
     * already. One that can't be read now, is too big for a map or has no
     * room keeps the address it came with, and fails as it would have when
     * its map takes it.
     */
    fun copyFiles(shared: SharedFiles, resolver: ContentResolver): List<Uri>? {
        read(shared.id) ?: return null
        val copies = File(folder, shared.id)

        val uris = shared.uris.mapIndexed { index, uri ->
            if (uri.scheme == "file") {
                uri
            } else {
                copyFile(uri, File(copies, index.toString()), resolver) ?: uri
            }
        }

        return uris
    }

    /** Keeps `uris`, copied by [copyFiles], as `shared`'s files: false, and the copies go, when it was forgotten while they were copied. */
    fun keepCopies(shared: SharedFiles, uris: List<Uri>): Boolean {
        val record = read(shared.id)

        if (record == null) {
            forget(shared.id)
            return false
        }

        write(shared.id, JsonObject(record + record(shared.copy(uris = uris)) + (COPIED to JsonPrimitive(true))))
        return true
    }

    /** Every share kept, oldest first; one that can't be read stays, unless it's a week old by `now`, and copies no record names go. */
    fun readAll(now: Long): List<SharedFiles> {
        val files = folder.listFiles().orEmpty()
        val records = files.filter { it.isFile && it.name.endsWith(SUFFIX) }
        val ids = records.mapTo(HashSet()) { it.name.removeSuffix(SUFFIX) }

        files.filter { it.isDirectory && it.name !in ids }.forEach { it.deleteRecursively() }

        return records.mapNotNull { file ->
            val id = file.name.removeSuffix(SUFFIX)
            val shared = read(id)?.let { sharedOf(id, it) }

            if (shared == null && now - file.lastModified() > SHARE_LIFETIME_MILLISECONDS) {
                forget(id)
            }

            shared
        }.sortedBy { it.at }
    }

    /** Share `id` goes, and the copies of its files. */
    fun forget(id: String) {
        if (!safe(id)) {
            return
        }

        File(folder, id + SUFFIX).delete()
        File(folder, id).deleteRecursively()
    }

    private fun copyFile(uri: Uri, into: File, resolver: ContentResolver): Uri? {
        val (said, size) = fromProvider { nameAndSize(uri, resolver) } ?: (null to -1L)

        if (size > MEDIA_FILE_LIMIT || (size >= 0 && folder.usableSpace < size + SHARE_ROOM_LEFT_FREE)) {
            return null
        }

        val name = (said ?: uri.lastPathSegment?.substringAfterLast('/'))?.replace('/', '_')?.trimStart('.')?.takeIf { it.isNotBlank() } ?: "file"
        val file = File(into, name)

        return try {
            into.mkdirs()
            val input = fromProvider { resolver.openInputStream(uri) } ?: return null
            var copied = 0L

            writeAtomically(file) { output ->
                input.use {
                    val buffer = ByteArray(BUFFER_SIZE)

                    while (true) {
                        val read = it.read(buffer)

                        if (read < 0) {
                            break
                        }

                        copied += read

                        // Bigger than any map takes, or than the storage has room for: the address it came with is kept.
                        if (copied > MEDIA_FILE_LIMIT || folder.usableSpace < SHARE_ROOM_LEFT_FREE) {
                            throw IOException("Too big to keep")
                        }

                        output.write(buffer, 0, read)
                    }
                }
            }

            Uri.fromFile(file)
        } catch (failed: IOException) {
            into.deleteRecursively()
            null
        } catch (failed: SecurityException) {
            into.deleteRecursively()
            null
        }
    }

    private fun record(shared: SharedFiles): JsonObject = JsonObject(
        buildMap {
            put(MAP, JsonPrimitive(shared.mapId))
            put(AT, JsonPrimitive(shared.at))
            shared.text?.let { put(TEXT, JsonPrimitive(it)) }
            put(FILES, JsonArray(shared.uris.map { JsonPrimitive(it.toString()) }))
        },
    )

    private fun sharedOf(id: String, record: JsonObject): SharedFiles? = try {
        val map = record[MAP]?.jsonPrimitive?.contentOrNull ?: return null
        val at = record[AT]?.jsonPrimitive?.longOrNull ?: return null
        val text = record[TEXT]?.jsonPrimitive?.contentOrNull
        val uris = record[FILES]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.toUri() }.orEmpty()
        val tries = record[TRIES]?.jsonPrimitive?.intOrNull ?: 0
        SharedFiles(map, uris, text, id = id, at = at, tries = tries)
    } catch (unreadable: IllegalArgumentException) {
        null
    }

    /** Writes `record` as share `id`'s, keeping what a newer version wrote in it that this one doesn't know. */
    private fun write(id: String, record: JsonObject) {
        if (!safe(id)) {
            return
        }

        folder.mkdirs()
        val before = read(id).orEmpty()
        writeAtomically(File(folder, id + SUFFIX), JSON.encodeToString(JsonObject.serializer(), JsonObject(before + record)))
    }

    private fun read(id: String): JsonObject? {
        val file = File(folder, id + SUFFIX).takeIf { safe(id) && it.isFile } ?: return null

        return try {
            JSON.parseToJsonElement(file.readText()).jsonObject
        } catch (unreadable: IOException) {
            null
        } catch (unreadable: SerializationException) {
            null
        } catch (unreadable: IllegalArgumentException) {
            null
        }
    }

    private fun safe(id: String): Boolean = id.isNotEmpty() && '/' !in id && !id.startsWith(".")

    private companion object {
        const val SUFFIX = ".json"
        const val MAP = "map"
        const val AT = "at"
        const val TEXT = "text"
        const val FILES = "files"
        const val COPIED = "copied"
        const val TRIES = "tries"
        const val BUFFER_SIZE = 64 * 1024
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
