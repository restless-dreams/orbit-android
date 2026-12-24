package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.writeAtomically
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.security.MessageDigest
import java.util.WeakHashMap

/** The conversations' format: a newer one that this version would misread raises `compatible` past it, and this version leaves those out. */
internal const val CONVERSATION_FORMAT = 1

private const val JSON_ENDING = ".json"
private const val FILES_ENDING = ".files"

/** Conversation ids are UUIDs: anything else can't name a file here. */
private val ID = Regex("[A-Za-z0-9-]{1,64}")

/** The fields of a conversation and of a turn this version reads and writes: any other is a newer version's, kept as it was. */
private val CONVERSATION_FIELDS = setOf("format", "compatible", "id", "map", "created", "connection", "turns", "touched", "made", "approved", "offer", "model")
private val TURN_FIELDS = setOf("id", "asked", "context", "place", "started", "connection", "messages", "steps", "changes", "usage", "end", "takenBack")

/**
 * The conversations kept on this phone, in `filesDir/assistant/`: Home's
 * in `home/`, each map's in `maps/<a hash of its id>/`, each conversation
 * a JSON file written whole ([writeAtomically]), with the pictures and
 * documents it sent in a folder beside it, by their content's hash. No
 * backup, export, share or sync takes them (`OrbitBackupAgent.backupFiles`
 * picks what leaves), and a private conversation is never here: writing
 * one deletes what was kept of it.
 *
 * A file this version can't read whole, or that a newer version marks as
 * one it would misread, is left out of the lists, and never written over:
 * only deleting the conversation, its map's or all of them removes it.
 */
class ConversationStore(private val folder: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Mutex()

    /** The hashes of attachments already written, so each is hashed once. */
    private val hashes = WeakHashMap<Attachment, String>()

    /** `mapId`'s conversations (Home's for null), newest first, without reading their files' pictures. */
    suspend fun summaries(mapId: String?): List<ConversationSummary> = withContext(io) {
        lock.withLock {
            folderOf(mapId).listFiles { file -> file.isFile && file.name.endsWith(JSON_ENDING) }.orEmpty()
                .mapNotNull { file -> decode(file, withFiles = false)?.takeIf { it.mapId == mapId }?.summary }
                .sortedByDescending { it.changed }
        }
    }

    /** Conversation `id` of `mapId`, with its pictures and documents; null when it isn't here or can't be read. */
    suspend fun read(mapId: String?, id: String): Conversation? = withContext(io) {
        lock.withLock { fileOf(mapId, id)?.let { decode(it, withFiles = true) }?.takeIf { it.mapId == mapId } }
    }

    /** Keeps `conversation`, in place of what was kept of it; a private one isn't kept, and what was is deleted. */
    suspend fun write(conversation: Conversation) = withContext(io) {
        lock.withLock {
            val file = fileOf(conversation.mapId, conversation.id) ?: return@withLock

            if (conversation.private) {
                deleteLocked(file)
                return@withLock
            }

            // One a newer version wrote, that this version would misread, is never written over.
            if (file.isFile && !readable(file)) {
                return@withLock
            }

            val files = File(file.parentFile, conversation.id + FILES_ENDING)
            file.parentFile?.mkdirs()
            writeAtomically(file, encode(conversation, files).toString())
        }
    }

    /** Deletes what's kept of conversation `id` of `mapId`. */
    suspend fun delete(mapId: String?, id: String) = withContext(io) {
        lock.withLock { fileOf(mapId, id)?.let(::deleteLocked) }
    }

    /** Deletes every conversation of `mapId` (Home's for null). */
    suspend fun deleteAll(mapId: String?) = withContext(io) {
        lock.withLock { folderOf(mapId).deleteRecursively() }
    }

    /** Deletes every conversation kept. */
    suspend fun deleteAll() = withContext(io) {
        lock.withLock {
            File(folder, "home").deleteRecursively()
            File(folder, "maps").deleteRecursively()
        }
    }

    /** The conversations kept that are on, read or changed any of `mapIds`: as (their map, their id). */
    suspend fun touching(mapIds: Set<String>): List<Pair<String?, String>> = withContext(io) {
        lock.withLock {
            val folders = listOf(File(folder, "home")) + File(folder, "maps").listFiles { file -> file.isDirectory }.orEmpty()

            folders.flatMap { each -> each.listFiles { file -> file.isFile && file.name.endsWith(JSON_ENDING) }.orEmpty().toList() }.mapNotNull { file ->
                // One that can't be read is checked by the maps it names, as far as they can be read: it may hold a private map's words.
                val fields = parsed(file) ?: return@mapNotNull null
                val conversation = decodeFields(fields, null)
                val named = conversation?.let { it.touched + listOfNotNull(it.mapId) + it.turns.mapNotNull { turn -> turn.place.mapId } } ?: strings(fields["touched"]) + listOfNotNull(fields.string("map"))
                val id = fields.string("id") ?: file.name.removeSuffix(JSON_ENDING)
                if (named.any { it in mapIds }) fields.string("map") to id else null
            }
        }
    }

    /** The maps that have conversations kept, by the map each folder's conversations name (one read is enough: a folder is its map's). */
    suspend fun mapIds(): Set<String> = withContext(io) {
        lock.withLock {
            File(folder, "maps").listFiles { file -> file.isDirectory }.orEmpty().mapNotNull { each ->
                each.listFiles { file -> file.isFile && file.name.endsWith(JSON_ENDING) }.orEmpty().firstNotNullOfOrNull { parsed(it)?.string("map") }
            }.toSet()
        }
    }

    private fun deleteLocked(file: File) {
        file.delete()
        File(file.parentFile, file.name.removeSuffix(JSON_ENDING) + FILES_ENDING).deleteRecursively()
    }

    private fun folderOf(mapId: String?): File = if (mapId == null) File(folder, "home") else File(File(folder, "maps"), hash(mapId).take(32))

    private fun fileOf(mapId: String?, id: String): File? = id.takeIf { ID.matches(it) }?.let { File(folderOf(mapId), it + JSON_ENDING) }

    private fun parsed(file: File): JsonObject? = runCatching { streamJson.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()

    /** Whether this version reads `file` right: JSON whose `compatible` isn't past this version's format. */
    private fun readable(file: File): Boolean = parsed(file)?.let(::compatible) == true

    private fun compatible(fields: JsonObject): Boolean = ((fields["compatible"] as? JsonPrimitive)?.intOrNull ?: CONVERSATION_FORMAT) <= CONVERSATION_FORMAT

    private fun decode(file: File, withFiles: Boolean): Conversation? {
        val fields = parsed(file) ?: return null
        return decodeFields(fields, if (withFiles) File(file.parentFile, file.name.removeSuffix(JSON_ENDING) + FILES_ENDING) else null)
    }

    /** The conversation `fields` hold, its files read from `files` (none when null); null when this version can't read it right. */
    private fun decodeFields(fields: JsonObject, files: File?): Conversation? {
        if (!compatible(fields)) {
            return null
        }

        val id = fields.string("id")?.takeIf { ID.matches(it) } ?: return null

        return runCatching {
            Conversation(
                id = id,
                mapId = fields.string("map"),
                created = fields.long("created") ?: 0,
                connectionId = fields.string("connection"),
                turns = (fields["turns"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { turn -> turnOf(turn, files) } },
                touched = strings(fields["touched"]).toSet(),
                made = strings(fields["made"]).toSet(),
                approved = strings(fields["approved"]).toSet(),
                offer = fields.obj("offer")?.let(::offerOf),
                // The model picked with the chip names the connection it was picked for: an earlier version, which keeps it as it is, may have changed the connection since.
                model = fields.obj("model")?.let { model -> PickedModel(model.string("connection") ?: return@let null, model.string("model") ?: return@let null) },
                rest = JsonObject(fields.filterKeys { it !in CONVERSATION_FIELDS }),
            )
        }.getOrNull()
    }

    private fun offerOf(fields: JsonObject): Offer? = Offer(
        system = fields.string("system") ?: return null,
        tools = (fields["tools"] as? JsonArray).orEmpty().mapNotNull { tool ->
            val each = tool as? JsonObject ?: return@mapNotNull null
            ToolDefinition(each.string("name") ?: return@mapNotNull null, each.string("description").orEmpty(), each.obj("inputSchema") ?: return@mapNotNull null, each.boolean("readOnly") == true, each.boolean("destructive") == true)
        },
        webSearch = fields.boolean("webSearch") == true,
    )

    private fun turnOf(fields: JsonObject, files: File?): Turn? {
        val place = fields.obj("place")

        return Turn(
            id = fields.string("id") ?: return null,
            asked = (fields.obj("asked")?.let { messageOf(it, files) } as? ChatMessage.User) ?: return null,
            context = fields.string("context").orEmpty(),
            place = TurnPlace(place?.string("map"), place?.string("focus"), place?.string("subject")),
            started = fields.long("started") ?: 0,
            connectionId = fields.string("connection"),
            messages = (fields["messages"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { message -> messageOf(message, files) } },
            steps = (fields["steps"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::stepOf) },
            changes = (fields["changes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::changeOf) },
            usage = fields.obj("usage")?.let { Usage(it.long("input") ?: 0, it.long("output") ?: 0, it.long("cachedInput") ?: 0, it.long("reasoning") ?: 0, it.boolean("estimated") == true) } ?: Usage(),
            // A turn read back that never ended was running as Orbit closed.
            end = fields.string("end")?.let { name -> TurnEnd.entries.firstOrNull { it.name == name } ?: TurnEnd.Answered },
            takenBack = fields.boolean("takenBack") == true,
            rest = JsonObject(fields.filterKeys { it !in TURN_FIELDS }),
        )
    }

    private fun messageOf(fields: JsonObject, files: File?): ChatMessage? = when (fields.string("role")) {
        "user" -> ChatMessage.User(fields.string("text").orEmpty(), attachmentsOf(fields["files"], files), attachmentsOf(fields["originals"], files))

        "assistant" -> ChatMessage.Assistant(
            text = fields.string("text").orEmpty(),
            toolCalls = (fields["calls"] as? JsonArray).orEmpty().mapNotNull { call ->
                val each = call as? JsonObject ?: return@mapNotNull null
                val arguments = each.string("arguments").orEmpty()
                ToolCall(each.string("id") ?: return@mapNotNull null, each.string("name").orEmpty(), inputOf(arguments), arguments)
            },
            // A record without its model is from before it was written: it names no model, so its reasoning goes as text.
            kept = fields.obj("kept")?.let { kept ->
                val raw = kept["raw"] ?: return@let null
                Kept(kept.string("maker") ?: return@let null, kept.string("baseUrl") ?: return@let null, raw, kept.string("model").orEmpty())
            },
            citations = (fields["citations"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { citation -> citation.string("url")?.let { url -> Citation(url, citation.string("title")) } } },
            searchSuggestions = fields.string("searchSuggestions"),
        )

        "results" -> ChatMessage.ToolResults(
            (fields["results"] as? JsonArray).orEmpty().mapNotNull { result ->
                val each = result as? JsonObject ?: return@mapNotNull null
                ToolResult(each.string("call") ?: return@mapNotNull null, each.string("name").orEmpty(), each.string("text").orEmpty(), attachmentsOf(each["files"], files), each.boolean("error") == true)
            },
        )

        else -> null
    }

    private fun stepOf(fields: JsonObject): TurnStep? {
        val kind = fields.string("kind")?.let { name -> StepKind.entries.firstOrNull { it.name == name } } ?: return null
        val status = fields.string("status")?.let { name -> StepStatus.entries.firstOrNull { it.name == name } } ?: StepStatus.Done
        // A reason this version doesn't know reads as none: the step says only that it didn't work.
        val failure = fields.string("why")?.let { name -> StepFailure.entries.firstOrNull { it.name == name } }

        return TurnStep(
            callId = fields.string("call"),
            answer = (fields["answer"] as? JsonPrimitive)?.intOrNull ?: return null,
            step = Step(
                kind,
                strings(fields["names"]),
                (fields["count"] as? JsonPrimitive)?.intOrNull,
                fields.string("map"),
                strings(fields["ideas"]),
                status,
                failure,
                fields.obj("renamed")?.mapNotNull { (from, to) -> (to as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { from to it } }?.toMap().orEmpty(),
                strings(fields["removed"]),
            ),
        )
    }

    private fun changeOf(fields: JsonObject): TurnChange? = TurnChange(
        mapId = fields.string("map") ?: return null,
        version = fields.string("version"),
        before = fields.string("before")?.let(::Revision),
        after = Revision(fields.string("after") ?: return null),
        unbroken = fields.boolean("unbroken"),
        made = fields.boolean("made") == true,
    )

    /** The pictures and documents `element` names, read from `folder`: those whose file is gone are left out, and all of them without a folder (a list's summary). */
    private fun attachmentsOf(element: JsonElement?, folder: File?): List<Attachment> {
        if (folder == null) {
            return emptyList()
        }

        return (element as? JsonArray).orEmpty().mapNotNull { entry ->
            val fields = entry as? JsonObject ?: return@mapNotNull null
            val file = fields.string("file")?.takeIf { HASH.matches(it) } ?: return@mapNotNull null
            val bytes = runCatching { File(folder, file).readBytes() }.getOrNull() ?: return@mapNotNull null
            Attachment(fields.string("name").orEmpty(), fields.string("type").orEmpty(), bytes, fields.string("as")).also { hashes[it] = file }
        }
    }

    private fun encode(conversation: Conversation, files: File): JsonObject = JsonObject(
        conversation.rest + mapOf(
            "format" to JsonPrimitive(CONVERSATION_FORMAT),
            "compatible" to JsonPrimitive(CONVERSATION_FORMAT),
            "id" to JsonPrimitive(conversation.id),
            "map" to (conversation.mapId?.let(::JsonPrimitive) ?: JsonNull),
            "created" to JsonPrimitive(conversation.created),
            "connection" to (conversation.connectionId?.let(::JsonPrimitive) ?: JsonNull),
            "turns" to JsonArray(conversation.turns.map { encode(it, files) }),
            "touched" to strings(conversation.touched),
            "made" to strings(conversation.made),
            "approved" to strings(conversation.approved),
            "offer" to (conversation.offer?.let(::encode) ?: JsonNull),
            "model" to (conversation.model?.let { JsonObject(mapOf("connection" to JsonPrimitive(it.connectionId), "model" to JsonPrimitive(it.model))) } ?: JsonNull),
        ),
    )

    private fun encode(offer: Offer): JsonObject = JsonObject(
        mapOf(
            "system" to JsonPrimitive(offer.system),
            "tools" to JsonArray(
                offer.tools.map {
                    JsonObject(
                        mapOf(
                            "name" to JsonPrimitive(it.name),
                            "description" to JsonPrimitive(it.description),
                            "inputSchema" to it.inputSchema,
                            "readOnly" to JsonPrimitive(it.readOnly),
                            "destructive" to JsonPrimitive(it.destructive),
                        ),
                    )
                },
            ),
            "webSearch" to JsonPrimitive(offer.webSearch),
        ),
    )

    private fun encode(turn: Turn, files: File): JsonObject = JsonObject(
        turn.rest + mapOf(
            "id" to JsonPrimitive(turn.id),
            "asked" to encode(turn.asked, files),
            "context" to JsonPrimitive(turn.context),
            "place" to JsonObject(
                mapOf("map" to nullable(turn.place.mapId), "focus" to nullable(turn.place.focusId), "subject" to nullable(turn.place.subjectId)),
            ),
            "started" to JsonPrimitive(turn.started),
            "connection" to nullable(turn.connectionId),
            "messages" to JsonArray(turn.messages.map { encode(it, files) }),
            "steps" to JsonArray(
                turn.steps.map { each ->
                    JsonObject(
                        mapOf(
                            "call" to nullable(each.callId),
                            "answer" to JsonPrimitive(each.answer),
                            "kind" to JsonPrimitive(each.step.kind.name),
                            "names" to strings(each.step.names),
                            "count" to (each.step.count?.let(::JsonPrimitive) ?: JsonNull),
                            "map" to nullable(each.step.mapId),
                            "ideas" to strings(each.step.nodeIds),
                            "status" to JsonPrimitive(each.step.status.name),
                        ) + listOfNotNull(each.step.failure?.let { "why" to JsonPrimitive(it.name) }) +
                            (if (each.step.renamed.isEmpty()) emptyMap() else mapOf("renamed" to JsonObject(each.step.renamed.mapValues { (_, to) -> JsonPrimitive(to) }))) +
                            if (each.step.removed.isEmpty()) emptyMap() else mapOf("removed" to strings(each.step.removed)),
                    )
                },
            ),
            "changes" to JsonArray(
                turn.changes.map { change ->
                    JsonObject(
                        mapOf(
                            "map" to JsonPrimitive(change.mapId),
                            "version" to nullable(change.version),
                            "before" to nullable(change.before?.hash),
                            "after" to JsonPrimitive(change.after.hash),
                            "unbroken" to (change.unbroken?.let(::JsonPrimitive) ?: JsonNull),
                        ) + if (change.made) mapOf("made" to JsonPrimitive(true)) else emptyMap(),
                    )
                },
            ),
            "usage" to JsonObject(
                mapOf(
                    "input" to JsonPrimitive(turn.usage.input),
                    "output" to JsonPrimitive(turn.usage.output),
                    "cachedInput" to JsonPrimitive(turn.usage.cachedInput),
                    "reasoning" to JsonPrimitive(turn.usage.reasoning),
                ) + if (turn.usage.estimated) mapOf("estimated" to JsonPrimitive(true)) else emptyMap(),
            ),
            "end" to nullable(turn.end?.name),
            "takenBack" to JsonPrimitive(turn.takenBack),
        ),
    )

    // The error isn't written: it's for the screen while Orbit runs, and a maker's message in it may quote anything.
    private fun encode(message: ChatMessage, files: File): JsonObject = when (message) {
        is ChatMessage.User -> JsonObject(
            mapOf("role" to JsonPrimitive("user"), "text" to JsonPrimitive(message.text), "files" to encode(message.attachments, files)) +
                if (message.originals.isEmpty()) emptyMap() else mapOf("originals" to encode(message.originals, files)),
        )

        is ChatMessage.Assistant -> JsonObject(
            mapOf(
                "role" to JsonPrimitive("assistant"),
                "text" to JsonPrimitive(message.text),
                "calls" to JsonArray(message.toolCalls.map { JsonObject(mapOf("id" to JsonPrimitive(it.id), "name" to JsonPrimitive(it.name), "arguments" to JsonPrimitive(it.arguments))) }),
                "kept" to (message.kept?.let { JsonObject(mapOf("maker" to JsonPrimitive(it.makerId), "baseUrl" to JsonPrimitive(it.baseUrl), "model" to JsonPrimitive(it.model), "raw" to it.raw)) } ?: JsonNull),
                "citations" to JsonArray(message.citations.map { JsonObject(mapOf("url" to JsonPrimitive(it.url), "title" to nullable(it.title))) }),
                "searchSuggestions" to nullable(message.searchSuggestions),
            ),
        )

        is ChatMessage.ToolResults -> JsonObject(
            mapOf(
                "role" to JsonPrimitive("results"),
                "results" to JsonArray(
                    message.results.map {
                        JsonObject(
                            mapOf(
                                "call" to JsonPrimitive(it.callId),
                                "name" to JsonPrimitive(it.name),
                                "text" to JsonPrimitive(it.text),
                                "files" to encode(it.attachments, files),
                                "error" to JsonPrimitive(it.isError),
                            ),
                        )
                    },
                ),
            ),
        )
    }

    /** Each attachment as its name, type and file, written into `files` by its hash the first time, and a person's own file with the name its copy for the AI went by. */
    private fun encode(attachments: List<Attachment>, files: File): JsonArray = JsonArray(
        attachments.map { attachment ->
            val name = hashes.getOrPut(attachment) { hash(attachment.bytes) }
            val file = File(files, name)

            if (!file.isFile && attachment.bytes.isNotEmpty()) {
                files.mkdirs()
                writeAtomically(file, attachment.bytes)
            }

            JsonObject(mapOf("name" to JsonPrimitive(attachment.name), "type" to JsonPrimitive(attachment.mediaType), "file" to JsonPrimitive(name)) + listOfNotNull(attachment.sentAs?.let { "as" to JsonPrimitive(it) }))
        },
    )

    private companion object {
        val HASH = Regex("[0-9a-f]{64}")

        fun hash(text: String): String = hash(text.toByteArray(Charsets.UTF_8))

        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun nullable(text: String?): JsonElement = text?.let(::JsonPrimitive) ?: JsonNull

        fun strings(values: Collection<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

        fun strings(element: JsonElement?): List<String> = (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
    }
}
