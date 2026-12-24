package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.data.MapLinkEditor
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.EditedMap
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.Locale

/** What the AI gives as `map` that isn't a map's id: none of them is the turn's own map. */
private val NOT_IDS: List<JsonElement> = listOf(JsonObject(emptyMap()), JsonArray(listOf(JsonPrimitive("trip"))), JsonPrimitive(7), JsonPrimitive(true), JsonNull, JsonPrimitive("  "))

/**
 * The assistant's tools at the engine's edges: Stop keeps back every change
 * not sent yet, a `map` that isn't a map's id is refused, a split is part of
 * its turn's Undo, one turn at a time changes a map, a map opened goes on in
 * the turn that opened it, and nothing copied for a change that failed
 * stays in the map. Through the session and the real tools, on real maps'
 * files, the map's page standing in where it would draw.
 */
class ToolBoundariesTest {
    private val root: File = Files.createTempDirectory("orbit-tool-boundaries").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val words = FileWords(Locale.US)
    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words).also { runBlocking { it.load() } }
    private val view = MutableStateFlow(PrivateView(locked = false))
    private val openings = MapOpenings()

    /** The calls the spare page ran on maps' text, by tool. */
    private val onText: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The spare page, as Orbit's answers on a map's text: add_nodes adds each item as a heading. */
    private val runner = MapToolRunner { markdown, name, input, _ ->
        onText += name

        when (name) {
            "add_nodes" -> {
                val items = input.getValue("outline").jsonPrimitive.content.lines().filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
                MapToolAnswer(ok = true, text = "Added ${items.size} nodes.", changed = true, count = items.size, markdown = markdown + items.joinToString("") { "\n## $it\n" })
            }
            "update_node" -> MapToolAnswer(ok = true, text = "Changed.", changed = true, markdown = markdown.replace("# New map", "# Made"))
            else -> MapToolAnswer(ok = false, text = "$name isn't here.")
        }
    }

    private val catalog = lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText()))
    private val mapTools = MapTools(catalog, maps, view, MapToolsOnText(maps, runner))

    /** What runs as a link's id is written into the map it leads to, on the spare page. */
    private var linking: suspend () -> Unit = {}

    private val editor = object : MapLinkEditor {
        override suspend fun keep(markdown: String, from: List<String>): String? = null

        override suspend fun link(markdown: String, edit: LinkEdit): EditedMap {
            linking()
            val orbitId = MapOrbitId.read(markdown) ?: edit.orbitId
            return EditedMap(markdown = orbitId?.let { MapOrbitId.write(markdown, it) } ?: markdown, orbitId = orbitId)
        }
    }

    private val app = AppTools(mapTools, maps, view, MapLinks(maps, view, editor, words), runner, openings, words, screenWait = 300)

    @After
    fun cleanUp() {
        scope.cancel()
        root.deleteRecursively()
    }

    private fun session(
        keepVersion: suspend (String) -> BeforeChange = mapTools::keepVersion,
        maker: ScriptedMaker,
        allowed: Allowances = everything,
        privateMaps: FakePrivateMaps = FakePrivateMaps(),
    ) = AssistantSession(scope, FakeMakers(client = maker), app, app, keepVersion, { allowed }, ConversationStore(File(root, "assistant")), privateMaps)

    /** A call's context for the tools alone, on `mapId`. */
    private fun context(mapId: String?) = object : ToolCallContext {
        override val place = TurnPlace(mapId, null, null)
        override val allowances = everything
        private val versions = TurnVersions(mapTools::keepVersion)

        override suspend fun beforeChanging(mapId: String) = versions.beforeChanging(mapId)

        override fun touched(mapId: String, changed: Boolean, private: Boolean) = Unit

        override fun seen(address: String) = false

        override fun approved(mapId: String) = true
    }

    /** A map's screen, its text `text`, that counts what reaches its page. */
    private open inner class Screen(var text: String) : ScreenMapTools {
        val runs: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override suspend fun text(): String? = text

        override suspend fun takesChanges() = true

        override suspend fun saveTyping() = true

        override suspend fun trial(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "", changed = true)

        override suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer {
            runs += name
            val before = text
            text += "\n## Added\n"
            return MapToolAnswer(ok = true, text = "Done.", changed = true, markdown = text, base = before)
        }

        override suspend fun idea(given: String) = ScreenIdea("flights", listOf(0), "Flights", 2)

        override suspend fun link(id: String, url: String): MapToolAnswer {
            runs += "link"
            val before = text
            text += "\n[Link]($url)\n"
            return MapToolAnswer(ok = true, text = "Linked.", changed = true, markdown = text, base = before)
        }
    }

    /** A screen whose saving of what's typed runs `saving` first, once. */
    private open inner class Saving(text: String, private val saving: suspend () -> Unit) : Screen(text) {
        private var first = true

        override suspend fun saveTyping(): Boolean {
            if (first) {
                first = false
                saving()
            }

            return true
        }
    }

    /** A map's screen whose page, sent a change, answers only once [lands] completes: until then, the change is landing. */
    private inner class Lands(text: String) : Screen(text) {
        val sent = CompletableDeferred<Unit>()
        val lands = CompletableDeferred<Unit>()

        override suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer {
            sent.complete(Unit)
            lands.await()
            return super.run(name, input, allowed)
        }
    }

    /** What `tool` does with `input` in a turn whose job is `turn`: its outcome, or the cancellation Stop ended it with. */
    private suspend fun stoppedRun(tool: AssistantTool, input: JsonObject, context: ToolCallContext, turn: Job): Result<ToolOutcome> =
        runCatching { withContext(TurnGoing(turn)) { tool.run(input, context) } }

    private fun ended(session: AssistantSession, id: String): Turn = runBlocking {
        withTimeout(10_000) { session.state.first { it.conversations[id]?.turns?.lastOrNull()?.end != null } }.conversations.getValue(id).turns.last()
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000

        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Never: $what" }
            Thread.sleep(10)
        }
    }

    /** The AI that adds seats to map `budget`, then answers the next question with "Here.". */
    private fun addingSeats(budget: String) = ScriptedMaker()
        .calls(ScriptedMaker.call("c1", "add_nodes", """{"map":"$budget","parent_id":"budget","outline":"- Seats"}"""))
        .answers("Here.")

    /**
     * Asks conversation `id`, where `where` says, to add seats to map
     * `budget`, says yes to its changing it, and returns once the change has
     * reached `screen`'s page, which hasn't answered yet.
     */
    private suspend fun changeLanding(session: AssistantSession, id: String, where: Where, budget: String, screen: Lands) {
        assertTrue(session.send(id, "Add seats to the budget", where = where))
        withTimeout(10_000) { session.state.first { it.running[id]?.question != null } }
        session.answer(id, true)
        withTimeout(10_000) { screen.sent.await() }
        assertEquals(listOf(id), session.state.value.workingOn(budget))
    }

    /**
     * Checks that map `budget` stays taken while `screen`'s change lands,
     * conversation `gone` forgotten meanwhile: a question in the map's own
     * panel isn't sent, as on a map another conversation is changing, while
     * Home isn't taken by a conversation that's gone. Once the change has
     * landed, the map is free and the question goes, and nothing of `gone`
     * came back: in the session, its lists, or on the phone.
     */
    private suspend fun heldUntilLanded(session: AssistantSession, budget: String, screen: Lands, gone: String) {
        val own = session.begin(budget)
        val onBudget = Where(TurnPlace(budget, null, null), "Budget")

        assertFalse("a question went on the budget while a change to it landed", session.send(own, "What's in it?", where = onBudget))
        assertEquals(listOf(gone), session.state.value.workingOn(budget))
        assertTrue(session.state.value.workingOn(null).isEmpty())
        assertTrue(session.state.value.runningOn(null).isEmpty())
        assertTrue("the change landed early", screen.runs.isEmpty())

        screen.lands.complete(Unit)
        withTimeout(10_000) { session.state.first { it.workingOn(budget).isEmpty() } }
        assertEquals(listOf("add_nodes"), screen.runs.toList())
        assertTrue(session.send(own, "What's in it?", where = onBudget))
        assertEquals(TurnEnd.Answered, ended(session, own).end)

        val state = session.state.value
        assertFalse(gone in state.conversations)
        assertFalse(gone in state.running)
        assertTrue(state.kept.values.flatten().none { it.id == gone })
        assertTrue(state.list(null).none { it.id == gone })
        assertEquals(emptyList<String>(), File(root, "assistant").walk().filter { it.isFile && it.name.startsWith(gone) }.map { it.name }.toList())
    }

    @Test
    fun `Stop as what's typed on the map is saved sends no change`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val read = maps.read(trip)

        val screen = object : Screen(read) {
            override suspend fun saveTyping(): Boolean {
                saving.complete(Unit)
                release.await()
                return true
            }
        }

        mapTools.showing(trip, screen)
        val maker = ScriptedMaker().calls(ScriptedMaker.call("c1", "add_nodes", """{"parent_id":"flights","outline":"- Added"}""")).answers("Done.")
        val session = session(maker = maker)
        val id = session.begin(trip)
        session.send(id, "Add an idea", where = Where(TurnPlace(trip, null, null), "Trip"))
        withTimeout(10_000) { saving.await() }
        session.stop(id)
        release.complete(Unit)
        val turn = ended(session, id)

        assertEquals(TurnEnd.Stopped, turn.end)
        assertTrue("the change reached the page", screen.runs.isEmpty())
        assertEquals(StepStatus.Stopped, turn.steps.single().step.status)
        assertTrue(turn.changes.isEmpty())
    }

    @Test
    fun `Stop as the version is kept before a change on a map's text writes nothing`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val keeping = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val maker = ScriptedMaker().calls(ScriptedMaker.call("c1", "add_nodes", """{"parent_id":"flights","outline":"- Added"}""")).answers("Done.")

        val session = session(
            keepVersion = { mapId ->
                keeping.complete(Unit)
                release.await()
                mapTools.keepVersion(mapId)
            },
            maker = maker,
        )

        val id = session.begin(trip)
        session.send(id, "Add an idea", where = Where(TurnPlace(trip, null, null), "Trip"))
        withTimeout(10_000) { keeping.await() }
        session.stop(id)
        release.complete(Unit)
        val turn = ended(session, id)

        assertEquals(TurnEnd.Stopped, turn.end)
        assertEquals("# Trip\n\n## Flights\n", maps.read(trip))
        assertEquals(StepStatus.Stopped, turn.steps.single().step.status)
        assertTrue(turn.changes.isEmpty())
    }

    @Test
    fun `a map that isn't given as a map's id is refused, never taken for the turn's own`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n\n### Outbound\n")
        val screen = Screen(maps.read(trip))
        mapTools.showing(trip, screen)
        val tools = app.tools(TurnPlace(trip, null, null), everything)

        val calls = mapOf(
            "remove_node" to mapOf("node_id" to JsonPrimitive("flights")),
            "add_nodes" to mapOf("parent_id" to JsonPrimitive("flights"), "outline" to JsonPrimitive("- Seats")),
            "read_map" to emptyMap(),
            "link_to_map" to mapOf("node_id" to JsonPrimitive("flights"), "to_map" to JsonPrimitive(trip)),
            "make_map_of_its_own" to mapOf("node_id" to JsonPrimitive("flights")),
            "attach_to_idea" to mapOf("node_id" to JsonPrimitive("flights"), "file" to JsonPrimitive("Document 1.txt")),
            "picture_from_web" to mapOf("node_id" to JsonPrimitive("flights"), "url" to JsonPrimitive("https://example.com/a.png")),
            "look_at" to mapOf("file" to JsonPrimitive("media/a.png")),
        )

        for ((name, fields) in calls) {
            val tool = tools.single { it.definition.name == name }

            for (notAnId in NOT_IDS) {
                // In any case, as Orbit reads fields' names.
                val input = JsonObject(fields + ("Map" to notAnId))
                val outcome = tool.run(input, context(trip))

                assertFalse("$name with map $notAnId", outcome.ok)
                assertEquals("$name with map $notAnId", StepFailure.NotTaken, outcome.step.failure)
                assertNull("$name with map $notAnId asked", tool.approval(input, context(trip)))
                assertNull("$name with map $notAnId shows a map", tool.preview(input, context(trip)).mapId)
            }
        }

        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
        assertTrue("reached the spare page: $onText", onText.isEmpty())
        assertEquals("# Trip\n\n## Flights\n\n### Outbound\n", maps.read(trip))
    }

    @Test
    fun `a split is part of its turn's Undo, with the text it was made on`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n\n### Outbound\n")
        val made = maps.add("# Flights\n\n## Outbound\n")
        val after = "# Trip\n\n## [Flights](orbit:abcdefghij)\n"

        val read = maps.read(trip)

        val screen = object : Screen(read) {
            override suspend fun split(id: String, private: Boolean): ScreenSplit {
                val before = text
                text = after
                return ScreenSplit.Made(made, 1, after, base = before)
            }
        }

        mapTools.showing(trip, screen)
        val maker = ScriptedMaker().calls(ScriptedMaker.call("c1", "make_map_of_its_own", """{"node_id":"flights"}""")).answers("Done.")
        val session = session(maker = maker)
        val id = session.begin(trip)
        session.send(id, "Make Flights a map", where = Where(TurnPlace(trip, null, null), "Trip"))
        val turn = ended(session, id)
        val source = turn.changes.single { it.mapId == trip }

        assertEquals(true, source.unbroken)
        assertEquals(revisionOf("# Trip\n\n## Flights\n\n### Outbound\n"), source.before)
        assertEquals(revisionOf(after), source.after)
        assertTrue(source.version != null)
        assertEquals(true, turn.changes.single { it.mapId == made }.made)
    }

    @Test
    fun `a map a Home conversation changes takes no other conversation's question until that turn ends`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val waiting = CompletableDeferred<Unit>()

        val maker = ScriptedMaker()
            .calls(ScriptedMaker.call("c1", "add_nodes", """{"map":"$budget","parent_id":"budget","outline":"- Seats"}"""))
            .hangs("Thinking", waiting)
            .answers("Here.")

        val session = session(maker = maker)
        val home = session.begin(null)
        session.send(home, "Add seats to the budget", where = Where(TurnPlace(null, null, null)))
        until("asked about the budget") { session.state.value.running[home]?.question != null }
        session.answer(home, true)
        withTimeout(10_000) { waiting.await() }

        // The budget's own panel: its map is the Home turn's now.
        assertEquals(listOf(home), session.state.value.workingOn(budget))
        val own = session.begin(budget)
        assertFalse(session.send(own, "What's in it?", where = Where(TurnPlace(budget, null, null), "Budget")))
        assertEquals("# Budget\n\n## Seats\n", maps.read(budget))

        session.stop(home)
        ended(session, home)
        assertTrue(session.state.value.workingOn(budget).isEmpty())
        assertTrue(session.send(own, "What's in it?", where = Where(TurnPlace(budget, null, null), "Budget")))
        assertEquals(TurnEnd.Answered, ended(session, own).end)
    }

    @Test
    fun `a turn shows it ended only as the maps it changed are free again`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val waiting = CompletableDeferred<Unit>()

        val maker = ScriptedMaker()
            .calls(ScriptedMaker.call("c1", "add_nodes", """{"map":"$budget","parent_id":"budget","outline":"- Seats"}"""))
            .hangs("Thinking", waiting)
            .answers("Here.")

        val session = session(maker = maker)
        val home = session.begin(null)
        session.send(home, "Add seats to the budget", where = Where(TurnPlace(null, null, null)))
        until("asked about the budget") { session.state.value.running[home]?.question != null }
        session.answer(home, true)
        withTimeout(10_000) { waiting.await() }
        assertEquals(listOf(home), session.state.value.workingOn(budget))

        // Each state as it's set, on the thread that sets it: the first one with the turn ended is the one the panels
        // and a question asked right then see.
        val holding = CompletableDeferred<List<String>>()

        launch(Dispatchers.Unconfined) {
            val ended = session.state.first { it.conversations[home]?.turns?.lastOrNull()?.end != null }
            holding.complete(ended.workingOn(budget))
        }

        session.stop(home)
        assertEquals("the Home turn's maps when it showed it ended", emptyList<String>(), withTimeout(10_000) { holding.await() })
    }

    @Test
    fun `a conversation deleted as its change lands keeps the map it was changing taken until the change has landed`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val screen = Lands(maps.read(budget))
        mapTools.showing(budget, screen)
        val session = session(maker = addingSeats(budget))
        val home = session.begin(null)
        changeLanding(session, home, Where(TurnPlace(null, null, null)), budget, screen)

        session.delete(home)
        heldUntilLanded(session, budget, screen, gone = home)
    }

    @Test
    fun `a conversation stopped and then deleted as its change lands keeps the map taken until the change has landed`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val screen = Lands(maps.read(budget))
        mapTools.showing(budget, screen)
        val session = session(maker = addingSeats(budget))
        val home = session.begin(null)
        changeLanding(session, home, Where(TurnPlace(null, null, null)), budget, screen)

        // "Stopping…": the change goes on landing, and the map stays the turn's.
        session.stop(home)
        assertEquals(true, session.state.value.running[home]?.stopping)
        assertEquals(listOf(home), session.state.value.workingOn(budget))

        session.delete(home)
        heldUntilLanded(session, budget, screen, gone = home)
    }

    @Test
    fun `every conversation deleted from Settings as a change lands keeps the map taken until the change has landed`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val screen = Lands(maps.read(budget))
        mapTools.showing(budget, screen)
        val session = session(maker = addingSeats(budget))
        val home = session.begin(null)
        changeLanding(session, home, Where(TurnPlace(null, null, null)), budget, screen)

        session.deleteAll()
        heldUntilLanded(session, budget, screen, gone = home)
    }

    @Test
    fun `a private conversation dropped as private maps lock keeps the map it was changing taken until the change has landed`() = runBlocking {
        val secret = maps.add("# Secret\n")
        val budget = maps.add("# Budget\n")
        val screen = Lands(maps.read(budget))
        mapTools.showing(budget, screen)
        val privateMaps = FakePrivateMaps().also { it.private += secret }
        val session = session(maker = addingSeats(budget), allowed = everything.copy(privateMaps = true), privateMaps = privateMaps)

        // Asked on the private map, so only memory holds it: it changes the budget from there.
        val onSecret = session.begin(secret)
        changeLanding(session, onSecret, Where(TurnPlace(secret, null, null), "Secret"), budget, screen)
        assertTrue(session.state.value.conversations.getValue(onSecret).private)

        privateMaps.lock()
        withTimeout(10_000) { session.state.first { onSecret !in it.conversations } }

        // The map it ran on, which its turn wasn't changing, isn't held.
        assertTrue(session.state.value.workingOn(secret).isEmpty())
        heldUntilLanded(session, budget, screen, gone = onSecret)
        assertTrue(session.state.value.list(secret).isEmpty())
    }

    @Test
    fun `a map whose own turn runs isn't changed from Home meanwhile`() = runBlocking {
        val budget = maps.add("# Budget\n")
        val started = CompletableDeferred<Unit>()

        val maker = ScriptedMaker()
            .hangs("Thinking", started)
            .calls(ScriptedMaker.call("c1", "add_nodes", """{"map":"$budget","parent_id":"budget","outline":"- Seats"}"""))
            .answers("It's busy.")

        val session = session(maker = maker)
        val own = session.begin(budget)
        session.send(own, "What's in it?", where = Where(TurnPlace(budget, null, null), "Budget"))
        withTimeout(10_000) { started.await() }

        val home = session.begin(null)
        session.send(home, "Add seats to the budget", where = Where(TurnPlace(null, null, null)))
        // Ended without an answer: never asked about a change that can't be made.
        val turn = ended(session, home)

        assertEquals(StepStatus.Failed, turn.steps.single().step.status)
        assertEquals(StepFailure.MapLocked, turn.steps.single().step.failure)
        assertTrue(turn.changes.isEmpty())
        assertEquals("# Budget\n", maps.read(budget))
        assertTrue("reached the spare page: $onText", onText.isEmpty())
        assertEquals(MAP_TAKEN, turn.messages.filterIsInstance<ChatMessage.ToolResults>().single().results.single().text)
        session.stop(own)
    }

    @Test
    fun `a map a turn opens goes on in that turn, never in a newer one from where it was asked`() = runBlocking {
        val trip = maps.add("# Trip\n")
        val budget = maps.add("# Budget\n")
        val waiting = CompletableDeferred<Unit>()

        // Another Home conversation's turn runs meanwhile: the newest one on Home.
        val maker = ScriptedMaker()
            .hangs("Thinking", waiting)
            .calls(ScriptedMaker.call("c1", "open_map", """{"map":"$trip"}"""))
            .calls(ScriptedMaker.call("c2", "open_map", """{"map":"$budget"}"""))
            .answers("Both are open.")

        val session = session(maker = maker)
        val other = session.begin(null)
        session.send(other, "Wait", where = Where(TurnPlace(null, null, null)))
        withTimeout(10_000) { waiting.await() }

        // As the app's screen takes each opening: the conversation it goes on in is carried there.
        val shown = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

        val taking = scope.launch {
            app.toOpen.collect { opening ->
                session.state.value.goingOnIn(opening)?.let { conversation ->
                    session.carry(conversation, opening.mapId)
                    shown += conversation to opening.mapId
                }
            }
        }

        val asking = session.begin(null)
        session.send(asking, "Open the trip, then the budget", where = Where(TurnPlace(null, null, null)))
        ended(session, asking)
        taking.cancel()

        assertEquals(listOf(asking to trip, asking to budget), shown.toList())
        session.stop(other)
    }

    @Test
    fun `an opening that comes while the person presents isn't taken, and create_map doesn't ask for one then`() = runBlocking {
        val trip = maps.add("# Trip\n")
        var presenting = true

        val read = maps.read(trip)

        val screen = object : Screen(read) {
            override suspend fun busy() = presenting
        }

        mapTools.showing(trip, screen)
        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "create_map" }
        val outcome = tool.run(JsonObject(mapOf("title" to JsonPrimitive("Made"), "open" to JsonPrimitive(true))), context(trip))

        assertTrue(outcome.ok)
        assertTrue(outcome.text, outcome.text.contains("It wasn't opened"))
        assertNull(withTimeoutOrNull(300) { openings.openings.first() })

        // Asked before the presentation began, it isn't taken while it lasts.
        openings.open(AssistantOpening(trip))
        assertNull(withTimeoutOrNull(300) { app.toOpen.first() })
        presenting = false
        openings.open(AssistantOpening(trip))
        assertEquals(trip, withTimeout(2_000) { app.toOpen.first() }.mapId)
    }

    @Test
    fun `a file an attachment that was refused copied doesn't stay in the map`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Gate\n")
        var answer = MapToolAnswer(ok = false, text = "The map can't change now.", refused = "map")

        val read = maps.read(trip)

        val screen = object : Screen(read) {
            override suspend fun attach(id: String, file: MapFile) = answer
        }

        mapTools.showing(trip, screen)
        val own = Attachment("notes.txt", "text/plain", "Words".toByteArray())

        val withFile = object : ToolCallContext by context(trip) {
            override fun files(): List<AddedFile> = listOf(AddedFile("Document 1.txt", own))
        }

        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "attach_to_idea" }
        val input = JsonObject(mapOf("node_id" to JsonPrimitive("gate"), "file" to JsonPrimitive("Document 1.txt")))
        val media = File(maps.folder(trip), "media")

        assertFalse(tool.run(input, withFile).ok)
        assertTrue("left ${media.list()?.toList()}", media.listFiles().orEmpty().isEmpty())
        assertEquals("# Trip\n\n## Gate\n", maps.read(trip))

        // A page that may have taken it yet keeps its copy, for the tidying up once nothing points at it.
        answer = MapToolAnswer(ok = false, text = "The page didn't answer.")
        assertFalse(tool.run(input, withFile).ok)
        assertEquals(1, media.listFiles().orEmpty().size)
    }

    @Test
    fun `Stop before a link is made writes into neither map`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val turn = Job()
        val screen = Saving(maps.read(trip)) { turn.cancel() }
        mapTools.showing(trip, screen)
        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "link_to_map" }
        val input = JsonObject(mapOf("node_id" to JsonPrimitive("flights"), "to_map" to JsonPrimitive(budget)))

        val outcome = stoppedRun(tool, input, context(trip), turn)

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertEquals("# Budget\n", maps.read(budget))
        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
    }

    @Test
    fun `a link whose id went into the map it leads to is made, Stop or not`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val turn = Job()
        val screen = Screen(maps.read(trip))
        mapTools.showing(trip, screen)
        linking = { turn.cancel() }
        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "link_to_map" }
        val input = JsonObject(mapOf("node_id" to JsonPrimitive("flights"), "to_map" to JsonPrimitive(budget)))

        val outcome = stoppedRun(tool, input, context(trip), turn).getOrThrow()

        assertTrue(outcome.text, outcome.ok)
        assertEquals(listOf("link"), screen.runs.toList())
        val orbitId = MapOrbitId.read(maps.read(budget))
        assertTrue(orbitId != null)
        // Both maps' changes are the turn's, for its Undo.
        assertEquals(setOf(trip, budget), outcome.changes.map { it.mapId }.toSet())
    }

    @Test
    fun `a link from a map another conversation works on fails before anything is asked or written`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val started = CompletableDeferred<Unit>()
        mapTools.showing(trip, Screen(maps.read(trip)))

        val maker = ScriptedMaker()
            .hangs("Thinking", started)
            .calls(ScriptedMaker.call("c1", "link_to_map", """{"map":"$trip","node_id":"flights","to_map":"$budget"}"""))
            .answers("It's busy.")

        val session = session(maker = maker)
        val own = session.begin(trip)
        session.send(own, "What's in it?", where = Where(TurnPlace(trip, null, null), "Trip"))
        withTimeout(10_000) { started.await() }

        val home = session.begin(null)
        session.send(home, "Link the flights to the budget", where = Where(TurnPlace(null, null, null)))
        // Ended without an answer: never asked.
        val turn = ended(session, home)

        assertEquals(StepFailure.MapLocked, turn.steps.single().step.failure)
        assertEquals("# Budget\n", maps.read(budget))
        assertTrue(turn.changes.isEmpty())
        session.stop(own)
    }

    @Test
    fun `a link to a map another conversation works on fails before the person is asked about the other map`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val started = CompletableDeferred<Unit>()
        val screen = Screen(maps.read(trip))
        mapTools.showing(trip, screen)

        val maker = ScriptedMaker()
            .hangs("Thinking", started)
            .calls(ScriptedMaker.call("c1", "link_to_map", """{"map":"$trip","node_id":"flights","to_map":"$budget"}"""))
            .answers("It's busy.")

        val session = session(maker = maker)
        val own = session.begin(budget)
        session.send(own, "What's in it?", where = Where(TurnPlace(budget, null, null), "Budget"))
        withTimeout(10_000) { started.await() }

        // Trip isn't approved yet: the person would be asked about it first.
        val home = session.begin(null)
        session.send(home, "Link the flights to the budget", where = Where(TurnPlace(null, null, null)))
        val turn = ended(session, home)

        assertEquals(StepFailure.MapLocked, turn.steps.single().step.failure)
        assertEquals("# Budget\n", maps.read(budget))
        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
        session.stop(own)
    }

    @Test
    fun `a link to a map another conversation took meanwhile writes into neither`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()

        val screen = Saving(maps.read(trip)) {
            saving.complete(Unit)
            release.await()
        }

        mapTools.showing(trip, screen)

        val maker = ScriptedMaker()
            .calls(ScriptedMaker.call("c1", "link_to_map", """{"node_id":"flights","to_map":"$budget"}"""))
            .hangs("Thinking", started)
            .answers("It's busy.")

        // Asked about the budget, then saving what's typed on the trip as the budget's own turn starts.
        val session = session(maker = maker)
        val linking = session.begin(trip)
        session.send(linking, "Link the flights to the budget", where = Where(TurnPlace(trip, null, null), "Trip"))
        until("asked about the budget") { session.state.value.running[linking]?.question != null }
        session.answer(linking, true)
        withTimeout(10_000) { saving.await() }
        val own = session.begin(budget)
        assertTrue(session.send(own, "What's in it?", where = Where(TurnPlace(budget, null, null), "Budget")))
        withTimeout(10_000) { started.await() }
        release.complete(Unit)
        val turn = ended(session, linking)

        assertEquals(StepFailure.MapLocked, turn.steps.single().step.failure)
        assertEquals("# Budget\n", maps.read(budget))
        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
        session.stop(own)
    }

    @Test
    fun `of two turns that may change a map, the first to start changing it is the only one that does`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()

        val screen = Saving(maps.read(trip)) {
            saving.complete(Unit)
            release.await()
        }

        mapTools.showing(trip, screen)

        val maker = ScriptedMaker()
            .calls(ScriptedMaker.call("c1", "add_nodes", """{"map":"$trip","parent_id":"flights","outline":"- Seats"}"""))
            .calls(ScriptedMaker.call("c2", "add_nodes", """{"map":"$trip","parent_id":"flights","outline":"- Meals"}"""))
            .hangs("Thinking", started)
            .answers("It's busy.")

        // Both Home conversations may change the trip: the first stops saving what's typed there as the second changes it.
        val session = session(maker = maker)
        val first = session.begin(null)
        session.send(first, "Add seats", where = Where(TurnPlace(null, null, null)))
        until("asked about the trip") { session.state.value.running[first]?.question != null }
        session.answer(first, true)
        withTimeout(10_000) { saving.await() }
        val second = session.begin(null)
        session.send(second, "Add meals", where = Where(TurnPlace(null, null, null)))
        until("asked about the trip") { session.state.value.running[second]?.question != null }
        session.answer(second, true)
        withTimeout(10_000) { started.await() }
        release.complete(Unit)
        val turn = ended(session, first)

        assertEquals(StepFailure.MapLocked, turn.steps.single().step.failure)
        assertEquals(listOf("add_nodes"), screen.runs.toList())
        assertTrue(turn.changes.isEmpty())
        session.stop(second)
    }

    @Test
    fun `Stop before a branch is made a map of its own makes none`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n\n### Outbound\n")
        val turn = Job()
        val before = maps.maps.value.orEmpty().size

        val read = maps.read(trip)

        val screen = object : Saving(read, { turn.cancel() }) {
            override suspend fun split(id: String, private: Boolean): ScreenSplit {
                runs += "split"
                return ScreenSplit.NotMade("Not here.")
            }
        }

        mapTools.showing(trip, screen)
        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "make_map_of_its_own" }

        val outcome = stoppedRun(tool, JsonObject(mapOf("node_id" to JsonPrimitive("flights"))), context(trip), turn)

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
        assertEquals(before, maps.maps.value.orEmpty().size)
    }

    @Test
    fun `Stop before a file goes on an idea leaves no copy of it`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Gate\n")
        val turn = Job()

        val read = maps.read(trip)

        val screen = object : Saving(read, { turn.cancel() }) {
            override suspend fun attach(id: String, file: MapFile): MapToolAnswer {
                runs += "attach"
                return MapToolAnswer(ok = true, text = "Attached.", changed = true)
            }
        }

        mapTools.showing(trip, screen)
        val own = Attachment("notes.txt", "text/plain", "Words".toByteArray())

        val withFile = object : ToolCallContext by context(trip) {
            override fun files(): List<AddedFile> = listOf(AddedFile("Document 1.txt", own))
        }

        val tool = app.tools(TurnPlace(trip, null, null), everything).single { it.definition.name == "attach_to_idea" }
        val input = JsonObject(mapOf("node_id" to JsonPrimitive("gate"), "file" to JsonPrimitive("Document 1.txt")))

        val outcome = stoppedRun(tool, input, withFile, turn)

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertTrue("reached the page: ${screen.runs}", screen.runs.isEmpty())
        assertTrue(File(maps.folder(trip), "media").listFiles().orEmpty().isEmpty())
    }
}
