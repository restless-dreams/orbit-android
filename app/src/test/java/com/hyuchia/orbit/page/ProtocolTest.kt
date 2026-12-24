package com.hyuchia.orbit.page

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.assistant.StepFailure
import com.hyuchia.orbit.assistant.failureIn
import com.hyuchia.orbit.present.AUDIENCE_PROTOCOL
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The app and its pages read each other's JSON. web/protocol-examples.ts
 * has one of each message between them, written as the sender writes it and
 * checked against the pages' own types; the pages' build writes them into
 * `page-protocol.json`, which these tests read.
 */
class ProtocolTest {
    private val examples: JsonObject = protocolJson.parseToJsonElement(
        requireNotNull(ProtocolTest::class.java.classLoader?.getResource("page-protocol.json")) { "No page-protocol.json on the test classpath: build web/" }.readText(),
    ).jsonObject

    /** The examples of `kind` (`commands` or `messages`) for `page` (`map` or `audience`). */
    private fun examples(page: String, kind: String): List<JsonObject> = examples.getValue(page).jsonObject.getValue(kind).jsonArray.map { it.jsonObject }

    private val JsonObject.type: String get() = getValue("type").jsonPrimitive.content

    /** The kinds of messages a sealed type has, by the names they're written with. */
    private fun kinds(serializer: KSerializer<*>): Set<String> = serializer.descriptor.getElementDescriptor(1).elementNames.toSet()

    @Test
    fun `messages from the page are read with the map they're about, and words a newer page adds`() {
        val message = protocolJson.decodeFromString(MapMessage.serializer(), """{"type":"details","id":"tokyo","map":"trip","later":true}""")

        assertEquals(MapMessage.Details("tokyo"), message)
    }

    @Test
    fun `numbers a map writes that an Int can't hold never lose the map's state, nor a save with an edit in it`() {
        // As Orbit reads them, and as the page sent them before it made them whole (web/whole-numbers.ts): `maxDepth: 1.5`,
        // `type: goal@99999999999`, `priority: 1000000000000` and `priority: -1e21`.
        val state = """{"title":"Plans","options":{"maxDepth":1.5},"nodes":[{"id":"plans","text":"Plans"},""" +
            """{"id":"savings","text":"Savings","parentId":"plans","type":"goal","typeVersion":99999999999},""" +
            """{"id":"errands","text":"Errands","parentId":"plans","priority":1000000000000},""" +
            """{"id":"chores","text":"Chores","parentId":"plans","priority":-1e+21}]}"""
        val ready = protocolJson.decodeFromString(MapMessage.serializer(), """{"type":"ready","state":$state}""")
        val saved = protocolJson.decodeFromString(MapMessage.serializer(), """{"type":"saved","kind":"update","markdown":"# Plans","state":$state}""")
        val read = (saved as MapMessage.Saved).state

        assertEquals(MapMessage.Ready(read), ready)
        // Orbit shows the levels up to maxDepth, so 1.5 shows what 2 does; a goal written for a version past an Int's is newer than
        // this app's, an idea like any other here.
        assertEquals(2, read.options.maxDepth)
        assertEquals(Int.MAX_VALUE, read.nodes[1].typeVersion)
        assertFalse(read.nodes[1].isGoal)
        assertEquals(listOf(Int.MAX_VALUE, Int.MIN_VALUE), read.nodes.drop(2).map { it.priority })
    }

    @Test
    fun `a job's answer is read whatever map the page has`() {
        val message = protocolJson.decodeFromString(MapMessage.serializer(), """{"type":"result","job":7,"value":{"count":2},"map":"other"}""")

        assertEquals(7, (message as MapMessage.Result).job)
    }

    @Test
    fun `the app writes each command as the map's page reads it, field for field`() {
        for (example in examples("map", "commands").filter { it.type != LANGUAGE }) {
            val command = protocolJson.decodeFromJsonElement(MapCommand.serializer(), example)

            assertEquals(example.type, canonical(example), canonical(protocolJson.encodeToJsonElement(MapCommand.serializer(), command)))
        }
    }

    @Test
    fun `the app writes each command as the audience's page reads it, field for field`() {
        for (example in examples("audience", "commands").filter { it.type != LANGUAGE }) {
            val command = protocolJson.decodeFromJsonElement(AudienceCommand.serializer(), example)

            assertEquals(example.type, canonical(example), canonical(protocolJson.encodeToJsonElement(AudienceCommand.serializer(), command)))
        }
    }

    @Test
    fun `the audience's page speaks the protocol the app sends TVs and browsers`() {
        val receiver = examples.getValue("audience").jsonObject.getValue("protocol").jsonPrimitive.int

        assertEquals("AUDIENCE_PROTOCOL and the pages' RECEIVER_PROTOCOL change together", receiver, AUDIENCE_PROTOCOL)
    }

    @Test
    fun `the app gives the pages every word they say`() {
        val written = protocolJson.encodeToJsonElement(LanguageCommand.serializer(), LanguageCommand(FileWords(Locale.US).pageWords())).jsonObject

        for (example in (examples("map", "commands") + examples("audience", "commands")).filter { it.type == LANGUAGE }) {
            val missing = example.getValue("words").jsonObject.keys - written.getValue("words").jsonObject.keys

            assertEquals(LANGUAGE, written.type)
            assertTrue("Words the pages have and the app doesn't give them: $missing", missing.isEmpty())
        }
    }

    @Test
    fun `the pages have an example of every command the app sends`() {
        assertEquals(emptySet<String>(), kinds(MapCommand.serializer()) - examples("map", "commands").map { it.type }.toSet())
        assertEquals(emptySet<String>(), kinds(AudienceCommand.serializer()) - examples("audience", "commands").map { it.type }.toSet())
    }

    @Test
    fun `the app reads each message the pages send, with all it says`() {
        for (example in examples("map", "messages") + examples("audience", "messages")) {
            val message = protocolJson.decodeFromJsonElement(MapMessage.serializer(), example)
            val read = canonical(protocolJson.encodeToJsonElement(MapMessage.serializer(), message))

            assertTrue("The app doesn't read all of ${example.type}: it read $read from $example", says(read, canonical(example)))
        }
    }

    @Test
    fun `the app reads every kind of message the pages send, and the pages send every kind it reads`() {
        val sent = (examples("map", "messages") + examples("audience", "messages")).map { it.type }.toSet()

        assertEquals(sent, kinds(MapMessage.serializer()) - MADE_BY_THE_APP)
    }

    @Test
    fun `the app reads the answers to the assistant's calls of the map tools, with all they say`() {
        val answers = examples.getValue("map").jsonObject.getValue("answers").jsonObject
        val readers = listOf("tool", "toolIcon", "toolMarked", "toolPlaced", "toolRemoved", "toolRefused", "mapTool").associateWith { MapToolAnswer.serializer() }

        assertEquals(readers.keys, answers.keys)

        for ((kind, reader) in readers) {
            val example = answers.getValue(kind)
            val read = canonical(protocolJson.encodeToJsonElement(reader, protocolJson.decodeFromJsonElement(reader, example)))

            assertTrue("The app doesn't read all of $kind's answer: it read $read from $example", says(read, canonical(example)))
        }
    }

    @Test
    fun `the app reads the answer to each of the page's other jobs, each way it comes, with all it says`() {
        val jobs = examples.getValue("map").jsonObject.getValue("jobs").jsonObject
        // What the app reads each with, by the command it answers.
        val readers = mapOf<String, KSerializer<*>>(
            "check" to CheckedMap.serializer(),
            "importFile" to ImportedFile.serializer(),
            "editMap" to EditedMap.serializer(),
            "keepLinks" to KeptText.serializer(),
            "link" to LinkedIdea.serializer(),
            "find" to FoundIdea.serializer(),
            "planSplit" to PlannedSplit.serializer(),
            "split" to SplitMade.serializer(),
            "copy" to CopiedIdea.serializer(),
            "paste" to PastedIdeas.serializer(),
            "addNodes" to PastedIdeas.serializer(),
            "dropAt" to DropPlace.serializer(),
        )

        assertEquals(readers.keys, jobs.keys)

        for ((job, reader) in readers) {
            for (example in jobs.getValue(job).jsonArray) {
                @Suppress("UNCHECKED_CAST")
                val read = canonical(protocolJson.encodeToJsonElement(reader as KSerializer<Any?>, protocolJson.decodeFromJsonElement(reader, example)))

                assertTrue("The app doesn't read all of $job's answer: it read $read from $example", says(read, canonical(example)))
            }
        }

        // Each job with a reader of its answers here is one the app sends the page. A job whose answer has no reader here
        // isn't caught: its examples are held to the app's reader only once it's added above.
        assertEquals(emptySet<String>(), readers.keys - examples("map", "commands").map { it.type }.toSet())
    }

    @Test
    fun `answers the page gives a job read as the app acts on them, a refusal, a map that makes none, an idea not found`() {
        val jobs = examples.getValue("map").jsonObject.getValue("jobs").jsonObject
        fun <T> read(job: String, reader: KSerializer<T>): List<T> = jobs.getValue(job).jsonArray.map { protocolJson.decodeFromJsonElement(reader, it) }

        assertEquals(listOf(null, "newer", "unreadable", "idea"), read("editMap", EditedMap.serializer()).map { it.refused })
        assertEquals(listOf(Renamed("trip-to-japan", "japan-in-spring")), read("editMap", EditedMap.serializer()).first().renamed)
        assertEquals(listOf(2, 0), read("importFile", ImportedFile.serializer()).map { it.maps.size })
        assertEquals("password-protected", read("importFile", ImportedFile.serializer()).last().error?.code)
        assertEquals(listOf("x3f9k2", null), read("link", LinkedIdea.serializer()).map { it.anchor })
        assertEquals(listOf("tokyo", null), read("find", FoundIdea.serializer()).map { it.id })
        assertEquals(listOf(null, "center"), read("planSplit", PlannedSplit.serializer()).map { it.refused })
        assertEquals(listOf(null, "changed"), read("split", SplitMade.serializer()).map { it.refused })
        assertEquals(listOf(null), read("keepLinks", KeptText.serializer()).drop(1).map { it.markdown })
        assertTrue(read("check", CheckedMap.serializer()).single().diagnostics.none { it.isError })
    }

    @Test
    fun `the app reads what a step did more closely than its tool says, an icon, a status, a place among the same siblings, the ideas a removal took`() {
        val answers = examples.getValue("map").jsonObject.getValue("answers").jsonObject
        val icon = protocolJson.decodeFromJsonElement(MapToolAnswer.serializer(), answers.getValue("toolIcon"))
        val marked = protocolJson.decodeFromJsonElement(MapToolAnswer.serializer(), answers.getValue("toolMarked"))
        val placed = protocolJson.decodeFromJsonElement(MapToolAnswer.serializer(), answers.getValue("toolPlaced"))
        val removed = protocolJson.decodeFromJsonElement(MapToolAnswer.serializer(), answers.getValue("toolRemoved"))

        assertEquals("icon" to listOf("Tokyo", "🗼"), icon.detail to icon.names)
        assertEquals("status" to listOf("Shibuya", "done", "todo"), marked.detail to marked.names)
        assertEquals(Triple("placed", 0, listOf("Kyoto", "Trip to Japan")), Triple(placed.detail, placed.count, placed.names))
        assertEquals(Triple(2, listOf("tokyo"), listOf("shibuya", "the-crossing")), Triple(removed.count, removed.nodes, removed.removed))
        assertEquals(listOf(Renamed("tokio", "tokyo")), protocolJson.decodeFromJsonElement(MapToolAnswer.serializer(), answers.getValue("mapTool")).renamed)
    }

    @Test
    fun `each way Orbit's map tools fail, as the library the pages are built on words it, reads as its reason`() {
        val failures = examples.getValue("map").jsonObject.getValue("toolFailures").jsonArray.map { it.jsonObject }
        val reasons = failures.map { StepFailure.valueOf(it.getValue("reason").jsonPrimitive.content) }

        failures.zip(reasons).forEach { (failure, reason) ->
            val text = failure.getValue("text").jsonPrimitive.content
            assertEquals(text, reason, failureIn(text))
        }

        // Among them, sentences that start with ideas whose titles start as Orbit's own do: "Mom needs a ride", "Dad takes kids".
        assertTrue(failures.any { it.getValue("text").jsonPrimitive.content.startsWith("\"Mom needs a ride\" #mom-needs-a-ride is the root") })
        assertTrue(failures.any { it.getValue("text").jsonPrimitive.content.startsWith("\"Dad takes kids\" #dad-takes-kids can't go under itself") })
        assertTrue(reasons.containsAll(listOf(StepFailure.NoSuchIdea, StepFailure.UnclearIdea, StepFailure.LeftOut, StepFailure.OutlineUnreadable, StepFailure.NotTaken, StepFailure.CantArrange, StepFailure.MapLocked)))
    }

    @Test
    fun `a message the app can't read is reported by its kind alone, never what it says`() {
        assertEquals("saved", messageKind(protocolJson.parseToJsonElement("""{"type":"saved","markdown":"# Plans"}""").jsonObject))
        assertEquals("unknown", messageKind(protocolJson.parseToJsonElement("""{"type":"# Plans for the surprise party"}""").jsonObject))
        assertEquals("unknown", messageKind(protocolJson.parseToJsonElement("""{"markdown":"# Plans"}""").jsonObject))
        assertEquals("unknown", messageKind(null))
    }

    private companion object {
        /** The command that tells a page the app's language and words, which both pages have. */
        const val LANGUAGE = "language"

        /** Messages the app gives itself about its page, never from the page: its process stopped, or it didn't load. */
        val MADE_BY_THE_APP = setOf("stopped", "didNotLoad")

        /** `element` with every number written one way: 56 and 56.0 are the same number to a page. */
        fun canonical(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.mapValues { (_, value) -> canonical(value) })
            is JsonArray -> JsonArray(element.map(::canonical))
            is JsonPrimitive -> if (element.isString) element else element.doubleOrNull?.let(::JsonPrimitive) ?: element
        }

        /** Whether `whole` says everything `part` does, the same: each of its fields at any depth, and its lists item for item. */
        fun says(whole: JsonElement, part: JsonElement): Boolean = when (part) {
            is JsonObject -> whole is JsonObject && part.all { (key, value) -> whole[key]?.let { says(it, value) } == true }
            is JsonArray -> whole is JsonArray && whole.size == part.size && part.indices.all { says(whole[it], part[it]) }
            is JsonPrimitive -> whole == part
        }
    }
}
