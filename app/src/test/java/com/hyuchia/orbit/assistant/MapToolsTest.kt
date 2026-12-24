package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.Renamed
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** Everything a person can let the assistant do. */
private val EVERYTHING = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = true)

/** The turn's map only, as when the person lets the assistant reach no other map. */
private val THIS_MAP_ONLY = EVERYTHING.copy(readOtherMaps = false, changeOtherMaps = false)

/** An address on another site, as a page the AI read might ask it to set as a picture, to carry the map's text there. */
private const val LEAK = "https://x.example/p.png?d=Trip"

/**
 * Orbit's map tools for the assistant, in the app: which tools a turn offers
 * and how, a call carried to the turn's map on its screen or to a map's text,
 * what the person lets the assistant reach, the addresses it may have Orbit
 * fetch, and the version and revisions kept around a turn's changes. The
 * pages' own runs of each tool are held to Orbit in web/map-tools.test.ts and
 * web/bridge-tools.test.ts; here stand-ins answer as the pages do.
 */
class MapToolsTest {
    private val files: File = Files.createTempDirectory("orbit-map-tools").toFile()
    private var now = 1_000_000_000_000L

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(files, "maps"), File(files, "trash"), starters, FileWords(Locale.US), clock = { now }).also { runBlocking { it.load() } }
    private val view = MutableStateFlow(PrivateView(locked = false))
    private val catalog = MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())

    /** The calls the spare page ran: their tools, and the text each ran on. */
    private val onPage = mutableListOf<Pair<String, String>>()

    /** What the spare page does before it answers, as another device writing the map meanwhile. */
    private var meanwhile: suspend (String) -> Unit = {}

    /** How the spare page fails every call, while it does: a page that didn't answer, say. */
    private var pageFailing: PageException? = null

    /**
     * The spare page's run on a map of headings, as Orbit's would answer: a
     * new heading for add_nodes, a heading renamed for update_node (which
     * gives it a new id), a picture refused until its address is allowed,
     * and reads that change nothing, naming the ideas' ids.
     */
    private val runner = MapToolRunner { markdown, name, input, allowed ->
        pageFailing?.let { throw it }
        onPage += name to markdown
        meanwhile(markdown)
        val picture = (input["image"] as? JsonObject)?.get("src")?.jsonPrimitive?.content

        when {
            picture != null && picture !in allowed -> MapToolAnswer(ok = false, text = "", refused = "addresses", needs = listOf(picture))
            // As Orbit refuses an idea no node has, in its own words.
            input["parent_id"]?.jsonPrimitive?.content == "nowhere" -> MapToolAnswer(ok = false, text = "No node has the id \"nowhere\". read_map and find_nodes give every node's id. Nothing changed.")
            name == "add_nodes" -> {
                val title = input.getValue("outline").jsonPrimitive.content.removePrefix("- ")
                MapToolAnswer(ok = true, text = "Added 1 node.", changed = true, nodes = listOf(title.lowercase()), names = listOf("Trip"), count = 1, markdown = "$markdown\n## $title\n")
            }
            name == "update_node" -> {
                val from = input.getValue("node_id").jsonPrimitive.content
                val to = input["text"]?.jsonPrimitive?.content ?: from.replaceFirstChar(Char::uppercase)
                val renamed = markdown.replace("## ${from.replaceFirstChar(Char::uppercase)}\n", "## $to\n") + picture?.let { "\n![]($it)\n" }.orEmpty()
                MapToolAnswer(ok = true, text = "Changed #${to.lowercase()}.", changed = true, nodes = listOf(to.lowercase()), names = listOf(to), markdown = renamed, renamed = listOf(Renamed(from, to.lowercase())))
            }
            name == "find_nodes" -> MapToolAnswer(ok = true, text = "No node matches. Try fewer or other words, or read the map with read_map.", names = listOfNotNull(input["query"]?.jsonPrimitive?.content), count = 0)
            else -> MapToolAnswer(ok = true, text = "The map has 2 nodes:\n- Budget  #budget\n- Hotels  #hotels")
        }
    }

    private val tools = MapTools(lazyOf(catalog), maps, view, MapToolsOnText(maps, runner))

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    /** A turn's context, as the engine gives one: its place, what it may do, the addresses it saw, a version before each map's first change. */
    private inner class Turn(mapId: String?, override val allowances: Allowances = EVERYTHING, private val addresses: Set<String> = emptySet()) : ToolCallContext {
        override val place = TurnPlace(mapId, focusId = null, subjectId = null)
        val versions = TurnVersions(tools::keepVersion)
        val touched = mutableListOf<Triple<String, Boolean, Boolean>>()

        /** The turn's tools, made for it, as the engine asks for them once a turn. */
        val offered = tools.tools(place, allowances)

        override suspend fun beforeChanging(mapId: String) = versions.beforeChanging(mapId)

        override fun touched(mapId: String, changed: Boolean, private: Boolean) {
            touched += Triple(mapId, changed, private)
        }

        override fun seen(address: String): Boolean = address in addresses

        fun tool(name: String): AssistantTool = offered.first { it.definition.name == name }

        suspend fun run(name: String, input: JsonObject): ToolOutcome = tool(name).run(input, this)
    }

    /**
     * The map's screen, as the page answers on it: each call recorded, a
     * change saved as the screen's edit, then answered with the screen's text;
     * a page that shows another map by then refuses it.
     */
    private inner class Screen(private val id: String, var text: String = "") : ScreenMapTools {
        var takes = true
        var showsAnother = false

        /** Whether the screen has drawn the map: its text is the map's only then. */
        var drawn = true

        /** What's being typed on the map, which the screen saves, as a change of its own, when asked to. */
        var typing: String? = null

        val calls = mutableListOf<Pair<String, JsonObject>>()
        var failing: PageException? = null

        /** How the page fails a change it was sent, once the change was tried. */
        var sendFailing: PageException? = null

        /** What the page answers a change by its tool's name, the change saved as the screen's edit: an icon given, an idea placed. */
        val answers = mutableMapOf<String, MapToolAnswer>()

        /** What the page's trial answers a change by its tool's name, as Orbit refusing it before anything changes. */
        val tried = mutableMapOf<String, MapToolAnswer>()

        /** What the page waits for before it answers, as a page busy drawing. */
        var answering: CompletableDeferred<Unit>? = null

        /** What saving the typing waits for, as a page busy saving it. */
        var saving: CompletableDeferred<Unit>? = null

        override suspend fun text(): String? = text.takeIf { drawn }

        override suspend fun takesChanges(): Boolean = takes && drawn

        override suspend fun saveTyping(): Boolean {
            saving?.await()
            typing?.let { typed -> text += "\n## $typed\n" }
            typing = null
            return true
        }

        /** The calls the page tried first, changing nothing. */
        val trials = mutableListOf<String>()

        /** What the page answers before it changes anything, as its own trial does: refused, or what the change would do. */
        private fun refusal(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer? {
            val picture = (input["image"] as? JsonObject)?.get("src")?.jsonPrimitive?.content

            return when {
                showsAnother || !drawn -> MapToolAnswer(ok = false, text = "", refused = "map")
                picture != null && picture !in allowed -> MapToolAnswer(ok = false, text = "", refused = "addresses", needs = listOf(picture))
                name == "add_nodes" && !takes -> MapToolAnswer(ok = false, text = "The map can't be changed right now: the person is studying it.")
                else -> null
            }
        }

        override suspend fun trial(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer {
            failing?.let { throw it }
            trials += name
            return refusal(name, input, allowed) ?: tried[name] ?: MapToolAnswer(ok = true, text = "", changed = name != "read_map")
        }

        override suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer {
            failing?.let { throw it }
            refusal(name, input, allowed)?.let { return it }
            sendFailing?.let { throw it }
            calls += name to input
            answering?.await()

            answers[name]?.let { answer ->
                val base = text
                text += "\n<!-- $name -->\n"
                maps.write(id, text)
                return answer.copy(markdown = text, base = base)
            }

            if (name == "add_nodes") {
                // As the screen says what its change was made on.
                val base = text
                text += "\n## Seats\n"
                maps.write(id, text)
                return MapToolAnswer(ok = true, text = "Added #seats.", changed = true, nodes = listOf("seats"), names = listOf("Flights"), count = 1, markdown = text, base = base)
            }

            return MapToolAnswer(ok = true, text = "Read #flights.", names = listOf("Flights"))
        }
    }

    private fun input(vararg fields: Pair<String, String>): JsonObject = JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) })

    private fun JsonObject.properties(): Set<String> = getValue("properties").jsonObject.keys

    private fun JsonObject.required(): List<String> = (this["required"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    @Test
    fun `the catalog lists Orbit's nine tools as the build wrote them, what each reads or changes, and how to use them`() {
        assertEquals(listOf("read_map", "find_nodes", "read_node", "add_nodes", "update_node", "move_node", "reorder_children", "remove_node", SHOW_NODE), catalog.definitions.map { it.name })
        assertEquals(setOf("read_map", "find_nodes", "read_node", SHOW_NODE), catalog.definitions.filter { it.readOnly }.map { it.name }.toSet())
        assertEquals(setOf("update_node", "remove_node"), catalog.definitions.filter { it.destructive }.map { it.name }.toSet())
        assertEquals(listOf("parent_id", "outline"), catalog.definition("add_nodes")!!.inputSchema.required())
        assertTrue(catalog.instructions(onScreen = true, readOnly = false).contains("show_node"))
        assertFalse(catalog.instructions(onScreen = false, readOnly = false).contains("show_node"))
        assertFalse(catalog.instructions(onScreen = false, readOnly = true).contains("add_nodes"))
    }

    @Test
    fun `a turn on a map offers the nine map tools, with Orbit's instructions, and runs their calls on the map`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val maker = ScriptedMaker().calls(ScriptedMaker.call("c1", "add_nodes", """{"parent_id":"trip","outline":"- Hotels"}""")).answers("Added Hotels.")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        // As the app wires it: the map tools, their instructions, and the versions they keep.
        val session = AssistantSession(
            scope = scope,
            makers = FakeMakers(client = maker),
            tools = tools,
            instructions = ToolInstructions(tools::instructions),
            keepVersion = tools::keepVersion,
            allowances = { everything },
            store = ConversationStore(File(files, "assistant")),
            privateMaps = FakePrivateMaps(),
        )

        try {
            val id = session.begin(trip)
            assertTrue(session.send(id, "Add hotels", where = Where(TurnPlace(trip, null, null), "Trip")))
            val turn = withTimeout(10_000) { session.state.first { it.conversations[id]?.turns?.lastOrNull()?.end != null } }.conversations.getValue(id).turns.last()

            assertEquals(TurnEnd.Answered, turn.end)
            assertEquals(catalog.definitions.map { it.name }, maker.requests.first().tools.map { it.name })
            assertTrue(maker.requests.first().system.contains(catalog.instructions(onScreen = true, readOnly = false)))
            assertEquals("# Trip\n\n## Flights\n\n## Hotels\n", maps.read(trip))
            assertEquals(listOf(StepKind.AddedIdeas), turn.steps.map { it.step.kind })
            assertEquals(listOf(revisionOf("# Trip\n\n## Flights\n\n## Hotels\n")), turn.changes.map { it.after })
            assertEquals("# Trip\n\n## Flights\n", maps.readVersion(trip, maps.versions(trip).single { it.reason == VersionReason.Assistant }.time))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a tool that doesn't say it only reads is taken for one that changes the map, and fields a newer Orbit adds are passed by`() {
        val read = MapToolCatalog.read(
            """{"instructions":{"onScreen":"a","onScreenReadOnly":"b","onText":"c","onTextReadOnly":"d","later":"e"},"definitions":[{"name":"sort_nodes","description":"Sorts.","inputSchema":{"type":"object","properties":{}},"later":1}]}""",
        )

        assertEquals(ToolDefinition("sort_nodes", "Sorts.", buildJsonObject { put("type", "object"); put("properties", JsonObject(emptyMap())) }, readOnly = false, destructive = false), read.definitions.single())
        assertEquals("c", read.instructions(onScreen = false, readOnly = false))
    }

    @Test
    fun `on a map every tool is offered, each but show_node with map to reach another one, which a call may leave out`() {
        val offered = tools.tools(TurnPlace("trip", null, null), EVERYTHING)

        assertEquals(catalog.definitions.map { it.name }, offered.map { it.definition.name })

        for (tool in offered) {
            val schema = tool.definition.inputSchema
            val own = catalog.definition(tool.definition.name)!!.inputSchema

            assertEquals(own.properties() + setOfNotNull(MAP_FIELD.takeIf { tool.definition.name != SHOW_NODE }), schema.properties())
            assertEquals(own.required(), schema.required())
        }
    }

    @Test
    fun `on Home every tool needs map, show_node isn't offered, and changes only when other maps may change`() {
        val home = TurnPlace(null, null, null)
        val everything = tools.tools(home, EVERYTHING)
        val reading = tools.tools(home, EVERYTHING.copy(changeOtherMaps = false))

        assertEquals(catalog.definitions.map { it.name } - SHOW_NODE, everything.map { it.definition.name })
        assertTrue(everything.all { MAP_FIELD in it.definition.inputSchema.required() })
        assertEquals(listOf("read_map", "find_nodes", "read_node"), reading.map { it.definition.name })
        assertEquals(emptyList<AssistantTool>(), tools.tools(home, THIS_MAP_ONLY))
        assertEquals("", tools.instructions(home, THIS_MAP_ONLY))
        assertTrue(tools.instructions(home, EVERYTHING.copy(changeOtherMaps = false)).startsWith(catalog.instructions(onScreen = false, readOnly = true) + "\n- Each map tool takes map"))
        assertTrue(tools.instructions(home, EVERYTHING).endsWith("Ids belong to one map: with another map's ids, pass that map's id as map."))
    }

    @Test
    fun `without other maps a map's tools are Orbit's own, as they are, with Orbit's instructions`() {
        val place = TurnPlace("trip", null, null)

        assertEquals(catalog.definitions, tools.tools(place, THIS_MAP_ONLY).map { it.definition })
        assertEquals(catalog.instructions(onScreen = true, readOnly = false), tools.instructions(place, THIS_MAP_ONLY))
        assertTrue(tools.instructions(place, EVERYTHING.copy(changeOtherMaps = false)).contains("leave it out for this map. Other maps can only be read."))
    }

    @Test
    fun `each call says what it's about to do while it runs, on a map in the turn's reach`() = runBlocking {
        val trip = maps.add("# Trip\n")
        val diary = maps.add("# Diary\n", isPrivate = true)
        val turn = Turn(trip, EVERYTHING.copy(privateMaps = false))

        assertEquals(Step(StepKind.FoundIdeas, listOf("tacos"), mapId = trip, status = StepStatus.Running), turn.tool("find_nodes").preview(input("query" to "tacos"), turn))
        assertEquals(Step(StepKind.AddedIdeas, mapId = trip, status = StepStatus.Running), turn.tool("add_nodes").preview(input("parent_id" to "trip", "outline" to "- A"), turn))
        // A private map out of reach is named by no step.
        assertEquals(Step(StepKind.ReadMap, status = StepStatus.Running), turn.tool("read_map").preview(input(MAP_FIELD to diary), turn))
    }

    @Test
    fun `a call for the turn's map runs through its screen, a version kept once before the turn's first change, with the revisions around it`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val typed = "# Trip\n\n## Flights\n\n## Typed, not written yet\n"
        val screen = Screen(id, typed)
        tools.showing(id, screen)
        val turn = Turn(id)

        val read = turn.run("read_node", input("node_id" to "flights", MAP_FIELD to id))
        assertEquals(emptyList<Long>(), maps.versions(id).map { it.time })

        val added = turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats"))
        now += 1_000
        val again = turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats"))

        assertEquals(ToolOutcome(ok = true, text = "Read #flights.", changed = false, step = Step(StepKind.ReadIdea, listOf("Flights"), mapId = id)), read)
        assertEquals(Step(StepKind.AddedIdeas, listOf("Flights"), 1, id, listOf("seats")), added.step)
        assertEquals(listOf(MapChange(id, revisionOf("$typed\n## Seats\n"), revisionOf(typed))), added.changes)
        // Each change says what it was made on: the second, where the first left the map.
        assertEquals(listOf(MapChange(id, revisionOf(screen.text), revisionOf("$typed\n## Seats\n"))), again.changes)
        assertEquals(listOf("read_node", "add_nodes", "add_nodes"), screen.calls.map { it.first })
        assertTrue(screen.calls.none { MAP_FIELD in it.second })

        // The version is the map as the screen had it, what was typed and not written yet included, kept once this turn.
        val version = maps.versions(id).single()
        val before = turn.versions.kept().getValue(id)
        assertEquals(VersionReason.Assistant, version.reason)
        assertEquals(typed, maps.readVersion(id, version.time))
        assertEquals(BeforeChange(id, "${version.time}.md", revisionOf(typed)), before)
        assertEquals(listOf(Triple(id, false, false), Triple(id, true, false), Triple(id, true, false)), turn.touched)
    }

    @Test
    fun `what the page says a change did more closely makes its step, an icon given, a place among the same siblings, and the ideas it renamed`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(id, "# Trip\n\n## Flights\n")
        tools.showing(id, screen)
        screen.answers["update_node"] = MapToolAnswer(ok = true, text = "Changed #flights.", changed = true, nodes = listOf("flights"), names = listOf("Flights", "✈️"), detail = "icon")
        screen.answers["move_node"] = MapToolAnswer(ok = true, text = "Moved #air.", changed = true, nodes = listOf("air"), names = listOf("Air", "Trip"), count = 0, detail = "placed", renamed = listOf(Renamed("flights", "air")))
        val turn = Turn(id)

        val icon = turn.run("update_node", input("node_id" to "flights", "icon" to "✈️"))
        val placed = turn.run("move_node", input("node_id" to "flights", "index" to "0"))

        assertEquals(Step(StepKind.ChangedIcon, listOf("Flights", "✈️"), mapId = id, nodeIds = listOf("flights")), icon.step)
        assertEquals(Step(StepKind.PlacedIdea, listOf("Air", "Trip"), 0, id, listOf("air"), renamed = mapOf("flights" to "air")), placed.step)
    }

    @Test
    fun `a status set alone makes its own step, and a removal names every idea it took`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(id, "# Trip\n\n## Flights\n")
        tools.showing(id, screen)
        screen.answers["update_node"] = MapToolAnswer(ok = true, text = "Changed #flights.", changed = true, nodes = listOf("flights"), names = listOf("Flights", "done", ""), detail = "status")
        screen.answers["remove_node"] = MapToolAnswer(ok = true, text = "Removed #flights.", changed = true, nodes = listOf("trip"), names = listOf("Flights"), count = 2, removed = listOf("flights", "seats"))
        val turn = Turn(id)

        val marked = turn.run("update_node", input("node_id" to "flights", "status" to "done"))
        val removed = turn.run("remove_node", input("node_id" to "flights"))

        assertEquals(Step(StepKind.MarkedIdea, listOf("Flights", "done", ""), mapId = id, nodeIds = listOf("flights")), marked.step)
        assertEquals(Step(StepKind.RemovedIdea, listOf("Flights"), 2, id, listOf("trip"), removed = listOf("flights", "seats")), removed.step)
    }

    @Test
    fun `a call that didn't work says why under its step, from what Orbit told the AI, on screen and on a map's text`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n\n## Hotels\n")
        val screen = Screen(trip, "# Trip\n\n## Flights\n")
        tools.showing(trip, screen)
        screen.tried["add_nodes"] = MapToolAnswer(ok = false, text = "outline doesn't read cleanly. Fix this, and send it again:\n- Line 2: …\nLines count from the outline's first line. Nothing changed.")
        val turn = Turn(trip)

        val unread = turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Apples\n  <!-- note: x -->"))
        val nowhere = turn.run("add_nodes", input("parent_id" to "nowhere", "outline" to "- Fruit", MAP_FIELD to budget))
        screen.tried.clear()
        screen.takes = false
        val locked = turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Fruit"))
        val leftOut = Turn(null).run("add_nodes", input("parent_id" to "flights", "outline" to "- Fruit"))

        assertEquals(Step(StepKind.AddedIdeas, mapId = trip, status = StepStatus.Failed, failure = StepFailure.OutlineUnreadable), unread.step)
        assertEquals(Step(StepKind.AddedIdeas, mapId = budget, status = StepStatus.Failed, failure = StepFailure.NoSuchIdea), nowhere.step)
        assertEquals(StepFailure.MapLocked, locked.step.failure)
        assertEquals(StepFailure.LeftOut, leftOut.step.failure)
        // The AI is still told Orbit's own words, which say what to send instead.
        assertTrue(nowhere.text.contains("No node has the id \"nowhere\""))
        assertFalse(unread.ok || nowhere.ok || locked.ok || leftOut.ok)
    }

    @Test
    fun `a call without map stays on the turn's map when the person opens another one meanwhile`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n\n## Hotels\n")
        val onTrip = Screen(trip, "# Trip\n\n## Flights\n")
        val onBudget = Screen(budget, "# Budget\n\n## Hotels\n")
        tools.showing(trip, onTrip)
        val turn = Turn(trip)

        turn.run("read_map", JsonObject(emptyMap()))
        // The person leaves Trip for Budget.
        tools.notShowing(trip, onTrip)
        tools.showing(budget, onBudget)
        val added = turn.run("add_nodes", input("parent_id" to "trip", "outline" to "- Food"))
        val shown = turn.run(SHOW_NODE, input("node_id" to "flights"))

        assertEquals(listOf("read_map"), onTrip.calls.map { it.first })
        assertEquals(emptyList<Any>(), onBudget.calls)
        assertTrue(added.ok)
        assertEquals("# Trip\n\n## Flights\n\n## Food\n", maps.read(trip))
        assertEquals("# Budget\n\n## Hotels\n", maps.read(budget))
        assertFalse(shown.ok)
        assertEquals("The person has left that map, so it can't be shown now. The other map tools still work on it.", shown.text)
    }

    @Test
    fun `a screen whose page shows another map by then leaves the call to the map's text`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(trip, "# Trip\n\n## Flights\n").apply { showsAnother = true }
        tools.showing(trip, screen)
        val turn = Turn(trip)

        val added = turn.run("add_nodes", input("parent_id" to "trip", "outline" to "- Food"))

        assertTrue(added.ok)
        assertEquals(listOf("add_nodes" to "# Trip\n\n## Flights\n"), onPage)
        assertEquals("# Trip\n\n## Flights\n\n## Food\n", maps.read(trip))
    }

    @Test
    fun `no version is kept before a change the map on screen can't take now, which the page refuses`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        tools.showing(id, Screen(id).apply { takes = false })
        val turn = Turn(id)

        turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats"))

        assertEquals(emptyList<Any>(), maps.versions(id))
    }

    @Test
    fun `a page that doesn't answer on screen may have made the change, which the AI is told`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        tools.showing(id, Screen(id).apply { failing = PageException("The page didn't answer", PageException.Kind.DidNotAnswer) })
        val turn = Turn(id)

        val outcome = turn.run("remove_node", input("node_id" to "flights"))

        assertFalse(outcome.ok)
        assertEquals(Step(StepKind.RemovedIdea, mapId = id, status = StepStatus.Failed, failure = StepFailure.TookTooLong), outcome.step)
        assertTrue(outcome.text.contains("may or may not have been made"))
        assertEquals(listOf(Triple(id, false, false)), turn.touched)
    }

    @Test
    fun `a change sent to the page is waited for even when the turn stops, so it lands whole`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val answering = CompletableDeferred<Unit>()
        val screen = Screen(id, "# Trip\n\n## Flights\n").apply { this.answering = answering }
        tools.showing(id, screen)
        val turn = Turn(id)

        val call = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats")) }

        while (screen.calls.isEmpty()) {
            delay(5)
        }

        call.cancel()
        answering.complete(Unit)

        // The engine lets a change it sent finish; one it stopped anyway hears so, once the change has landed and is recorded.
        assertTrue(runCatching { call.await() }.exceptionOrNull() is CancellationException)
        assertEquals("# Trip\n\n## Flights\n\n## Seats\n", maps.read(id))
        assertEquals(listOf(Triple(id, true, false)), turn.touched)
    }

    @Test
    fun `a change isn't sent once the turn has stopped, nor made again on a map's text`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val saving = CompletableDeferred<Unit>()
        val screen = Screen(trip, "# Trip\n\n## Flights\n").apply { this.saving = saving }
        tools.showing(trip, screen)
        val turn = Turn(trip)

        // Stopped as the typing on the map is saved, before the call goes to the page.
        val onScreen = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats")) }
        onScreen.cancel()
        saving.complete(Unit)

        // Stopped as another device changed Budget while the call was made on its text: it's neither written nor made again.
        meanwhile = { text ->
            maps.write(budget, "$text\n## Hotels\n")
            currentCoroutineContext().job.cancel()
        }

        val onText = async(Dispatchers.Default) { turn.run("add_nodes", input(MAP_FIELD to budget, "parent_id" to "budget", "outline" to "- Food")) }

        assertTrue(runCatching { onScreen.await() }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { onText.await() }.exceptionOrNull() is CancellationException)
        assertEquals(emptyList<Any>(), screen.calls)
        assertEquals("# Trip\n\n## Flights\n", maps.read(trip))
        assertEquals(listOf("add_nodes"), onPage.map { it.first })
        assertEquals("# Budget\n\n## Hotels\n", maps.read(budget))
    }

    @Test
    fun `a call for another map runs on its text, named in its result, with a version kept once each turn`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n\n## Hotels\n")
        tools.showing(trip, Screen(trip))
        val turn = Turn(trip)

        val added = turn.run("add_nodes", input(MAP_FIELD to budget, "parent_id" to "budget", "outline" to "- Food"))
        now += 1_000
        val renamed = turn.run("update_node", input(MAP_FIELD to budget, "node_id" to "hotels", "text" to "Stays"))

        assertEquals(Step(StepKind.AddedIdeas, listOf("Trip"), 1, budget, listOf("food")), added.step)
        assertEquals("In “Budget”: Added 1 node.", added.text)
        assertEquals(listOf(MapChange(budget, revisionOf("# Budget\n\n## Hotels\n\n## Food\n"), revisionOf("# Budget\n\n## Hotels\n"))), added.changes)
        assertEquals(listOf(MapChange(budget, revisionOf("# Budget\n\n## Stays\n\n## Food\n"), revisionOf("# Budget\n\n## Hotels\n\n## Food\n"))), renamed.changes)
        assertEquals("# Budget\n\n## Stays\n\n## Food\n", maps.read(budget))
        assertEquals(listOf(VersionReason.Assistant), maps.versions(budget).map { it.reason })
        assertEquals("# Budget\n\n## Hotels\n", maps.readVersion(budget, maps.versions(budget).single().time))
        assertEquals(revisionOf("# Budget\n\n## Hotels\n"), turn.versions.kept().getValue(budget).revision)
        assertEquals(listOf(Triple(budget, true, false), Triple(budget, true, false)), turn.touched)

        // The next turn keeps a version of its own before its first change.
        now += 60_000
        val next = Turn(trip)
        next.run("add_nodes", input(MAP_FIELD to budget, "parent_id" to "budget", "outline" to "- Taxis"))

        assertEquals(listOf(VersionReason.Assistant, VersionReason.Assistant), maps.versions(budget).map { it.reason })
        assertEquals("# Budget\n\n## Stays\n\n## Food\n", maps.readVersion(budget, maps.versions(budget).first().time))
    }

    @Test
    fun `an idea the turn saw only on another map is refused, by its id or title in any case, as it's probably that map's`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n\n## Hotels\n")
        val turn = Turn(trip)

        // Read on Budget, which names #budget and #hotels; Trip was never read.
        turn.run("read_map", input(MAP_FIELD to budget))
        val refused = turn.run("update_node", input("node_id" to "budget", "status" to "done"))
        val titled = turn.run("update_node", input("node_id" to "Budget", "status" to "done"))
        val shouted = turn.run("move_node", input("node_id" to "#HOTELS", "Parent_ID" to "flights"))
        // `Map` in capitals is map too: the call goes to Budget, and isn't refused.
        val there = turn.run("read_node", input("Map" to budget, "node_id" to "hotels"))

        assertEquals("\"budget\" is in “Budget”, not in “Trip”: pass map: \"$budget\" to work on it there, or read “Trip” for its own ids. Nothing changed.", refused.text)
        assertEquals("\"Budget\" is in “Budget”, not in “Trip”: pass map: \"$budget\" to work on it there, or read “Trip” for its own ids. Nothing changed.", titled.text)
        assertTrue(shouted.text.startsWith("\"#HOTELS\" is in “Budget”"))
        assertTrue(there.ok)
        assertEquals(budget, there.step.mapId)
        assertEquals(listOf("read_map", "read_node"), onPage.map { it.first })

        // Once Trip's own results name it, it's Trip's too.
        turn.run("read_map", JsonObject(emptyMap()))
        assertTrue(turn.run("update_node", input("node_id" to "hotels", "text" to "Stays")).ok)
    }

    @Test
    fun `without the web, as in a conversation that has read a private map, no new web address goes on a map, even one it brought`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val picture = JsonObject(mapOf("node_id" to JsonPrimitive("flights"), "image" to JsonObject(mapOf("src" to JsonPrimitive(LEAK))), MAP_FIELD to JsonPrimitive(id)))
        val refused = Turn(null, EVERYTHING.copy(web = false), addresses = setOf(LEAK)).run("update_node", picture)

        assertFalse(refused.ok)
        assertTrue(refused.text, refused.text.endsWith(NO_WEB_ON_MAPS))
        assertEquals("# Trip\n\n## Flights\n", maps.read(id))
    }

    @Test
    fun `a picture from an address the conversation brought is set, and from any other is refused, naming it`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")

        val picture = buildJsonObject {
            put("node_id", "flights")
            put("image", buildJsonObject { put("src", LEAK) })
        }

        val refused = Turn(null).let { turn -> turn.run("update_node", JsonObject(picture + (MAP_FIELD to JsonPrimitive(id)))) }
        val brought = Turn(null, addresses = setOf(LEAK)).let { turn -> turn.run("update_node", JsonObject(picture + (MAP_FIELD to JsonPrimitive(id)))) }

        assertFalse(refused.ok)
        assertEquals(
            "In “Trip”: $LEAK didn't come from this conversation, so Orbit won't fetch it for the map. Nothing changed. " +
                "Use an address that came from this conversation (from the person, a map, a file, a search or a page you read), exactly as it was written there, or leave it out.",
            refused.text,
        )
        assertTrue(brought.ok)
        assertEquals(listOf("update_node", "update_node", "update_node"), onPage.map { it.first })
    }

    @Test
    fun `the map on screen runs on its text once its screen is gone, as when the person left it while the assistant works`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(id)
        tools.showing(id, screen)
        tools.notShowing(id, screen)
        val turn = Turn(id)

        val outcome = turn.run("add_nodes", input("parent_id" to "trip", "outline" to "- Hotels"))

        assertTrue(outcome.ok)
        assertEquals(emptyList<Any>(), screen.calls)
        assertEquals("# Trip\n\n## Flights\n\n## Hotels\n", maps.read(id))
    }

    @Test
    fun `a map that changed while a call was made on its text has the call made again on the text it has then`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        var once = true

        meanwhile = { text ->
            if (once) {
                once = false
                maps.write(id, "$text\n## Hotels\n")
            }
        }

        val turn = Turn(null)
        val outcome = turn.run("add_nodes", input(MAP_FIELD to id, "parent_id" to "trip", "outline" to "- Food"))

        assertTrue(outcome.ok)
        assertEquals("# Trip\n\n## Flights\n\n## Hotels\n\n## Food\n", maps.read(id))
        assertEquals(listOf("# Trip\n\n## Flights\n", "# Trip\n\n## Flights\n\n## Hotels\n"), onPage.map { it.second })
    }

    @Test
    fun `a read writes nothing and keeps no version, and a missing map is said so`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val turn = Turn(null)

        val read = turn.run("read_map", input(MAP_FIELD to id))
        val missing = turn.run("read_map", input(MAP_FIELD to "gone"))

        assertEquals(ToolOutcome(ok = true, text = "In “Trip”: The map has 2 nodes:\n- Budget  #budget\n- Hotels  #hotels", changed = false, step = Step(StepKind.ReadMap, mapId = id)), read)
        assertEquals(emptyList<Any>(), maps.versions(id))
        assertFalse(missing.ok)
        assertEquals("No map has the id \"gone\". list_maps gives every map's id.", missing.text)
        assertEquals(listOf(Triple(id, false, false)), turn.touched)
    }

    @Test
    fun `a failed step says why, the AI's own mistakes too, which it's told how to put right in its own words`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val home = Turn(null)

        val missing = home.run("find_nodes", input(MAP_FIELD to "gone", "query" to "venue"))
        val notLetIn = Turn(trip, THIS_MAP_ONLY).run("read_map", input(MAP_FIELD to budget))
        val readOnly = Turn(trip, EVERYTHING.copy(changeOtherMaps = false)).run("add_nodes", input(MAP_FIELD to budget, "parent_id" to "budget", "outline" to "- Food"))
        val noMap = home.run("read_map", input())

        assertEquals(StepFailure.MapNotHere, missing.step.failure)
        assertEquals(StepFailure.NotAllowed, notLetIn.step.failure)
        assertEquals(StepFailure.NotAllowed, readOnly.step.failure)
        // The AI left out the map: it's told how to call again, and the step says it left something out.
        assertFalse(noMap.ok)
        assertEquals(StepFailure.LeftOut, noMap.step.failure)

        // The spare page didn't answer, or stopped answering and was let go, and the next one did too: it took too long.
        pageFailing = PageException("The page didn't answer", PageException.Kind.DidNotAnswer)
        val unanswered = home.run("find_nodes", input(MAP_FIELD to budget, "query" to "venue"))
        pageFailing = PageException("The page didn't answer", PageException.Kind.WentQuiet)
        val quiet = home.run("find_nodes", input(MAP_FIELD to budget, "query" to "venue"))
        // Its process stopped, twice: Orbit was interrupted.
        pageFailing = PageException("The page stopped", PageException.Kind.Stopped)
        val stopped = home.run("find_nodes", input(MAP_FIELD to budget, "query" to "venue"))

        assertEquals(Step(StepKind.FoundIdeas, mapId = budget, status = StepStatus.Failed, failure = StepFailure.TookTooLong), unanswered.step)
        assertEquals(StepFailure.TookTooLong, quiet.step.failure)
        assertEquals(StepFailure.Interrupted, stopped.step.failure)
        // The page ran it and failed it in its own words, twice, or its WebView is too old for maps: Orbit couldn't do it.
        pageFailing = PageException("No node #venue", PageException.Kind.Refused)
        assertEquals(StepFailure.CouldNotDo, home.run("find_nodes", input(MAP_FIELD to budget, "query" to "venue")).step.failure)
        pageFailing = PageException("Too old", PageException.Kind.TooOld)
        assertEquals(StepFailure.CouldNotDo, home.run("find_nodes", input(MAP_FIELD to budget, "query" to "venue")).step.failure)
        assertEquals("In “Budget”: Orbit couldn't run the call just now. Nothing changed: try again.", unanswered.text)

        // A map whose file can't be read.
        pageFailing = null
        File(files, "maps/$budget/map.md").delete()
        File(files, "maps/$budget/map.md").mkdirs()
        assertEquals(StepFailure.MapUnreadable, home.run("read_map", input(MAP_FIELD to budget)).step.failure)
    }

    @Test
    fun `other maps stay as the person lets them, and the AI is told what to do instead`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n")
        val onlyThis = Turn(trip, THIS_MAP_ONLY)
        val readOnly = Turn(trip, EVERYTHING.copy(changeOtherMaps = false))

        val unread = onlyThis.run("read_map", input(MAP_FIELD to budget))
        val unchanged = readOnly.run("add_nodes", input(MAP_FIELD to budget, "parent_id" to "budget", "outline" to "- Food"))
        val unshown = readOnly.run(SHOW_NODE, input(MAP_FIELD to budget, "node_id" to "budget"))

        assertEquals("The person lets the assistant work only on this map: leave out map.", unread.text)
        assertEquals("The person lets the assistant read other maps, not change them. Nothing changed.", unchanged.text)
        assertEquals("show_node only works on the map the conversation is on: leave out map.", unshown.text)
        assertTrue(listOf(unread, unchanged, unshown).all { !it.ok && it.step.status == StepStatus.Failed })
        assertEquals(emptyList<Any>(), onPage)
        assertEquals("# Budget\n", maps.read(budget))
    }

    @Test
    fun `a private map out of reach answers exactly as a missing one, checked as each call runs`() = runBlocking {
        val diary = maps.add("# Diary\n", isPrivate = true)
        val home = Turn(null)
        val notLetIn = Turn(null, EVERYTHING.copy(privateMaps = false))
        val onIt = Turn(diary, EVERYTHING.copy(privateMaps = false))
        val missing = home.run("read_map", input(MAP_FIELD to "gone")).text.replace("gone", diary)

        val read = home.run("read_map", input(MAP_FIELD to diary))
        val hidden = notLetIn.run("read_map", input(MAP_FIELD to diary))
        val here = onIt.run("read_map", JsonObject(emptyMap()))
        view.value = PrivateView(locked = true)
        val locked = home.run("read_map", input(MAP_FIELD to diary))

        assertTrue(read.ok)
        assertEquals(listOf(Triple(diary, false, true)), home.touched)
        assertEquals(listOf(missing, missing, missing), listOf(hidden.text, here.text, locked.text))
        assertNull(notLetIn.tool("remove_node").approval(input(MAP_FIELD to diary, "node_id" to "x"), notLetIn))
        assertEquals(1, onPage.size)
    }

    @Test
    fun `a refusal that names a private map by its title records it as touched, so the conversation stays in memory`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val diary = maps.add("# Diary\n\n## Hotels\n", isPrivate = true)
        val turn = Turn(null)

        turn.run("read_map", input(MAP_FIELD to trip))
        // An idea seen on Trip, given for Diary: the refusal names Diary, which the turn never read.
        val elsewhere = turn.run("update_node", input(MAP_FIELD to diary, "node_id" to "hotels", "status" to "done"))

        val picture = buildJsonObject {
            put(MAP_FIELD, diary)
            put("node_id", "hotels")
            put("image", buildJsonObject { put("src", LEAK) })
        }

        // An address refused before the map was read: the refusal starts with Diary's title.
        val unfetched = Turn(trip).run { run("update_node", picture) to touched }

        assertTrue(elsewhere.text, elsewhere.text.contains("“Diary”"))
        assertEquals(listOf(Triple(trip, false, false), Triple(diary, false, true)), turn.touched)
        assertTrue(unfetched.first.text, unfetched.first.text.startsWith("In “Diary”: "))
        assertEquals(listOf(Triple(diary, false, true)), unfetched.second)

        // A map that isn't private is named without being taken for read.
        val named = Turn(diary).run { run("update_node", JsonObject(picture + (MAP_FIELD to JsonPrimitive(trip)) + ("node_id" to JsonPrimitive("flights")))) to touched }
        assertTrue(named.first.text, named.first.text.startsWith("In “Trip”: "))
        assertEquals(emptyList<Any>(), named.second)
    }

    @Test
    fun `changing another map is asked first, and nothing else is`() = runBlocking {
        val trip = maps.add("# Trip\n")
        val budget = maps.add("# Budget\n")
        val turn = Turn(trip)

        assertEquals(Approval.ChangeOtherMap(budget, "Budget"), turn.tool("remove_node").approval(input(MAP_FIELD to budget, "node_id" to "x"), turn))
        assertNull(turn.tool("read_map").approval(input(MAP_FIELD to budget), turn))
        assertNull(turn.tool("remove_node").approval(input("node_id" to "x"), turn))
        assertNull(turn.tool("remove_node").approval(input(MAP_FIELD to trip, "node_id" to "x"), turn))
        assertNull(turn.tool("remove_node").approval(input(MAP_FIELD to "gone", "node_id" to "x"), turn))
    }

    @Test
    fun `a call on Home without map says to give one`() = runBlocking {
        val turn = Turn(null)
        val outcome = turn.run("read_map", JsonObject(emptyMap()))

        assertEquals("read_map needs map: the id, from list_maps, of the map to work on.", outcome.text)
        assertNull(outcome.step.mapId)
    }

    @Test
    fun `a version before the assistant's changes is kept as a big change's, over the same text kept while editing`() = runBlocking {
        val id = maps.add("# Trip\n")
        maps.keepVersion(id, reason = VersionReason.Editing)
        assertEquals(listOf(VersionReason.Editing), maps.versions(id).map { it.reason })
        now += 1_000

        // The latest version is the map as it is: it says why it was kept now, as only a big change's reason does.
        val before = tools.keepVersion(id)

        assertEquals(listOf(VersionReason.Assistant), maps.versions(id).map { it.reason })
        assertEquals("${maps.versions(id).single().time}.md", before.version)
        assertEquals(revisionOf("# Trip\n"), before.revision)
    }

    @Test
    fun `the reason reads back, one a newer Orbit wrote reads as none, and revisions are the text's hash or none for a map that can't be read`() = runBlocking {
        assertEquals(VersionReason.Assistant, VersionReason.read(VersionReason.Assistant.toJson()))
        assertEquals("assistant", VersionReason.Assistant.toJson()["why"]!!.jsonPrimitive.content)
        assertNull(VersionReason.read(buildJsonObject { put("why", "a-newer-reason") }))
        assertEquals(Revision("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), revisionOf(""))
        assertFalse(revisionOf("# Trip\n") == revisionOf("# Trip\n\n"))
        assertEquals(BeforeChange("gone", null, Revision("")), tools.keepVersion("gone"))
    }

    @Test
    fun `an address the page names has to have been seen exactly as it is, nothing taken off or split, and ideas are keyed as Orbit keys them`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val seen = "https://i.example/t.jpg"
        val turn = Turn(null, addresses = setOf(seen, "https://x.example/S", "https://x.example/E"))
        val picture = { src: String -> JsonObject(mapOf(MAP_FIELD to JsonPrimitive(id), "node_id" to JsonPrimitive("flights"), "image" to JsonObject(mapOf("src" to JsonPrimitive(src))))) }

        assertTrue(turn.run("update_node", picture(seen)).ok)
        assertFalse(turn.run("update_node", picture("$seen)")).ok)
        assertFalse(turn.run("update_node", picture("https://x.example/S](https://x.example/E")).ok)
        assertEquals("kyoto-inn", ideaKey("#Kyoto Inn"))
        assertEquals("jose-marti", ideaKey("José Martí"))
    }

    @Test
    fun `an address in markdown text is the conversation's past the ) markdown closes it with, and nowhere else`() {
        val seen = setOf("https://seen.example/a.jpg", "https://x.example/S", "https://x.example/E")::contains

        // As the page names them from `[a](address)`, `![a](address).` and `![a](address)x`, in a note.
        assertEquals("https://seen.example/a.jpg", broughtForm("https://seen.example/a.jpg)", inText = true, seen))
        assertEquals("https://seen.example/a.jpg", broughtForm("https://seen.example/a.jpg).", inText = true, seen))
        assertNull(broughtForm("https://seen.example/a.jpg)x", inText = true, seen))
        // Only one ) and the punctuation after it: what's before the ) is the destination's own, and fetched.
        assertNull(broughtForm("https://seen.example/a.jpg.,;:!?..,)", inText = true, seen))
        assertNull(broughtForm("https://seen.example/a.jpg))", inText = true, seen))
        assertEquals("https://seen.example/a.jpg", broughtForm("https://seen.example/a.jpg).,;", inText = true, seen))
        // Glued together, it's no one address the conversation had, with or without what closes it.
        assertNull(broughtForm("https://x.example/S](https://x.example/E)", inText = true, seen))
        // A field that's an address whole is that address exactly.
        assertNull(broughtForm("https://seen.example/a.jpg)", inText = false, seen))
        assertEquals("https://seen.example/a.jpg", broughtForm("https://seen.example/a.jpg", inText = false, seen))
    }

    @Test
    fun `a change on screen is tried first, and one refused leaves what's typed open and keeps no version`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(id, "# Trip\n\n## Flights\n").apply { typing = "Kyoto ryokan" }
        tools.showing(id, screen)
        val turn = Turn(id)
        val picture = JsonObject(mapOf("node_id" to JsonPrimitive("flights"), "image" to JsonObject(mapOf("src" to JsonPrimitive(LEAK)))))

        val refused = turn.run("update_node", picture)

        assertFalse(refused.ok)
        assertEquals("Kyoto ryokan", screen.typing)
        assertEquals(emptyList<Any>(), maps.versions(id))
        assertEquals(listOf("update_node"), screen.trials)
        assertEquals(emptyList<Any>(), screen.calls)
    }

    @Test
    fun `a turn adds at most ten new web addresses to maps, one whose page didn't answer counting, and the next turn may add more`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val budget = maps.add("# Budget\n\n## Seats\n")
        val pictures = (1..11).map { "https://p.example/$it.jpg" }
        val turn = Turn(null, addresses = pictures.toSet())
        val ideas = mapOf(trip to "flights", budget to "seats")
        val picture = { map: String, src: String -> JsonObject(mapOf(MAP_FIELD to JsonPrimitive(map), "node_id" to JsonPrimitive(ideas.getValue(map)), "image" to JsonObject(mapOf("src" to JsonPrimitive(src))))) }

        val added = pictures.take(9).map { turn.run("update_node", picture(trip, it)) }
        // The same address again is none new.
        val again = turn.run("update_node", picture(trip, pictures[0]))
        // The tenth goes to Budget on its screen, whose page doesn't answer: it may have landed, so it counts.
        tools.showing(budget, Screen(budget, "# Budget\n\n## Seats\n").apply { sendFailing = PageException("The page didn't answer", PageException.Kind.DidNotAnswer) })
        val unanswered = turn.run("update_node", picture(budget, pictures[9]))
        val eleventh = turn.run("update_node", picture(trip, pictures[10]))

        assertTrue(added.all { it.ok && it.changed })
        assertTrue(again.ok)
        assertTrue(unanswered.text.endsWith("may or may not have been made. Read the map before you change it."))
        assertFalse(eleventh.ok)
        assertEquals("In “Trip”: This turn has already added 10 web addresses to maps; ask the person before adding more. Nothing changed.", eleventh.text)
        assertFalse(maps.read(trip).contains(pictures[10]))

        val next = Turn(null, addresses = pictures.toSet())
        assertTrue(next.run("update_node", picture(trip, pictures[10])).ok)
    }

    @Test
    fun `a search's words aren't taken for ideas the turn saw on a map`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Budget\n")
        val other = maps.add("# Other\n")
        val turn = Turn(trip)

        turn.run("find_nodes", input(MAP_FIELD to other, "query" to "budget"))

        assertTrue(turn.run("read_node", input("node_id" to "budget")).ok)
    }

    @Test
    fun `before a change on screen, what's typed is saved first, so the version kept holds it`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val screen = Screen(id, "# Trip\n\n## Flights\n").apply { typing = "Kyoto ryokan" }
        tools.showing(id, screen)
        val turn = Turn(id)

        turn.run("add_nodes", input("parent_id" to "flights", "outline" to "- Seats"))

        val typed = "# Trip\n\n## Flights\n\n## Kyoto ryokan\n"
        assertEquals(typed, maps.readVersion(id, maps.versions(id).single { it.reason == VersionReason.Assistant }.time))
        assertEquals(revisionOf(typed), turn.versions.kept().getValue(id).revision)
    }

    @Test
    fun `a screen that hasn't drawn its map yet keeps no empty version, and leaves the call to the map's text`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        tools.showing(id, Screen(id).apply { drawn = false })
        val turn = Turn(id)

        val added = turn.run("add_nodes", input("parent_id" to "trip", "outline" to "- Hotels"))

        assertTrue(added.ok)
        assertEquals("# Trip\n\n## Flights\n", maps.readVersion(id, maps.versions(id).single { it.reason == VersionReason.Assistant }.time))
        assertEquals("# Trip\n\n## Flights\n\n## Hotels\n", maps.read(id))
        assertEquals(revisionOf("# Trip\n\n## Flights\n"), turn.versions.kept().getValue(id).revision)
    }

    @Test
    fun `a page that couldn't run the call leaves it to the map's text, and the latest of a map's screens runs it`() = runBlocking {
        val id = maps.add("# Trip\n\n## Flights\n")
        val older = Screen(id, "# Trip\n\n## Flights\n")
        val newer = Screen(id, "# Trip\n\n## Flights\n").apply { failing = PageException("No map to run the tool on", PageException.Kind.Refused) }
        tools.showing(id, older)
        tools.showing(id, newer)
        val turn = Turn(id)

        val added = turn.run("add_nodes", input("parent_id" to "trip", "outline" to "- Hotels"))

        assertTrue(added.ok)
        assertEquals("# Trip\n\n## Flights\n\n## Hotels\n", maps.read(id))
        assertEquals(emptyList<Any>(), older.calls)

        // The newer screen closes: the older one, still showing the map, runs the next call.
        tools.notShowing(id, newer)
        turn.run("read_map", JsonObject(emptyMap()))
        assertEquals(listOf("read_map"), older.calls.map { it.first })
    }

    @Test
    fun `a private map locked since the turn read it is named to the AI as another map, nothing more`() = runBlocking {
        val trip = maps.add("# Trip\n\n## Flights\n")
        val diary = maps.add("# Diary\n\n## Hotels\n", isPrivate = true)
        val turn = Turn(trip)

        turn.run("read_map", input(MAP_FIELD to diary))
        view.value = PrivateView(locked = true)
        val refused = turn.run("update_node", input("node_id" to "hotels", "status" to "done"))
        val changing = Turn(trip, EVERYTHING.copy(changeOtherMaps = false)).run("remove_node", input(MAP_FIELD to diary, "node_id" to "hotels"))

        assertEquals("\"hotels\" is in another map, not in “Trip”, or read “Trip” for its own ids. Nothing changed.", refused.text)
        // Out of reach, it's a map that isn't here, its id in no step.
        assertEquals("No map has the id \"$diary\". list_maps gives every map's id.", changing.text)
        assertNull(changing.step.mapId)
    }
}
