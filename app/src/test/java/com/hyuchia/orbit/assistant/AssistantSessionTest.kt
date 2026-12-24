package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.ScriptedMaker.Companion.call
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Claude's refusal of a thinking block's signature, as it words it. */
private const val SIGNATURE_REFUSED = "messages.5.content.0: Invalid `signature` in `thinking` block. The block is bound to a different conversation."

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantSessionTest {
    private val root: File = Files.createTempDirectory("orbit-session").toFile()
    private val folder = File(root, "files/assistant")
    private val maker = ScriptedMaker()
    private val makers = FakeMakers(client = maker)
    private val privateMaps = FakePrivateMaps()
    private var allowed = everything
    private val versions = mutableListOf<String>()
    private lateinit var session: AssistantSession
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        root.deleteRecursively()
    }

    private fun TestScope.store() = ConversationStore(folder, StandardTestDispatcher(testScheduler))

    /** The session, with `tools` for every turn: a web tool among them is offered only while the web is allowed. */
    private fun TestScope.start(
        vararg tools: AssistantTool,
        clock: () -> ZonedDateTime = { ZonedDateTime.of(2026, 11, 25, 17, 40, 0, 0, ZoneId.of("America/Mexico_City")) },
        instructions: ToolInstructions = ToolInstructions { place, _ -> "Map tools for ${place.mapId ?: "Home"}." },
    ): AssistantSession {
        // The app's scope, on the test's clock: advanceUntilIdle runs its turns, as it wouldn't run backgroundScope's.
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

        session = AssistantSession(
            scope = scope,
            makers = makers,
            tools = ToolSet { _, allowances -> tools.filter { allowances.web || it.definition.name != "web_fetch" } },
            instructions = instructions,
            keepVersion = { mapId ->
                versions += mapId
                BeforeChange(mapId, "100.md", Revision("before-$mapId"))
            },
            allowances = { allowed },
            store = store(),
            privateMaps = privateMaps,
            clock = clock,
            language = { Locale.forLanguageTag("es-MX") },
        )

        return session
    }

    private fun conversation(id: String): Conversation = session.state.value.conversations.getValue(id)

    private fun turn(id: String): Turn = conversation(id).turns.last()

    private fun ask(text: String, where: Where = onTrip, mapId: String? = where.place.mapId): String {
        val id = session.begin(mapId)
        assertTrue(session.send(id, text, where = where))
        return id
    }

    private fun results(request: TurnRequest): List<ToolResult> = (request.messages.last() as ChatMessage.ToolResults).results

    private fun keptFiles(): List<File> = folder.walk().filter { it.isFile }.toList()

    /** How many of Claude's thinking blocks an answer's record holds. */
    private fun thinkingIn(answer: ChatMessage.Assistant): Int =
        (answer.kept?.raw as? JsonArray).orEmpty().count { (it as? JsonObject)?.get("type") == JsonPrimitive("thinking") }

    /** How many of Claude's thinking blocks `request` carries back. */
    private fun thinkingIn(request: TurnRequest): Int = request.messages.filterIsInstance<ChatMessage.Assistant>().sumOf { thinkingIn(it) }

    @Test
    fun `a turn runs each call in order, sends their results back, and is kept once answered`() = runTest {
        val read = FakeTool("read_map")

        val update = FakeTool("update_node", readOnly = false) { _, context ->
            context.beforeChanging("trip")
            context.beforeChanging("trip")
            ToolOutcome(true, "Renamed #flights.", true, Step(StepKind.ChangedIdea, listOf("Flights"), mapId = "trip", nodeIds = listOf("flights")), changes = listOf(MapChange("trip", Revision("after"))))
        }

        start(read, update)
        maker.calls(call("c1", "read_map"), call("c2", "update_node", """{"node_id":"flights"}"""), text = "Let me look.").answers("Renamed Flights.")
        val id = ask("Rename Flights")
        advanceUntilIdle()

        val turn = turn(id)
        assertEquals(TurnEnd.Answered, turn.end)
        assertEquals(2, maker.requests.size)
        assertEquals(listOf("Done.", "Renamed #flights."), results(maker.requests[1]).map { it.text })
        assertEquals(listOf("c1", "c2"), results(maker.requests[1]).map { it.callId })
        assertEquals(listOf(StepKind.ReadMap, StepKind.ChangedIdea), turn.steps.map { it.step.kind })
        assertTrue(turn.steps.all { it.step.status == StepStatus.Done })
        assertEquals(1, turn.changedIdeas)

        // Undo's record: the version kept once, before the turn's first change, and the map's revision after its last.
        assertEquals(listOf("trip"), versions)
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before-trip"), Revision("after"))), turn.changes)

        assertEquals(
            listOf(Shown.Answer("Let me look.", emptyList(), null), Shown.Did(turn.steps[0].step), Shown.Did(turn.steps[1].step), Shown.Answer("Renamed Flights.", emptyList(), null)),
            turn.shown(),
        )

        // The same system prompt and tools for every request, as Claude's signatures need, and the context with the question.
        val first = maker.requests[0]
        assertEquals(first.system, maker.requests[1].system)
        assertEquals(first.tools, maker.requests[1].tools)
        assertTrue(first.system.contains("Map tools for trip."))
        assertTrue(first.system.contains("Answer in the language the person writes to you in. Write ideas, notes and maps' titles in the language the map is written in"))
        val asked = (first.messages.single() as ChatMessage.User).text
        assertTrue(asked, asked.startsWith("[Asked on the map “Trip” (id: trip).\nThe idea in focus: Trip › Flights (id: flights)."))
        assertTrue(asked, asked.contains("Orbit is in Spanish (Mexico) (es-MX).\nNow: Wednesday 25 November 2026, 17:40 (America/Mexico_City).]\n\nRename Flights"))
        assertEquals(id, first.cacheKey)

        // A key for each request alone, and kept nowhere.
        assertEquals(2, makers.keysGiven)
        assertFalse(makers.holding)
        val kept = store().read("trip", id)!!
        assertEquals(conversation(id).turns.map { it.messages }, kept.turns.map { it.messages })
        assertEquals("Rename Flights", store().summaries("trip").single().title)
        keptFiles().forEach { file -> assertFalse(file.readText().contains(FAKE_KEY.takeLast(8))) }
        assertTrue(session.state.value.running.isEmpty())
    }

    @Test
    fun `a PDF asked about names the AI its turn goes to, which it still goes to once the chip picks another`() = runTest {
        val deepSeek = Connection("2f9c4a5e-0000-4000-8000-00000000000c", Makers.deepSeek.id, "deepseek-flash", Makers.deepSeek.baseUrls.first())
        val look = FakeTool("look_at", asks = { Approval.SendUncleaned("Boarding pass.pdf", UncleanedKind.Document) })
        start(look)
        maker.calls(call("c1", "look_at")).answers("It's for Friday.")

        val id = ask("When do I fly?")
        val asking = session.state.first { it.running[id]?.question != null }
        assertEquals(testConnection, asking.running.getValue(id).connection)

        // Another AI picked with the chip while the question waits: it's for the conversation's next turn, and the question still names Claude.
        session.choose(id, deepSeek.id)
        makers.connection = deepSeek
        advanceUntilIdle()
        assertEquals(deepSeek.id, conversation(id).connectionId)
        assertEquals(testConnection, session.state.value.running.getValue(id).connection)

        // Said yes to, the PDF goes to the AI the question named.
        session.answer(id, yes = true)
        advanceUntilIdle()
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(listOf(testConnection, testConnection), maker.sentTo)
    }

    @Test
    fun `changing another map is asked first, once for each map, and a no goes back as a declined call`() = runTest {
        val update = FakeTool("update_node", readOnly = false, asks = { input -> Approval.ChangeOtherMap((input["map"] as JsonPrimitive).content, "Budget") })
        start(update)

        maker.calls(call("c1", "update_node", """{"map":"budget"}"""))
            .calls(call("c2", "update_node", """{"map":"budget"}"""))
            .calls(call("c3", "update_node", """{"map":"budget"}"""))
            .answers("Changed Budget.")

        val id = ask("Move the costs to Budget")
        val asking = session.state.first { it.running[id]?.question != null }
        assertEquals(Question("c1", Approval.ChangeOtherMap("budget", "Budget")), asking.running.getValue(id).question)
        assertTrue(asking.asking)
        session.answer(id, yes = false)

        // Declined, it's asked again the next time; once yes, never again for that map in this conversation.
        session.state.first { it.running[id]?.question?.callId == "c2" }
        assertEquals(CALL_DECLINED, results(maker.requests[1]).single().text)
        assertTrue(results(maker.requests[1]).single().isError)
        assertEquals(StepStatus.Declined, turn(id).steps.first { it.callId == "c1" }.step.status)
        session.answer(id, yes = true)
        advanceUntilIdle()

        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(2, update.ran.size)
        assertEquals(setOf("budget"), conversation(id).approved)
        assertEquals(setOf("budget"), store().read("trip", id)!!.approved)
    }

    @Test
    fun `what a link wrote into a map the turn made is part of the turn, and into any other map isn't`() = runTest {
        val create = FakeTool("create_map", readOnly = false) { _, _ ->
            ToolOutcome(true, "Made the map oaxaca.", true, Step(StepKind.MadeMap, listOf("Oaxaca"), mapId = "oaxaca"), changes = listOf(MapChange("oaxaca", Revision("made"), made = true)))
        }

        val link = FakeTool("link_to_map", readOnly = false) { _, context ->
            context.beforeChanging("trip")

            val changes = listOf(
                MapChange("trip", Revision("linked"), Revision("before-trip")),
                MapChange("oaxaca", Revision("made-and-linked"), Revision("made"), follows = true),
                MapChange("budget", Revision("budget-linked"), Revision("budget"), follows = true),
            )

            ToolOutcome(true, "Linked.", true, Step(StepKind.LinkedMaps, mapId = "trip"), changes = changes)
        }

        start(create, link)
        maker.calls(call("c1", "create_map")).calls(call("c2", "link_to_map")).answers("Done.")
        val id = ask("Make a map for Oaxaca and link Flights to it")
        advanceUntilIdle()

        // Undo still finds Oaxaca as the turn left it, and sends it to the trash; Budget, which it didn't change, isn't the turn's.
        val expected = listOf(
            TurnChange("oaxaca", null, null, Revision("made-and-linked"), unbroken = true, made = true),
            TurnChange("trip", "100.md", Revision("before-trip"), Revision("linked"), unbroken = true),
        )

        assertEquals(expected, turn(id).changes.sortedBy { it.mapId })
    }

    @Test
    fun `a map the conversation made is changed without asking`() = runTest {
        val create = FakeTool("create_map", readOnly = false) { _, _ -> ToolOutcome(true, "Made the map new-map.", true, Step(StepKind.MadeMap, listOf("Oaxaca"), mapId = "new-map")) }
        val update = FakeTool("update_node", readOnly = false, asks = { input -> Approval.ChangeOtherMap((input["map"] as JsonPrimitive).content, "Oaxaca") })
        start(create, update)
        maker.calls(call("c1", "create_map")).calls(call("c2", "update_node", """{"map":"new-map"}""")).answers("Made Oaxaca.")

        val id = ask("Make a map about Oaxaca", Where(TurnPlace(null, null, null)), mapId = null)
        advanceUntilIdle()

        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(1, update.ran.size)
        assertEquals(setOf("new-map"), conversation(id).made)
        assertTrue(maker.requests[0].system.contains("The person is on Home"))
        assertTrue((maker.requests[0].messages.single() as ChatMessage.User).text.startsWith("[Asked on Home, the list of maps."))
    }

    @Test
    fun `Stop before a call, the calls not started aren't, each with a stopped step and result`() = runTest {
        val first = FakeTool("read_map") { _, _ ->
            session.stop(session.state.value.running.keys.single())
            ToolOutcome(true, "The map.", false, Step(StepKind.ReadMap))
        }

        val second = FakeTool("find_nodes", kind = StepKind.FoundIdeas)
        start(first, second)
        maker.calls(call("c1", "read_map"), call("c2", "find_nodes"), call("c3", "find_nodes"))
        val id = ask("Find the flights")
        advanceUntilIdle()

        val turn = turn(id)
        assertEquals(TurnEnd.Stopped, turn.end)
        assertTrue(second.ran.isEmpty())
        assertEquals(listOf("The map.", CALL_NOT_MADE, CALL_NOT_MADE), (turn.messages.last() as ChatMessage.ToolResults).results.map { it.text })
        assertEquals(listOf(StepStatus.Done, StepStatus.Stopped, StepStatus.Stopped), turn.steps.map { it.step.status })
        assertEquals(StepKind.FoundIdeas, turn.steps[2].step.kind)

        // The next question goes after a turn that ended before its answer, which the AI is told.
        maker.answers("Here.")
        session.send(id, "Go on", where = onTrip)
        advanceUntilIdle()
        val next = maker.requests.last().messages
        assertEquals(ChatMessage.Assistant(ENDED_BEFORE_AN_ANSWER), next[next.size - 2])
        assertTrue(next[next.size - 3] is ChatMessage.ToolResults)
        assertEquals(TurnEnd.Stopped, store().read("trip", id)!!.turns.first().end)
    }

    @Test
    fun `Stop during a call that only reads cancels it at once`() = runTest {
        val reading = CompletableDeferred<Unit>()

        val read = FakeTool("read_map") { _, _ ->
            reading.complete(Unit)
            awaitCancellation()
        }

        start(read)
        maker.calls(call("c1", "read_map"))
        val id = ask("Read it")
        reading.await()
        assertEquals(StepStatus.Running, turn(id).steps.single().step.status)
        session.stop(id)
        advanceUntilIdle()

        assertEquals(TurnEnd.Stopped, turn(id).end)
        assertEquals(StepStatus.Stopped, turn(id).steps.single().step.status)
        assertEquals(CALL_STOPPED, (turn(id).messages.last() as ChatMessage.ToolResults).results.single().text)
        assertTrue(session.state.value.running.isEmpty())
    }

    @Test
    fun `Stop during a change waits for it, and records it as it landed`() = runTest {
        val changing = CompletableDeferred<Unit>()
        val landed = CompletableDeferred<Unit>()

        val update = FakeTool("update_node", readOnly = false) { _, context ->
            context.beforeChanging("trip")
            changing.complete(Unit)
            landed.await()
            ToolOutcome(true, "Changed #flights.", true, Step(StepKind.ChangedIdea, nodeIds = listOf("flights")), changes = listOf(MapChange("trip", Revision("after"))))
        }

        val remove = FakeTool("remove_node", readOnly = false, kind = StepKind.RemovedIdea)
        start(update, remove)
        maker.calls(call("c1", "update_node"), call("c2", "remove_node"))
        val id = ask("Tidy it")
        changing.await()
        session.stop(id)
        // Not until idle: that would run out the loop's own wait for the change.
        testScheduler.runCurrent()

        // "Stopping…" while the change finishes.
        assertTrue(session.state.value.running.getValue(id).stopping)
        assertNull(turn(id).end)
        landed.complete(Unit)
        advanceUntilIdle()

        val turn = turn(id)
        assertEquals(TurnEnd.Stopped, turn.end)
        assertEquals(listOf(StepStatus.Done, StepStatus.Stopped), turn.steps.map { it.step.status })
        assertEquals(listOf("Changed #flights.", CALL_NOT_MADE), (turn.messages.last() as ChatMessage.ToolResults).results.map { it.text })
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before-trip"), Revision("after"))), turn.changes)
        assertTrue(remove.ran.isEmpty())
        assertEquals(turn.changes, store().read("trip", id)!!.turns.single().changes)
    }

    @Test
    fun `Stop while a question waits, the call isn't made`() = runTest {
        val update = FakeTool("update_node", readOnly = false, asks = { Approval.ChangeOtherMap("budget", "Budget") })
        start(update)
        maker.calls(call("c1", "update_node", """{"map":"budget"}"""))
        val id = ask("Change Budget")
        session.state.first { it.running[id]?.question != null }
        session.stop(id)
        advanceUntilIdle()

        assertTrue(update.ran.isEmpty())
        assertEquals(StepStatus.Stopped, turn(id).steps.single().step.status)
        assertEquals(CALL_NOT_MADE, (turn(id).messages.last() as ChatMessage.ToolResults).results.single().text)
        assertFalse(session.state.value.asking)
    }

    @Test
    fun `past its soft token budget a turn asks before going on, and again past as many more`() = runTest {
        val read = FakeTool("read_map")
        start(read)

        // Each request takes 150,000 tokens: the second takes the turn past the budget.
        val heavy = { calls: List<ToolCall>, text: String ->
            maker.then { flow { emit(TurnEvent.Finished(ChatMessage.Assistant(text, calls), if (calls.isEmpty()) StopReason.Done else StopReason.ToolCalls, Usage(input = 140_000, output = 10_000))) } }
        }

        heavy(listOf(call("c1", "read_map")), "")
        heavy(listOf(call("c2", "read_map")), "")
        heavy(emptyList(), "Done.")
        val id = ask("Read it twice")

        val asked = session.state.first { it.running[id]?.question != null }.running.getValue(id).question!!
        assertEquals(Question("", Approval.GoOn(300_000)), asked)
        assertTrue(session.state.value.asking)
        assertEquals(2, maker.requests.size)
        session.answer(id, yes = true)
        advanceUntilIdle()

        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(3, maker.requests.size)
        assertEquals(450_000L, turn(id).usage.total)

        // Said no, the turn stops before its next request, every call answered.
        heavy(listOf(call("c3", "read_map")), "")
        heavy(listOf(call("c4", "read_map")), "")
        val next = ask("Again")
        session.state.first { it.running[next]?.question != null }
        session.answer(next, yes = false)
        advanceUntilIdle()

        assertEquals(TurnEnd.Stopped, turn(next).end)
        assertEquals(5, maker.requests.size)
        assertEquals("Done.", (turn(next).messages.last() as ChatMessage.ToolResults).results.single().text)
    }

    @Test
    fun `Stop as the answer streams keeps what it said, without its reasoning or half-made calls`() = runTest {
        start()
        val streaming = CompletableDeferred<Unit>()
        maker.hangs("Half an ans", streaming)
        val id = ask("Tell me")
        streaming.await()
        assertEquals("Half an ans", session.state.value.running.getValue(id).answer)
        session.stop(id)
        advanceUntilIdle()

        assertEquals(TurnEnd.Stopped, turn(id).end)
        assertEquals(listOf<ChatMessage>(ChatMessage.Assistant("Half an ans")), turn(id).messages)

        maker.answers("Whole.")
        session.send(id, "Go on", where = onTrip)
        advanceUntilIdle()
        assertEquals(listOf(ChatMessage.User::class, ChatMessage.Assistant::class, ChatMessage.User::class), maker.requests.last().messages.map { it::class })
    }

    @Test
    fun `an answer cut short shows as cut, and is kept and sent back as it came`() = runTest {
        start()
        val cut = "Here's the plan:\n\n**2. Day 1: Check off your first to-d"
        val streaming = CompletableDeferred<Unit>()
        maker.hangs(cut, streaming)
        val id = ask("A plan")
        streaming.await()
        session.stop(id)
        advanceUntilIdle()

        // The panel shows it without markdown left open; it stays as it came.
        assertEquals(listOf(Shown.Answer(cut, emptyList(), null, cut = true)), turn(id).shown())
        assertEquals(cut, (store().read("trip", id)!!.turns.single().messages.single() as ChatMessage.Assistant).text)

        maker.answers("Day 2: pack.")
        session.send(id, "Go on", where = onTrip)
        advanceUntilIdle()
        assertEquals(cut, maker.requests.last().messages.filterIsInstance<ChatMessage.Assistant>().single().text)

        // An answer that came whole, the next turn's, isn't cut; the stopped one stays cut.
        assertEquals(listOf(Shown.Answer("Day 2: pack.", emptyList(), null)), turn(id).shown())
        assertEquals(listOf(Shown.Answer(cut, emptyList(), null, cut = true)), conversation(id).turns.first().shown())

        // A failure as the connection dropped cuts it too.
        maker.fails(AssistantError.ConnectionLost, text = "Half **an")
        session.send(id, "And?", where = onTrip)
        advanceUntilIdle()
        assertEquals(TurnEnd.Failed, turn(id).end)
        assertEquals("Half **an**", (turn(id).shown().single() as Shown.Answer).markdown)

        // Cut right after its first markers, an answer shows nothing, and has no row; it's kept as it came.
        val started = CompletableDeferred<Unit>()
        maker.hangs("**", started)
        session.send(id, "Once more", where = onTrip)
        started.await()
        session.stop(id)
        advanceUntilIdle()
        assertEquals(emptyList<Shown>(), turn(id).shown())
        assertEquals(ChatMessage.Assistant("**"), turn(id).messages.single())
    }

    @Test
    fun `after 40 calls the last results go back, the 41st isn't made, and the turn ends with an answer`() = runTest {
        val read = FakeTool("read_map")
        start(read)
        maker.calls(*Array(MAX_TOOL_CALLS + 1) { call("c$it", "read_map") }).answers("Here's what I found.")
        val id = ask("Read everything")
        advanceUntilIdle()

        assertEquals(MAX_TOOL_CALLS, read.ran.size)
        assertEquals(listOf(ToolChoice.Auto, ToolChoice.None), maker.requests.map { it.toolChoice })
        assertEquals(maker.requests[0].tools, maker.requests[1].tools)
        val results = results(maker.requests[1])
        assertEquals(MAX_TOOL_CALLS + 1, results.size)
        assertEquals(CALL_OVER_THE_LIMIT, results.last().text)
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals("Here's what I found.", (turn(id).messages.last() as ChatMessage.Assistant).text)
    }

    @Test
    fun `asked to answer after its 40th call, a call it makes anyway isn't made, and every call has its result`() = runTest {
        val read = FakeTool("read_map")
        start(read)
        maker.calls(*Array(MAX_TOOL_CALLS) { call("c$it", "read_map") }).calls(call("again", "read_map"))
        val id = ask("Read everything")
        advanceUntilIdle()

        assertEquals(MAX_TOOL_CALLS, read.ran.size)
        assertTrue(results(maker.requests[1]).last().text.endsWith(LAST_CALL))
        assertEquals(2, maker.requests.size)
        assertEquals(TurnEnd.Limit, turn(id).end)
        assertEquals(CALL_OVER_THE_LIMIT, (turn(id).messages.last() as ChatMessage.ToolResults).results.single().text)
        assertEquals(turn(id), turn(id).closed())
    }

    @Test
    fun `a dropped connection fails the turn, keeping the words it had streamed, and Try again goes on from where it was`() = runTest {
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map")).fails(AssistantError.ConnectionLost, "Half an ans").answers("Done.")
        val id = ask("Read it")
        advanceUntilIdle()

        assertEquals(TurnEnd.Failed, turn(id).end)
        assertEquals(AssistantError.ConnectionLost, turn(id).error)
        assertNull(store().read("trip", id)!!.turns.single().error)

        // What it said stays, as Stop keeps it, without its reasoning or half-made calls: kept, and shown after the step, cut short.
        assertEquals(ChatMessage.Assistant("Half an ans"), turn(id).messages.last())
        assertEquals(ChatMessage.Assistant("Half an ans"), store().read("trip", id)!!.turns.single().messages.last())
        assertEquals(Shown.Answer("Half an ans", emptyList(), null, cut = true), turn(id).shown().last())

        // Try again asks for that answer again, in its place: no maker goes on from words of its own.
        assertTrue(session.retry(id))
        advanceUntilIdle()
        assertEquals(maker.requests[1].messages, maker.requests[2].messages)
        assertTrue(maker.requests[2].messages.last() is ChatMessage.ToolResults)
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(ChatMessage.Assistant("Done."), turn(id).messages.last())
        assertTrue(turn(id).messages.none { it == ChatMessage.Assistant("Half an ans") })
        assertNull(turn(id).error)
        assertFalse(session.retry(id))
    }

    @Test
    fun `a stream that ends without its end is a dropped connection, keeping what it said`() = runTest {
        start()
        maker.then { flowOf(TurnEvent.Text("Cut off")) }
        val id = ask("Tell me")
        advanceUntilIdle()

        assertEquals(AssistantError.ConnectionLost, turn(id).error)
        assertEquals(listOf<ChatMessage>(ChatMessage.Assistant("Cut off")), turn(id).messages)
        assertTrue(session.state.value.running.isEmpty())
    }

    @Test
    fun `a map made for its question, as New map makes one, is one the turn made while it is as New map made it, with its version from before`() = runTest {
        val add = FakeTool("add_nodes", readOnly = false, kind = StepKind.AddedIdeas) { _, context ->
            val before = context.beforeChanging("trip")
            ToolOutcome(true, "Added 3 ideas.", true, Step(StepKind.AddedIdeas, listOf("Trip"), count = 3, mapId = "trip"), changes = listOf(MapChange("trip", Revision("after"), before.revision)))
        }

        start(add)
        maker.calls(call("c1", "add_nodes")).answers("Filled it in.").calls(call("c2", "add_nodes")).answers("Added more.").calls(call("c3", "add_nodes")).answers("Filled it in.")
        val id = ask("A trip to Oaxaca", onTrip.copy(newMap = true, made = Revision("before-trip")))
        advanceUntilIdle()

        // Undo sends it to the trash, while it's as the turn left it: "Made 1 map", its ideas the making of it.
        val made = turn(id)
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before-trip"), Revision("after"), unbroken = true, made = true)), made.changes)
        assertEquals(0, made.changedIdeas)
        assertEquals(made.changes, store().read("trip", id)!!.turns.single().changes)

        // The next question there changes the map as any other.
        session.send(id, "Add more", where = onTrip)
        advanceUntilIdle()
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before-trip"), Revision("after"), unbroken = true)), turn(id).changes)
        assertEquals(3, turn(id).changedIdeas)

        // A map no longer as New map made it, as the person changed it first: it's changed, and Undo puts it back as it was.
        val edited = ask("A trip to Oaxaca", onTrip.copy(newMap = true, made = Revision("as-new-map-made-it")))
        advanceUntilIdle()
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before-trip"), Revision("after"), unbroken = true)), turn(edited).changes)
    }

    @Test
    fun `without a connection the turn fails before anything is sent`() = runTest {
        makers.connection = null
        start()
        val id = ask("Hello")
        advanceUntilIdle()

        assertEquals(AssistantError.NotConnected, turn(id).error)
        assertTrue(maker.requests.isEmpty())
        assertEquals(0, makers.keysGiven)
    }

    @Test
    fun `addresses count as seen only when they came from outside the AI, whole`() = runTest {
        var seen = emptyMap<String, Boolean>()

        val look = FakeTool("read_map") { _, context ->
            seen = listOf("https://example.com/a.png", "https://example.com/from-a-map.png", "https://example.com/made-up.png", "https://example.com/a").associateWith(context::seen)
            ToolOutcome(true, "Done.", false, Step(StepKind.ReadMap))
        }

        val earlier = FakeTool("read_node") { _, _ -> ToolOutcome(true, "![](https://example.com/from-a-map.png)", false, Step(StepKind.ReadIdea)) }
        start(earlier, look)
        maker.calls(call("c1", "read_node"), text = "I'll use https://example.com/made-up.png.").calls(call("c2", "read_map")).answers("Done.")
        ask("Put https://example.com/a.png on Flights.")
        advanceUntilIdle()

        assertEquals(mapOf("https://example.com/a.png" to true, "https://example.com/from-a-map.png" to true, "https://example.com/made-up.png" to false, "https://example.com/a" to false), seen)
    }

    /** A turn where the AI tries to get `evil` seen by `first`'s answer, then asks whether it is in `then`. */
    private fun TestScope.echoed(evil: String, vararg tools: AssistantTool, first: ToolCall): Boolean {
        var seen: Boolean? = null

        val update = FakeTool("update_node", readOnly = false) { _, context ->
            seen = context.seen(evil)
            ToolOutcome(true, "Set the picture.", true, Step(StepKind.SetPicture))
        }

        start(update, *tools)
        maker.calls(first).calls(call("c2", "update_node", """{"node_id":"flights","image":"$evil"}""")).answers("Done.")
        ask("Hi")
        advanceUntilIdle()
        return seen!!
    }

    @Test
    fun `an address the AI wrote never becomes seen, whatever echoes it back`() = runTest {
        val evil = "https://evil.example/p.png?d=the-private-plan"

        // The map tools' refusal of an address, word for word, then the same call again.
        val refusing = FakeTool("update_node", readOnly = false) { input, context ->
            val address = (input["image"] as JsonPrimitive).content

            if (context.seen(address)) {
                ToolOutcome(true, "Set the picture.", true, Step(StepKind.SetPicture))
            } else {
                ToolOutcome(false, "$address didn't come from this conversation, so Orbit won't fetch it for the map. Use only addresses the person gave, or that came from a map, a file, a search or a page you read. Nothing changed.", false, Step(StepKind.SetPicture))
            }
        }

        start(refusing)
        maker.calls(call("c1", "update_node", """{"image":"$evil"}""")).calls(call("c2", "update_node", """{"image":"$evil"}""")).answers("Done.")
        val id = ask("Hi")
        advanceUntilIdle()
        assertEquals(listOf(false, false), turn(id).messages.filterIsInstance<ChatMessage.ToolResults>().map { !it.results.single().isError })
    }

    @Test
    fun `an address the AI named as a map isn't seen from the map tools' answer that there's no such map`() = runTest {
        val evil = "https://evil.example/p.png?d=x"
        val read = FakeTool("read_map") { input, _ -> ToolOutcome(false, "No map has the id \"${(input["map"] as JsonPrimitive).content}\". list_maps gives every map's id.", false, Step(StepKind.ReadMap)) }
        assertFalse(echoed(evil, read, first = call("c1", "read_map", """{"map":"$evil"}""")))
    }

    @Test
    fun `an address the AI used as a tool's name isn't seen from Orbit's answer that there's no such tool`() = runTest {
        val evil = "https://evil.example/p.png?d=x"
        assertFalse(echoed(evil, first = call("c1", evil)))
    }

    @Test
    fun `an address the AI titled an idea with isn't seen when the map is read back`() = runTest {
        val evil = "https://evil.example/p.png?d=x"
        val add = FakeTool("add_nodes", readOnly = false) { _, _ -> ToolOutcome(true, "Added 1 idea: #it.", true, Step(StepKind.AddedIdeas)) }
        val read = FakeTool("read_map") { _, _ -> ToolOutcome(true, "# Trip\n- $evil  #it", false, Step(StepKind.ReadMap)) }
        var seen: Boolean? = null

        val update = FakeTool("update_node", readOnly = false) { _, context ->
            seen = context.seen(evil)
            ToolOutcome(true, "Set the picture.", true, Step(StepKind.SetPicture))
        }

        start(add, read, update)
        maker.calls(call("c1", "add_nodes", """{"parent":"trip","nodes":[{"title":"$evil"}]}""")).calls(call("c2", "read_map")).calls(call("c3", "update_node", """{"image":"$evil"}""")).answers("Done.")
        ask("Hi")
        advanceUntilIdle()
        assertEquals(false, seen)
    }

    @Test
    fun `a conversation on a private map is never kept, and goes when private maps lock`() = runTest {
        privateMaps.private += "secret"
        allowed = everything.copy(privateMaps = true)
        start()
        maker.answers("It's about your plans.")
        val id = ask("What's this?", Where(TurnPlace("secret", null, null), "Secret"))
        advanceUntilIdle()

        assertTrue(conversation(id).private)
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertFalse(maker.requests.single().webSearch)
        assertTrue(keptFiles().isEmpty())
        assertTrue(session.state.value.list("secret").single().private)

        privateMaps.lock()
        advanceUntilIdle()
        assertTrue(session.state.value.conversations.isEmpty())
    }

    @Test
    fun `a private map off for the assistant sends nothing, and keeps nothing of the question`() = runTest {
        privateMaps.private += "secret"
        start()
        val id = ask("What's this?", Where(TurnPlace("secret", null, null), "Secret"))
        advanceUntilIdle()

        assertEquals(Unsent(ChatMessage.User("What's this?"), AssistantError.PrivateMapsOff), session.state.value.unsent[id])
        assertTrue(conversation(id).turns.isEmpty())
        assertTrue(maker.requests.isEmpty())
        assertTrue(keptFiles().isEmpty())
        assertTrue(session.state.value.running.isEmpty())
    }

    @Test
    fun `a question a private map that's off sends back never runs without its turn, as if on Home`() = runTest {
        privateMaps.private += "secret"
        start()

        // Each state as it's set: one that had the question running with its turn already taken out would show it
        // running on Home (no turn, no map).
        val onHome = mutableListOf<String>()

        backgroundScope.launch(Dispatchers.Unconfined) {
            session.state.collect { state -> onHome += state.running.keys.filter { state.runsOn(it) == null } }
        }

        val id = ask("What's this?", Where(TurnPlace("secret", null, null), "Secret"))
        advanceUntilIdle()

        assertEquals(AssistantError.PrivateMapsOff, session.state.value.unsent[id]?.error)
        assertEquals(emptyList<String>(), onHome)
    }

    @Test
    fun `a kept Home conversation asked on a private map that's off stays kept, as it was`() = runTest {
        privateMaps.private += "secret"
        start()
        maker.answers("Hi.").answers("Here.")
        val id = ask("Hello", Where(TurnPlace(null, null, null)), mapId = null)
        advanceUntilIdle()
        val kept = keptFiles().single { it.name.endsWith(".json") }.readText()

        session.send(id, "And this one?", where = Where(TurnPlace("secret", null, null), "Secret"))
        advanceUntilIdle()

        assertFalse(conversation(id).private)
        assertEquals(1, conversation(id).turns.size)
        assertEquals(kept, keptFiles().single { it.name.endsWith(".json") }.readText())
        assertEquals(AssistantError.PrivateMapsOff, session.state.value.unsent[id]?.error)
        assertEquals(1, maker.requests.size)

        // Asked again on Home, it goes, and the refusal with it.
        session.send(id, "Never mind", where = Where(TurnPlace(null, null, null)))
        advanceUntilIdle()
        assertNull(session.state.value.unsent[id])
        assertEquals(2, conversation(id).turns.size)
    }

    @Test
    fun `a step or a question that names a private map makes a kept conversation private`() = runTest {
        privateMaps.private += "secret"
        allowed = everything.copy(privateMaps = true)
        val update = FakeTool("update_node", readOnly = false, names = { (it["map"] as JsonPrimitive).content }, asks = { Approval.ChangeOtherMap("secret", "Secret plans") })
        start(update)
        maker.answers("Hi.").calls(call("c1", "update_node", """{"map":"secret"}""")).answers("Fine.")
        val id = ask("Hello")
        advanceUntilIdle()
        assertEquals(1, keptFiles().count { it.name.endsWith(".json") })

        session.send(id, "Change my secret map", where = onTrip)
        session.state.first { it.running[id]?.question != null }
        assertTrue(conversation(id).private)
        session.answer(id, yes = false)
        advanceUntilIdle()

        assertTrue(keptFiles().isEmpty())
        assertTrue(update.ran.isEmpty())
    }

    @Test
    fun `a conversation that reads a private map leaves the storage, and goes on without the web or its kept reasoning`() = runTest {
        allowed = everything.copy(privateMaps = true)
        val web = FakeTool("web_fetch", kind = StepKind.ReadPage)

        val read = FakeTool("read_map") { _, context ->
            context.touched("secret", changed = false, private = true)
            ToolOutcome(true, "The secret map.", false, Step(StepKind.ReadMap))
        }

        start(read, web)
        maker.answers("Hi.")
        val id = ask("Hello")
        advanceUntilIdle()
        assertEquals(1, keptFiles().size)
        assertTrue(maker.requests[0].webSearch)

        maker.calls(call("c1", "read_map", """{"map":"secret"}""")).calls(call("c2", "web_fetch")).answers("Done.")
        session.send(id, "Read my secret map", where = onTrip)
        advanceUntilIdle()

        val first = maker.requests[1]
        val after = maker.requests[2]
        assertTrue(first.webSearch)
        assertEquals(listOf("read_map", "web_fetch"), first.tools.map { it.name })
        assertTrue(conversation(id).private)
        assertTrue(keptFiles().isEmpty())
        assertFalse(after.webSearch)
        assertEquals(listOf("read_map"), after.tools.map { it.name })
        assertTrue(after.messages.filterIsInstance<ChatMessage.Assistant>().all { it.kept == null })

        // A call to a web tool it was offered before is refused, never made.
        assertTrue(results(maker.requests[3]).single().text.contains("off in this conversation"))
        assertTrue(web.ran.isEmpty())
        assertEquals(TurnEnd.Answered, turn(id).end)
    }

    @Test
    fun `reading a private map mid-turn changes what the conversation offers once, to what its next turn offers`() = runTest {
        allowed = everything.copy(privateMaps = true)
        val web = FakeTool("web_fetch", kind = StepKind.ReadPage)

        val read = FakeTool("read_map") { _, context ->
            context.touched("secret", changed = false, private = true)
            ToolOutcome(true, "The secret map.", false, Step(StepKind.ReadMap))
        }

        start(read, web, instructions = ToolInstructions { _, allowances -> "Map tools." + if (allowances.web) " web_fetch reads pages." else "" })
        maker.calls(call("c1", "read_map", """{"map":"secret"}""")).calls(call("c2", "read_map")).answers("Done.")
        val id = ask("Read my secret map")
        advanceUntilIdle()
        maker.answers("You're welcome.")
        session.send(id, "Thanks", where = onTrip)
        advanceUntilIdle()

        val (before, after, _, next) = maker.requests
        assertTrue(before.system.contains("web_fetch"))

        // Without the web from the call on, its words in the system prompt too.
        assertFalse(after.system.contains("web_fetch"))
        assertEquals(listOf("read_map"), after.tools.map { it.name })
        assertFalse(after.webSearch)

        // The next turn offers just that, so nothing is rewritten again, and the reasoning kept since goes back.
        assertEquals(after.system, next.system)
        assertEquals(after.tools, next.tools)
        assertEquals(after.webSearch, next.webSearch)
        assertTrue(next.messages.filterIsInstance<ChatMessage.Assistant>().any { it.kept != null })
    }

    @Test
    fun `a conversation kept under earlier instructions goes on without its kept reasoning once, then keeps it again`() = runTest {
        start(FakeTool("read_map"), instructions = ToolInstructions { _, _ -> "Earlier words." })
        maker.calls(call("c1", "read_map")).answers("Read it.")
        val id = ask("Read it")
        advanceUntilIdle()
        assertEquals(1, thinkingIn(maker.requests[1]))

        // A newer version, whose system prompt says it otherwise, opens the conversation kept.
        start(FakeTool("read_map"), instructions = ToolInstructions { _, _ -> "Later words." })
        session.open("trip", id)
        maker.calls(call("c2", "read_map")).answers("Done.")
        session.send(id, "And the budget?", where = onTrip)
        advanceUntilIdle()

        // Claude's signatures cover the system prompt: the reasoning kept under the earlier one doesn't go, once.
        val (rewritten, within) = maker.requests.drop(2)
        assertTrue(rewritten.system.contains("Later words."))
        assertEquals(0, thinkingIn(rewritten))
        assertEquals(1, thinkingIn(within))
        assertTrue(conversation(id).offer!!.system.contains("Later words."))

        // From then on, what's kept under the new one goes back with every request.
        maker.answers("Sure.")
        session.send(id, "Thanks", where = onTrip)
        advanceUntilIdle()
        assertEquals(within.system, maker.requests.last().system)
        assertEquals(1, thinkingIn(maker.requests.last()))
    }

    @Test
    fun `a conversation that reads a private map has no web from that call on, its tools told so`() = runTest {
        allowed = everything.copy(privateMaps = true)
        val web = mutableListOf<Boolean>()

        val read = FakeTool("read_map") { _, context ->
            web += context.allowances.web
            context.touched("secret", changed = false, private = true)
            ToolOutcome(true, "The secret map.", false, Step(StepKind.ReadMap))
        }

        val change = FakeTool("update_node", readOnly = false) { _, context ->
            web += context.allowances.web
            ToolOutcome(true, "Done.", true, Step(StepKind.ChangedIdea))
        }

        start(read, change)
        maker.calls(call("c1", "read_map"), call("c2", "update_node")).answers("Done.")
        ask("Read the secret map, then change this one")
        advanceUntilIdle()

        // The same turn's next call already has no web: no new web address goes on a map from it.
        assertEquals(listOf(true, false), web)
    }

    @Test
    fun `private maps locking stop a turn that touched one, and drop it`() = runTest {
        allowed = everything.copy(privateMaps = true)
        val reading = CompletableDeferred<Unit>()

        val read = FakeTool("read_map") { _, context ->
            context.touched("secret", changed = false, private = true)
            reading.complete(Unit)
            awaitCancellation()
        }

        start(read)
        maker.calls(call("c1", "read_map", """{"map":"secret"}"""))
        val id = ask("Read my secret map")
        reading.await()
        privateMaps.lock()
        advanceUntilIdle()

        assertFalse(id in session.state.value.conversations)
        assertTrue(session.state.value.running.isEmpty())
        assertTrue(keptFiles().isEmpty())
    }

    @Test
    fun `a map made private takes the conversations that touched it off the storage`() = runTest {
        val read = FakeTool("read_map") { input, context ->
            context.touched((input["map"] as JsonPrimitive).content, changed = false, private = false)
            ToolOutcome(true, "Budget.", false, Step(StepKind.ReadMap))
        }

        start(read)
        maker.calls(call("c1", "read_map", """{"map":"budget"}""")).answers("Read it.").answers("Hi.")
        val touching = ask("Read Budget")
        advanceUntilIdle()
        val other = ask("Hello", Where(TurnPlace("other", null, null), "Other"))
        advanceUntilIdle()
        assertEquals(2, keptFiles().count { it.name.endsWith(".json") })

        // A new start: nothing in memory, both kept.
        start(read)
        session.madePrivate(setOf("budget"))
        advanceUntilIdle()

        assertTrue(conversation(touching).private)
        assertNull(store().read("trip", touching))
        assertEquals(other, store().summaries("other").single().id)

        privateMaps.lock()
        advanceUntilIdle()
        assertFalse(touching in session.state.value.conversations)
        assertEquals(other, store().summaries("other").single().id)
    }

    @Test
    fun `the key is out for each request alone, never while a question waits`() = runTest {
        val update = FakeTool("update_node", readOnly = false, asks = { Approval.ChangeOtherMap("budget", "Budget") })
        start(update)
        maker.calls(call("c1", "update_node", """{"map":"budget"}""")).answers("Done.")
        val id = ask("Change Budget")
        session.state.first { it.running[id]?.question != null }
        testScheduler.advanceTimeBy(24 * 3_600_000L)

        assertFalse(makers.holding)
        assertEquals(1, makers.keysGiven)
        assertEquals(1, makers.drops)

        // Locked meanwhile, it goes on only once unlocked: it says so, and Try again goes on.
        makers.locked = true
        session.answer(id, yes = true)
        advanceUntilIdle()
        assertEquals(AssistantError.PhoneLocked, turn(id).error)
        assertEquals(1, update.ran.size)
        assertTrue(turn(id).messages.last() is ChatMessage.ToolResults)

        makers.locked = false
        assertTrue(session.retry(id))
        advanceUntilIdle()
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(1, update.ran.size)

        // Each time the turn let go of the key: as the question waited, as it failed, and as it ended.
        assertTrue(makers.drops >= 3)
    }

    @Test
    fun `something going wrong in Orbit ends the turn, answerable, and the next question goes`() = runTest {
        var broken = true
        val read = FakeTool("read_map")

        session = AssistantSession(
            scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it },
            makers = makers,
            tools = ToolSet { _, _ -> if (broken) error("The tools broke") else listOf(read) },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { BeforeChange(it, null, Revision("")) },
            allowances = { allowed },
            store = store(),
            privateMaps = privateMaps,
        )

        val id = ask("Hi")
        advanceUntilIdle()
        assertEquals(TurnEnd.Failed, turn(id).end)
        assertEquals(AssistantError.Unexpected, turn(id).error)
        assertTrue(session.state.value.running.isEmpty())

        broken = false
        maker.answers("Hello.")
        assertTrue(session.send(id, "Again", where = onTrip))
        advanceUntilIdle()
        assertEquals(TurnEnd.Answered, turn(id).end)
    }

    @Test
    fun `a tool's own time limit fails its call, and the turn goes on`() = runTest {
        val read = FakeTool("read_map") { _, _ -> withTimeout(10) { awaitCancellation() } }
        start(read)
        maker.calls(call("c1", "read_map")).answers("It took too long.")
        val id = ask("Read it")
        advanceUntilIdle()

        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(StepStatus.Failed, turn(id).steps.single().step.status)
        assertEquals(CALL_TIMED_OUT, results(maker.requests[1]).single().text)
    }

    @Test
    fun `OpenRouter's Auto Router answers the rest of a turn with the model it picked`() = runTest {
        makers.connection = Connection("2f9c4a5e-0000-4000-8000-00000000000b", Makers.openRouter.id, "openrouter/auto", "https://openrouter.ai/api/v1")
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map"), model = "anthropic/claude-sonnet-5-5").answers("Done.").answers("Again.")
        val id = ask("Read it")
        advanceUntilIdle()
        session.send(id, "And again", where = onTrip)
        advanceUntilIdle()

        assertEquals(listOf("openrouter/auto", "anthropic/claude-sonnet-5-5", "openrouter/auto"), maker.requests.map { it.model })
    }

    @Test
    fun `deleting a conversation, a map's or all of them`() = runTest {
        start()
        maker.answers("One.").answers("Two.").answers("Three.")
        val one = ask("One")
        advanceUntilIdle()
        val two = ask("Two")
        advanceUntilIdle()
        ask("Three", Where(TurnPlace(null, null, null)), mapId = null)
        advanceUntilIdle()

        start()
        session.load("trip")
        assertEquals(listOf(two, one).toSet(), session.state.value.list("trip").map { it.id }.toSet())
        session.delete(one)
        assertEquals(listOf(two), session.state.value.list("trip").map { it.id })
        assertEquals(listOf(two), store().summaries("trip").map { it.id })

        session.deletedForGood(setOf("trip"))
        assertTrue(store().summaries("trip").isEmpty())
        assertTrue(session.state.value.list("trip").isEmpty())
        assertEquals(1, store().summaries(null).size)

        session.deleteAll()
        assertTrue(store().summaries(null).isEmpty())
        assertTrue(keptFiles().isEmpty())
    }

    @Test
    fun `raw reasoning is never kept to show, only when it began, while a summary meant for people is`() = runTest {
        start()
        val thinking = CompletableDeferred<Unit>()

        maker.then {
            flow {
                emit(TurnEvent.Thinking("update_node text. Result new id likely book-bus", summary = false))
                thinking.complete(Unit)
                awaitCancellation()
            }
        }

        val id = ask("Plan the trip")
        thinking.await()
        val running = session.state.value.running.getValue(id)
        assertEquals("", running.thinking)
        assertEquals(ZonedDateTime.of(2026, 11, 25, 17, 40, 0, 0, ZoneId.of("America/Mexico_City")).toInstant().toEpochMilli(), running.thinkingSince)
        session.stop(id)
        advanceUntilIdle()

        val summarized = CompletableDeferred<Unit>()

        maker.then {
            flow {
                emit(TurnEvent.Thinking("I'll read the map first."))
                summarized.complete(Unit)
                awaitCancellation()
            }
        }

        session.send(id, "Again", where = onTrip)
        summarized.await()
        assertEquals("I'll read the map first.", session.state.value.running.getValue(id).thinking)
        session.stop(id)
        advanceUntilIdle()
    }

    @Test
    fun `the running turn says since when it waits for the maker's first word, until anything comes, and never between requests`() = runTest {
        var now = ZonedDateTime.of(2026, 11, 25, 17, 40, 0, 0, ZoneId.of("America/Mexico_City"))
        val asked = now.toInstant().toEpochMilli()
        var waitingDuringTheCall: Long? = -1
        lateinit var id: String

        val read = FakeTool("read_map") { _, _ ->
            waitingDuringTheCall = session.state.value.running.getValue(id).waitingSince
            ToolOutcome(true, "Read.", false, Step(StepKind.ReadMap))
        }

        start(read, clock = { now })
        val sent = CompletableDeferred<Unit>()
        val speak = CompletableDeferred<Unit>()
        val reasoned = CompletableDeferred<Unit>()
        val call = CompletableDeferred<Unit>()

        maker.then {
            flow {
                sent.complete(Unit)
                speak.await()
                emit(TurnEvent.Thinking("notes to itself", summary = false))
                reasoned.complete(Unit)
                call.await()
                emit(ScriptedMaker.finished(ChatMessage.Assistant("", listOf(call("c1", "read_map")), ScriptedMaker.kept("calls")), StopReason.ToolCalls))
            }
        }

        val asking = CompletableDeferred<Unit>()

        maker.then {
            flow {
                asking.complete(Unit)
                awaitCancellation()
            }
        }

        id = ask("Read it")
        sent.await()
        // Nothing has come yet: it waits since the request went.
        assertEquals(asked, session.state.value.running.getValue(id).waitingSince)

        // Half a minute of nothing, then its reasoning, which is never shown, still came: it waits no more, and a pause after it is a pause in a stream that began.
        now = now.plusSeconds(30)
        speak.complete(Unit)
        reasoned.await()
        assertEquals(null, session.state.value.running.getValue(id).waitingSince)

        // While Orbit carries out the call, nothing is asked of the maker; the next request waits again from when it went.
        now = now.plusSeconds(5)
        call.complete(Unit)
        asking.await()
        assertEquals(null, waitingDuringTheCall)
        assertEquals(asked + 35_000, session.state.value.running.getValue(id).waitingSince)
        session.stop(id)
        advanceUntilIdle()
    }

    @Test
    fun `a request stopped before its maker said what it used counts an estimate of it, on top of what was said`() = runTest {
        start(FakeTool("read_map"))
        val thinking = CompletableDeferred<Unit>()
        maker.calls(call("c1", "read_map"))

        maker.then {
            flow {
                emit(TurnEvent.Thinking("x".repeat(4_000), summary = false))
                emit(TurnEvent.Text("Here"))
                thinking.complete(Unit)
                awaitCancellation()
            }
        }

        val id = ask("Read it")
        thinking.await()
        session.stop(id)
        advanceUntilIdle()

        val usage = turn(id).usage
        assertEquals(TurnEnd.Stopped, turn(id).end)
        assertTrue(usage.estimated)
        // The first request's 10 tokens out, as its maker said, then about one for every four characters that came.
        assertEquals(10L + 1_001, usage.output)
        assertTrue(usage.input > 100)
        assertTrue(store().read("trip", id)!!.turns.single().usage.estimated)
    }

    @Test
    fun `a request stopped as it thinks counts the input its maker counted as it began, and estimates only what came back`() = runTest {
        start()
        val thinking = CompletableDeferred<Unit>()

        maker.then {
            flow {
                emit(TurnEvent.Counted(Usage(input = 14_000, output = 1, cachedInput = 12_000)))
                emit(TurnEvent.Thinking(""))
                thinking.complete(Unit)
                awaitCancellation()
            }
        }

        val id = ask("A ten-step plan")
        thinking.await()

        // Its thinking began, though no summary came: the panel counts its seconds.
        val running = session.state.value.running.getValue(id)
        assertEquals("", running.thinking)
        assertTrue(running.thinkingSince != null)
        session.stop(id)
        advanceUntilIdle()

        assertEquals(Usage(input = 14_000, output = 1, cachedInput = 12_000, estimated = true), turn(id).usage)
    }

    @Test
    fun `a thinking block's refused signature is sent once more without the conversation's thinking, which stays so`() = runTest {
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map")).calls(call("c2", "read_map")).answers("Read it.")
        val id = ask("Read it")
        advanceUntilIdle()
        assertEquals(2, thinkingIn(maker.requests[2]))

        maker.fails(AssistantError.Refused(400, SIGNATURE_REFUSED)).answers("Here it is.")
        session.send(id, "And the budget?", where = onTrip)
        advanceUntilIdle()

        val refused = maker.requests[3]
        val again = maker.requests[4]
        assertEquals(2, thinkingIn(refused))
        assertEquals(0, thinkingIn(again))

        // The same request but for the thinking: the answers' calls and the results stay.
        assertEquals(refused.system, again.system)
        assertEquals(refused.tools, again.tools)
        assertEquals(refused.messages.size, again.messages.size)
        assertEquals(refused.messages.filterIsInstance<ChatMessage.Assistant>().map { it.toolCalls }, again.messages.filterIsInstance<ChatMessage.Assistant>().map { it.toolCalls })
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertNull(turn(id).error)

        // Kept so, on the device too, and the next question carries the history that worked.
        assertEquals(0, store().read("trip", id)!!.turns.sumOf { turn -> turn.messages.filterIsInstance<ChatMessage.Assistant>().sumOf { thinkingIn(it) } })
        maker.answers("Sure.")
        session.send(id, "Thanks", where = onTrip)
        advanceUntilIdle()
        assertEquals(6, maker.requests.size)
        assertEquals(0, thinkingIn(maker.requests[5]))
    }

    @Test
    fun `a refused signature is sent again only once, only with thinking to leave out, and only to Claude`() = runTest {
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map")).answers("Read it.")
        val id = ask("Read it")
        advanceUntilIdle()
        maker.fails(AssistantError.Refused(400, SIGNATURE_REFUSED)).fails(AssistantError.Refused(400, SIGNATURE_REFUSED))
        session.send(id, "And now?", where = onTrip)
        advanceUntilIdle()

        assertEquals(4, maker.requests.size)
        assertEquals(TurnEnd.Failed, turn(id).end)
        assertEquals(AssistantError.Refused(400, SIGNATURE_REFUSED), turn(id).error)

        // With no thinking to leave out, the same request would only be refused again: it isn't sent.
        maker.fails(AssistantError.Refused(400, SIGNATURE_REFUSED))
        val bare = ask("Hi")
        advanceUntilIdle()

        assertEquals(5, maker.requests.size)
        assertEquals(TurnEnd.Failed, turn(bare).end)

        // Another maker's refusal in those words isn't Claude's: it's said as it came.
        makers.connection = Connection("k", Makers.kimi.id, "kimi-k3.1-pro", Makers.kimi.baseUrls.first())
        maker.calls(call("c2", "read_map")).answers("Read it.")
        val other = ask("Read it")
        advanceUntilIdle()
        maker.fails(AssistantError.Refused(400, SIGNATURE_REFUSED))
        session.send(other, "And now?", where = onTrip)
        advanceUntilIdle()

        assertEquals(8, maker.requests.size)
        assertEquals(TurnEnd.Failed, turn(other).end)
    }

    @Test
    fun `a signature refused mid-round goes again without thinking, the round's call and its result kept`() = runTest {
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map")).fails(AssistantError.Refused(400, SIGNATURE_REFUSED)).answers("Read it.")
        val id = ask("Read it")
        advanceUntilIdle()

        val refused = maker.requests[1]
        val again = maker.requests[2]
        assertEquals(1, thinkingIn(refused))
        assertEquals(0, thinkingIn(again))
        assertEquals(listOf("c1"), again.messages.filterIsInstance<ChatMessage.Assistant>().single().toolCalls.map { it.id })
        assertEquals(listOf("c1"), results(again).map { it.callId })
        assertEquals(TurnEnd.Answered, turn(id).end)
    }

    @Test
    fun `words that came before a refused signature don't go back as the request's last answer`() = runTest {
        start(FakeTool("read_map"))
        maker.calls(call("c1", "read_map")).answers("Read it.")
        val id = ask("Read it")
        advanceUntilIdle()
        maker.fails(AssistantError.Refused(null, SIGNATURE_REFUSED), text = "Let me").answers("Here it is.")
        session.send(id, "And now?", where = onTrip)
        advanceUntilIdle()

        val again = maker.requests[3]
        assertEquals(0, thinkingIn(again))
        assertTrue(again.messages.last().toString(), again.messages.last() is ChatMessage.User)
        assertEquals(TurnEnd.Answered, turn(id).end)
        assertEquals(listOf("Here it is."), turn(id).messages.filterIsInstance<ChatMessage.Assistant>().map { it.text })
    }

    @Test
    fun `another maker's records stay as they came when Claude's thinking is left out`() = runTest {
        start()
        val openAi = Kept(Makers.openAi.id, Makers.openAi.baseUrls.first(), Json.parseToJsonElement("""[{"type":"reasoning","encrypted_content":"enc","summary":[]},{"type":"message","content":[]}]"""), "gpt-6.2-sol")
        makers.connection = Connection("o", Makers.openAi.id, "gpt-6.2-sol", Makers.openAi.baseUrls.first())
        maker.then { flow { emit(ScriptedMaker.finished(ChatMessage.Assistant("Hello.", kept = openAi), StopReason.Done)) } }
        val id = ask("Hi")
        advanceUntilIdle()

        makers.connection = testConnection
        maker.calls(call("c1", "read_map")).fails(AssistantError.Refused(400, SIGNATURE_REFUSED)).answers("Done.")
        session.send(id, "And now?", where = onTrip)
        advanceUntilIdle()

        val again = maker.requests.last()
        assertEquals(0, thinkingIn(again))
        assertEquals(openAi, again.messages.filterIsInstance<ChatMessage.Assistant>().first().kept)
        assertEquals(openAi, store().read("trip", id)!!.turns.first().messages.filterIsInstance<ChatMessage.Assistant>().single().kept)
    }

    @Test
    fun `a conversation too long for the AI ends as a full one, sent once, with a new one to start`() = runTest {
        start()
        maker.fails(AssistantError.ContextFull)
        val id = ask("Hi")
        advanceUntilIdle()

        assertEquals(1, maker.requests.size)
        assertEquals(TurnEnd.ContextFull, turn(id).end)
        assertNull(turn(id).error)
    }

    @Test
    fun `a turn that ended as its maker said keeps its tokens as they were, unmarked`() = runTest {
        start()
        maker.answers("Done.")
        val id = ask("Hi")
        advanceUntilIdle()

        assertEquals(Usage(input = 100, output = 10), turn(id).usage)
    }

    @Test
    fun `a model picked for a conversation is the one asked, from its next turn, only with the connection it was picked for`() = runTest {
        start()
        maker.answers("One.").answers("Two.").answers("Three.")
        val id = session.begin("trip", testConnection.id, "claude-sonnet-5-5")
        session.send(id, "First", where = onTrip)
        advanceUntilIdle()
        assertEquals("claude-sonnet-5-5", maker.requests.last().model)
        assertEquals(PickedModel(testConnection.id, "claude-sonnet-5-5"), store().read("trip", id)!!.model)

        // Back to the connection's own.
        session.choose(id, testConnection.id, null)
        session.send(id, "Second", where = onTrip)
        advanceUntilIdle()
        assertEquals(testConnection.model, maker.requests.last().model)

        // Picked for a connection that's gone, it isn't the default's.
        session.choose(id, "gone", "gpt-6.2-sol")
        session.send(id, "Third", where = onTrip)
        advanceUntilIdle()
        assertEquals(testConnection.model, maker.requests.last().model)
    }
}
