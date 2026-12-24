package com.hyuchia.orbit.map

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.FILE_FOR_THE_AI
import com.hyuchia.orbit.assistant.ForTheAi
import com.hyuchia.orbit.assistant.NotForTheAi
import com.hyuchia.orbit.assistant.PreparedFile
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.reads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The biggest picture read to be added, in bytes: past any photo's, and drawn again much smaller before it goes. */
private const val LARGEST_PICTURE = 64L * 1024 * 1024

/** The most the person's own files added to one question may come to together, in bytes: what's kept of them, beside the copies, while the conversation is. */
private const val QUESTION_FILES = LARGEST_PICTURE

/** The most the copies of one question's files for the AI may come to together, in bytes: as much as one document, near the makers' own limits for a request. */
private const val QUESTION_FILES_FOR_THE_AI = FILE_FOR_THE_AI

/**
 * A file added to what's about to be asked, as [AssistantFiles.prepare]
 * made it ready for the AI, the only way one goes: a picture drawn again,
 * clean, a text file as its words (cut when [PreparedFile.cut] says so), or
 * a file Orbit can't clean, as a PDF, as it is (`uncleaned` says what it is),
 * once the person said yes to it.
 */
data class Added(val file: PreparedFile, val uncleaned: UncleanedKind? = null, val id: String = UUID.randomUUID().toString()) {
    val name: String get() = file.name
}

/** Why a file couldn't be added. */
enum class NotAdded {
    /** Neither a picture, a PDF nor a text file. */
    Kind,

    /** Bigger than the AI takes. */
    Size,

    /** A video or a sound, which no AI connected here takes. */
    VideoOrSound,

    /** The AI connected doesn't take its kind: a picture, to a model that doesn't see them. */
    NotThisAi,

    /** It couldn't be read. */
    Unreadable,

    /** With it, the question's files would come to more than one question takes ([QUESTION_FILES], [QUESTION_FILES_FOR_THE_AI]). */
    TooMuch,
}

/** What the field says of a file that wasn't added: its name is the first argument, the AI's the second. */
internal val NotAdded.words: Int
    get() = when (this) {
        NotAdded.Kind -> R.string.assistant_not_added_kind
        NotAdded.Size -> R.string.assistant_not_added_size
        NotAdded.Unreadable -> R.string.assistant_not_added_unreadable
        NotAdded.VideoOrSound -> R.string.assistant_not_added_video_or_sound
        NotAdded.NotThisAi -> R.string.assistant_not_added_this_ai
        NotAdded.TooMuch -> R.string.assistant_not_added_too_much
    }

/**
 * The files added to what's about to be asked, as they go to the AI
 * `connection` says the question goes to: each made ready by
 * [AssistantFiles.prepare], the only way one reaches it; one Orbit can't
 * clean waits in [askFirst] for the person's yes. The panel's field has
 * them, and New map's "Make it with the assistant". Files are read and made
 * ready one at a time, so only one is in memory twice at once, and together
 * they come to no more than a question takes ([QUESTION_FILES],
 * [QUESTION_FILES_FOR_THE_AI]).
 */
class AssistantAttachments(
    private val scope: CoroutineScope,
    private val files: AssistantFiles,

    /** The most the person's own files may come to together ([QUESTION_FILES]). */
    private val filesMost: Long = QUESTION_FILES,

    /** The most their copies for the AI may come to together ([QUESTION_FILES_FOR_THE_AI]). */
    private val forTheAiMost: Long = QUESTION_FILES_FOR_THE_AI,

    /** The AI the question goes to now. */
    private val connection: () -> Connection?,
) {
    /** The files added, ready to go. */
    val added = mutableStateListOf<Added>()

    /** Files Orbit can't clean, each waiting for the person's yes before it's added, the first asked first. */
    val askFirst = mutableStateListOf<Added>()

    /** Files being read as they're added. */
    var adding by mutableStateOf(0)
        private set

    /**
     * How many times every file was let go ([clear]): a file still being
     * read or made ready as they go, as a private map locks, is never added
     * after, nor said not to be.
     */
    private val cleared = AtomicInteger()

    /** The files at addresses being read and made ready now ([add]), called off as every file is let go. */
    private val reading = Collections.newSetFromMap(ConcurrentHashMap<Job, Boolean>())

    /** One file is read and made ready at a time, the others waiting their turn. */
    private val intake = Mutex()

    /** How many times every file was let go ([clear]) so far: a picker opened before the next clear is answered for this draft alone. */
    val clears: Int get() = cleared.get()

    fun remove(file: Added) {
        added.remove(file)
    }

    /** Lets every file go, added, waiting, or still being read or made ready. */
    fun clear() {
        cleared.incrementAndGet()
        reading.toList().forEach { it.cancel() }
        added.clear()
        askFirst.clear()
    }

    /** Reads the files at `uris` and adds each as it goes to the AI; `onNotAdded` hears of each that couldn't be, and why. */
    fun add(uris: List<Uri>, resolver: ContentResolver, onNotAdded: (String, NotAdded) -> Unit) {
        val asOf = cleared.get()

        uris.forEach { uri ->
            adding += 1

            val job = scope.launch(start = CoroutineStart.LAZY) {
                intake.withLock {
                    when (val read = withContext(Dispatchers.IO) { read(resolver, uri, room()) }) {
                        is Read.Done -> admit(read.name, read.type, read.bytes, onNotAdded, asOf)
                        is Read.Failed -> {
                            if (cleared.get() == asOf) {
                                onNotAdded(read.name, read.why)
                            }
                        }
                    }
                }
            }

            reading += job

            // However it ends, called off before it began too.
            job.invokeOnCompletion {
                reading -= job
                adding -= 1
            }

            job.start()
        }
    }

    /**
     * Adds file `name`, of `type`, as [AssistantFiles.prepare] makes it ready
     * for the AI: a file Orbit can't clean waits in [askFirst] for the
     * person's yes ([addUncleaned]), and one the AI can't take is refused,
     * `onNotAdded` hearing why.
     */
    suspend fun add(name: String, type: String?, bytes: ByteArray, onNotAdded: (String, NotAdded) -> Unit) {
        val asOf = cleared.get()
        adding += 1

        try {
            intake.withLock { admit(name, type, bytes, onNotAdded, asOf) }
        } finally {
            adding -= 1
        }
    }

    /**
     * [add], unless every file was let go since [cleared] was `asOf`: made
     * ready after, it's let go too. One the AI connected now doesn't take,
     * as when the model was switched while it was made ready, or that would
     * take the question past what it takes, isn't added either.
     */
    private suspend fun admit(name: String, type: String?, bytes: ByteArray, onNotAdded: (String, NotAdded) -> Unit, asOf: Int) {
        val ready = prepare(name, type, bytes)

        if (cleared.get() != asOf) {
            return
        }

        val file = when (ready) {
            is ForTheAi.Ready -> Added(ready.file)
            is ForTheAi.AsItIs -> Added(ready.file, ready.kind)

            is ForTheAi.Refused -> {
                onNotAdded(name, notAdded(ready.why, AssistantFiles.typeOf(name, type)))
                return
            }
        }

        when {
            connection()?.reads(file.file.forTheAi.mediaType) != true -> onNotAdded(name, NotAdded.NotThisAi)
            !fits(file.file) -> onNotAdded(name, NotAdded.TooMuch)
            ready is ForTheAi.AsItIs -> askFirst += file
            else -> added += file
        }
    }

    /** Whether `file` fits in the question beside the files added and waiting for a yes. */
    private fun fits(file: PreparedFile): Boolean {
        val with = added + askFirst
        return with.sumOf { it.file.original.bytes.size.toLong() } + file.original.bytes.size <= filesMost &&
            with.sumOf { it.file.forTheAi.bytes.size.toLong() } + file.forTheAi.bytes.size <= forTheAiMost
    }

    /** How many bytes of the person's own files the question has room for still. */
    private fun room(): Long = filesMost - (added + askFirst).sumOf { it.file.original.bytes.size.toLong() }

    /**
     * Takes off the files `connection`'s AI doesn't take, added or waiting
     * for a yes, as after the model chip switched to one that doesn't see
     * pictures: what's sent goes as the field shows it. The files taken off
     * come back, for the field to say so.
     */
    fun recheck(connection: Connection): List<Added> {
        val off = (added + askFirst).filter { !connection.reads(it.file.forTheAi.mediaType) }
        added.removeAll(off)
        askFirst.removeAll(off)
        return off
    }

    /** The person's answer about `file`, which Orbit can't clean: it's added only on yes. */
    fun addUncleaned(file: Added, yes: Boolean) {
        if (askFirst.remove(file) && yes) {
            added += file
        }
    }

    /**
     * The person's own files (`originals`), made ready again, as a question
     * given back unsent brings them back: a file Orbit can't clean was said
     * yes to already. Null when every file was let go ([clear]) while they
     * were made ready, as a private map locked: the question went with it.
     */
    suspend fun again(originals: List<Attachment>): List<Added>? {
        val asOf = cleared.get()

        val again = originals.mapNotNull { original ->
            when (val ready = prepare(original.name, original.mediaType, original.bytes)) {
                is ForTheAi.Ready -> Added(ready.file)
                is ForTheAi.AsItIs -> Added(ready.file, ready.kind)
                is ForTheAi.Refused -> null
            }
        }

        return again.takeIf { cleared.get() == asOf }
    }

    private suspend fun prepare(name: String, type: String?, bytes: ByteArray): ForTheAi {
        val connection = connection()
        return files.prepare(name, type, bytes) { connection?.reads(it) == true }
    }

    /** What reading a file to add came to. */
    private sealed interface Read {
        class Done(val name: String, val type: String, val bytes: ByteArray) : Read

        data class Failed(val name: String, val why: NotAdded) : Read
    }

    /**
     * The file at `uri`, as it is: a video or a sound, one bigger than goes
     * to the AI, or one bigger than the `room` the question has left, isn't
     * read, nor the rest of one once it's called off.
     */
    private suspend fun read(resolver: ContentResolver, uri: Uri, room: Long): Read {
        val name = nameOf(resolver, uri)
        val type = AssistantFiles.typeOf(name, resolver.getType(uri))

        if (type.startsWith("video/") || type.startsWith("audio/")) {
            return Read.Failed(name, NotAdded.VideoOrSound)
        }

        val own = if (type.startsWith("image/")) LARGEST_PICTURE else FILE_FOR_THE_AI
        val most = minOf(own, room.coerceAtLeast(0))

        return try {
            bytes(resolver, uri, most)?.let { Read.Done(name, type, it) } ?: Read.Failed(name, if (most < own) NotAdded.TooMuch else NotAdded.Size)
        } catch (failed: IOException) {
            Logs.warn("Assistant", "Couldn't read a file added to a question", failed)
            Read.Failed(name, NotAdded.Unreadable)
        } catch (failed: SecurityException) {
            Read.Failed(name, NotAdded.Unreadable)
        }
    }
}

/**
 * A file's name as the panel shows it: a picture the system's photo picker
 * named by its number alone ("1000000023.jpg"), or by nothing, is
 * "Photo". The file keeps its own name for the AI and for an idea it's put
 * on, so two photos stay two files.
 */
@Composable
internal fun shownFileName(name: String, mediaType: String?): String = if (unnamedPhoto(name, mediaType)) stringResource(R.string.assistant_photo) else name

/** Whether `name` names a picture by a number alone, or by nothing, as the system's photo picker does. */
internal fun unnamedPhoto(name: String, mediaType: String?): Boolean =
    AssistantFiles.typeOf(name, mediaType).startsWith("image/") && name.substringBeforeLast('.').trim().all { it.isDigit() }

/**
 * A picture, small, `size` square and cropped to `shape`: drawn off the
 * main thread from its bytes at about the size it shows, its kind's icon
 * until then, or when it can't be.
 */
@Composable
internal fun Thumbnail(picture: Attachment, size: Dp, shape: Shape) {
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val drawn by produceState<ImageBitmap?>(null, picture, pixels) { value = withContext(Dispatchers.Default) { thumbnailOf(picture.bytes, pixels) } }

    Box(Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        drawn?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(size * 0.6f))
    }
}

/** The picture in `bytes`, decoded no smaller than `pixels` on its short side, or null when it can't be. */
private fun thumbnailOf(bytes: ByteArray, pixels: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        return null
    }

    var sample = 1

    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= pixels) {
        sample *= 2
    }

    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

/** Why a file of `type` wasn't made ready for the AI, as the field says it. */
private fun notAdded(why: NotForTheAi, type: String): NotAdded = when (why) {
    NotForTheAi.TooBig -> NotAdded.Size
    NotForTheAi.VideoOrSound -> NotAdded.VideoOrSound
    NotForTheAi.NotThisAi -> NotAdded.NotThisAi
    // A picture, PDF or text that couldn't be read, else a kind of file that doesn't go.
    NotForTheAi.Unreadable -> if (type.startsWith("image/") || type.startsWith("text/") || type == "application/pdf" || type == "application/json") NotAdded.Unreadable else NotAdded.Kind
}

/** A file's name as the app it came from gives it, or the end of its address. */
private fun nameOf(resolver: ContentResolver, uri: Uri): String = try {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
} catch (failed: Exception) {
    null
} ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

/** The file's bytes, or null when it's bigger than `most`; called off, it stops between reads. */
private suspend fun bytes(resolver: ContentResolver, uri: Uri, most: Long): ByteArray? {
    val stream = resolver.openInputStream(uri) ?: throw IOException("No file")

    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L

        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)

            if (read < 0) {
                break
            }

            total += read

            if (total > most) {
                return null
            }

            out.write(buffer, 0, read)
        }

        out.toByteArray()
    }
}

/**
 * The photo picker and the file picker of the assistant's field, whose
 * files `add` adds. Each is waited for, as the microphone's listening screen
 * is ([AssistantVoice.waiting]): the draft going as private maps lock
 * (`draftGone`, [AssistantChat.draftGone]), or the map's lock covering it
 * (`covered`), while one is open lets its answer go, so nothing picked then
 * joins the draft that went with the lock, nor the one after it. `clears`
 * is [AssistantAttachments.clears]: a clear since the picker opened lets its
 * answer go too, even before the screen hears of the lock.
 */
class AssistantPickers internal constructor(awaiting: MutableState<Boolean>, private val clears: () -> Int) {
    /** A picker is open, and its answer is still to count: kept as Android brings Orbit back. */
    internal var awaiting by awaiting

    /** [clears] as the picker open now opened; null when none is, or since Android brought Orbit back. */
    private var opened: Int? = null

    internal var photos: () -> Unit = {}
    internal var files: () -> Unit = {}

    fun addPhotos() {
        open(photos)
    }

    fun addFiles() {
        open(files)
    }

    /** The draft went, or the lock covers it: the picker open now is answered for nothing. */
    internal fun letGo() {
        awaiting = false
        opened = null
    }

    /** The picker answered: whether its answer counts, as nothing let it go since it opened. */
    internal fun answered(): Boolean {
        val counts = awaiting && opened.let { it == null || it == clears() }
        letGo()
        return counts
    }

    private fun open(picker: () -> Unit) {
        awaiting = true
        opened = clears()
        picker()
    }
}

/** [AssistantPickers] for a field whose draft goes as `draftGone` says, on a map `covered` by its lock or not, adding what's picked with `add`. */
@Composable
internal fun rememberAssistantPickers(clears: () -> Int, covered: Boolean, draftGone: Flow<Unit>, add: (List<Uri>) -> Unit): AssistantPickers {
    val awaiting = rememberSaveable { mutableStateOf(false) }
    val pickers = remember { AssistantPickers(awaiting, clears) }
    val coveredNow by rememberUpdatedState(covered)
    val adding by rememberUpdatedState(add)

    val answer = { uris: List<Uri> ->
        if (pickers.answered() && !coveredNow && uris.isNotEmpty()) {
            adding(uris)
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> answer(uris) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> answer(uris) }
    pickers.photos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    pickers.files = { files.launch(arrayOf("image/*", "application/pdf", "text/*", "application/json")) }

    LaunchedEffect(pickers, covered) {
        if (covered) {
            pickers.letGo()
        }
    }

    LaunchedEffect(pickers, draftGone) {
        draftGone.collect { pickers.letGo() }
    }

    return pickers
}
