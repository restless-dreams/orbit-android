package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.MEDIA_DIRECTORY
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.MediaNames
import com.hyuchia.orbit.data.MediaRefusedException
import com.hyuchia.orbit.data.fileLabelsIn
import com.hyuchia.orbit.data.fileNamesIn
import com.hyuchia.orbit.page.MapFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException

/**
 * The most pages and pictures from the web a turn reads, each address once:
 * every one has to have come from the conversation exactly as written, but
 * a page can list many, all then seen, and signal a few bytes to its site
 * through which of them a turn reads, and in what order. This bounds that,
 * as [ADDRESSES_A_TURN] bounds what a turn puts on maps; past it, the AI is
 * told to ask the person.
 */
internal const val PAGES_A_TURN = 10

/** How much of a page's text goes to the AI at once: a page goes on with `start`. */
internal const val PAGE_CHARACTERS = 30_000

/** What web_fetch reads: pages and text. */
private val PAGE_TYPES = setOf("text/html", "application/xhtml+xml", "text/plain", "text/markdown", "text/csv", "application/json", "text/xml", "application/xml", "application/rss+xml", "application/atom+xml")

/** What a picture from the web may be. */
private val PICTURE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/heif", "image/heic", "image/avif")

private const val WEB_FETCH = "web_fetch"
private const val PICTURE_FROM_WEB = "picture_from_web"
private const val LOOK_AT = "look_at"
private const val ATTACH_TO_IDEA = "attach_to_idea"
private const val UPDATE_NODE = "update_node"

/** Why a change failed when its page may have made it after all, as it didn't answer: a picture copied for it may be on the map yet. */
private val MAYBE_LANDED = setOf(StepFailure.TookTooLong, StepFailure.Interrupted, StepFailure.CouldNotDo)

/** The most a turn keeps of what it read from the web, pages' text and pictures together, to give it again without asking again. */
internal const val TURN_KEEPS = 4L * 1024 * 1024

/** What an address came to in a turn ([TurnPages]). */
internal sealed interface FromTheWeb {
    /** A page, as text: what it says, the address it was read at when its redirects or HTTPS took it elsewhere, and a note when it was cut short. */
    class Page(val page: ReadPage, val address: String?, val note: String?) : FromTheWeb

    /** A picture: its kind, and its bytes, cut short when it was bigger than a picture may be. */
    class Picture(val type: String, val bytes: ByteArray, val cut: Boolean) : FromTheWeb

    /** Read already this turn, and let go, as the turn keeps only so much: not asked for again. */
    class LetGo(val type: String) : FromTheWeb

    class Failed(val why: String) : FromTheWeb
}

/**
 * What a turn has read from the web, by address, each once: for
 * [PAGES_A_TURN], and so that reading an address again, as a page or as a
 * picture, never asks its site again (which would let the order of a turn's
 * calls carry more to it). It keeps a page's text, never its body, and a
 * picture's bytes, at most `keeps` bytes in all; what doesn't fit is let go,
 * and answered as read already.
 */
internal class TurnPages(private val keeps: Long = TURN_KEEPS) {
    private val got = LinkedHashMap<String, FromTheWeb>()
    private var kept = 0L

    @Synchronized
    fun count(): Int = got.size

    @Synchronized
    fun has(address: String): Boolean = address in got

    /** What `address` came to this turn, fetched with `fetch` the first time only: it counts as it's asked for, whatever comes of it. */
    suspend fun fetch(address: String, fetch: suspend () -> FromTheWeb): FromTheWeb {
        synchronized(this) { got[address] }?.let { return it }

        val fetched = try {
            fetch()
        } catch (refused: IOException) {
            FromTheWeb.Failed(refused.message ?: "It couldn't be read.")
        }

        synchronized(this) {
            val size = when (fetched) {
                is FromTheWeb.Page -> 2L * fetched.page.text.length
                is FromTheWeb.Picture -> fetched.bytes.size.toLong()
                else -> 0L
            }

            val type = when (fetched) {
                is FromTheWeb.Picture -> fetched.type
                else -> "text/html"
            }

            got[address] = if (kept + size <= keeps) fetched.also { kept += size } else FromTheWeb.LetGo(type)
        }

        return fetched
    }
}

/**
 * The app's own tools for the web and files, made for one turn: reading a
 * page (web_fetch), a picture from the web onto an idea
 * (picture_from_web), showing the AI an idea's picture or file (look_at),
 * and putting a file of the conversation onto an idea (attach_to_idea).
 *
 * The web is read only while the person lets the assistant use it, and the
 * engine takes these two away from a conversation that read a private map:
 * an address is read only when the conversation brought it exactly as
 * written ([ToolCallContext.seen]), only on the public internet
 * ([WebPages]), and at most [PAGES_A_TURN] a turn. Changes go through
 * Orbit's own update_node, or the map's screen, as the map tools' do.
 */
internal class WebAndFileTools(
    private val app: AppTools,
    private val place: TurnPlace,
    private val allowances: Allowances,
    private val mapTools: List<AssistantTool>,
    private val pages: TurnPages,
) {
    /** The turn's update_node, which puts a picture on an idea, on the map on screen or on its text, as any change of the map tools'. */
    private val updateNode = mapTools.firstOrNull { it.definition.name == UPDATE_NODE }

    /** Whether update_node takes `map` this turn: other maps are in reach. */
    private val takesMap = updateNode?.definition?.inputSchema?.get("properties")?.let { it as? JsonObject }?.containsKey(MAP_FIELD) == true

    fun offered(): List<AssistantTool> {
        val reading = if (place.mapId != null || allowances.readOtherMaps) listOf(LookAt()) else emptyList()
        val changing = if (updateNode != null) listOf(AttachToIdea()) else emptyList()

        val web = when {
            !allowances.web -> emptyList()
            updateNode != null -> listOf(WebFetch(), PictureFromWeb())
            else -> listOf(WebFetch())
        }

        return reading + changing + web
    }

    /** The map a call on an idea is for, in reach, or why not: none for a map that isn't given as a map's id ([misgiven]). */
    private fun mapOf(input: JsonObject): Pair<String?, MapSummary?> {
        val mapId = if (input.misgiven(MAP_FIELD)) null else input.text(MAP_FIELD) ?: place.mapId
        return mapId to mapId?.let { app.reachable(it, allowances) }
    }

    /** The question before changing a map other than the conversation's, once a conversation for each. */
    private fun changing(input: JsonObject): Approval? {
        val (mapId, map) = mapOf(input)

        if (mapId == null || mapId == place.mapId || map == null || !allowances.changeOtherMaps) {
            return null
        }

        return Approval.ChangeOtherMap(mapId, map.title)
    }

    /**
     * Puts the picture `src`, in map `map`'s folder, on idea `nodeId`, through
     * the turn's update_node: on the map's screen or its text, as any change
     * of the map tools', its step `kind`.
     */
    private suspend fun setPicture(map: MapSummary, nodeId: String, src: String, alt: String?, context: ToolCallContext, kind: StepKind): ToolOutcome {
        val tool = updateNode ?: return refused(kind, "Pictures can't be put on ideas in this conversation.", map.id, StepFailure.NotAllowed)

        // Another map's idea only through update_node's own map field: never this map's idea of the same id.
        if (map.id != place.mapId && !takesMap) {
            return refused(kind, "The person lets the assistant change only this map: leave out map. Nothing changed.", map.id, failure = StepFailure.NotAllowed)
        }

        val image = JsonObject(mapOf("src" to JsonPrimitive(src)) + (alt?.let { mapOf("alt" to JsonPrimitive(it)) } ?: emptyMap()))
        val fields = mapOf("node_id" to JsonPrimitive(nodeId), "image" to image) + if (takesMap && map.id != place.mapId) mapOf(MAP_FIELD to JsonPrimitive(map.id)) else emptyMap()

        val outcome = try {
            tool.run(JsonObject(fields), context)
        } catch (taken: MapTaken) {
            // Another conversation works on the map: nothing was sent.
            notJoined(map.id, src, mayHaveLanded = false)
            throw taken
        } catch (failed: Throwable) {
            notJoined(map.id, src, mayHaveLanded = true)
            throw failed
        }

        // A change that didn't go through takes back the picture it would have put on the map, unless its page didn't answer.
        if (!outcome.ok) {
            notJoined(map.id, src, mayHaveLanded = outcome.step.failure in MAYBE_LANDED)
        }

        return outcome.copy(step = outcome.step.copy(kind = kind))
    }

    /**
     * What was copied into map `mapId` for a change that didn't go through
     * (`src`): it takes none of the map's room, whatever happens to the turn
     * ([MapMediaIn.notJoined]).
     */
    private suspend fun notJoined(mapId: String, src: String, mayHaveLanded: Boolean) = withContext(NonCancellable) {
        app.media.notJoined(mapId, src, mayHaveLanded)
    }

    private inner class WebFetch : AssistantTool {
        override val definition = ToolDefinition(
            name = WEB_FETCH,
            description = "Read a web page: its title, its address and its text, as markdown, with its links and pictures. Only an address that came from this conversation (from the person, a map, a file, a search or a page you read), exactly as written there, and only on the public internet, over HTTPS (an http address is read over HTTPS); at most $PAGES_A_TURN addresses a turn. A long page comes in parts: call again with start to read on.",
            inputSchema = schemaOf(
                listOf(
                    Field("url", "string", "The page's address, exactly as it came into the conversation.", required = true),
                    Field("start", "integer", "Where to go on reading a long page from, as the last part said. Leave out to read it from its start.", minimum = 0),
                ),
            ),
            readOnly = true,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step =
            Step(StepKind.ReadPage, listOfNotNull(input.text("url")?.let { it.toHttpUrlOrNull()?.host ?: it }), status = StepStatus.Running)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val url = input.text("url") ?: return refused(StepKind.ReadPage, "web_fetch needs url: the page's address.", failure = StepFailure.LeftOut)
            val host = url.toHttpUrlOrNull()?.host ?: url

            if (!context.seen(url)) {
                return refused(StepKind.ReadPage, unseen(url), failure = StepFailure.AddressNotSeen)
            }

            // Without the web from the call that read a private map on, this one's included.
            if (!context.allowances.web) {
                return refused(StepKind.ReadPage, WEB_OFF, failure = StepFailure.NotAllowed)
            }

            if (!pages.has(url) && pages.count() >= PAGES_A_TURN) {
                return refused(StepKind.ReadPage, tooManyPages(), failure = StepFailure.TooManyAddresses)
            }

            val read = when (val got = fetchOnce(url)) {
                is FromTheWeb.Failed -> return refused(StepKind.ReadPage, got.why, failure = StepFailure.WebUnreachable)
                is FromTheWeb.Picture -> return refused(StepKind.ReadPage, "That address holds ${got.type}, not a page: picture_from_web puts a picture on an idea.", failure = StepFailure.NotTaken)
                is FromTheWeb.LetGo -> return refused(StepKind.ReadPage, letGo(), failure = StepFailure.TooManyAddresses)
                is FromTheWeb.Page -> got
            }

            val page = read.page

            val start = (input.whole("start") ?: 0).coerceIn(0, page.text.length)
            val part = page.text.substring(start, minOf(page.text.length, start + PAGE_CHARACTERS))
            val end = start + part.length

            val text = buildString {
                page.title?.let { append("Title: ").append(it).append('\n') }
                append("Address: ").append(read.address ?: url).append('\n')

                if (start > 0) {
                    append("From character ").append(start).append(" of ").append(page.text.length).append(":\n")
                }

                append('\n').append(part.ifBlank { "(The page has no text to read.)" })

                if (end < page.text.length) {
                    append("\n\n[The page goes on: call web_fetch again with start: ").append(end).append(" to read on (").append(page.text.length).append(" characters in all).]")
                }

                read.note?.let { append("\n\n[").append(it).append(']') }
            }

            return ToolOutcome(ok = true, text = text, changed = false, step = Step(StepKind.ReadPage, listOf(page.title ?: host)))
        }
    }

    private inner class PictureFromWeb : AssistantTool {
        override val definition = ToolDefinition(
            name = PICTURE_FROM_WEB,
            description = "Put a picture from the web on an idea: Orbit downloads it, keeps a copy in the map, cleaned of everything but the picture, and shows it on the idea. Only an address that came from this conversation, exactly as written there, and only on the public internet, over HTTPS. It counts among the turn's $PAGES_A_TURN addresses.",
            inputSchema = schemaOf(
                listOf(
                    Field("node_id", "string", "The idea to put it on, by its id.", required = true),
                    Field("url", "string", "The picture's address, exactly as it came into the conversation.", required = true),
                    Field("alt", "string", "What the picture shows, for people who can't see it."),
                ) + if (takesMap) listOf(Field(MAP_FIELD, "string", "The map the idea is on, by its id from list_maps. Leave out for this conversation's map.")) else emptyList(),
            ),
            readOnly = false,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step =
            Step(StepKind.SetPicture, listOfNotNull(input.text("node_id")), mapId = mapOf(input).second?.id, status = StepStatus.Running)

        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? = changing(input)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            if (input.misgiven(MAP_FIELD)) {
                return refused(StepKind.SetPicture, mapNotAnId(PICTURE_FROM_WEB), failure = StepFailure.NotTaken)
            }

            val (mapId, map) = mapOf(input)
            mapId ?: return refused(StepKind.SetPicture, "picture_from_web needs map: the id, from list_maps, of the map the idea is on.", failure = StepFailure.LeftOut)
            map ?: return refused(StepKind.SetPicture, noMapWithId(mapId), failure = StepFailure.MapNotHere)

            if (map.id != place.mapId && !allowances.changeOtherMaps) {
                return refused(StepKind.SetPicture, "The person lets the assistant change only this map: leave out map. Nothing changed.", map.id, failure = StepFailure.NotAllowed)
            }

            val nodeId = input.text("node_id") ?: return refused(StepKind.SetPicture, "picture_from_web needs node_id: the idea to put it on.", map.id, failure = StepFailure.LeftOut)
            val url = input.text("url") ?: return refused(StepKind.SetPicture, "picture_from_web needs url: the picture's address.", map.id, failure = StepFailure.LeftOut)

            if (!context.allowances.web) {
                return refused(StepKind.SetPicture, WEB_OFF, map.id, failure = StepFailure.NotAllowed)
            }

            if (!context.seen(url)) {
                return refused(StepKind.SetPicture, unseen(url), map.id, StepFailure.AddressNotSeen)
            }

            if (!pages.has(url) && pages.count() >= PAGES_A_TURN) {
                return refused(StepKind.SetPicture, tooManyPages(), map.id, StepFailure.TooManyAddresses)
            }

            // Another map's idea only through update_node's own map field, checked before anything is downloaded or kept.
            if (map.id != place.mapId && !takesMap) {
                return refused(StepKind.SetPicture, "The person lets the assistant change only this map: leave out map. Nothing changed.", map.id, failure = StepFailure.NotAllowed)
            }

            val picture = when (val got = fetchOnce(url)) {
                is FromTheWeb.Failed -> return refused(StepKind.SetPicture, got.why, map.id, StepFailure.WebUnreachable)
                is FromTheWeb.Page -> return refused(StepKind.SetPicture, "That address holds a page, not a picture. Nothing changed.", map.id, StepFailure.NotTaken)
                is FromTheWeb.LetGo -> return refused(StepKind.SetPicture, letGo(), map.id, StepFailure.TooManyAddresses)
                is FromTheWeb.Picture -> got
            }

            if (picture.cut) {
                return refused(StepKind.SetPicture, "That picture is bigger than ${PICTURE_BYTES / 1024 / 1024} MB, so it wasn't kept. Nothing changed.", map.id, StepFailure.NotTaken)
            }

            // Stopped while it came: nothing is kept.
            ensureGoing()

            val src = try {
                withContext(NonCancellable) { app.media.picture(map.id, picture.bytes) }
            } catch (refused: MediaRefusedException) {
                return refused(StepKind.SetPicture, "${refused.message} Nothing changed.", map.id, StepFailure.MapNotChanged)
            } catch (failed: IOException) {
                return refused(StepKind.SetPicture, "That picture couldn't be kept: it may not be one Android can draw. Nothing changed.", map.id, StepFailure.CouldNotDo)
            }

            return setPicture(map, nodeId, src, input.text("alt"), context, StepKind.SetPicture)
        }
    }

    private inner class LookAt : AssistantTool {
        override val definition = ToolDefinition(
            name = LOOK_AT,
            description = "Look at one of a map's own pictures or files, as read_node names them (media/…): a picture, a video's poster, or a file such as a PDF or a text, shown to you with the result. A file Orbit can't clean of what it may carry besides what it shows (an author, a place, dates) is sent only if the person says so. Videos and sounds can't be sent.",
            inputSchema = schemaOf(
                listOf(Field("file", "string", "The picture or file, as read_node names it: media/….", required = true)) +
                    if (allowances.readOtherMaps) listOf(Field(MAP_FIELD, "string", "The map it's in, by its id from list_maps. Leave out for this conversation's map.")) else emptyList(),
            ),
            readOnly = true,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step {
            val name = input.text("file")?.substringAfterLast('/')
            val kind = if (name != null && AssistantFiles.typeOf(name, null).startsWith("image/")) StepKind.LookedAtPicture else StepKind.ReadFile
            return Step(kind, listOfNotNull(name), mapId = lookable(input)?.id, status = StepStatus.Running)
        }

        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? {
            val found = found(input) ?: return null
            // Asked only for what will really be sent: a PDF this AI takes. Pictures go drawn again, texts as their words.
            return if (found.type == "application/pdf" && context.reads(found.type)) Approval.SendUncleaned(found.label, UncleanedKind.Document) else null
        }

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val given = input.text("file") ?: return refused(StepKind.ReadFile, "look_at needs file: the picture or file, as read_node names it.", failure = StepFailure.LeftOut)

            if (input.misgiven(MAP_FIELD)) {
                return refused(StepKind.ReadFile, mapNotAnId(LOOK_AT), failure = StepFailure.NotTaken)
            }

            val mapId = input.text(MAP_FIELD) ?: place.mapId ?: return refused(StepKind.ReadFile, "look_at needs map: the id, from list_maps, of the map it's in.", failure = StepFailure.LeftOut)

            if (mapId != place.mapId && !allowances.readOtherMaps) {
                return refused(StepKind.ReadFile, "The person lets the assistant read only this map: leave out map.", failure = StepFailure.NotAllowed)
            }

            val map = app.reachable(mapId, allowances) ?: return refused(StepKind.ReadFile, noMapWithId(mapId), failure = StepFailure.MapNotHere)
            context.touched(map.id, changed = false, private = map.metadata.isPrivate)
            val found = found(input) ?: return refused(StepKind.ReadFile, "“${map.title}” has no picture or file \"$given\". read_node names an idea's (media/…).", map.id, StepFailure.NoSuchFile)
            val kind = if (found.picture) StepKind.LookedAtPicture else StepKind.ReadFile

            val why = when {
                found.type.startsWith("video/") || found.type.startsWith("audio/") -> "“${found.label}” is a video or a sound, which can't be sent: look at its poster, if read_node names one."
                !found.picture && found.type != "application/pdf" && !found.text -> "“${found.label}” is a kind of file no AI here reads: only pictures, PDFs and text files go."
                found.picture && !context.reads(found.type) -> "This AI can't look at pictures, so “${found.label}” wasn't sent."
                !context.reads(found.type) -> "This AI can't take “${found.label}” (${found.type}) in a tool's result, so it wasn't sent."
                found.file.length() > if (found.picture) PICTURE_BYTES else FILE_FOR_THE_AI -> "“${found.label}” is too big to send."
                else -> null
            }

            why?.let { return refused(kind, it, map.id, StepFailure.CouldNotDo) }

            val bytes = try {
                withContext(Dispatchers.IO) { found.file.readBytes() }
            } catch (unreadable: IOException) {
                return refused(kind, "“${found.label}” couldn't be read.", map.id, StepFailure.CouldNotDo)
            }

            var left: Int? = null

            val attachment = when {
                found.picture -> app.pictures.of(found.label, bytes) ?: return refused(kind, "“${found.label}” couldn't be read as a picture.", map.id, StepFailure.CouldNotDo)
                found.text -> textForTheAi(found.label, bytes).let { (text, cut) -> left = cut; Attachment(found.label, "text/plain", text) }
                else -> Attachment(found.label, found.type, bytes)
            }

            // A text cut short says so, to the AI and in the conversation (the step's count: the characters left out).
            val cut = left?.let { " It's cut: its last $it characters weren't sent." }.orEmpty()
            val step = Step(kind, listOf(found.label), count = left, mapId = map.id)
            return ToolOutcome(ok = true, text = "Here is “${found.label}”, from “${map.title}”.$cut", changed = false, step = step, attachments = listOf(attachment))
        }

        /** The map look_at may read, in reach. */
        private fun lookable(input: JsonObject): MapSummary? {
            val mapId = (if (input.misgiven(MAP_FIELD)) null else input.text(MAP_FIELD) ?: place.mapId) ?: return null
            return if (mapId != place.mapId && !allowances.readOtherMaps) null else app.reachable(mapId, allowances)
        }

        /**
         * The file `input` names in its map's folder: one the map's own text
         * points at, by its name there (with or without `media/`), never any
         * other file of the phone's; with the name the person knows it by.
         */
        private suspend fun found(input: JsonObject): Found? {
            val map = lookable(input) ?: return null
            val name = input.text("file")?.removePrefix("./")?.removePrefix("$MEDIA_DIRECTORY/") ?: return null

            val markdown = try {
                app.maps.read(map.id)
            } catch (unreadable: IOException) {
                return null
            }

            val named = MediaNames.references(markdown).map { it.removePrefix("$MEDIA_DIRECTORY/") } + fileNamesIn(markdown).map { it.removePrefix("$MEDIA_DIRECTORY/") }

            if (name !in named || name.contains('/') || name.contains('\\') || name.startsWith(".")) {
                return null
            }

            val file = File(app.maps.folder(map.id), "$MEDIA_DIRECTORY/$name").takeIf { it.isFile } ?: return null
            val label = fileLabelsIn(markdown)["$MEDIA_DIRECTORY/$name"] ?: fileLabelsIn(markdown)[name] ?: name
            val type = AssistantFiles.typeOf(name, null)
            return Found(file, label, type, type.startsWith("image/"), type.startsWith("text/") || type == "application/json")
        }
    }

    /** A map's own file look_at found: where it is, the name the person knows it by, its kind, and whether it's a picture (drawn again clean) or text (sent as words). */
    private class Found(val file: File, val label: String, val type: String, val picture: Boolean, val text: Boolean)

    private inner class AttachToIdea : AssistantTool {
        override val definition = ToolDefinition(
            name = ATTACH_TO_IDEA,
            description = "Put a file the person added to this conversation on an idea, as adding one by hand does: a picture becomes the idea's picture, any other file joins its files (on a map on screen: open_map first otherwise). It counts against the map's room for files.",
            inputSchema = schemaOf(
                listOf(
                    Field("node_id", "string", "The idea to put it on, by its id.", required = true),
                    Field("file", "string", "The file's name, as this conversation names it.", required = true),
                ) + if (takesMap) listOf(Field(MAP_FIELD, "string", "The map the idea is on, by its id from list_maps. Leave out for this conversation's map.")) else emptyList(),
            ),
            readOnly = false,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step =
            Step(StepKind.AttachedFile, listOfNotNull(input.text("file"), input.text("node_id")), mapId = mapOf(input).second?.id, status = StepStatus.Running)

        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? = changing(input)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            if (input.misgiven(MAP_FIELD)) {
                return refused(StepKind.AttachedFile, mapNotAnId(ATTACH_TO_IDEA), failure = StepFailure.NotTaken)
            }

            val (mapId, map) = mapOf(input)
            mapId ?: return refused(StepKind.AttachedFile, "attach_to_idea needs map: the id, from list_maps, of the map the idea is on.", failure = StepFailure.LeftOut)
            map ?: return refused(StepKind.AttachedFile, noMapWithId(mapId), failure = StepFailure.MapNotHere)

            if (map.id != place.mapId && !allowances.changeOtherMaps) {
                return refused(StepKind.AttachedFile, "The person lets the assistant change only this map: leave out map. Nothing changed.", map.id, failure = StepFailure.NotAllowed)
            }

            val nodeId = input.text("node_id") ?: return refused(StepKind.AttachedFile, "attach_to_idea needs node_id: the idea to put it on.", map.id, failure = StepFailure.LeftOut)
            val name = input.text("file") ?: return refused(StepKind.AttachedFile, "attach_to_idea needs file: the name of a file the person added.", map.id, failure = StepFailure.LeftOut)
            val files = context.files()

            val file = files.lastOrNull { it.name == name } ?: files.lastOrNull { it.name.equals(name, ignoreCase = true) } ?: return refused(
                StepKind.AttachedFile,
                if (files.isEmpty()) "The person hasn't added any file to this conversation." else "No file of this conversation is called \"$name\": it has ${files.joinToString(", ") { "“${it.name}”" }}.",
                map.id,
                StepFailure.NoSuchFile,
            )

            // The AI finds it by the name Orbit gave it, and is only ever told that one; the idea and the step get the person's own file, by its own name.
            val own = file.own
            // Stopped while it was looked for: nothing is copied.
            ensureGoing()

            if (own.isPicture) {
                val src = try {
                    withContext(NonCancellable) { app.media.picture(map.id, own.bytes) }
                } catch (refused: MediaRefusedException) {
                    return refused(StepKind.AttachedFile, "${refused.message} Nothing changed.", map.id, StepFailure.MapNotChanged)
                } catch (failed: IOException) {
                    return refused(StepKind.AttachedFile, "“${file.name}” couldn't be kept as a picture. Nothing changed.", map.id, StepFailure.CouldNotDo)
                }

                return setPicture(map, nodeId, src, null, context, StepKind.SetPicture).let { it.copy(step = it.step.copy(names = listOf(own.name) + it.step.names)) }
            }

            val screen = app.screenOf(map.id)?.takeIf { it.text() != null } ?: return refused(StepKind.AttachedFile, "“${map.title}” isn't on screen: open it with open_map first, then try again. Nothing changed.", map.id, StepFailure.NotOnScreen)
            val idea = screen.idea(nodeId) ?: return refused(StepKind.AttachedFile, "“${map.title}” has no idea \"$nodeId\", or several have that title. Read it for its ids.", map.id, StepFailure.NoSuchIdea)

            val added = try {
                withContext(NonCancellable) { app.media.file(map.id, own.name, own.mediaType, own.bytes) }
            } catch (refused: MediaRefusedException) {
                return refused(StepKind.AttachedFile, "${refused.message} Nothing changed.", map.id, StepFailure.MapNotChanged)
            } catch (failed: IOException) {
                return refused(StepKind.AttachedFile, "“${file.name}” couldn't be kept in the map. Nothing changed.", map.id, StepFailure.CouldNotDo)
            }

            var sent = false

            val answer = try {
                // What's being typed on the map saved first, so the version kept holds it, and the turn's Undo never takes it back.
                screen.saveTyping()
                context.beforeChanging(map.id)
                ensureGoing()
                sent = true
                withContext(NonCancellable) { screen.attach(idea.id, added) }
            } catch (taken: MapTaken) {
                notJoined(map.id, added.src, mayHaveLanded = false)
                throw taken
            } catch (stopped: CancellationException) {
                // Stopped before it went, the copy goes; given up on as it went, it takes none of the map's room, and stays for the tidying up.
                notJoined(map.id, added.src, mayHaveLanded = sent)
                throw stopped
            }

            // Refused before the page had it, the copy goes; one whose page may hold it yet stays for the tidying up.
            if (!answer.ok) {
                notJoined(map.id, added.src, mayHaveLanded = answer.refused == null)
                return refused(StepKind.AttachedFile, answer.text.ifBlank { "“${map.title}” isn't on screen any more: open it with open_map, then try again." }, map.id, StepFailure.NotOnScreen)
            }

            context.touched(map.id, changed = true, private = map.metadata.isPrivate)
            val step = Step(StepKind.AttachedFile, listOf(own.name, idea.name), mapId = map.id, nodeIds = listOf(idea.id))
            // With the text it was made on, as the map tools' changes: the turn's Undo takes the file back with the rest.
            val changes = answer.markdown?.let { listOf(MapChange(map.id, revisionOf(it), answer.base?.let(::revisionOf))) }.orEmpty()
            return ToolOutcome(ok = true, text = "Put “${file.name}” among “${idea.name}”'s files.", changed = true, step = step, changes = changes)
        }
    }

    /** What `url` came to this turn: fetched once, as a page or a picture, whichever it is, and never again this turn. */
    private suspend fun fetchOnce(url: String): FromTheWeb = pages.fetch(url) {
        val got = app.web.fetch(url, { it in PAGE_TYPES || it in PICTURE_TYPES }) { type -> if (type in PICTURE_TYPES) PICTURE_BYTES else PAGE_BYTES }

        if (got.mediaType in PICTURE_TYPES) {
            FromTheWeb.Picture(got.mediaType, got.bytes, got.cut)
        } else {
            val note = if (got.cut) "The page is longer than ${PAGE_BYTES / 1024 / 1024} MB: only its start was read." else null
            FromTheWeb.Page(readPage(got), got.url.toString().takeIf { it != url }?.let { "$it (from $url)" }, note)
        }
    }

    /** A page's text, read on another thread and stopped as the turn is. */
    private suspend fun readPage(fetched: FetchedPage): ReadPage {
        val text = PageText.decode(fetched.bytes, fetched.charset)

        return withContext(Dispatchers.Default) {
            val reading = currentCoroutineContext()
            if (fetched.mediaType == "text/html" || fetched.mediaType == "application/xhtml+xml") PageText.of(text, fetched.url) { reading.ensureActive() } else PageText.plain(text)
        }
    }

    private fun letGo() = "That address was read already this turn, and Orbit doesn't keep it to read again: work from what came of it, or ask the person to go on in a new question."

    private fun unseen(url: String) =
        "$url didn't come from this conversation, so Orbit won't read it. Use an address that came from this conversation (from the person, a map, a file, a search or a page you read), exactly as it was written there."

    private companion object {
        const val WEB_OFF = "The web is off in this conversation: it has read a private map, so nothing of it goes to the web. Nothing was read."
    }

    private fun tooManyPages() = "This turn has read $PAGES_A_TURN pages from the web already: say what you found, and ask the person before reading more."
}

/** Where the app's tools copy what comes into a map: a picture, cleaned and drawn again, or a file for an idea, each within the map's room. */
interface MapMediaIn {
    /** Copies picture `bytes` into map `mapId`'s folder, as pictures coming in are: where its text points at it (`media/…`). */
    suspend fun picture(mapId: String, bytes: ByteArray): String

    /** Copies a file into map `mapId`'s folder for one of its ideas. */
    suspend fun file(mapId: String, name: String, type: String?, bytes: ByteArray): MapFile

    /**
     * What was copied into map `mapId` (`src`, `media/…`) for a change that
     * didn't go through: taken back, unless the map's text points at it
     * ([MapRepository.takeBack]); or, when the change `mayHaveLanded` (its
     * page didn't answer, or its save went into the map's history), let go
     * of, so it takes none of the map's room, for the tidying up to delete
     * once nothing points at it ([MapRepository.letGo]).
     */
    suspend fun notJoined(mapId: String, src: String, mayHaveLanded: Boolean) = Unit

    companion object {
        /** The maps' own intake ([MapRepository.addPicture], [MapRepository.addFile]), as adding them by hand copies them. */
        fun of(maps: MapRepository) = object : MapMediaIn {
            override suspend fun picture(mapId: String, bytes: ByteArray): String = maps.addPicture(mapId, bytes).src

            override suspend fun file(mapId: String, name: String, type: String?, bytes: ByteArray): MapFile = maps.addFile(mapId, name, type, bytes).let { MapFile(it.src, it.name, it.type, it.size) }

            override suspend fun notJoined(mapId: String, src: String, mayHaveLanded: Boolean) {
                if (mayHaveLanded) {
                    maps.letGo(mapId, listOf(src))
                } else {
                    maps.takeBack(mapId, listOf(src))
                }
            }
        }
    }
}
