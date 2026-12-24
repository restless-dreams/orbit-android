package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.IdeaPlace
import com.hyuchia.orbit.data.IdeaWords
import com.hyuchia.orbit.data.LinkResult
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.MapTags
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.ui.foldCase
import com.hyuchia.orbit.ui.searchWords
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How many maps list_maps lists unless asked for fewer, and at most. */
private const val LISTED = 50
private const val LISTED_AT_MOST = 200

/** How many maps search_maps gives, and how many of each one's ideas. */
private const val FOUND_MAPS = 12
private const val FOUND_IDEAS = 6

/** How much of a note's line a search hit quotes. */
private const val QUOTED = 140

/** The longest title a new map takes, as a title is a few words. */
private const val TITLE_LENGTH = 200

/** The center a new map is made with, before it's given its title by Orbit's own update_node, which checks what's written. */
private const val NEW_CENTER = "New map"

/** Its id, as Orbit gives one to that title. */
private const val NEW_CENTER_ID = "new-map"

/** When a map was changed, as the AI reads it. */
private val CHANGED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

/** An id Orbit gave the second or a later idea with one title (`flights-2`), and the one it tells apart. */
private val NUMBERED = Regex("""^(.*)-(\d+)$""")

private const val LIST_MAPS = "list_maps"
private const val SEARCH_MAPS = "search_maps"
private const val CREATE_MAP = "create_map"
private const val OPEN_MAP = "open_map"
private const val LINK_TO_MAP = "link_to_map"
private const val MAKE_MAP_OF_ITS_OWN = "make_map_of_its_own"

/**
 * The app's own tools on maps, made for one turn: finding the person's maps
 * (list_maps, search_maps), making one (create_map), showing one
 * (open_map), and links between maps (link_to_map, make_map_of_its_own).
 * Which are offered follows what the person lets the assistant do: none of
 * them while it may read only this map; making maps and changing other maps'
 * ideas only while it may change other maps.
 */
internal class MapAppTools(private val app: AppTools, private val place: TurnPlace, private val allowances: Allowances, private val addresses: TurnAddresses) {
    /** Private maps may come in: the person lets them, and the tools take [PRIVATE_FIELD]. */
    private val privateOffered = allowances.privateMaps

    fun offered(): List<AssistantTool> {
        if (!allowances.readOtherMaps) {
            return emptyList()
        }

        // Linking writes the target's id into it, so it's a change of another map, as making one is.
        val reading = listOf(ListMaps(), SearchMaps(), OpenMap())
        return if (allowances.changeOtherMaps) reading + LinkToMap() + CreateMap() + MakeMapOfItsOwn() else reading
    }

    fun instructions(): String {
        if (!allowances.readOtherMaps) {
            return ""
        }

        val lines = mutableListOf(
            "- list_maps lists the person's maps with their ids, and search_maps finds words across them, with each idea's place; open_map shows one on screen when the person asks to see it. Calls without map always work on this conversation's map, whatever is on screen.",
        )

        if (allowances.changeOtherMaps) {
            lines += "- link_to_map links an idea of a map on screen to another map, or to an idea in it: a tap on it goes there. Link ideas of one map with update_node's link, #id."
            lines += "- create_map makes a new map, with its ideas from an outline; make_map_of_its_own moves an idea's branch into a map of its own, the idea staying as a link to it."
        }

        if (privateOffered) {
            // Said so it can't be read backwards (an AI once told the person that reading one "puts this conversation on this phone's storage"),
            // with what sets it off: a list or a search that brings one in, its title alone, as much as a read.
            lines += "- Private maps come into list_maps and search_maps only with $PRIVATE_FIELD. " +
                "Pass it only when the person's question is about private maps, and then without asking first: the person let them in under Settings. " +
                "As soon as a list, a search or a read brings in a private map (its title is enough), Orbit stops saving this conversation: " +
                "it deletes the copy on this phone and keeps the conversation only in memory, until private maps lock. " +
                "It also switches the web off for the rest of the conversation: no searches, and no pages read."
        }

        return lines.joinToString("\n")
    }

    /** The private field, where private maps may come in. */
    private fun privateField(what: String): List<Field> =
        if (privateOffered) listOf(Field(PRIVATE_FIELD, "boolean", "true to $what private maps too. Leave out unless the person's question needs them.")) else emptyList()

    /** Whether a call lets private maps in: asked for, and let in by the person. */
    private fun withPrivate(input: JsonObject): Boolean = privateOffered && input.flag(PRIVATE_FIELD) == true

    /** The maps a call may see now: none locked, a private one only when asked for and let in, never one in the trash. */
    private fun visible(input: JsonObject): List<MapSummary>? {
        val private = withPrivate(input)
        return app.maps.maps.value?.filter { map -> app.inReach(map, allowances) && (private || !map.metadata.isPrivate) }
    }

    /** The map a call names with `field`, in reach, or why not. */
    private fun named(input: JsonObject, field: String = MAP_FIELD): Pair<String, MapSummary?>? {
        val mapId = input.text(field) ?: return null
        return mapId to app.reachable(mapId, allowances)
    }

    /** The map a call on an idea is for: the one it names, or the turn's when it leaves it out; none when it gives one that isn't a map's id ([misgiven]). */
    private fun targetOf(input: JsonObject): String? = if (input.misgiven(MAP_FIELD)) null else input.text(MAP_FIELD) ?: place.mapId

    /** "“Trip” (id: trip)", as the AI reads a map. */
    private fun MapSummary.named(): String = "“${title}” (id: $id)"

    private inner class ListMaps : AssistantTool {
        override val definition = ToolDefinition(
            name = LIST_MAPS,
            description = "List the person's maps, the latest changed first: each with its title, id, tags, how many ideas it has and when it was changed. The map tools and open_map take these ids.",
            inputSchema = schemaOf(
                listOf(
                    Field("tag", "string", "Only maps with this tag."),
                    Field("title", "string", "Only maps with every one of these words in their title, in any case, with or without accents."),
                    Field("limit", "integer", "How many to list, at most: $LISTED unless you say.", minimum = 1),
                ) + privateField("list"),
            ),
            readOnly = true,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step =
            Step(StepKind.ListedMaps, listOfNotNull(input.text("tag"), input.text("title")), status = StepStatus.Running)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val all = visible(input) ?: return refused(StepKind.ListedMaps, MAPS_LOADING)
            val tag = input.text("tag")
            val words = searchWords(input.text("title").orEmpty())

            val listed = all
                .filter { map -> tag == null || map.outline.tags.any { MapTags.key(it) == MapTags.key(tag) } }
                .filter { map -> foldCase(map.title).let { title -> words.all { it in title } } }
                .sortedByDescending { it.modified }

            val limit = (input.whole("limit") ?: LISTED).coerceIn(1, LISTED_AT_MOST)
            val shown = listed.take(limit)
            // Every map counted is touched, those past the limit too: the count says they're there.
            listed.forEach { context.touched(it.id, changed = false, private = it.metadata.isPrivate) }

            val text = buildString {
                append(if (listed.isEmpty()) "No maps match." else "${listed.size} map${if (listed.size == 1) "" else "s"}, the latest changed first:")

                for (map in shown) {
                    append("\n- ").append(describe(map))
                }

                if (listed.size > shown.size) {
                    append("\n…and ${listed.size - shown.size} more: narrow it with tag or title, or raise limit.")
                }
            }

            val step = Step(StepKind.ListedMaps, listOfNotNull(tag, input.text("title")), count = listed.size)
            return ToolOutcome(ok = true, text = text, changed = false, step = step)
        }

        private fun describe(map: MapSummary): String = buildList {
            add(map.named())
            add("${map.outline.ideas} idea${if (map.outline.ideas == 1) "" else "s"}")

            if (map.outline.tags.isNotEmpty()) {
                add("tags: ${map.outline.tags.joinToString(", ")}")
            }

            add("changed ${CHANGED.format(Instant.ofEpochMilli(map.modified).atZone(app.zone()))}")

            if (map.id == place.mapId) {
                add("this conversation's map")
            }

            if (map.metadata.pinned) {
                add("pinned")
            }

            if (map.metadata.isPrivate) {
                add("private")
            }

            if (map.unreadable) {
                add("Orbit can't read all of it, so it can only be shown")
            }
        }.joinToString(" · ")
    }

    private inner class SearchMaps : AssistantTool {
        override val definition = ToolDefinition(
            name = SEARCH_MAPS,
            description = "Search the person's maps for words, as Home's search does: in titles, ideas, notes and tags, in any case, with or without accents. Returns each map that has every word, with the ideas that have them and where each is (the titles from the map's center to it). Pass an idea's title to the map tools, with the map's id as map, or read the map for its ids.",
            inputSchema = schemaOf(
                listOf(
                    Field("query", "string", "The words to look for: a map matches when it has every one.", required = true),
                    Field("tag", "string", "Only maps with this tag."),
                ) + privateField("search"),
            ),
            readOnly = true,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step = Step(StepKind.SearchedMaps, listOfNotNull(input.text("query")), status = StepStatus.Running)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val query = input.text("query") ?: return refused(StepKind.SearchedMaps, "search_maps needs query: the words to look for.", failure = StepFailure.LeftOut)
            val words = searchWords(query)
            val all = visible(input) ?: return refused(StepKind.SearchedMaps, MAPS_LOADING)
            val tag = input.text("tag")

            // Home's search: a map with every word in its title, its text or its tags; those with them in the title first.
            val matching = all.filter { map -> tag == null || map.outline.tags.any { MapTags.key(it) == MapTags.key(tag) } }.mapNotNull { map ->
                val title = foldCase(map.title)
                val text = foldCase(map.searchText)
                val tags = foldCase(map.outline.tags.joinToString("\n"))

                if (words.all { it in title || it in text || it in tags }) map to words.all { it in title } else null
            }.sortedWith(compareByDescending<Pair<MapSummary, Boolean>> { it.second }.thenByDescending { it.first.modified }).map { it.first }

            val found = matching.take(FOUND_MAPS)
            matching.forEach { context.touched(it.id, changed = false, private = it.metadata.isPrivate) }
            val text = StringBuilder(if (matching.isEmpty()) "No map has every one of those words. Try fewer or other words." else "${matching.size} map${if (matching.size == 1) " has" else "s have"} every word:")

            for (map in found) {
                text.append("\n\n").append(map.named())

                if (map.outline.tags.isNotEmpty()) {
                    text.append(" · tags: ").append(map.outline.tags.joinToString(", "))
                }

                val markdown = try {
                    app.maps.read(map.id)
                } catch (unreadable: IOException) {
                    null
                }

                for (hit in markdown?.let { ideasWith(it, words) }.orEmpty()) {
                    text.append("\n- ").append(hit)
                }
            }

            if (matching.size > found.size) {
                text.append("\n\n…and ${matching.size - found.size} more maps: add words to narrow it.")
            }

            return ToolOutcome(ok = true, text = text.toString(), changed = false, step = Step(StepKind.SearchedMaps, listOf(query), count = matching.size))
        }

        /**
         * The ideas of a map's `markdown` with `words`: those with every one in
         * their title and note first, then those with any; each with its place,
         * the titles from the center to it, and the line of its note that has
         * them, when its title doesn't.
         */
        private fun ideasWith(markdown: String, words: List<String>): List<String> {
            val ideas = MapText.searchable(markdown)
            val names = ideas.associate { it.path to it.name }

            val scored = ideas.mapNotNull { idea ->
                val title = foldCase(idea.name)
                val note = idea.note.map(::foldCase)
                val has = words.count { word -> word in title || note.any { word in it } }
                if (has == 0) null else Triple(idea, has, words.all { it in title })
            }.sortedWith(compareByDescending<Triple<IdeaWords, Int, Boolean>> { it.second }.thenByDescending { it.third })

            return scored.take(FOUND_IDEAS).map { (idea, _, inTitle) ->
                val path = (1..idea.path.size).map { names[idea.path.take(it)] ?: "…" }
                val where = (listOfNotNull(names[emptyList()]) + path).joinToString(" › ")
                val quote = if (inTitle) null else idea.note.firstOrNull { line -> words.any { it in foldCase(line) } }?.let { MapText.shorten(it, QUOTED) }
                if (quote == null) "“${idea.name}”, at $where" else "“${idea.name}”, at $where: “$quote”"
            }
        }
    }

    private inner class CreateMap : AssistantTool {
        override val definition = ToolDefinition(
            name = CREATE_MAP,
            description = "Make a new map: its center's title and icon, and its first ideas from an outline. Returns its id, for the map tools and open_map.",
            inputSchema = schemaOf(
                listOf(
                    Field("title", "string", "The map's title, on its center: a few words.", required = true),
                    Field("icon", "string", "An emoji shown before its title."),
                    Field("outline", "string", "Its first ideas, under its center, as add_nodes takes them: a markdown list, each item an idea, items indented under it its ideas, indented lines that aren't items its note. Leave out to make it with its center alone."),
                    Field("open", "boolean", "true to open it on screen once it's made."),
                ) + if (privateOffered) listOf(Field("private", "boolean", "true to make it a private map, as a map holding anything from a private map should be.")) else emptyList(),
            ),
            readOnly = false,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step = Step(StepKind.MadeMap, listOfNotNull(input.text("title")), status = StepStatus.Running)

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val title = input.text("title")?.replace(Regex("""\s+"""), " ") ?: return refused(StepKind.MadeMap, "create_map needs title: the map's title, a few words.", failure = StepFailure.LeftOut)

            if (title.length > TITLE_LENGTH) {
                return refused(StepKind.MadeMap, "That title is too long for a map: keep it to a few words, and put the rest in the outline. Nothing was made.", failure = StepFailure.NotTaken)
            }

            // A conversation that has been on, read or changed a private map makes only private maps, whatever the AI asks:
            // they may hold what it read. The AI's private only ever adds privacy.
            val onPrivateMap = place.mapId?.let { app.maps.summary(it)?.metadata?.isPrivate ?: true } == true
            val mustBePrivate = context.private || onPrivateMap
            val private = mustBePrivate || privateOffered && input.flag("private") == true

            if (private && !app.privateMapsOpen(allowances)) {
                return refused(StepKind.MadeMap, if (mustBePrivate) PRIVATE_CLOSED else PRIVATE_LOCKED, failure = StepFailure.NotAllowed)
            }

            // Made in memory first, on Orbit's own tools, which check what it's given as they check any change: nothing is
            // made until all of it went through.
            val centered = JsonObject(mapOf("node_id" to JsonPrimitive(NEW_CENTER_ID), "text" to JsonPrimitive(title)) + (input.text("icon")?.let { mapOf("icon" to JsonPrimitive(it)) } ?: emptyMap()))
            val start = MapText.newMap(NEW_CENTER, app.words, app.newMapStyle())
            val (named, allowedForTitle, notNamed) = onNewMap(start, "update_node", centered, context, emptyList())

            if (!named.ok) {
                return refused(StepKind.MadeMap, named.text.ifBlank { NOT_MADE }, failure = notNamed)
            }

            var markdown = named.markdown ?: start
            var allowed = allowedForTitle
            var added: MapToolAnswer? = null
            val outline = input.text("outline")

            if (outline != null) {
                // The center's id, as update_node gave it its title.
                val center = named.renamed.firstOrNull { it.from == NEW_CENTER_ID }?.to ?: NEW_CENTER_ID
                val adding = JsonObject(mapOf("parent_id" to JsonPrimitive(center), "outline" to JsonPrimitive(outline)))
                val (answer, allowedAfter, notAdded) = onNewMap(markdown, "add_nodes", adding, context, allowed)

                if (!answer.ok || answer.markdown == null) {
                    return refused(StepKind.MadeMap, "${answer.text.ifBlank { NOT_MADE }} No map was made.".trim(), failure = notAdded)
                }

                markdown = answer.markdown
                allowed = allowedAfter
                added = answer
            }

            // Stopped while it was made in memory: nothing is made.
            ensureGoing()
            // Never opened in the middle of a presentation or a study session, which opening it would end: it's made all the same.
            val opens = input.flag("open") == true && !app.presenting()

            val made = try {
                withContext(NonCancellable) { app.maps.add(markdown, isPrivate = private, randomId = true) }
            } catch (failed: IOException) {
                return refused(StepKind.MadeMap, "The phone couldn't keep the new map: its storage may be full, or a newer version of Orbit keeps the maps. Nothing was made.", failure = StepFailure.MapNotChanged)
            }

            addresses.add(made, allowed)
            context.touched(made, changed = true, private = private)
            val summary = app.maps.summary(made)
            val opened = opens

            if (opened) {
                app.openings.open(AssistantOpening(made, from = place.mapId, turn = context.turn))
            }

            val text = buildString {
                append("Made the map “").append(summary?.title ?: title).append("” (id: ").append(made).append(")")
                append(if (private) ", a private map." else ".")

                added?.text?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }

                if (opened) {
                    append(" It's opening on screen.")
                } else if (input.flag("open") == true) {
                    append(" It wasn't opened: the person is presenting or studying a map now, which opening it would end. Tell them, and open it once they're done if they still want it.")
                }
            }

            // Made in this turn: the turn's Undo sends it to the trash while it's as it was made.
            val written = withContext(NonCancellable) { runCatching { app.maps.read(made) }.getOrNull() } ?: markdown
            val step = Step(StepKind.MadeMap, listOf(summary?.title ?: title), count = added?.count, mapId = made)
            return ToolOutcome(ok = true, text = text, changed = true, step = step, changes = listOf(MapChange(made, revisionOf(written), made = true)))
        }

        /**
         * `name` carried out with `input` on a new map's `markdown`, on the
         * spare page, as Orbit's map tools carry a call out on a map's text: a
         * change that would fetch from addresses elsewhere is made only once
         * each was brought by the conversation, exactly as written, within the
         * turn's [ADDRESSES_A_TURN] (`allowed` so far, which it gives back with
         * those it let in). A page that failed has it tried once more on a new
         * one, when a new one may not fail ([onPage]), as for a map's text.
         */
        private suspend fun onNewMap(markdown: String, name: String, input: JsonObject, context: ToolCallContext, allowedBefore: List<String>): NewMapRun {
            var allowed = allowedBefore

            while (true) {
                val answer = try {
                    onPage { app.runner.run(markdown, name, input, allowed) }
                } catch (failed: PageException) {
                    return NewMapRun(MapToolAnswer(ok = false, text = if (failed.kind == PageException.Kind.TooOld) TOO_OLD else PAGE_FAILED), allowed, failureOf(failed))
                }

                if (answer.refused != "addresses") {
                    return NewMapRun(answer, allowed)
                }

                val brought = answer.needs.associateWith { broughtForm(it, it in answer.inText, context::seen) }
                val unseen = brought.filterValues { it == null }.keys.toList()

                if (unseen.isNotEmpty() || brought.values.all { it in allowed }) {
                    return NewMapRun(MapToolAnswer(ok = false, text = unfetched(unseen.ifEmpty { answer.needs })), allowed)
                }

                val adding = (allowed + brought.values.filterNotNull()).distinct()

                if (!context.allowances.web) {
                    return NewMapRun(MapToolAnswer(ok = false, text = NO_WEB_ON_MAPS), allowed, StepFailure.NotAllowed)
                }

                // A new map has none of them yet: each counts.
                if (addresses.count() + adding.size > ADDRESSES_A_TURN) {
                    return NewMapRun(MapToolAnswer(ok = false, text = tooManyAddresses(addresses.count())), allowed)
                }

                allowed = adding
            }
        }
    }

    private inner class OpenMap : AssistantTool {
        override val definition = ToolDefinition(
            name = OPEN_MAP,
            description = "Open one of the person's maps on screen, in place of the one open, as a tap on its card does; with idea, at that idea. Use it when they ask to see or go to a map.",
            inputSchema = schemaOf(
                listOf(
                    Field(MAP_FIELD, "string", "The map to open, by its id from list_maps.", required = true),
                    Field("idea", "string", "An idea to open it at, by its id or title."),
                ),
            ),
            readOnly = true,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step {
            val map = named(input)?.second
            return Step(StepKind.OpenedMap, listOfNotNull(map?.title), mapId = map?.id, status = StepStatus.Running)
        }

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            val (mapId, map) = named(input) ?: return refused(StepKind.OpenedMap, "open_map needs map: the id, from list_maps, of the map to open.", failure = StepFailure.LeftOut)
            map ?: return refused(StepKind.OpenedMap, noMapWithId(mapId), failure = StepFailure.MapNotHere)

            // Never in the middle of a presentation or a study session, which opening a map would end.
            if (app.presenting()) {
                return refused(StepKind.OpenedMap, "The person is presenting or studying a map now, and opening another would end it: tell them, and open it once they're done if they still want it.")
            }

            context.touched(map.id, changed = false, private = map.metadata.isPrivate)
            val given = input.text("idea")
            val screen = app.screenOf(map.id)

            // On screen already: it flies to the idea, as show_node does.
            if (screen != null && screen.text() != null) {
                app.openings.open(AssistantOpening(map.id, from = place.mapId, turn = context.turn))

                if (given == null) {
                    return opened(map, null, "“${map.title}” is open on screen.")
                }

                val idea = screen.idea(given) ?: return refused(StepKind.OpenedMap, noIdea(given, map), map.id, StepFailure.NoSuchIdea)
                val shown = screen.run("show_node", JsonObject(mapOf("node_id" to JsonPrimitive(idea.id))), emptyList())
                return opened(map, idea.name, if (shown.ok) "“${map.title}” is open on screen, at “${idea.name}”." else "“${map.title}” is open on screen; “${idea.name}” couldn't be shown.")
            }

            val found = given?.let { ideaOnText(map, it) ?: return refused(StepKind.OpenedMap, noIdea(given, map), map.id, StepFailure.NoSuchIdea) }
            app.openings.open(AssistantOpening(map.id, found?.path, found?.name, from = place.mapId, turn = context.turn))
            val drawn = waitForScreen(map.id)
            val at = found?.let { ", at “${it.name}”" }.orEmpty()
            return opened(map, found?.name, if (drawn) "Opened “${map.title}” on screen$at." else "Asked Orbit to open “${map.title}”$at: it's opening.")
        }

        /** What open_map answers: what it opened, and where the calls after it go, which opening a map doesn't change. */
        private fun opened(map: MapSummary, idea: String?, text: String): ToolOutcome {
            val turnMap = place.mapId?.let { app.maps.summary(it) }

            val calls = when {
                place.mapId == null -> " Calls still need map: pass map: \"${map.id}\" to work on “${map.title}”."
                place.mapId == map.id -> ""
                else -> " Calls without map still work on “${turnMap?.title ?: place.mapId}”, this conversation's map: pass map: \"${map.id}\" to work on “${map.title}”."
            }

            return ToolOutcome(ok = true, text = text + calls, changed = false, step = Step(StepKind.OpenedMap, listOfNotNull(map.title, idea), mapId = map.id))
        }

        /** Waits a while for map `mapId` to be drawn on a screen: whether it was. */
        private suspend fun waitForScreen(mapId: String): Boolean = withTimeoutOrNull(app.screenWait) {
            while (app.screenOf(mapId)?.text() == null) {
                delay(SCREEN_POLL_MILLIS)
            }

            true
        } ?: false
    }

    private inner class LinkToMap : AssistantTool {
        override val definition = ToolDefinition(
            name = LINK_TO_MAP,
            description = "Link an idea to another of the person's maps, or to an idea in it (which gets an id it is linked by): a tap on the idea then opens that map there, and the link holds as either is renamed. The idea must be on a map on screen. Links between ideas of one map are update_node's link, #id.",
            inputSchema = schemaOf(
                listOf(
                    Field("node_id", "string", "The idea to give the link, by its id on its map.", required = true),
                    Field(MAP_FIELD, "string", "The map the idea is on, by its id. Leave out for this conversation's map."),
                    Field("to_map", "string", "The map to link to, by its id from list_maps.", required = true),
                    Field("to_idea", "string", "An idea of to_map to link to, by its id or title there. Leave out to link to the whole map."),
                ),
            ),
            readOnly = false,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step {
            val source = targetOf(input)?.let { app.reachable(it, allowances) }
            val target = named(input, "to_map")?.second
            return Step(StepKind.LinkedMaps, listOfNotNull(input.text("node_id"), target?.title, input.text("to_idea")), mapId = source?.id, status = StepStatus.Running)
        }

        /** The maps it changes other than the conversation's, in reach: the idea's, and the one it links to, which gets an id. */
        private fun others(input: JsonObject): List<MapSummary> =
            listOfNotNull(targetOf(input), input.text("to_map")).distinct().filter { it != place.mapId }.mapNotNull { app.reachable(it, allowances) }
                // A private map is asked about first: the question names it, and makes the conversation private before anything else does.
                .sortedByDescending { it.metadata.isPrivate }

        /**
         * Asked once a conversation for each map it changes: the first the person hasn't let it change yet. One another
         * conversation's turn works on comes first, so the call fails before the person is asked about the other.
         */
        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? {
            val others = others(input)
            val map = others.firstOrNull { context.taken(it.id) } ?: others.firstOrNull { !context.approved(it.id) } ?: return null
            return Approval.ChangeOtherMap(map.id, map.title)
        }

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            if (input.misgiven(MAP_FIELD)) {
                return refused(StepKind.LinkedMaps, mapNotAnId(LINK_TO_MAP), failure = StepFailure.NotTaken)
            }

            val sourceId = targetOf(input) ?: return refused(StepKind.LinkedMaps, "link_to_map needs map: the id, from list_maps, of the map the idea is on.", failure = StepFailure.LeftOut)

            val source = app.reachable(sourceId, allowances) ?: return refused(StepKind.LinkedMaps, noMapWithId(sourceId), failure = StepFailure.MapNotHere)

            if (source.id != place.mapId && !allowances.changeOtherMaps) {
                return refused(StepKind.LinkedMaps, "The person lets the assistant change only this map: link an idea of this map, leaving out map. Nothing changed.", source.id, failure = StepFailure.NotAllowed)
            }

            val (targetId, target) = named(input, "to_map") ?: return refused(StepKind.LinkedMaps, "link_to_map needs to_map: the id, from list_maps, of the map to link to.", source.id, failure = StepFailure.LeftOut)
            target ?: return refused(StepKind.LinkedMaps, noMapWithId(targetId), source.id, failure = StepFailure.MapNotHere)
            context.touched(target.id, changed = false, private = target.metadata.isPrivate)

            // The person is asked about one map at a time: the other is asked about as the call comes again.
            others(input).firstOrNull { !context.approved(it.id) }?.let { unasked ->
                // Named in the refusal, a private map makes the conversation private first, so its title never reaches a kept one.
                context.touched(unasked.id, changed = false, private = unasked.metadata.isPrivate)
                return refused(StepKind.LinkedMaps, "The link changes “${unasked.title}” too, which the person hasn't let this conversation change yet: call link_to_map again to ask them. Nothing changed.", unasked.id, StepFailure.NotAllowed)
            }

            if (target.id == source.id) {
                return refused(StepKind.LinkedMaps, "That's the map the idea is on: link ideas of one map with update_node's link, #id. Nothing changed.", source.id, StepFailure.NotTaken)
            }

            if (target.unreadable) {
                return refused(StepKind.LinkedMaps, "Orbit can't read all of “${target.title}”, so it can only be shown, and nothing links into it until the person fixes its text. Nothing changed.", source.id, StepFailure.MapUnreadable)
            }

            val screen = app.screenOf(source.id)?.takeIf { it.text() != null } ?: return refused(StepKind.LinkedMaps, notOnScreen(source), source.id, StepFailure.NotOnScreen)
            val nodeId = input.text("node_id") ?: return refused(StepKind.LinkedMaps, "link_to_map needs node_id: the idea to give the link.", source.id, failure = StepFailure.LeftOut)
            val idea = screen.idea(nodeId) ?: return refused(StepKind.LinkedMaps, noIdea(nodeId, source), source.id, StepFailure.NoSuchIdea)

            // The idea it goes to, as the map's screen has it when it shows it, else as its text reads.
            val toIdea = input.text("to_idea")
            val targetScreen = app.screenOf(target.id)?.takeIf { it.text() != null }
            val onTarget = toIdea?.let { given -> targetScreen?.idea(given)?.let { Triple(it.path, it.name, it.id) } ?: ideaOnText(target, given)?.let { Triple(it.path, it.name, null) } }

            if (toIdea != null && onTarget == null) {
                return refused(StepKind.LinkedMaps, noIdea(toIdea, target), source.id, StepFailure.NoSuchIdea)
            }

            // What's being typed on the map saved first, so the version kept holds it, and the turn's Undo never takes it back.
            // Both maps are this turn's before either is written, and once stopped, neither is: after the link's id is
            // written, the link is made, Stop or not.
            screen.saveTyping()
            context.beforeChanging(source.id)
            context.take(target.id)
            ensureGoing()
            val targetBefore = textOf(target.id)
            // A copy sharing the target's id gets one of its own first (see MapLinks.linkTo).
            val sourceIdBefore = textOf(source.id)?.let(MapOrbitId::read)

            val made = app.links?.linkTo(target.id, onTarget?.first, onTarget?.second, onTarget?.third, hidingPrivate = !allowances.privateMaps, from = source.id)
                ?: LinkResult.NotLinked(MapEditResult.Missing)

            val link = when (made) {
                is LinkResult.Linked -> made.link
                LinkResult.Locked -> return refused(StepKind.LinkedMaps, noMapWithId(targetId), source.id, failure = StepFailure.MapNotHere)
                LinkResult.IdeaChanged -> return refused(StepKind.LinkedMaps, "That idea of “${target.title}” changed as the link was being made: read that map again. Nothing changed.", source.id, StepFailure.MapNotChanged)
                is LinkResult.NotLinked -> return refused(StepKind.LinkedMaps, notLinked(made.why, target), source.id, failure = linkFailure(made.why))
            }

            // What the link wrote into the map it leads to: part of the turn where the turn changed or made that map already.
            val targetAfter = textOf(target.id)
            val intoTarget = targetAfter?.takeIf { it != targetBefore }?.let { MapChange(target.id, revisionOf(it), targetBefore?.let(::revisionOf), follows = true) }
            val targetIdNew = targetAfter?.let(MapOrbitId::read) != targetBefore?.let(MapOrbitId::read)

            val answer = withContext(NonCancellable) { screen.link(idea.id, link.url) }

            if (answer.refused == "map") {
                return keptInTarget(refused(StepKind.LinkedMaps, notOnScreen(source), source.id, StepFailure.NotOnScreen), context, source, renewed(source, sourceIdBefore), target, onTarget?.second, intoTarget, targetIdNew)
            }

            if (!answer.ok) {
                return keptInTarget(refused(StepKind.LinkedMaps, answer.text, source.id), context, source, renewed(source, sourceIdBefore), target, onTarget?.second, intoTarget, targetIdNew)
            }

            context.touched(source.id, changed = true, private = source.metadata.isPrivate)
            // With the text it was made on, as the map tools' changes: the turn's Undo takes the link back with the rest.
            val changes = answer.markdown?.let { listOf(MapChange(source.id, revisionOf(it), answer.base?.let(::revisionOf))) }.orEmpty() + listOfNotNull(intoTarget)
            val to = listOfNotNull("“${target.title}”", onTarget?.second?.let { "“$it”" }).joinToString(" › ")
            val step = Step(StepKind.LinkedMaps, listOfNotNull(idea.name, target.title, onTarget?.second), mapId = source.id, nodeIds = listOf(idea.id))
            return ToolOutcome(ok = true, text = "Linked “${idea.name}” to $to: a tap on it opens there.", changed = true, step = step, changes = changes)
        }
    }

    private inner class MakeMapOfItsOwn : AssistantTool {
        override val definition = ToolDefinition(
            name = MAKE_MAP_OF_ITS_OWN,
            description = "Move an idea, with every idea under it, into a new map of its own, as the long-press menu's \"Make it a map of its own\" does: the idea stays where it was, as a link to the new map, and links into the branch keep working. The idea must be on a map on screen. Returns the new map's id.",
            inputSchema = schemaOf(
                listOf(
                    Field("node_id", "string", "The idea whose branch becomes a map: not the center, and with ideas under it.", required = true),
                    Field(MAP_FIELD, "string", "The map the idea is on, by its id. Leave out for this conversation's map."),
                ),
            ),
            readOnly = false,
            destructive = false,
        )

        override fun preview(input: JsonObject, context: ToolCallContext): Step = Step(StepKind.SplitMap, listOfNotNull(input.text("node_id")), status = StepStatus.Running)

        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? {
            val mapId = targetOf(input) ?: return null

            if (mapId == place.mapId) {
                return null
            }

            val map = app.reachable(mapId, allowances) ?: return null
            return Approval.ChangeOtherMap(mapId, map.title)
        }

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            if (input.misgiven(MAP_FIELD)) {
                return refused(StepKind.SplitMap, mapNotAnId(MAKE_MAP_OF_ITS_OWN), failure = StepFailure.NotTaken)
            }

            val mapId = targetOf(input) ?: return refused(StepKind.SplitMap, "make_map_of_its_own needs map: the id, from list_maps, of the map the idea is on.", failure = StepFailure.LeftOut)
            val map = app.reachable(mapId, allowances) ?: return refused(StepKind.SplitMap, noMapWithId(mapId), failure = StepFailure.MapNotHere)
            val screen = app.screenOf(map.id)?.takeIf { it.text() != null } ?: return refused(StepKind.SplitMap, notOnScreen(map), map.id, StepFailure.NotOnScreen)
            val nodeId = input.text("node_id") ?: return refused(StepKind.SplitMap, "make_map_of_its_own needs node_id: the idea whose branch becomes a map.", map.id, StepFailure.LeftOut)
            val idea = screen.idea(nodeId) ?: return refused(StepKind.SplitMap, noIdea(nodeId, map), map.id, StepFailure.NoSuchIdea)

            // A private conversation's maps are all private, a split's too.
            if (context.private && !map.metadata.isPrivate && !app.privateMapsOpen(allowances)) {
                return refused(StepKind.SplitMap, PRIVATE_CLOSED, map.id, StepFailure.NotAllowed)
            }

            // What's being typed on the map saved first, so the version kept holds it, and the turn's Undo never takes it back.
            screen.saveTyping()
            context.beforeChanging(map.id)
            ensureGoing()

            return when (val split = withContext(NonCancellable) { screen.split(idea.id, private = context.private) }) {
                is ScreenSplit.NotMade -> refused(StepKind.SplitMap, split.why, map.id)
                is ScreenSplit.Made -> {
                    val private = map.metadata.isPrivate || context.private
                    context.touched(map.id, changed = true, private = map.metadata.isPrivate)
                    context.touched(split.mapId, changed = true, private = private)
                    val made = app.maps.summary(split.mapId)?.title ?: idea.name
                    val text = "Moved “${idea.name}” and the ${split.moved} idea${if (split.moved == 1) "" else "s"} under it to a new map, “$made” (id: ${split.mapId}). The idea stays on “${map.title}” as a link to it."
                    val step = Step(StepKind.SplitMap, listOf(idea.name), count = split.moved, mapId = split.mapId, nodeIds = listOf(idea.id))
                    // The new map was made in this turn: the turn's Undo sends it to the trash while it's as it was made.
                    val newMap = withContext(NonCancellable) { runCatching { app.maps.read(split.mapId) }.getOrNull() }
                    val madeChange = newMap?.let { listOf(MapChange(split.mapId, revisionOf(it), made = true)) }.orEmpty()
                    // With the text it was made on, as the map tools' changes: the turn's Undo puts the branch back with the rest.
                    val sourceChange = MapChange(map.id, revisionOf(split.after), split.base?.let(::revisionOf))
                    ToolOutcome(ok = true, text = text, changed = true, step = step, changes = listOf(sourceChange) + madeChange)
                }
            }
        }
    }

    /**
     * The idea `given` names in `map`'s text, as Orbit's tools find one by
     * its title (with or without its icon), or by the id Orbit gives a title
     * (`flights`, and `flights-2` for the second "Flights"); null when none
     * does, several do, or the map can't be read.
     */
    private suspend fun ideaOnText(map: MapSummary, given: String): IdeaPlace? {
        val markdown = try {
            app.maps.read(map.id)
        } catch (unreadable: IOException) {
            return null
        }

        val places = MapText.places(markdown)
        val wanted = ideaKey(given)

        fun keys(name: String): Set<String> = setOf(ideaKey(name), ideaKey(name.dropWhile { !it.isLetterOrDigit() }))

        places.filter { wanted in keys(it.name) }.singleOrNull()?.let { return it }
        val numbered = NUMBERED.matchEntire(wanted) ?: return null
        val (base, number) = numbered.destructured
        return places.filter { base in keys(it.name) }.getOrNull(number.toInt() - 1)
    }

    /** Map `mapId`'s text as its screen has it, else as its file has it, as the turn's versions and its Undo read it; null when it can't be read. */
    private suspend fun textOf(mapId: String): String? = app.screenOf(mapId)?.text() ?: try {
        app.maps.read(mapId)
    } catch (unreadable: IOException) {
        null
    }

    private fun noIdea(given: String, map: MapSummary) = "“${map.title}” has no idea \"$given\", or several have that title. Read it for its ids (read_map, with map: \"${map.id}\")."

    /** Whether `source` has another link id now than `before`, the one it had as the link was asked for. */
    private suspend fun renewed(source: MapSummary, before: String?): Boolean = before != null && textOf(source.id)?.let(MapOrbitId::read) != before

    /**
     * A link its idea's map didn't take (`outcome`), once the maps took what
     * links to them name them by: the map it leads to its id (`targetIdNew`)
     * or its idea's anchor (`intoTarget`), and its own map, a copy sharing
     * that id, one of its own (`sourceRenewed`). Those stay, as every id and
     * anchor does through Undo, so a link made again finds them; the outcome
     * says so, naming the source once the conversation knows it read it,
     * rather than that nothing changed, and holds the target's change, which
     * the turn's Undo counts as any link's ([MapChange.follows]).
     */
    private fun keptInTarget(
        outcome: ToolOutcome,
        context: ToolCallContext,
        source: MapSummary,
        sourceRenewed: Boolean,
        target: MapSummary,
        idea: String?,
        intoTarget: MapChange?,
        targetIdNew: Boolean,
    ): ToolOutcome {
        if (intoTarget == null && !sourceRenewed) {
            return outcome
        }

        // Named below, a private map makes the conversation private first, so its title never reaches a kept one.
        context.touched(source.id, changed = false, private = source.metadata.isPrivate)
        val why = outcome.text.trim().removeSuffix("Nothing changed.").trim()

        val given = when {
            !targetIdNew && idea != null -> "an anchor for “$idea”"
            idea == null -> "the id links to it name it by"
            else -> "the id links to it name it by, and “$idea” its anchor"
        }

        val renewal = "“${source.title}” took a link id of its own, as it shared “${target.title}”'s"

        val text = when {
            intoTarget == null -> "$why $renewal, which it keeps; “${target.title}” didn't change."
            sourceRenewed -> "$why $renewal, and “${target.title}” took $given: they keep them, so a link made again lands there."
            else -> "$why “${source.title}” didn't change, but “${target.title}” did: it took $given, which it keeps, so a link made again lands there."
        }

        return outcome.copy(text = text.trim(), changes = listOfNotNull(intoTarget))
    }

    private fun notOnScreen(map: MapSummary) =
        "“${map.title}” isn't on screen now, and this is done only on a map on screen. Pass map with the id of a map that's on screen, or tell the person it can be done once they open “${map.title}”. Nothing changed."

    /** Why a link wasn't made, under its step: the target map isn't here, or can't be read or changed, or the page failed. */
    private fun linkFailure(why: MapEditResult): StepFailure? = when (why) {
        MapEditResult.Missing -> StepFailure.MapNotHere
        MapEditResult.Unreadable -> StepFailure.MapUnreadable
        MapEditResult.Newer, MapEditResult.Refused, MapEditResult.NotWritten, MapEditResult.KeptChanging -> StepFailure.MapNotChanged
        MapEditResult.Written -> null
        is MapEditResult.PageFailed -> why.kind?.let(::failureOf)
    }

    private fun notLinked(why: MapEditResult, target: MapSummary): String = when (why) {
        MapEditResult.Missing -> noMapWithId(target.id)
        MapEditResult.Newer -> "A newer version of Orbit wrote “${target.title}”, so this one only shows it, and nothing links into it. Nothing changed."
        MapEditResult.Unreadable -> "Orbit can't read all of “${target.title}”, so nothing links into it until the person fixes its text. Nothing changed."
        MapEditResult.Refused -> "“${target.title}” can't take a link now: its file couldn't be read, or the maps can only be read here. Nothing changed."
        MapEditResult.NotWritten -> "The phone's storage didn't take the change “${target.title}” needs for the link. Nothing changed."
        MapEditResult.KeptChanging -> "“${target.title}” kept changing elsewhere as the link was being made. Nothing changed: try again."
        MapEditResult.Written -> NOT_MADE
        is MapEditResult.PageFailed -> "Orbit couldn't make the link just now. Nothing changed: try again."
    }

    /** What came of a call made on a new map's text: Orbit's answer, the addresses it may fetch, and why it failed when Orbit knows. */
    private data class NewMapRun(val answer: MapToolAnswer, val allowed: List<String>, val failure: StepFailure? = null)

    private companion object {
        const val MAPS_LOADING = "Orbit is still reading the maps: try again in a moment."
        const val PRIVATE_LOCKED = "Private maps are off for the assistant or locked now, so a private map can't be made. Nothing was made: make it public, or ask the person to unlock private maps."
        const val PRIVATE_CLOSED = "This conversation is on, or has read, a private map, so every map it makes has to be private, and private maps are off for the assistant or locked now. Nothing was made: ask the person to unlock them, or to let them in under Settings → Assistant."
        const val NOT_MADE = "Orbit couldn't make that map. Nothing was made."
        const val TOO_OLD = "This phone's WebView is too old for Orbit to make maps. Nothing was made."
        const val PAGE_FAILED = "Orbit couldn't make the map just now. Nothing was made: try again."
        const val SCREEN_POLL_MILLIS = 100L
    }
}
