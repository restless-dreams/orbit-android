package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

/** The fields of a connection this version reads and writes: any other one is a newer version's, kept as it was. */
private val FIELDS = setOf("id", "maker", "model", "baseUrl", "name", "workspace", "listedModel")

/**
 * A model as its maker listed it when the person chose it, from "more
 * models" too: the name the maker gives it, whether it takes Claude's
 * adaptive thinking, and whether it sees pictures and reads PDFs. It says
 * something of a connection's model only while that's still [id], so a
 * version that changes the model without knowing this field leaves nothing
 * wrong behind.
 */
data class ListedModel(
    val id: String,
    val name: String = "",
    val adaptiveThinking: Boolean? = null,

    /** Whether it sees pictures, as the list says (Anthropic's `image_input`); null when it says nothing. */
    val pictures: Boolean? = null,

    /** Whether it reads PDFs as documents, as the list says (Anthropic's `pdf_input`); null when it says nothing. */
    val pdfs: Boolean? = null,

    /** What a newer version wrote in it, and what of it this version can't read (a `name` of another shape), kept as it was. */
    val rest: JsonObject = JsonObject(emptyMap()),
)

/**
 * What a connection keeps of its model once it's chosen again: `fresh`, as
 * the maker's list says it now, with what a newer version added to `kept`
 * that the list doesn't set; `kept` when there's no list, or it says nothing.
 */
fun refreshedListing(kept: ListedModel?, fresh: ListedModel?): ListedModel? {
    if (kept == null || fresh == null) {
        return fresh ?: kept
    }

    val written = setOf("id", "name") + mapOf("adaptiveThinking" to fresh.adaptiveThinking, "pictures" to fresh.pictures, "pdfs" to fresh.pdfs).filterValues { it != null }.keys
    return fresh.copy(rest = JsonObject(kept.rest.filterKeys { it !in written }))
}

/**
 * An AI the person connected: its maker, model and address, and what they
 * call it. Its key is never here: only the phone's Keystore can open it
 * ([AssistantKeys]), so connections are settings, and a phone restored
 * from a backup lists them with "Add the key again".
 */
data class Connection(
    /** Random (a UUID): it names the key's file, and is the key's associated data, so it never says anything of the person. */
    val id: String,

    /** The maker's [Maker.id]; one this version doesn't know is a newer Orbit's, kept as it is. */
    val makerId: String,

    val model: String,

    /** Where its API answers, without a trailing slash: one of the maker's [Maker.baseUrls], or an `https://` address typed in. */
    val baseUrl: String,

    /** What the person calls it; empty for the maker's and model's names. */
    val name: String = "",

    /** Anthropic: the workspace a key that spans several sends its requests to (`anthropic-workspace-id`); empty for none. */
    val workspace: String = "",

    /** What its maker listed of its model when it was chosen ([ListedModel]): none for a model typed in, or one the maker said nothing of. */
    val listed: ListedModel? = null,

    /** What a newer version wrote in this connection, kept as it was. */
    val rest: JsonObject = JsonObject(emptyMap()),
) {
    val maker: Maker? get() = Makers.find(makerId)

    companion object {
        /** A new connection, with an id of its own. */
        fun new(maker: Maker, model: String, baseUrl: String, name: String = "", workspace: String = "", listed: ListedModel? = null): Connection =
            Connection(UUID.randomUUID().toString(), maker.id, model, baseUrl, name, workspace, listed?.takeIf { it.id == model })
    }
}

/**
 * The name `model` goes by on this connection: Orbit's for one its maker
 * recommends ("Claude Opus 5.5"), else the maker's own, as it listed it when
 * it was chosen ("Claude Fable 5.2"), else its id.
 */
fun Connection.modelName(model: String = this.model): String =
    maker?.recommended?.firstOrNull { it.id == model }?.name ?: listed?.takeIf { it.id == model }?.name?.takeIf { it.isNotBlank() } ?: model

/**
 * What the model chip calls `model` beside its maker's mark: the short name
 * its maker's entry gives a recommended one ([Model.short]), else the name
 * its maker listed without the words the mark already says
 * ([Maker.modelPrefix]: "Fable 5.2"), else its id.
 */
fun Connection.shortModelName(model: String = this.model): String {
    maker?.recommended?.firstOrNull { it.id == model }?.let { return it.short }
    val name = listed?.takeIf { it.id == model }?.name?.takeIf { it.isNotBlank() } ?: return model
    return maker?.modelPrefix?.let { prefix -> name.removePrefix(prefix).takeIf { it.isNotBlank() } } ?: name
}

/**
 * Whether `model` takes Claude's adaptive thinking, so it can be asked to
 * show a summary of it: as its maker listed it when it was chosen, else as
 * the maker's entry in Orbit says; null when neither says, as for a model
 * typed in, and then nothing is asked of its thinking.
 */
fun Connection.adaptiveThinking(model: String = this.model): Boolean? =
    listed?.takeIf { it.id == model }?.adaptiveThinking ?: maker?.recommended?.firstOrNull { it.id == model }?.adaptiveThinking

/** The connections as the settings keep them: a JSON array, which keeps what a newer version added to each. */
object Connections {
    private val json = Json { ignoreUnknownKeys = true }

    /** The connections in `text`; none when it's empty or isn't what this or a newer version writes. */
    fun decode(text: String?): List<Connection> {
        if (text.isNullOrBlank()) {
            return emptyList()
        }

        val entries = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()

        return entries.mapNotNull { entry ->
            val fields = entry as? JsonObject ?: return@mapNotNull null

            fun field(name: String): String? = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val id = field("id") ?: return@mapNotNull null
            val maker = field("maker") ?: return@mapNotNull null

            val listed = listedOf(fields["listedModel"])

            Connection(
                id = id,
                makerId = maker,
                model = field("model").orEmpty(),
                baseUrl = field("baseUrl").orEmpty(),
                name = field("name").orEmpty(),
                workspace = field("workspace").orEmpty(),
                listed = listed,
                // A listed model this version can't read stays as it was.
                rest = JsonObject(fields.filterKeys { it !in FIELDS || (it == "listedModel" && listed == null) }),
            )
        }
    }

    /**
     * A model as its maker listed it, as [encode] writes it, with what a
     * newer version added to it, and any field of it this version can't
     * read, in its `rest`; none without an id this version can read.
     */
    private fun listedOf(element: JsonElement?): ListedModel? {
        val fields = element as? JsonObject ?: return null
        val id = (fields["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        val name = (fields["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        fun flag(field: String): Boolean? = (fields[field] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val adaptiveThinking = flag("adaptiveThinking")
        val pictures = flag("pictures")
        val pdfs = flag("pdfs")
        val flags = mapOf("adaptiveThinking" to adaptiveThinking, "pictures" to pictures, "pdfs" to pdfs)
        val read = setOf("id") + listOfNotNull("name".takeIf { name != null }) + flags.filterValues { it != null }.keys
        return ListedModel(id, name.orEmpty(), adaptiveThinking, pictures, pdfs, JsonObject(fields.filterKeys { it !in read }))
    }

    fun encode(connections: List<Connection>): String = JsonArray(
        connections.map { connection ->
            JsonObject(
                connection.rest + mapOf(
                    "id" to JsonPrimitive(connection.id),
                    "maker" to JsonPrimitive(connection.makerId),
                    "model" to JsonPrimitive(connection.model),
                    "baseUrl" to JsonPrimitive(connection.baseUrl),
                    "name" to JsonPrimitive(connection.name),
                    "workspace" to JsonPrimitive(connection.workspace),
                ) + listOfNotNull(connection.listed?.let { "listedModel" to listedJson(it) }),
            )
        },
    ).toString()

    /** `listed` as the settings keep it: what this version reads of it, and its `rest` as it came, a field this version couldn't read included. */
    private fun listedJson(listed: ListedModel): JsonObject {
        val flags = mapOf("adaptiveThinking" to listed.adaptiveThinking, "pictures" to listed.pictures, "pdfs" to listed.pdfs)
        val read = mapOf("id" to JsonPrimitive(listed.id), "name" to JsonPrimitive(listed.name)) + flags.mapNotNull { (field, value) -> value?.let { field to JsonPrimitive(it) } }
        return JsonObject(read + listed.rest)
    }
}
