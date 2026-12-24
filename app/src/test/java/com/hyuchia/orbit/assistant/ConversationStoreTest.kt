package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.ScriptedMaker.Companion.call
import com.hyuchia.orbit.data.backupFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class ConversationStoreTest {
    private val root: File = Files.createTempDirectory("orbit-conversations").toFile()
    private val files = File(root, "files")
    private val store = ConversationStore(File(files, "assistant"), Dispatchers.Unconfined)

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private val picture = Attachment("sunset.png", "image/png", ByteArray(2048) { (it % 251).toByte() })
    private val pdf = Attachment("itinerary.pdf", "application/pdf", ByteArray(4096) { (it % 241).toByte() })

    private fun conversation(id: String = "2f9c4a5e-0000-4000-8000-0000000000c1", mapId: String? = "trip", private: Boolean = false): Conversation {
        val answer = ChatMessage.Assistant(
            text = "Let me look.",
            toolCalls = listOf(call("c1", "read_map", """{"map":"trip"}""")),
            kept = Kept("anthropic", "https://api.anthropic.com/v1", Json.parseToJsonElement("""[{"type":"thinking","thinking":"","signature":"sig"},{"type":"tool_use","id":"c1","name":"read_map","input":{"map":"trip"}}]""")),
            citations = listOf(Citation("https://example.com/oaxaca", "Oaxaca")),
        )

        val turn = Turn(
            id = "turn-1",
            asked = ChatMessage.User("What's in these?", listOf(picture, pdf)),
            context = "[Asked on the map “Trip” (id: trip).]",
            place = TurnPlace(mapId, "flights", null),
            started = 1_700_000_000_000,
            connectionId = "connection-1",
            messages = listOf(answer, ChatMessage.ToolResults(listOf(ToolResult("c1", "read_map", "The map.", listOf(picture)))), ChatMessage.Assistant("A sunset and a plan.")),
            steps = listOf(
                TurnStep("c1", 0, Step(StepKind.ReadMap, listOf("Trip"), 3, "trip", listOf("flights"))),
                TurnStep(null, 0, Step(StepKind.SearchedWeb, listOf("Oaxaca"))),
                TurnStep("c2", 0, Step(StepKind.ChangedIcon, listOf("Flights", "✈️"), mapId = "trip", nodeIds = listOf("flights"))),
                TurnStep("c3", 0, Step(StepKind.PlacedIdea, listOf("Flights", "Trip"), 0, "trip", listOf("flights"), renamed = mapOf("flight" to "flights"))),
            ),
            changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"))),
            // Part of it Orbit's estimate, as for a request stopped before its maker said what it used.
            usage = Usage(400, 50, 300, 20, estimated = true),
            end = TurnEnd.Answered,
            error = AssistantError.ConnectionLost,
        )

        val offer = Offer("You are the assistant in Orbit.", listOf(FakeMaker.readMap), webSearch = true)
        return Conversation(id, mapId, 1_699_999_999_000, "connection-1", listOf(turn), private, setOf("trip", "budget"), setOf("new-map"), setOf("budget"), offer, PickedModel("connection-1", "claude-sonnet-5-5"))
    }

    private fun keptFiles(): List<File> = File(files, "assistant").walk().filter { it.isFile }.toList()

    /** `conversation` without its pictures and documents, whose bytes are compared on their own: they're arrays. */
    private fun withoutFiles(conversation: Conversation): Conversation = conversation.copy(
        turns = conversation.turns.map { turn ->
            turn.copy(
                asked = turn.asked.copy(attachments = emptyList()),
                messages = turn.messages.map { message -> if (message is ChatMessage.ToolResults) ChatMessage.ToolResults(message.results.map { it.copy(attachments = emptyList()) }) else message },
            )
        },
    )

    @Test
    fun `a conversation is kept and read back as it was, its error aside, its files beside it`() = runBlocking {
        val written = conversation()
        store.write(written)
        val read = store.read("trip", written.id)!!

        // The error is the screen's while Orbit runs: a maker's message isn't written.
        assertEquals(withoutFiles(written.copy(turns = written.turns.map { it.copy(error = null) })), withoutFiles(read))
        assertEquals(listOf("sunset.png", "itinerary.pdf"), read.turns.single().asked.attachments.map { it.name })
        assertTrue(read.turns.single().asked.attachments[1].bytes.contentEquals(pdf.bytes))
        assertTrue((read.turns.single().messages[1] as ChatMessage.ToolResults).results.single().attachments.single().bytes.contentEquals(picture.bytes))

        // Each picture or document once, by its hash, and none of them in the conversation's text.
        val json = keptFiles().single { it.name.endsWith(".json") }
        assertEquals(2, keptFiles().count { it.parentFile!!.name.endsWith(".files") })
        assertFalse(json.readText().contains(Base64.getEncoder().encodeToString(picture.bytes).take(40)))

        assertEquals(listOf(ConversationSummary(written.id, "trip", "What's in these?", 1_700_000_000_000, false)), store.summaries("trip"))
        assertTrue(store.summaries(null).isEmpty())
        assertNull(store.read(null, written.id))
    }

    @Test
    fun `a removal keeps the ideas it took, so a reopened turn counts what it left, and offers Undo only when it left something`() = runBlocking {
        val added = TurnStep("c1", 0, Step(StepKind.AddedIdeas, listOf("Plans"), 4, "trip", listOf("swim", "hike", "lunch", "mezcal")))
        val marked = TurnStep("c2", 0, Step(StepKind.MarkedIdea, listOf("Swim", "done", ""), mapId = "trip", nodeIds = listOf("swim")))
        val removed = listOf("hike", "lunch", "mezcal").mapIndexed { index, id -> TurnStep("c${index + 3}", 0, Step(StepKind.RemovedIdea, listOf(id), 1, "trip", listOf("plans"), removed = listOf(id))) }
        val cameAndWent = TurnStep("c6", 0, Step(StepKind.RemovedIdea, listOf("Swim"), 1, "trip", listOf("plans"), removed = listOf("swim")))
        val conversation = conversation()

        val left = conversation.copy(id = "2f9c4a5e-0000-4000-8000-0000000000c2", turns = conversation.turns.map { it.copy(steps = listOf(added, marked) + removed) })
        val nothing = conversation.copy(id = "2f9c4a5e-0000-4000-8000-0000000000c3", turns = conversation.turns.map { it.copy(steps = listOf(added, marked) + removed + cameAndWent) })
        store.write(left)
        store.write(nothing)

        val leftRead = store.read("trip", left.id)!!.turns.single()
        val nothingRead = store.read("trip", nothing.id)!!.turns.single()

        assertEquals(left.turns.single().steps, leftRead.steps)
        assertEquals(1, leftRead.changedIdeas)
        assertFalse(leftRead.leftNothing)
        assertEquals(0, nothingRead.changedIdeas)
        assertTrue(nothingRead.leftNothing)
    }

    @Test
    fun `a person's own file is paired with its copy for the AI by the name Orbit gave it, never by place, and a file gone leaves the rest right`() = runBlocking {
        val first = Attachment("Photo 1.jpg", "image/jpeg", ByteArray(64) { 1 })
        val second = Attachment("Photo 2.jpg", "image/jpeg", ByteArray(64) { 2 })
        val itinerary = Attachment("Document 1.pdf", "application/pdf", ByteArray(64) { 3 })
        val ownFirst = Attachment("PXL_20261120_093012345.jpg", "image/jpeg", ByteArray(64) { 4 }, sentAs = "Photo 1.jpg")
        val ownSecond = Attachment("PXL_20261121_101500000.jpg", "image/jpeg", ByteArray(64) { 5 }, sentAs = "Photo 2.jpg")
        val ownItinerary = Attachment("Trip itinerary.pdf", "application/pdf", ByteArray(64) { 6 }, sentAs = "Document 1.pdf")
        val asked = ChatMessage.User("Put these on Gate", listOf(first, second, itinerary), listOf(ownFirst, ownSecond, ownItinerary))
        val written = conversation().let { it.copy(turns = it.turns.map { turn -> turn.copy(asked = asked) }) }
        store.write(written)

        // The first photo's own file is gone from the phone, as one whose stored bytes can't be read is left out: the list is shorter.
        File(files, "assistant").walk().single { it.isFile && it.readBytes().contentEquals(ownFirst.bytes) }.delete()
        val read = store.read("trip", written.id)!!.turns.single().asked

        assertEquals(listOf("Photo 1.jpg", "Photo 2.jpg", "Document 1.pdf"), read.attachments.map { it.name })
        assertEquals(listOf("Photo 2.jpg" to 5.toByte(), "Document 1.pdf" to 6.toByte()), read.added.map { it.name to it.own.bytes.first() })
        assertEquals(listOf("PXL_20261121_101500000.jpg", "Trip itinerary.pdf"), read.added.map { it.own.name })

        // The bubble names each copy by its own file, where it's kept, else by the name the AI knows it by: never another file's.
        assertEquals(listOf(null, "PXL_20261121_101500000.jpg", "Trip itinerary.pdf"), read.attachments.map { read.ownOf(it)?.name })

        // Put by place, the second photo would have been the first's, and the PDF would have gone by a photo's name.
        assertTrue(read.added.none { it.name == "Photo 1.jpg" })
    }

    @Test
    fun `a failed step's reason is kept with it, and one this version doesn't know reads as none`() = runBlocking {
        val failed = TurnStep("c1", 0, Step(StepKind.FoundIdeas, listOf("venue"), mapId = "budget", status = StepStatus.Failed, failure = StepFailure.TookTooLong))
        val written = conversation().let { it.copy(turns = it.turns.map { turn -> turn.copy(steps = listOf(failed, TurnStep(null, 0, Step(StepKind.SearchedWeb, listOf("Oaxaca"))))) }) }
        store.write(written)

        assertEquals(written.turns.single().steps, store.read("trip", written.id)!!.turns.single().steps)

        // A newer version's reason: the step says only that it didn't work.
        val json = keptFiles().single { it.name.endsWith(".json") }
        json.writeText(json.readText().replace("\"TookTooLong\"", "\"RanOutOfBattery\""))
        assertEquals(failed.copy(step = failed.step.copy(failure = null)), store.read("trip", written.id)!!.turns.single().steps.first())
    }

    @Test
    fun `a private conversation is never kept, and what was kept of it goes`() = runBlocking {
        store.write(conversation())
        assertEquals(3, keptFiles().size)

        store.write(conversation(private = true))
        assertTrue(keptFiles().isEmpty())
        assertNull(store.read("trip", conversation().id))
    }

    @Test
    fun `a newer version's conversation it would misread is left out and never written over, and fields it added are kept`() = runBlocking {
        store.write(conversation())
        val json = keptFiles().single { it.name.endsWith(".json") }

        // A newer version's field, beside this version's, at the top and in a turn.
        val fields = Json.parseToJsonElement(json.readText()).jsonObject
        val turn = (fields["turns"] as JsonArray).single().jsonObject
        json.writeText(JsonObject(fields + ("pinned" to JsonPrimitive(true)) + ("turns" to JsonArray(listOf(JsonObject(turn + ("mood" to JsonPrimitive("calm"))))))).toString())
        val read = store.read("trip", conversation().id)!!
        store.write(read.copy(approved = setOf("budget", "trip")))
        val rewritten = Json.parseToJsonElement(json.readText()).jsonObject
        assertEquals(JsonPrimitive(true), rewritten["pinned"])
        assertEquals(JsonPrimitive("calm"), (rewritten["turns"] as JsonArray).single().jsonObject["mood"])

        // One it would misread: not listed, not read, not written over.
        val newer = JsonObject(rewritten + ("compatible" to JsonPrimitive(CONVERSATION_FORMAT + 1))).toString()
        json.writeText(newer)
        assertTrue(store.summaries("trip").isEmpty())
        assertNull(store.read("trip", conversation().id))
        store.write(conversation())
        assertEquals(newer, json.readText())

        // Still found by the maps it names, so a map made private takes it too.
        assertEquals(listOf("trip" to conversation().id), store.touching(setOf("budget")))
        store.delete("trip", conversation().id)
        assertTrue(keptFiles().isEmpty())
    }

    @Test
    fun `a turn that was running as Orbit closed is read back closed, every call answered`() = runBlocking {
        val running = conversation().let { whole ->
            val turn = whole.turns.single()
            val answer = turn.messages.first() as ChatMessage.Assistant
            val calls = answer.copy(toolCalls = answer.toolCalls + call("c2", "find_nodes"))
            val results = ChatMessage.ToolResults(listOf(ToolResult("c1", "read_map", "The map.")))
            whole.copy(turns = listOf(turn.copy(messages = listOf(calls, results), steps = listOf(TurnStep("c2", 0, Step(StepKind.FoundIdeas, status = StepStatus.Running))), end = null)))
        }

        store.write(running)

        val session = AssistantSession(
            scope = CoroutineScope(Dispatchers.Unconfined),
            makers = FakeMakers(client = ScriptedMaker()),
            tools = ToolSet { _, _ -> emptyList() },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { everything },
            store = store,
            privateMaps = FakePrivateMaps(),
        )

        val turn = session.open("trip", running.id)!!.turns.single()
        assertEquals(TurnEnd.Stopped, turn.end)
        assertEquals(listOf("The map.", CALL_INTERRUPTED), (turn.messages[1] as ChatMessage.ToolResults).results.map { it.text })
        assertEquals(StepStatus.Stopped, turn.steps.single().step.status)
    }

    @Test
    fun `conversations never go into a backup, and hold no key`() = runBlocking {
        store.write(conversation())
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000c2", mapId = null))
        File(files, "maps/trip/map.md").apply { parentFile!!.mkdirs() }.writeText("# Trip")

        for (newPhone in listOf(false, true)) {
            val chosen = backupFiles(files, Long.MAX_VALUE, newPhone).filter { it.isFile }.map { it.relativeTo(files).invariantSeparatorsPath }
            assertEquals(listOf("maps/trip/map.md"), chosen)
        }

        // The conversations' own text (the pictures are the person's bytes, which count up through every letter).
        keptFiles().filter { it.name.endsWith(".json") }.forEach { assertFalse(it.name, it.readText().contains(FAKE_KEY.takeLast(8))) }
    }

    @Test
    fun `a map's conversations, Home's, and all of them are deleted`() = runBlocking {
        store.write(conversation())
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000c2", mapId = "other"))
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000c3", mapId = null))

        assertEquals(setOf("trip" to "2f9c4a5e-0000-4000-8000-0000000000c1", "other" to "2f9c4a5e-0000-4000-8000-0000000000c2", null to "2f9c4a5e-0000-4000-8000-0000000000c3"), store.touching(setOf("budget")).toSet())
        store.deleteAll("trip")
        assertTrue(store.summaries("trip").isEmpty())
        assertEquals(1, store.summaries("other").size)
        store.deleteAll(null)
        assertTrue(store.summaries(null).isEmpty())
        store.deleteAll()
        assertTrue(keptFiles().isEmpty())
    }
}
