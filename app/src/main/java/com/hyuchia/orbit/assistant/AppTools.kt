package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.ZoneId

/** The field of the app's own tools that lets private maps in, offered only while the person lets the assistant reach them. */
internal const val PRIVATE_FIELD = "include_private"

/** A field of an app tool's input, as its JSON Schema says it. */
internal class Field(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = false,

    /** The type of a list's items. */
    val items: String? = null,

    val minimum: Int? = null,
)

/** The JSON Schema of an app tool's input: an object of `fields`. */
internal fun schemaOf(fields: List<Field>): JsonObject {
    val properties = fields.associate { field ->
        val schema = buildMap<String, JsonElement> {
            put("type", JsonPrimitive(field.type))
            put("description", JsonPrimitive(field.description))
            field.items?.let { put("items", JsonObject(mapOf("type" to JsonPrimitive(it)))) }
            field.minimum?.let { put("minimum", JsonPrimitive(it)) }
        }

        field.name to JsonObject(schema)
    }

    val required = fields.filter { it.required }.map { JsonPrimitive(it.name) }
    return JsonObject(mapOf("type" to JsonPrimitive("object"), "properties" to JsonObject(properties)) + if (required.isEmpty()) emptyMap() else mapOf("required" to JsonArray(required)))
}

/** `input`'s field `name`, in any case, as models give fields: its text, trimmed; null when it's missing, blank or not text. */
internal fun JsonObject.text(name: String): String? =
    (entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Whether `input` gives field `name`, in any case, as anything but text:
 * an object, a list, a number, true or false, null, or blank text. A call
 * that gives [MAP_FIELD] so is refused, never taken for the turn's own map.
 */
internal fun JsonObject.misgiven(name: String): Boolean = entries.any { it.key.equals(name, ignoreCase = true) } && text(name) == null

/** What the AI is told of a call `tool` whose [MAP_FIELD] isn't a map's id ([misgiven]). */
internal fun mapNotAnId(tool: String) = "$tool's map has to be a map's id from list_maps, as text: leave it out to work on this conversation's map. Nothing was done."

/** `input`'s field `name`, in any case: true or false, also as text, as some models write them; null when missing. */
internal fun JsonObject.flag(name: String): Boolean? {
    val value = entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value as? JsonPrimitive ?: return null
    return value.booleanOrNull ?: value.content.lowercase().toBooleanStrictOrNull()
}

/** `input`'s field `name`, in any case, as a whole number, also as text; null when missing or not one. */
internal fun JsonObject.whole(name: String): Int? {
    val value = entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value as? JsonPrimitive ?: return null
    return value.intOrNull ?: value.content.trim().toIntOrNull()
}

/** What the AI is told when the map a call names isn't here, or is out of its reach: the same either way, so a private map isn't given away. */
internal fun noMapWithId(mapId: String) = "No map has the id \"$mapId\". list_maps gives every map's id."

/** A call that couldn't be carried out: nothing changed, and `text` says why, as `failure` says it under its step when it's given. */
internal fun refused(kind: StepKind, text: String, mapId: String? = null, failure: StepFailure? = null) =
    ToolOutcome(ok = false, text = text, changed = false, step = Step(kind, mapId = mapId, status = StepStatus.Failed, failure = failure))

/**
 * The app's own tools for the assistant, beside Orbit's map tools
 * ([MapTools]), which this offers with them: finding, reading, making and
 * opening maps, and linking them ([MapAppTools]). A turn's tools share what
 * it has added to maps: at most [ADDRESSES_A_TURN] new web addresses, the
 * map tools' changes and the app's together.
 *
 * What the person lets the assistant do holds for each: other maps only
 * while it may read them, new maps and other maps' changes only while it may
 * change them; and a private map only while private maps are let in and
 * unlocked, checked as a call runs, otherwise exactly as a map that isn't
 * here: never listed, found, read, opened, linked or named, in an error
 * either. Every private map a call reads makes the conversation private
 * ([ToolCallContext.touched]), which keeps it off the phone's storage and
 * the web.
 */
class AppTools(
    private val mapTools: MapTools,
    internal val maps: MapRepository,
    private val privateView: StateFlow<PrivateView>,
    internal val links: MapLinks?,

    /** Runs Orbit's map tools on a new map's text, on the spare page, as it's made. */
    internal val runner: MapToolRunner,

    internal val openings: MapOpenings,
    internal val words: Words,

    /** The style new maps take (Settings), as Home's New map gives them. */
    internal val newMapStyle: suspend () -> String? = { null },

    internal val zone: () -> ZoneId = ZoneId::systemDefault,

    /** How long open_map waits for the map it opened to be drawn on screen, before it answers without it. */
    internal val screenWait: Long = SCREEN_WAIT_MILLIS,

    /** Pages and pictures from the public internet. */
    internal val web: WebPages = WebPages(),

    /** Where pictures and files come into maps. */
    internal val media: MapMediaIn = MapMediaIn.of(maps),

    /** Pictures as they go to the AI, drawn again clean. */
    internal val pictures: PicturesForTheAi = AndroidPicturesForTheAi(),
) : ToolSet, ToolInstructions {
    /** Files the person adds to a conversation, as they go to the AI: the panel's. */
    val files = AssistantFiles(pictures)

    override fun tools(place: TurnPlace, allowances: Allowances): List<AssistantTool> = tools(place, allowances, TurnMemory())

    override fun tools(place: TurnPlace, allowances: Allowances, memory: TurnMemory): List<AssistantTool> {
        val orbits = mapTools.tools(place, allowances, memory)
        return orbits + MapAppTools(this, place, allowances, memory.addresses).offered() + WebAndFileTools(this, place, allowances, orbits, memory.pages).offered()
    }

    override fun instructions(place: TurnPlace, allowances: Allowances): String {
        val own = MapAppTools(this, place, allowances, TurnAddresses()).instructions()
        val web = if (allowances.web) WEB_INSTRUCTIONS else ""
        val files = if (place.mapId != null || allowances.readOtherMaps) FILE_INSTRUCTIONS else ""
        return listOf(mapTools.instructions(place, allowances), own, files, web).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** The map `mapId` names, while it's in the turn's reach: a private map only when private maps are let in and unlocked, checked now. */
    internal fun reachable(mapId: String, allowances: Allowances): MapSummary? = maps.summary(mapId)?.takeIf { inReach(it, allowances) }

    /** Whether `map` is in the turn's reach now. */
    internal fun inReach(map: MapSummary, allowances: Allowances): Boolean = !map.metadata.isPrivate || allowances.privateMaps && !privateView.value.hides(map)

    /** Whether a private map can be made now: private maps are let in, and unlocked. */
    internal fun privateMapsOpen(allowances: Allowances): Boolean = allowances.privateMaps && !privateView.value.locked

    /** Whether the person is presenting or studying a map now, which opening another would end. */
    internal suspend fun presenting(): Boolean = mapTools.screens().any { it.busy() }

    /**
     * The maps the assistant opens ([MapOpenings]), as the app's screen
     * opens them: one that comes while the person is presenting or studying
     * a map, as they began to while it waited, isn't opened, as opening it
     * would end that.
     */
    val toOpen: Flow<AssistantOpening> get() = openings.openings.filter { !presenting() }

    /** The screen that shows map `mapId` now, which carries out calls on it through its page. */
    internal fun screenOf(mapId: String): ScreenMapTools? = mapTools.screenOf(mapId)

    private companion object {
        const val SCREEN_WAIT_MILLIS = 8_000L

        const val FILE_INSTRUCTIONS = "- look_at shows you an idea's picture or file, as read_node names it; attach_to_idea puts a file the person added to the conversation on an idea."

        const val WEB_INSTRUCTIONS = "- web_fetch reads a web page, and picture_from_web puts a picture from the web on an idea: only addresses that came from this conversation, exactly as written there (from the person, a map, a file, a search or a page you read), over HTTPS, and a few a turn."
    }
}
