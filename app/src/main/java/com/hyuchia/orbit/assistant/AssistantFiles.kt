package com.hyuchia.orbit.assistant

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max

/** How wide or tall a picture goes to the AI, at most: what the makers read best, and no bigger. */
internal const val PICTURE_FOR_THE_AI = 1568

/** The most a document or text file going to the AI may come to: the makers' own limits are near it. */
internal const val FILE_FOR_THE_AI = 20L * 1024 * 1024

/** The kinds of file that go to the AI as text. */
private val TEXT_TYPES = setOf("text/plain", "text/markdown", "text/csv", "text/tab-separated-values", "application/json", "text/x-markdown")

/** The endings the names Orbit gives files take, by their kind ([namedByOrbit]). */
private val ENDINGS = mapOf(
    "image/jpeg" to "jpg",
    "image/png" to "png",
    "image/webp" to "webp",
    "image/gif" to "gif",
    "image/heic" to "heic",
    "image/heif" to "heif",
    "image/avif" to "avif",
    "application/pdf" to "pdf",
    "text/plain" to "txt",
    "text/markdown" to "md",
    "text/x-markdown" to "md",
    "text/csv" to "csv",
    "text/tab-separated-values" to "tsv",
    "application/json" to "json",
)

/** File endings that are text, for a file whose type isn't said. */
private val TEXT_ENDINGS = mapOf("txt" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown", "csv" to "text/csv", "tsv" to "text/tab-separated-values", "json" to "application/json")

/**
 * Pictures as they go to the AI: drawn again at most [PICTURE_FOR_THE_AI]
 * across, as a JPEG (a PNG when they're transparent), so nothing of their
 * file but the picture goes (no place, camera or dates), the way it's turned
 * included. Null when it isn't a picture that can be drawn.
 */
fun interface PicturesForTheAi {
    suspend fun of(name: String, bytes: ByteArray): Attachment?
}

/** [PicturesForTheAi] with Android's own decoder, which turns a photo as its file says. */
class AndroidPicturesForTheAi : PicturesForTheAi {
    override suspend fun of(name: String, bytes: ByteArray): Attachment? = withContext(Dispatchers.Default) {
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val longest = max(info.size.width, info.size.height)

                if (longest > PICTURE_FOR_THE_AI) {
                    val scale = PICTURE_FOR_THE_AI.toFloat() / longest
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                }

                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (unreadable: IOException) {
            return@withContext null
        } catch (unreadable: IllegalArgumentException) {
            return@withContext null
        }

        try {
            val transparent = bitmap.hasAlpha()
            val output = ByteArrayOutputStream()
            bitmap.compress(if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            val ending = if (transparent) "png" else "jpg"
            Attachment("${name.substringBeforeLast('.').ifBlank { "picture" }}.$ending", if (transparent) "image/png" else "image/jpeg", output.toByteArray())
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val JPEG_QUALITY = 85
    }
}

/** How much of a text file goes to the AI, in characters: about 200 KB, which a model's context takes with room to spare. */
internal const val TEXT_FOR_THE_AI = 200_000

/**
 * A text file's words as they go to the AI: at most [TEXT_FOR_THE_AI]
 * characters, and when it's longer, a line saying it was cut there and how
 * much is left out; with that many characters left out, or null.
 */
internal fun textForTheAi(name: String, bytes: ByteArray): Pair<ByteArray, Int?> {
    val text = bytes.decodeToString()

    if (text.length <= TEXT_FOR_THE_AI) {
        return bytes to null
    }

    val left = text.length - TEXT_FOR_THE_AI
    return "${text.take(TEXT_FOR_THE_AI)}\n\n[“$name” is cut here: its last $left characters weren't sent.]".toByteArray() to left
}

/** Why a file can't go to the AI: typed, so the panel words it in each of the app's languages. */
enum class NotForTheAi {
    /** Past [FILE_FOR_THE_AI]. */
    TooBig,

    /** A video or a sound, which no AI connected here takes. */
    VideoOrSound,

    /** A picture that couldn't be read, or a file of a kind the AI can't read. */
    Unreadable,

    /** A kind this AI doesn't take: a picture to one that doesn't see pictures, a PDF to one that neither reads PDFs nor sees pictures. */
    NotThisAi,
}

/**
 * A file the person added, made ready for the AI: only [AssistantFiles.prepare]
 * makes one, so nothing they add reaches an AI without going through it (a
 * picture drawn again, a text cut to what an AI takes). It goes with what
 * they asked ([AssistantSession.send]); `original` is the file as they added
 * it, kept beside the conversation for a tool to put on an idea, never sent;
 * `cut` says how many characters of a text were left out.
 */
class PreparedFile private constructor(val forTheAi: Attachment, val original: Attachment, val cut: Int?) {
    val name: String get() = original.name

    /**
     * The same file with its copy for the AI under another name, `name`, so
     * nothing of its own name goes to the AI, a text cut short saying it's
     * `name` that's cut; the person's own keeps theirs, which stays on the
     * phone.
     */
    internal fun named(name: String): PreparedFile {
        val copy = if (cut != null) textForTheAi(name, original.bytes).first else forTheAi.bytes
        return PreparedFile(Attachment(name, forTheAi.mediaType, copy), Attachment(original.name, original.mediaType, original.bytes, sentAs = name), cut)
    }

    internal companion object {
        /** The only way one is made: the file `name`, of `type`, as `pictures` draws it again or as text, or null when it doesn't go. */
        suspend fun of(name: String, type: String, bytes: ByteArray, pictures: PicturesForTheAi): PreparedFile? {
            val original = Attachment(name, type, bytes)

            return when {
                type.startsWith("image/") -> pictures.of(name, bytes)?.let { PreparedFile(it, original, null) }
                type == "application/pdf" -> PreparedFile(original, original, null)
                type in TEXT_TYPES && '\uFFFD' !in bytes.decodeToString() -> textForTheAi(name, bytes).let { (text, cut) -> PreparedFile(Attachment(name, type, text), original, cut) }
                else -> null
            }
        }
    }
}

/**
 * `files` with their copies for the AI under names Orbit makes, never their
 * own, which can say where and when a photo was taken, or what app a
 * screenshot is of: "Photo 1.jpg" for a picture, "Document 1.pdf" for any
 * other file, in the person's language (`photo` and `document`), numbered on
 * from the copies of the same kind the conversation sent before (`before`),
 * and never a name one of them has, nor one of `taken`, the names the
 * person's own files pair by. They're what the AI is told, what a tool
 * finds a file by, and what the conversation shows once it's asked, kept
 * with it, so every request sends the same words.
 */
internal fun namedByOrbit(
    files: List<PreparedFile>,
    before: List<Attachment>,
    taken: List<String> = emptyList(),
    photo: (Int) -> String,
    document: (Int) -> String,
): List<PreparedFile> {
    val used = (before.map { it.name } + taken).map { it.lowercase(Locale.ROOT) }.toMutableSet()
    var pictures = before.count { it.isPicture }
    var others = before.size - pictures

    return files.map { file ->
        val picture = file.forTheAi.isPicture
        val ending = endingOf(file.forTheAi)?.let { ".$it" }.orEmpty()
        var name: String

        do {
            name = if (picture) photo(++pictures) + ending else document(++others) + ending
        } while (name.lowercase(Locale.ROOT) in used)

        used += name.lowercase(Locale.ROOT)
        file.named(name)
    }
}

/** The ending a file's name takes for its kind ("jpg", "pdf", "md"), or none for a kind without one of its own. */
private fun endingOf(file: Attachment): String? = ENDINGS[file.mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)]

/** A file the person adds to a conversation, as it can go to the AI ([AssistantFiles.prepare]). */
sealed interface ForTheAi {
    /** Ready to go: a picture drawn again, clean, or a text file as text (cut, when [PreparedFile.cut] says so). */
    data class Ready(val file: PreparedFile) : ForTheAi

    /** A file Orbit can't clean, as a PDF: the person is asked first, as sharing asks, and it goes as it is only if they say so. */
    data class AsItIs(val file: PreparedFile, val kind: UncleanedKind) : ForTheAi

    data class Refused(val why: NotForTheAi) : ForTheAi
}

/**
 * Files on their way to the AI, as the plan for the assistant says they go:
 * a picture drawn again at most [PICTURE_FOR_THE_AI] across, which leaves
 * everything of its file but the picture behind; a PDF as it is, asked about
 * first since Orbit can't clean one (the engine sends it as its pages'
 * pictures to an AI that doesn't read PDFs); a text file as text, at most
 * [TEXT_FOR_THE_AI] characters of it; and anything else refused, saying why,
 * as videos, sounds and what the AI connected doesn't take (`reads`, as
 * [Connection.reads] says) are.
 */
class AssistantFiles(private val pictures: PicturesForTheAi) {
    suspend fun prepare(name: String, mediaType: String?, bytes: ByteArray, reads: (String) -> Boolean): ForTheAi {
        val type = typeOf(name, mediaType)
        val text = type in TEXT_TYPES && '\uFFFD' !in bytes.decodeToString()

        return when {
            type.startsWith("video/") || type.startsWith("audio/") -> ForTheAi.Refused(NotForTheAi.VideoOrSound)
            !type.startsWith("image/") && type != "application/pdf" && !text -> ForTheAi.Refused(NotForTheAi.Unreadable)
            !reads(if (text) "text/plain" else type) -> ForTheAi.Refused(NotForTheAi.NotThisAi)
            !type.startsWith("image/") && bytes.size > FILE_FOR_THE_AI -> ForTheAi.Refused(NotForTheAi.TooBig)
            else -> when (val file = PreparedFile.of(name, type, bytes, pictures)) {
                null -> ForTheAi.Refused(NotForTheAi.Unreadable)
                else -> if (type == "application/pdf") ForTheAi.AsItIs(file, UncleanedKind.Document) else ForTheAi.Ready(file)
            }
        }
    }

    internal companion object {
        /** The kind of a file, as it says, else as its name's ending says. */
        fun typeOf(name: String, mediaType: String?): String {
            val said = mediaType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.contains('/') && it != "application/octet-stream" }
            val ending = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

            return said ?: TEXT_ENDINGS[ending] ?: when (ending) {
                "pdf" -> "application/pdf"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic", "heif" -> "image/heif"
                "avif" -> "image/avif"
                "mp4", "mov", "webm", "mkv", "m4v" -> "video/$ending"
                "mp3", "m4a", "ogg", "opus", "wav", "flac", "aac" -> "audio/$ending"
                else -> "application/octet-stream"
            }
        }
    }
}
