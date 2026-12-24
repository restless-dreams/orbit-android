package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** The field the assistant adds to Orbit's map tools for the map a call is for: a map's id, from list_maps. */
const val MAP_FIELD = "map"

/** What each of Orbit's map tools shows as in the conversation. */
private val STEP_KINDS = mapOf(
    "read_map" to StepKind.ReadMap,
    "find_nodes" to StepKind.FoundIdeas,
    "read_node" to StepKind.ReadIdea,
    "add_nodes" to StepKind.AddedIdeas,
    "update_node" to StepKind.ChangedIdea,
    "move_node" to StepKind.MovedIdea,
    "reorder_children" to StepKind.ReorderedIdeas,
    "remove_node" to StepKind.RemovedIdea,
    SHOW_NODE to StepKind.ShowedIdea,
)

/** What the page says of an update_node that changed only an idea's icon ([com.hyuchia.orbit.page.MapToolAnswer.detail]). */
private const val ICON_DETAIL = "icon"

/** What the page says of a move_node that kept an idea under its parent. */
private const val PLACED_DETAIL = "placed"

/** What the page says of an update_node that changed only an idea's status, its priority, or its date, by the field's name. */
private val MARKED_DETAILS = mapOf("status" to StepKind.MarkedIdea, "priority" to StepKind.ChangedPriority, "due" to StepKind.ChangedDate)

/** The fields of Orbit's map tools that name ideas by their ids, under the names models give them too (`children`, only for reorder_children). */
private val ID_FIELDS = setOf("node_id", "id", "node", "nodeid", "parent_id", "parent", "parentid", "under", "to", "order", "ids", "child_ids")

/** An idea named in Orbit's results, `"Flights" #flights`: its title, and its id. */
private val NAMED = Regex(""""([^"\n]*)" #([\p{L}\p{N}][\p{L}\p{N}_-]*)""")

/** An idea's line in Orbit's outlines, `- Flights  #flights  (status: todo)`: its title, and its id. */
private val OUTLINED = Regex("""(?m)^\s*- (.*?) {2}#([\p{L}\p{N}][\p{L}\p{N}_-]*)""")

/** Accents, which Orbit's tools leave out as they match ids and titles. */
private val MARKS = Regex("""\p{M}+""")

/** What isn't a letter or a digit, which an id from a title has a hyphen for. */
private val NOT_A_WORD = Regex("""[^\p{L}\p{N}]+""")

/**
 * What markdown may close an address with, after its destination has ended:
 * one `)`, then only the punctuation `.,;:!?`, at the very end. It's safe to
 * take off, and only that: a markdown renderer ends a link's or a picture's
 * destination at that `)`, and what comes after it is text, never fetched,
 * so `[a](address)` and `![a](address).` fetch only `address`. Nothing
 * before the `)` is ever taken off, as it's the destination's own
 * (`address.,;)` fetches `address.,;`), and nothing is split, so addresses
 * glued with `](`, or anything else after the `)`, still aren't an address
 * the conversation brought.
 */
private val CLOSED_IN_MARKDOWN = Regex("\\)[.,;:!?]*\$")

/**
 * The most new web addresses a turn may add to maps, across all its calls:
 * every new address-like token (pictures, videos, sounds and pages on ideas,
 * and every address in their notes, plain links included, since telling a
 * link from a picture would mean parsing, and parsing leaves gaps), each
 * counted once for each map it wasn't on. Every one has to have come from
 * the conversation exactly as written, which stops a page the AI read from
 * making Orbit send new text to its site; but a page can still list many
 * addresses, which are then all "seen", and signal a few bytes through which
 * of them a turn uses, and in what order the map fetches them. This bounds
 * that to a few choices a turn, and past it the person is asked. A change
 * whose page didn't answer counts as if it landed.
 */
internal const val ADDRESSES_A_TURN = 10

/**
 * The form of `address`, as the page names it, that the conversation brought,
 * if any: itself, seen exactly as written; or, in markdown text (`inText`),
 * itself without what markdown closes it with, seen exactly. A field that's
 * an address whole is held to the first alone.
 */
internal fun broughtForm(address: String, inText: Boolean, seen: (String) -> Boolean): String? = when {
    seen(address) -> address
    inText -> address.replace(CLOSED_IN_MARKDOWN, "").takeIf { it != address && seen(it) }
    else -> null
}

/** What the AI is told of a call the page didn't answer: it may have landed. */
private const val MAYBE_MADE = "The map's page didn't answer, so the call may or may not have been made. Read the map before you change it."

/** What the AI is told of a call that would take its turn past [ADDRESSES_A_TURN] new web addresses on maps, having added `added`. */
internal fun tooManyAddresses(added: Int): String = if (added >= ADDRESSES_A_TURN) {
    "This turn has already added $ADDRESSES_A_TURN web addresses to maps; ask the person before adding more. Nothing changed."
} else {
    "This would take this turn past $ADDRESSES_A_TURN web addresses added to maps (it has added $added): add at most ${ADDRESSES_A_TURN - added} more, or ask the person first. Nothing changed."
}

/** The new web addresses a turn added to maps, by map, for [ADDRESSES_A_TURN]: the map tools' and the app's own tools' together. */
class TurnAddresses {
    private val added = HashSet<Pair<String, String>>()

    @Synchronized
    fun count(): Int = added.size

    /** How many of `addresses` would be new to map `mapId` this turn. */
    @Synchronized
    fun newTo(mapId: String, addresses: Collection<String>): Int = addresses.count { (mapId to it) !in added }

    @Synchronized
    fun add(mapId: String, addresses: Collection<String>) {
        addresses.forEach { added += mapId to it }
    }
}

/** What the AI is told of a change that would put a new web address on a map in a conversation without the web. */
internal const val NO_WEB_ON_MAPS = "The web is off in this conversation (the person switched it off, or the conversation has read a private map), so no new web address goes on a map: no picture, video, sound or page from the web, and no link to one. Nothing changed."

/** What the AI is told of a change that would fetch from addresses the conversation didn't bring, exactly as the map would have them. */
internal fun unfetched(addresses: List<String>): String {
    val named = addresses.joinToString(", ")
    val them = if (addresses.size == 1) "it" else "them"
    return "$named didn't come from this conversation, so Orbit won't fetch $them for the map. Nothing changed. " +
        "Use an address that came from this conversation (from the person, a map, a file, a search or a page you read), exactly as it was written there, or leave it out."
}

/** The revision of a map whose text couldn't be read: no map's text has it, so nothing is taken for unchanged since. */
private val UNKNOWN_REVISION = Revision("")

/** What the AI is told when the map a call is for isn't here, or is out of its reach: the same either way. */
private fun noSuchMap(mapId: String) = "No map has the id \"$mapId\". list_maps gives every map's id."

/** An idea's id or title as Orbit's tools match them, so it's compared as they compare it: in any case, with or without accents or its #. */
internal fun ideaKey(given: String): String =
    Normalizer.normalize(given.trim().removePrefix("#"), Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace(NOT_A_WORD, "-").trim('-')

/**
 * A map's text at one moment, as the turn's Undo compares it: the SHA-256 of
 * its text as it's saved, worked out the same way for the map on screen and
 * for a map's file.
 */
fun revisionOf(text: String): Revision =
    Revision(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) })

/**
 * How a map's screen runs the assistant's map tools on the map it shows,
 * through its page, while it shows it ([MapTools.showing]): each change
 * animates there, and is saved as any edit there is.
 */
interface ScreenMapTools {
    /** The map's text as the screen has it now, its latest edits included, which may not be written yet; null until the screen has drawn the map. */
    suspend fun text(): String?

    /** Whether the map takes changes now: drawn, and not locked, an earlier version on show, presented, studied, sketched on, edited as text or made into a path. */
    suspend fun takesChanges(): Boolean

    /** Saves what's being typed on the map, if a field is open there, as a change of its own, and waits for its save; false when the page didn't answer in time. */
    suspend fun saveTyping(): Boolean

    /**
     * Tries `name` with `input` on a copy of the map drawn, changing nothing,
     * not even the field for typing on the map: refused as [run] would refuse
     * it, or answered with whether it would change the map.
     */
    suspend fun trial(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer

    /**
     * Carries out `name` with `input` on the map drawn ([com.hyuchia.orbit.page.MapCommand.Tool]),
     * which the page answers once the change is saved, with the screen's text
     * then; `allowed`, the addresses elsewhere it may fetch. A map that can't
     * change now answers reads, and refuses changes, saying why; a screen
     * that hasn't drawn the map, or whose page shows another, refuses (`map`).
     */
    suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer

    /**
     * The idea `given` names on the map drawn, as Orbit's tools find one: by
     * its id, else by its title when only one idea has it. Null when none
     * does, several do, or the map isn't drawn.
     */
    suspend fun idea(given: String): ScreenIdea? = null

    /**
     * Gives idea `id` the link `url`, to another map or an idea in it, as an
     * edit made on the map (saved, and undone, as any): once the map takes
     * changes, what's being typed on it saved first. Answered as a change of
     * the map tools' is, with the screen's text after it and the text it was
     * made on, for the turn's Undo; refused (`map`) where the screen can't.
     */
    suspend fun link(id: String, url: String): MapToolAnswer = MapToolAnswer(ok = false, text = "", refused = "map")

    /**
     * Makes idea `id`'s branch a map of its own, as the long-press menu's
     * "Make it a map of its own" does, the screen saying so with Open and
     * Undo: the new map, and how many ideas moved there, or why not. It's
     * private when this map is, or `private` says so, and its id ends at
     * random, as every map the assistant makes.
     */
    suspend fun split(id: String, private: Boolean): ScreenSplit = ScreenSplit.NotMade(SPLIT_NOT_HERE)

    /**
     * Adds `file`, copied into the map's folder already, to idea `id`'s files,
     * as adding one by hand does, but as one of the turn's changes, which
     * the turn's Undo takes back: answered as a change of the map tools' is,
     * with the screen's text after it and the text it was made on; refused
     * (`map`) where the screen can't, or where it said no before its page
     * could add it, so the copy goes; a failure that isn't refused may have
     * added it after all, so the copy stays for the tidying up.
     */
    suspend fun attach(id: String, file: MapFile): MapToolAnswer = MapToolAnswer(ok = false, text = "", refused = "map")

    /** Whether the person is presenting or studying the map: another map opening would end it. */
    suspend fun busy(): Boolean = false
}

/** What a screen can't split that isn't its own: the map isn't on a screen that can. */
internal const val SPLIT_NOT_HERE = "The map isn't on screen, so its ideas can't be made a map of their own now."

/** An idea on the map a screen draws: its id there, its place among its parent's ideas at each level from the center's, its name with its icon, and how many ideas are right under it. */
data class ScreenIdea(val id: String, val path: List<Int>, val name: String, val children: Int)

/** What came of making an idea's branch a map of its own on a screen ([ScreenMapTools.split]). */
sealed interface ScreenSplit {
    /**
     * Made: the new map, how many ideas moved there with the idea, this
     * map's text once it was saved without them, and the text the split
     * was made on, for the turn's Undo; null when another change came in
     * between, so the turn's Undo is never offered over it.
     */
    data class Made(val mapId: String, val moved: Int, val after: String, val base: String? = null) : ScreenSplit

    /** Not made, `why` for the AI: nothing changed, or the new map went to the trash. */
    data class NotMade(val why: String) : ScreenSplit
}

/**
 * Orbit's map tools for the assistant ([MapToolCatalog]): read_map,
 * find_nodes, read_node, add_nodes, update_node, move_node,
 * reorder_children, remove_node and show_node, one [AssistantTool] each.
 *
 * A call is for the map that names it with [MAP_FIELD], or else the turn's
 * own ([TurnPlace.mapId]): never whichever map is on screen by then, and on
 * Home, a call must name one. One that gives [MAP_FIELD] as anything but a
 * map's id (an object, a number, blank text) is refused ([misgiven]),
 * never taken for the turn's own map. A call for a map a screen shows runs there,
 * through its page ([ScreenMapTools]), so each change animates as it's made
 * and is saved as any edit there; a call for any other map, or one whose
 * page shows another map, runs on its text ([MapToolsOnText]).
 *
 * What the person lets the assistant reach holds for each call, checked as it
 * runs: other maps read, or changed too, which is asked first
 * ([Approval.ChangeOtherMap]); private maps only when let in and unlocked,
 * and otherwise exactly as a map that isn't here. Ids belong to one map: an
 * id the turn saw only on another map is refused, and results from another
 * map name it. A change that would have Orbit fetch from an address
 * elsewhere (a picture, video, sound or page on an idea) is made only when
 * the conversation brought that address ([ToolCallContext.seen]). A version
 * of each map is kept before a turn's first change to it ([keepVersion],
 * through [ToolCallContext.beforeChanging]), and each change says the map's
 * [Revision] after it, for the turn's Undo.
 */
class MapTools(
    private val catalog: Lazy<MapToolCatalog>,
    private val maps: MapRepository,
    private val privateView: StateFlow<PrivateView>,
    private val onText: MapToolsOnText,
) : ToolSet {
    /** The screens showing maps, by map, the latest last, which run calls on their maps through their pages. */
    private val screens = ConcurrentHashMap<String, List<ScreenMapTools>>()

    /** Map `mapId`'s screen runs the calls for it through its page while it shows it: the latest of several. */
    fun showing(mapId: String, screen: ScreenMapTools) {
        screens.compute(mapId) { _, showing -> showing.orEmpty() - screen + screen }
    }

    /** Map `mapId`'s screen no longer shows it: calls for it run through another screen showing it, or on its text. */
    fun notShowing(mapId: String, screen: ScreenMapTools) {
        screens.computeIfPresent(mapId) { _, showing -> (showing - screen).ifEmpty { null } }
    }

    /** Every screen showing a map now. */
    internal fun screens(): List<ScreenMapTools> = screens.values.flatten()

    /** The screen that runs calls for map `mapId` now, if one shows it: the latest of several. */
    internal fun screenOf(mapId: String): ScreenMapTools? = screens[mapId]?.lastOrNull()

    /**
     * The tools a turn offers, sharing what the turn has seen: on a map,
     * every one, show_node included; on Home, where all maps are other maps,
     * the ones the person lets the assistant use on other maps, and none when
     * it may not read them.
     */
    override fun tools(place: TurnPlace, allowances: Allowances): List<AssistantTool> = tools(place, allowances, TurnMemory())

    /** The tools a turn offers, as [tools] makes them, counting the new web addresses they add to maps and the ideas they see in the turn's `memory`, which the app's own tools share. */
    override fun tools(place: TurnPlace, allowances: Allowances, memory: TurnMemory): List<AssistantTool> {
        val onScreen = place.mapId != null

        if (!onScreen && !allowances.readOtherMaps) {
            return emptyList()
        }

        val seen = memory.seen
        val addresses = memory.addresses

        return catalog.value.definitions.filter { definition ->
            when {
                definition.name == SHOW_NODE -> onScreen
                definition.readOnly -> true
                else -> onScreen || allowances.changeOtherMaps
            }
        }.map { definition ->
            val offered = if (allowances.readOtherMaps && definition.name != SHOW_NODE) withMapField(definition, onScreen) else definition
            MapTool(offered, definition.readOnly, seen, addresses)
        }
    }

    /**
     * How to use the tools a turn offers, for the AI's system prompt: Orbit's
     * own, for a map on screen or maps read as text, and how a call reaches
     * other maps, when it may. Empty when the turn offers none.
     */
    fun instructions(place: TurnPlace, allowances: Allowances): String {
        val onScreen = place.mapId != null

        if (!onScreen && !allowances.readOtherMaps) {
            return ""
        }

        val own = catalog.value.instructions(onScreen, readOnly = !onScreen && !allowances.changeOtherMaps)
        val readOnly = if (allowances.changeOtherMaps) "" else " Other maps can only be read."
        val ids = "\n- Ids belong to one map: with another map's ids, pass that map's id as map."

        return when {
            !allowances.readOtherMaps -> own
            onScreen -> "$own\n- Each map tool but show_node takes map, a map's id from list_maps, to work on another map; leave it out for this map.$readOnly$ids"
            else -> "$own\n- Each map tool takes map: the id, from list_maps, of the map to work on.$ids"
        }
    }

    /**
     * Keeps map `mapId` as it is now in its history, before the assistant's
     * changes ([VersionReason.Assistant]): as the screen showing it has it,
     * edits not written yet included, or as its file has it, never the
     * nothing a screen has before it drew the map; with the version kept, if
     * it could be, and the map's revision then, one no text has when the map
     * couldn't be read. A turn keeps one for each map it changes, before its
     * first change ([TurnVersions]).
     */
    suspend fun keepVersion(mapId: String): BeforeChange {
        val text = screenOf(mapId)?.text() ?: try {
            maps.read(mapId)
        } catch (unreadable: IOException) {
            null
        }

        val version = text?.let { maps.keepVersion(mapId, it, VersionReason.Assistant) }
        return BeforeChange(mapId, version, text?.let(::revisionOf) ?: UNKNOWN_REVISION)
    }

    /** `definition` with [MAP_FIELD]: one a call may leave out on a map, for the turn's map, and must give on Home. */
    private fun withMapField(definition: ToolDefinition, onScreen: Boolean): ToolDefinition {
        val schema = definition.inputSchema
        val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val description = if (onScreen) "The map to work on, by its id from list_maps. Leave it out for this map." else "The map to work on, by its id from list_maps."
        val field = JsonObject(mapOf("type" to JsonPrimitive("string"), "description" to JsonPrimitive(description)))
        var withField = schema + ("properties" to JsonObject(properties + (MAP_FIELD to field)))

        if (!onScreen) {
            val required = schema["required"] as? JsonArray ?: JsonArray(emptyList())
            withField = withField + ("required" to JsonArray(required + JsonPrimitive(MAP_FIELD)))
        }

        return definition.copy(inputSchema = JsonObject(withField))
    }

    /** The map `mapId` names, while it's in the turn's reach: a private map only when private maps are let in and unlocked, checked now. */
    private fun reachable(mapId: String, allowances: Allowances): MapSummary? =
        maps.summary(mapId)?.takeUnless { it.metadata.isPrivate && (!allowances.privateMaps || privateView.value.hides(it)) }

    /**
     * The map a call is for: the one `input` names, as Orbit reads fields'
     * names, in any case, or the turn's own when it leaves it out; none
     * when it gives one that isn't a map's id ([misgiven]).
     */
    private fun targetOf(input: JsonObject, place: TurnPlace): String? = if (input.misgiven(MAP_FIELD)) null else input.text(MAP_FIELD) ?: place.mapId

    /** `input` without [MAP_FIELD], in any case: Orbit would say it doesn't take it. */
    private fun withoutMapField(input: JsonObject): JsonObject = JsonObject(input.filterKeys { it.lowercase() != MAP_FIELD })

    /**
     * The ideas a turn has seen in its results, by map, by their ids and
     * titles as Orbit's tools match them ([ideaKey]): one seen only on
     * another map is refused, as it's probably that map's.
     */
    internal class SeenIds {
        private val byMap = ConcurrentHashMap<String, MutableSet<String>>()

        /** What `answer`, a call of `tool`, named on `mapId`: the ideas in its text, its ideas, and its step's titles, but a search's words. */
        fun saw(mapId: String, tool: String, answer: MapToolAnswer) {
            val named = (NAMED.findAll(answer.text) + OUTLINED.findAll(answer.text)).flatMap { it.groupValues.drop(1) }
            val titles = if (tool == "find_nodes") emptyList() else answer.names
            byMap.getOrPut(mapId) { ConcurrentHashMap.newKeySet() }.addAll((named + answer.nodes + titles).map(::ideaKey).filter { it.isNotEmpty() })
        }

        /** The map, other than `mapId`, where the turn saw an idea `input` names, by its id or title, when it never saw it on `mapId`. */
        fun elsewhere(mapId: String, input: JsonObject, reorders: Boolean): Pair<String, String>? {
            val here = byMap[mapId].orEmpty()

            for (given in idsIn(input, reorders)) {
                val key = ideaKey(given)

                if (key.isEmpty() || key in here) {
                    continue
                }

                byMap.entries.firstOrNull { (map, keys) -> map != mapId && key in keys }?.let { (map, _) -> return given.trim() to map }
            }

            return null
        }

        private fun idsIn(input: JsonObject, reorders: Boolean): List<String> = input.entries
            .filter { (key, _) -> key.lowercase() in ID_FIELDS || reorders && key.lowercase() == "children" }
            .flatMap { (_, value) -> strings(value) }

        private fun strings(value: JsonElement): List<String> = when (value) {
            is JsonPrimitive -> listOfNotNull(value.takeIf { it.isString }?.content)
            is JsonArray -> value.flatMap(::strings)
            else -> emptyList()
        }
    }

    private inner class MapTool(
        override val definition: ToolDefinition,
        private val readOnly: Boolean,
        private val seen: SeenIds,
        private val addresses: TurnAddresses,
    ) : AssistantTool {
        private val name = definition.name
        private val kind = STEP_KINDS[name] ?: if (readOnly) StepKind.ReadMap else StepKind.ChangedIdea

        /** What it's about to do, on which map (one in the turn's reach), and what it looks for. */
        override fun preview(input: JsonObject, context: ToolCallContext): Step {
            val mapId = targetOf(input, context.place)?.takeIf { reachable(it, context.allowances) != null }
            val looked = if (name == "find_nodes") listOf("query", "status", "tag").firstNotNullOfOrNull { (input[it] as? JsonPrimitive)?.takeIf { it.isString }?.content } else null
            return Step(kind, listOfNotNull(looked), mapId = mapId, status = StepStatus.Running)
        }

        /** Changing another map is asked first, for each map once a conversation (the engine remembers the answer). */
        override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? {
            val mapId = targetOf(input, context.place) ?: return null

            if (readOnly || mapId == context.place.mapId || !context.allowances.changeOtherMaps) {
                return null
            }

            val summary = reachable(mapId, context.allowances) ?: return null
            return Approval.ChangeOtherMap(mapId, summary.title)
        }

        override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
            if (input.misgiven(MAP_FIELD)) {
                return failed(mapNotAnId(name), failure = StepFailure.NotTaken)
            }

            val mapId = targetOf(input, context.place) ?: return failed("$name needs map: the id, from list_maps, of the map to work on.", failure = StepFailure.LeftOut)
            val turns = mapId == context.place.mapId

            if (!turns && !context.allowances.readOtherMaps) {
                return failed("The person lets the assistant work only on this map: leave out map.", failure = StepFailure.NotAllowed)
            }

            // Out of reach, a private map is as one that isn't here: nothing about it, its id in a step included.
            val summary = reachable(mapId, context.allowances) ?: return failed(noSuchMap(mapId), failure = StepFailure.MapNotHere)

            if (!turns && name == SHOW_NODE) {
                return failed("show_node only works on the map the conversation is on: leave out map.", mapId, StepFailure.NotOnScreen)
            }

            if (!turns && !readOnly && !context.allowances.changeOtherMaps) {
                return failed("The person lets the assistant read other maps, not change them. Nothing changed.", mapId, StepFailure.NotAllowed)
            }

            val call = withoutMapField(input)

            seen.elsewhere(mapId, call, reorders = name == "reorder_children")?.let { (given, other) ->
                val elsewhere = reachable(other, context.allowances)
                // The refusal names both maps' titles: a private one's keeps the conversation out of storage.
                context.named(mapId, summary)
                elsewhere?.let { context.named(other, it) }

                val where = when {
                    other == context.place.mapId -> "this conversation's map, not in “${summary.title}”: leave out map to work on it there"
                    elsewhere != null -> "“${elsewhere.title}”, not in “${summary.title}”: pass map: \"$other\" to work on it there"
                    else -> "another map, not in “${summary.title}”"
                }

                return failed("\"$given\" is in $where, or read “${summary.title}” for its own ids.${if (readOnly) "" else " Nothing changed."}", mapId, StepFailure.IdeaOnAnotherMap)
            }

            return outcome(mapId, summary, call, turns, context)
        }

        private suspend fun outcome(mapId: String, summary: MapSummary, call: JsonObject, turns: Boolean, context: ToolCallContext): ToolOutcome {
            val ran = carry(mapId, call, summary.metadata.isPrivate, context)

            if (ran.read) {
                if (!ran.touched) {
                    context.touched(mapId, ran.answer.changed, summary.metadata.isPrivate)
                }

                seen.saw(mapId, name, ran.answer)
            }

            val answer = ran.answer
            val text = if (turns || answer.text.isEmpty()) answer.text else "In “${summary.title}”: ${answer.text}"

            // A refusal that read nothing still names the map's title.
            if (text != answer.text && !ran.read && !ran.touched) {
                context.named(mapId, summary)
            }

            val changes = ran.written?.takeIf { answer.changed }?.let { listOf(MapChange(mapId, revisionOf(it), ran.base?.let(::revisionOf))) }.orEmpty()

            // The page says when a change was closer than its tool's name: an icon given or taken off, a status, a priority or a date set
            // alone, a move among the same siblings.
            val said = when (answer.detail) {
                ICON_DETAIL -> StepKind.ChangedIcon
                PLACED_DETAIL -> StepKind.PlacedIdea
                else -> MARKED_DETAILS[answer.detail] ?: kind
            }

            // Why it didn't work: what the page or the map's text came to, else what Orbit's result for the AI says, read for its shape alone.
            val failure = if (answer.ok) null else ran.failure ?: failureIn(answer.text)
            val status = if (answer.ok) StepStatus.Done else StepStatus.Failed
            val step = Step(said, answer.names, answer.count, mapId, answer.nodes, status, failure, answer.renamed.associate { it.from to it.to }, answer.removed)
            return ToolOutcome(ok = answer.ok, text = text, changed = answer.changed, step = step, changes = changes)
        }

        /**
         * Carries the call out on map `mapId`: through the screen showing it,
         * else on its text, as when the page shows another map by then, or
         * hasn't drawn it. A call that would have Orbit fetch from addresses
         * elsewhere is made only once every one of them was seen in the
         * conversation, exactly as the map would have it, and while the turn
         * stays within [ADDRESSES_A_TURN]; a turn stopped by then sends it no
         * more.
         */
        private suspend fun carry(mapId: String, call: JsonObject, private: Boolean, context: ToolCallContext): MapToolRun {
            var allowed = emptyList<String>()

            while (true) {
                val screen = screenOf(mapId)
                val ran = screen?.let { onScreen(it, mapId, call, allowed, private, context) }?.takeIf { it.answer.refused != "map" }

                val done = ran ?: if (name == SHOW_NODE) {
                    MapToolRun(MapToolAnswer(ok = false, text = "The person has left that map, so it can't be shown now. The other map tools still work on it."), read = false, failure = StepFailure.NotOnScreen)
                } else {
                    onText.run(mapId, name, call, allowed, beforeChanging = { context.beforeChanging(mapId) }, written = { context.touched(mapId, true, private) })
                }

                if (done.answer.refused != "addresses") {
                    // One the page didn't answer may have landed: its addresses count.
                    if (done.answer.changed || done.answer.text == MAYBE_MADE) {
                        addresses.add(mapId, allowed)
                    }

                    return done
                }

                val brought = done.answer.needs.associateWith { broughtForm(it, it in done.answer.inText, context::seen) }
                val unseen = brought.filterValues { it == null }.keys.toList()

                if (unseen.isNotEmpty() || brought.values.all { it in allowed }) {
                    return MapToolRun(MapToolAnswer(ok = false, text = unfetched(unseen.ifEmpty { done.answer.needs })), read = false, failure = StepFailure.AddressNotSeen)
                }

                val adding = (allowed + brought.values.filterNotNull()).distinct()

                // Without the web (Settings, or a conversation that has read a private map), no new web address goes on a map.
                if (!context.allowances.web) {
                    return MapToolRun(MapToolAnswer(ok = false, text = NO_WEB_ON_MAPS), read = false, failure = StepFailure.NotAllowed)
                }

                if (addresses.count() + addresses.newTo(mapId, adding) > ADDRESSES_A_TURN) {
                    return MapToolRun(MapToolAnswer(ok = false, text = tooManyAddresses(addresses.count())), read = false, failure = StepFailure.TooManyAddresses)
                }

                allowed = adding
            }
        }

        /**
         * Runs the call on the map a screen shows, through its page. A change
         * is tried first, on a copy of the map: one that won't go through
         * changes nothing, the person's field for typing included. One that
         * will has what's being typed on the map saved, then a version kept,
         * before the turn's first change to it, when it changes the map and the
         * map takes changes now: so the version holds the typing, which the
         * turn's Undo never takes back. A change isn't sent once the turn has
         * stopped, and once sent, its answer is waited for and recorded
         * whatever happens to the turn, in the page's own time. A page that
         * couldn't run the call leaves it to the map's text; one that didn't
         * answer may have made the change, so the AI is told to read the map
         * again.
         */
        private suspend fun onScreen(screen: ScreenMapTools, mapId: String, call: JsonObject, allowed: List<String>, private: Boolean, context: ToolCallContext): MapToolRun {
            if (readOnly) {
                val (answer, failure) = asked { screen.run(name, call, allowed) }
                return MapToolRun(answer, read = answer.refused == null, written = answer.markdown, failure = failure)
            }

            ensureGoing()
            val (tried, unanswered) = asked { screen.trial(name, call, allowed) }

            if (tried.refused != null || !tried.ok) {
                return MapToolRun(tried, read = tried.refused == null, failure = unanswered)
            }

            screen.saveTyping()

            if (tried.changed && screen.takesChanges()) {
                context.beforeChanging(mapId)
            }

            // Stopped while what was typed was saved or the version kept: the change isn't sent.
            ensureGoing()

            return withContext(NonCancellable) {
                val (answer, failure) = asked { screen.run(name, call, allowed) }

                if (answer.refused == null) {
                    context.touched(mapId, answer.changed, private)
                }

                MapToolRun(answer, read = answer.refused == null, written = answer.markdown, touched = true, base = answer.base, failure = failure)
            }
        }

        /**
         * The page's answer to `ask`, or what its failure means: nothing reached the map (its text takes the call), or
         * no one knows, and why, for its step.
         */
        private suspend fun asked(ask: suspend () -> MapToolAnswer): Pair<MapToolAnswer, StepFailure?> = try {
            ask() to null
        } catch (failed: PageException) {
            when (failed.kind) {
                PageException.Kind.TooOld, PageException.Kind.DidNotLoad, PageException.Kind.Refused -> MapToolAnswer(ok = false, text = "", refused = "map") to null
                else -> MapToolAnswer(ok = false, text = MAYBE_MADE) to failureOf(failed)
            }
        }

        private fun failed(text: String, mapId: String? = null, failure: StepFailure? = null) =
            ToolOutcome(ok = false, text = text, changed = false, step = Step(kind, mapId = mapId, status = StepStatus.Failed, failure = failure))

        /** What the AI is told names map `mapId` by its title: a private map's keeps the conversation only in memory, as one that read it. */
        private fun ToolCallContext.named(mapId: String, summary: MapSummary) {
            if (summary.metadata.isPrivate) {
                touched(mapId, changed = false, private = true)
            }
        }
    }
}

/**
 * The versions one turn of a conversation keeps before its changes: one for
 * each map, as the turn's first change to it is about to be made
 * ([ToolCallContext.beforeChanging]), which later calls get again without
 * keeping another. The engine makes one for each turn, keeping each with
 * [MapTools.keepVersion].
 */
class TurnVersions(private val keep: suspend (String) -> BeforeChange) {
    private val kept = HashMap<String, BeforeChange>()
    private val keeping = Mutex()

    suspend fun beforeChanging(mapId: String): BeforeChange = keeping.withLock {
        kept[mapId] ?: keep(mapId).also { kept[mapId] = it }
    }

    /** What the turn kept, by map. */
    suspend fun kept(): Map<String, BeforeChange> = keeping.withLock { kept.toMap() }
}
