package com.hyuchia.orbit.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.hyuchia.orbit.Logs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What a copy's or a kept original's folder holds, besides it: what the document is called, and whose it is. */
private const val NOTE = "kept.json"

/** The kept original itself, in its folder. */
private const val ORIGINAL = "original"

/** A document's copy, in its folder in the cache. */
private const val COPY = "document"

/** Where a new document is, beside no copy, in its save's folder in the cache, until the save is done. */
private const val NEW_DOCUMENT = "new-document"

/** How a copy's folder ends its name once its save is done, as it goes. */
private const val DONE = ".done"

/** The type of a file whose type isn't known. */
private const val ANY_TYPE = "application/octet-stream"

private val noteJson = Json { ignoreUnknownKeys = true }

/**
 * Copies of the documents Orbit is saving over, each kept in a folder of its
 * own in `folder` until its save is done, to put back if it fails. A copy
 * can hold a private map's text, so none outlives the save. Those an earlier
 * run of Orbit left go as Orbit starts again, but one whose save was under
 * way as Orbit stopped may be all that's left of what its document held, so
 * it's kept as one that couldn't be put back is.
 *
 * A copy that couldn't be put back is the only one left of what the
 * document held, so it's kept in `originals` instead, off the cache, which
 * Android empties first as storage runs low, until the person saves it
 * somewhere or lets it go ([originalsKept]).
 */
class KeptCopies internal constructor(
    private val folder: File,
    private val originals: File,
    scope: CoroutineScope,

    /** Where the earlier runs' copies are seen to and the kept originals read: off the main thread, or a test's own. */
    io: CoroutineDispatcher = Dispatchers.IO,

    /** What a new document an earlier run was saving into, and stopped in, is deleted or emptied with; none in tests that leave it. */
    private val resolver: ContentResolver? = null,

    private val opener: DocumentOpener = DocumentOpener.Descriptors,
) {
    /** This run's own: its copies' folders start with it, and no other run's do. */
    private val run = UUID.randomUUID().toString()

    private val kept = MutableStateFlow<List<KeptOriginal>>(emptyList())

    /** Done once the originals kept before Orbit last stopped are read back, and the earlier runs' copies seen to. */
    private val read = CompletableDeferred<Unit>()

    /** What documents held before saves that couldn't put it back, to save somewhere or let go. */
    val originalsKept: StateFlow<List<KeptOriginal>> = kept.asStateFlow()

    init {
        scope.launch(io) {
            try {
                forgetEarlier()
                val found = readOriginals()

                // One kept by this run meanwhile may be read half written: what this run knows of it stands.
                kept.update { known -> found.filterNot { original -> known.any { it.folder == original.folder } } + known }
            } finally {
                read.complete(Unit)
            }
        }
    }

    /** [originalsKept], once those kept before Orbit last stopped are read back: until then it may not hold them yet. */
    suspend fun originalsRead(): List<KeptOriginal> {
        read.await()
        return kept.value
    }

    /** A new, empty folder of this run's for one save's copy. */
    internal fun newFolder(): File {
        val made = File(folder, "$run-${UUID.randomUUID()}")

        if (!made.mkdirs()) {
            throw IOException("Couldn't make a folder for a copy")
        }

        return made
    }

    /**
     * Notes, beside the copy in `folder`, what its document is called
     * (`name`, of `type`) and whose it is (`map` and `private`, as
     * [KeptOriginal] says), once the copy is whole: a run of Orbit that stops
     * before the save is done leaves it to be kept by [forgetEarlier].
     */
    internal fun noteCopy(folder: File, name: String, type: String, map: String?, private: Boolean) {
        writeAtomically(File(folder, NOTE), noteJson.encodeToString(KeptNote.serializer(), KeptNote(name, type, map, private)))
    }

    /** Notes in `folder` that its save is into the new document at `uri`, for [forgetEarlier] to delete if Orbit stops before it's done. */
    internal fun noteNewDocument(folder: File, uri: Uri) {
        writeAtomically(File(folder, NEW_DOCUMENT), uri.toString())
    }

    /** The save `folder`'s copy was for is done, its document whole or put back: the copy goes. */
    internal fun forget(folder: File) {
        val done = File(folder.parentFile, folder.name + DONE)

        // Marked done in one step first, so a run that stops partway through deleting it doesn't keep what's left.
        (if (folder.renameTo(done)) done else folder).deleteRecursively()
    }

    /**
     * Sees to the copies earlier runs of Orbit left as they stopped, while
     * this run's are still at work. One whose save was done, or that was
     * still being made, before its document was touched, goes. One with its
     * note, whose save was under way, may be all that's left of what its
     * document held, so it's kept as an original. A new document whose save
     * was under way may hold part of a file, so it's deleted, or emptied
     * when its app won't.
     */
    internal suspend fun forgetEarlier() {
        folder.listFiles().orEmpty().filterNot { it.name.startsWith(run) }.forEach { earlier ->
            val copy = File(earlier, COPY)
            val note = File(earlier, NOTE)
            val newDocument = File(earlier, NEW_DOCUMENT)
            val unfinished = !earlier.name.endsWith(DONE)

            if (unfinished && copy.isFile && note.isFile) {
                val told = readNote(note)

                try {
                    keepOriginal(copy, told.name, told.type, told.map, told.private)
                } catch (failed: IOException) {
                    Logs.warn("OrbitSaving", "Couldn't keep what a document held before a save Orbit stopped in", failed)
                }
            } else if (unfinished && newDocument.isFile && resolver != null) {
                val uri = runCatching { Uri.parse(newDocument.readText()) }.getOrNull()

                // Android may not let this run write it any more: then it stays as it is.
                try {
                    uri?.let { deleteOrEmpty(resolver, it, opener) }
                } catch (refused: SecurityException) {
                    Logs.warn("OrbitSaving", "Couldn't delete a new document a save Orbit stopped in left", refused)
                }
            }

            earlier.deleteRecursively()
        }
    }

    /** Keeps `copy`, what the document `name` (of `type`) held before a save that couldn't put it back, of `map` (null for every map). */
    internal fun keepOriginal(copy: File, name: String, type: String, map: String?, private: Boolean): KeptOriginal {
        val made = File(originals, UUID.randomUUID().toString())

        if (!made.mkdirs()) {
            throw IOException("Couldn't make a folder for an original")
        }

        // Its note first: an original read back without one could be a private map's.
        writeAtomically(File(made, NOTE), noteJson.encodeToString(KeptNote.serializer(), KeptNote(name, type, map, private)))
        val file = File(made, ORIGINAL)

        if (!copy.renameTo(file)) {
            copy.copyTo(file)
        }

        val original = KeptOriginal(made, name, type, map, private)

        // The originals read back as this run starts may have it already.
        kept.update { known -> (known + original).distinctBy { it.folder } }
        return original
    }

    /** Lets `original` go: saved somewhere, or not wanted. */
    fun letGo(original: KeptOriginal) {
        original.folder.deleteRecursively()
        kept.update { it - original }
    }

    /** The originals kept before Orbit last stopped. */
    private fun readOriginals(): List<KeptOriginal> = originals.listFiles().orEmpty().filter { File(it, ORIGINAL).isFile }.sortedBy { it.lastModified() }.map { made ->
        val note = readNote(File(made, NOTE))
        KeptOriginal(made, note.name, note.type, note.map, note.private)
    }

    /**
     * What `note` says. One that can't be read says nothing, so its original
     * is unnamed and taken as a private map's, which is offered all the same
     * while private maps are unlocked, or once none is ([com.hyuchia.orbit.ui.offersKept]).
     */
    private fun readNote(note: File): KeptNote = runCatching { noteJson.decodeFromString(KeptNote.serializer(), note.readText()) }.getOrNull() ?: KeptNote(name = "", type = ANY_TYPE, private = true)
}

/**
 * What a document held before a save over it failed and couldn't put it
 * back, kept on this device: called `name`, of `type`, of the map `map`
 * (null for a zip of every map), a private map's or one that holds them
 * (`private`), which isn't offered while they're locked.
 */
data class KeptOriginal(val folder: File, val name: String, val type: String, val map: String?, val private: Boolean) {
    val file: File get() = File(folder, ORIGINAL)
}

@Serializable
private data class KeptNote(val name: String, val type: String, val map: String? = null, val private: Boolean = true)

/** The document Orbit was to save over couldn't be copied aside first, as the cache hasn't room for it, so it wasn't touched. */
internal class DocumentNotKept(cause: Throwable) : IOException(cause.message, cause)

/**
 * Saving into the document failed once it had been opened for writing, and
 * what it held before couldn't be put back either: it was deleted, or left
 * empty, never left as part of a file, and what it held is `kept`, when it
 * could be, to save somewhere else.
 */
internal class DocumentNotPutBack(cause: Throwable, val kept: KeptOriginal?) : IOException(cause.message, cause)

/** A document opened to be written: what to write to, and how it's closed, finished or given up. */
internal class OpenedDocument(val output: OutputStream, private val finished: () -> Unit, private val abandoned: () -> Unit) {
    /** Closes it as written whole: its app keeps it. Throws when it can't. */
    fun finish() = finished()

    /** Closes it as given up, so an app that keeps it elsewhere doesn't keep the part it got as a new version. */
    fun abandon() {
        runCatching { abandoned() }
    }
}

/** How documents are opened to be written. */
internal fun interface DocumentOpener {
    fun open(resolver: ContentResolver, uri: Uri, mode: String): OpenedDocument?

    companion object {
        /** By its file descriptor, which is closed with an error when the write is given up. */
        val Descriptors = DocumentOpener { resolver, uri, mode ->
            resolver.openFileDescriptor(uri, mode)?.let { descriptor ->
                OpenedDocument(
                    FileOutputStream(descriptor.fileDescriptor),
                    finished = { descriptor.close() },
                    abandoned = { descriptor.closeWithError("Orbit stopped writing it") },
                )
            }
        }
    }
}

/**
 * Writes what `write` writes into the document at `uri`, one the person
 * chose in the save screen: a new one, empty as the save screen makes it,
 * or one already there to save over. It ends holding exactly what `write`
 * wrote, or what it held before; never a mix of the two, nor part of either.
 *
 * `before` runs first, before the document is touched. Then a document
 * with something in it, or whose size its app can't tell, is copied aside
 * into `kept`: one that can't be ([DocumentNotKept]) is left as it was. It's
 * opened to be written from the start ([writeTruncating]), and once it is,
 * whatever stops it (a write, its app failing as it closes, the save
 * stopped) puts the copy back. A new document, or one whose copy can't be
 * put back ([DocumentNotPutBack]), is deleted, or emptied when its app
 * won't: the copy that couldn't be put back is kept, of `map` and
 * `private` as [KeptOriginal] says, for the person to save elsewhere. One
 * that couldn't be opened stays as it was, unless it's empty, as the save
 * screen makes a new one: that one goes. What stopped it is thrown, once the
 * document is seen to; the copy in the cache goes every way, and if Orbit
 * stops before it does, the next run keeps it, or deletes the new document
 * that was being saved into ([KeptCopies.forgetEarlier]).
 */
internal suspend fun <T> saveIntoDocument(
    resolver: ContentResolver,
    uri: Uri,
    kept: KeptCopies,
    map: String? = null,
    private: Boolean = true,
    opener: DocumentOpener = DocumentOpener.Descriptors,
    before: suspend () -> Unit = {},
    write: suspend (OutputStream) -> T,
): T {
    try {
        before()
    } catch (stopped: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { deleteIfEmpty(resolver, uri) }
        throw stopped
    }

    return withContext(Dispatchers.IO) {
        var folder: File? = null

        try {
            val copy = try {
                val made = kept.newFolder()
                folder = made

                keepCopy(resolver, uri, made)?.also { copy -> noteCopy(kept, made, copy, map, private) } ?: run {
                    noteNewDocument(kept, made, uri)
                    null
                }
            } catch (stopped: Throwable) {
                // Never opened, it's as it was: an empty new one goes.
                withContext(NonCancellable) { deleteIfEmpty(resolver, uri) }
                throw stopped
            }

            var opened = false

            try {
                writeTruncating(resolver, uri, opener) { output ->
                    opened = true
                    write(output)
                }
            } catch (stopped: Throwable) {
                withContext(NonCancellable) {
                    when {
                        !opened -> deleteIfEmpty(resolver, uri)
                        copy == null -> deleteOrEmpty(resolver, uri, opener)
                        !putBack(resolver, uri, copy.file, opener) -> {
                            val original = keepOriginal(kept, copy, map, private)
                            deleteOrEmpty(resolver, uri, opener)

                            // A save that was stopped stops, whatever it left; what it kept is offered all the same.
                            if (stopped !is CancellationException) {
                                throw DocumentNotPutBack(stopped, original)
                            }
                        }
                    }
                }

                throw stopped
            }
        } finally {
            folder?.let(kept::forget)
        }
    }
}

/**
 * Opens the document at `uri` to be written from its start, gives it to
 * `write`, and closes it, making sure nothing of what it held before is
 * left past what was written. Android's `"w"` mode may keep a longer
 * document's end (it does on the device's own storage since Android 10), so
 * it's opened with `"wt"`, or with `"w"` by an app that refuses `"wt"`. A
 * document on the device, which Orbit writes itself, is then cut to what was
 * written, and its size checked; one an app keeps elsewhere comes as a
 * stream that the app writes as it is, and opened with `"w"`, a size it says
 * that's more than what was written fails it. A failure as it closes, an
 * app saying it couldn't keep what it was given, fails it too; one before
 * closes it as given up ([OpenedDocument.abandon]).
 */
internal suspend fun <T> writeTruncating(resolver: ContentResolver, uri: Uri, opener: DocumentOpener = DocumentOpener.Descriptors, write: suspend (OutputStream) -> T): T {
    var mode = "wt"

    val document = try {
        opener.open(resolver, uri, mode)
    } catch (refused: IllegalArgumentException) {
        mode = "w"
        opener.open(resolver, uri, mode)
    } catch (refused: UnsupportedOperationException) {
        mode = "w"
        opener.open(resolver, uri, mode)
    } catch (refused: FileNotFoundException) {
        mode = "w"

        // An app that doesn't know "wt" may say so as it says a document isn't there: one that isn't there isn't with "w" either.
        try {
            opener.open(resolver, uri, mode)
        } catch (missing: FileNotFoundException) {
            throw refused
        }
    } ?: throw IOException("The document's app gave nothing to write to")

    val output = document.output
    val counted = CountedOutput(output)
    var closed = false

    try {
        val written = write(counted)
        counted.flush()
        val file = output as? FileOutputStream
        val channel = file?.channel?.takeIf { runCatching { it.position() }.isSuccess }

        if (channel != null) {
            channel.truncate(counted.count)

            // On to the disk, where the storage can: one that can't still has it whole.
            runCatching { file.fd.sync() }

            if (channel.size() != counted.count) {
                throw IOException("The document holds ${channel.size()} bytes, not the ${counted.count} written")
            }
        }

        closed = true
        document.finish()

        if (channel == null && mode == "w") {
            val size = sizeOf(resolver, uri)

            if (size != null && size > counted.count) {
                throw IOException("The document holds $size bytes, not the ${counted.count} written")
            }
        }

        return written
    } finally {
        if (!closed) {
            document.abandon()
        }
    }
}

/** A document's copy, in the cache, with what the document is called and its type, to keep it by if it can't be put back. */
private class DocumentCopy(val file: File, val name: String, val type: String)

/**
 * Copies the document at `uri` into `folder`, unless its app says it's
 * empty: then there's nothing to keep, and null. Throws [DocumentNotKept]
 * when the cache hasn't room for it, and what its app throws when it can't
 * be read.
 */
private fun keepCopy(resolver: ContentResolver, uri: Uri, folder: File): DocumentCopy? {
    val size = sizeOf(resolver, uri)

    if (size == 0L) {
        return null
    }

    val copy = File(folder, COPY)

    try {
        size?.let { requireRoom(folder, it) }
        val input = resolver.openInputStream(uri) ?: throw IOException("The document's app gave nothing to read")
        input.use { copy.outputStream().watched().use { output -> it.copyTo(output) } }
    } catch (full: OutputFailed) {
        throw DocumentNotKept(full)
    }

    // One whose size couldn't be told, and that was empty, is a new one.
    if (copy.length() == 0L) {
        return null
    }

    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
            if (row.moveToFirst() && !row.isNull(0)) row.getString(0) else null
        }
    }.getOrNull()

    return DocumentCopy(copy, name.orEmpty(), runCatching { resolver.getType(uri) }.getOrNull() ?: ANY_TYPE)
}

/** Notes beside `copy` what it's of ([KeptCopies.noteCopy]); one that can't be noted, as the cache hasn't room, isn't kept. */
private fun noteCopy(kept: KeptCopies, folder: File, copy: DocumentCopy, map: String?, private: Boolean) {
    try {
        kept.noteCopy(folder, copy.name, copy.type, map, private)
    } catch (full: IOException) {
        throw DocumentNotKept(full)
    }
}

/** Notes the new document at `uri` ([KeptCopies.noteNewDocument]), when the cache has room: it's only for a run that stops partway. */
private fun noteNewDocument(kept: KeptCopies, folder: File, uri: Uri) {
    try {
        kept.noteNewDocument(folder, uri)
    } catch (full: IOException) {
        Logs.warn("OrbitSaving", "Couldn't note a new document being saved into", full)
    }
}

/** Keeps `copy` as an original that couldn't be put back; null, with it gone, when even that can't be. */
private fun keepOriginal(kept: KeptCopies, copy: DocumentCopy, map: String?, private: Boolean): KeptOriginal? = try {
    kept.keepOriginal(copy.file, copy.name, copy.type, map, private)
} catch (failed: IOException) {
    Logs.warn("OrbitSaving", "Couldn't keep what a document held before a save over it", failed)
    null
}

/** Writes `copy` back into the document at `uri`, as it was before; false when it can't be. */
private suspend fun putBack(resolver: ContentResolver, uri: Uri, copy: File, opener: DocumentOpener): Boolean = try {
    writeTruncating(resolver, uri, opener) { output -> copy.inputStream().use { it.copyTo(output) } }
    true
} catch (failed: Exception) {
    Logs.warn("OrbitSaving", "Couldn't put back the document Orbit was saving over", failed)
    false
}

/** The size of the document at `uri` as its app says it; null when it doesn't. */
private fun sizeOf(resolver: ContentResolver, uri: Uri): Long? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { row ->
        if (row.moveToFirst() && !row.isNull(0)) row.getLong(0) else null
    }
}.getOrNull()

/** Deletes the document at `uri`, part of a file; when its app won't, it's opened once more to leave it empty, so nothing takes it for a whole one. */
private suspend fun deleteOrEmpty(resolver: ContentResolver, uri: Uri, opener: DocumentOpener) {
    if (runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)) {
        return
    }

    try {
        writeTruncating(resolver, uri, opener) {}
    } catch (failed: Exception) {
        Logs.warn("OrbitSaving", "Couldn't empty a document left part written", failed)
    }
}

/** Deletes the document at `uri` when its app says it's empty; one whose size can't be told stays. */
internal fun deleteIfEmpty(resolver: ContentResolver, uri: Uri) {
    if (sizeOf(resolver, uri) == 0L) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }
}

/** An output that counts what goes through it. */
private class CountedOutput(output: OutputStream) : FilterOutputStream(output) {
    var count = 0L
        private set

    override fun write(byte: Int) {
        out.write(byte)
        count++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        out.write(bytes, offset, length)
        count += length
    }

    // The document is closed by what opened it, once it's been cut to what was written.
    override fun close() = flush()
}
