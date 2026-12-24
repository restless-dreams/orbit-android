package com.hyuchia.orbit.assistant

/** What the maker's list said of this connection's model when it was chosen, while it's still that model. */
private val Connection.listedNow: ListedModel?
    get() = listed?.takeIf { it.id == model }

/**
 * Whether this connection's model sees pictures: only as the maker's line
 * in Orbit says it of that model, or as the maker's list said it when the
 * model was chosen from "more models". A model neither says it of is sent
 * none, since one that can't see them may refuse the whole conversation
 * for one.
 */
internal val Connection.seesPictures: Boolean
    get() = maker?.let { maker -> maker.pictures && (maker.recommended.firstOrNull { it.id == model }?.pictures ?: listedNow?.pictures) == true } == true

/**
 * Whether this connection's model reads PDFs as documents: its own line in
 * the maker's entry, else the maker's, unless the maker's list said, when
 * it was chosen from "more models", that it doesn't. A list can only say
 * less than the maker: a model can't read them where the maker's API
 * doesn't carry them.
 */
internal val Connection.readsPdfs: Boolean
    get() = maker?.let { maker -> maker.recommended.firstOrNull { it.id == model }?.pdfs ?: (maker.pdfs && listedNow?.pdfs != false) } == true

/**
 * Whether the AI of this connection takes a file of `mediaType`, in what
 * the person asks or, `inToolResult`, in a tool's result: a picture where it
 * sees pictures (and there, where its API carries them); a PDF as a document
 * where it reads PDFs, else as its first pages' pictures where it sees
 * pictures; text always, as words. What it doesn't take is never asked about
 * or sent.
 */
fun Connection.reads(mediaType: String, inToolResult: Boolean = false): Boolean {
    val maker = maker ?: return false
    val pictures = seesPictures && !(inToolResult && maker.chat?.toolPictures == ToolPictures.NotSent)

    return when {
        mediaType.startsWith("text/") || mediaType == "application/json" -> true
        mediaType == "application/pdf" -> pictures || readsPdfs && !(inToolResult && maker.chat?.toolPictures == ToolPictures.NotSent)
        mediaType.startsWith("image/") -> pictures && mediaType in maker.pictureTypes
        else -> false
    }
}
