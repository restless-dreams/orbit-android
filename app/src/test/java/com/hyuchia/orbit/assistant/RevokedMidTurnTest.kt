package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.assistant.ScriptedMaker.Companion.call
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** Each of what Settings lets the assistant do, and the tool that needs it. */
private enum class Permission(val tool: String) {
    Read("read_other_map"),
    Change("change_other_map"),
    Web("web_fetch"),
    Private("read_private_map"),
    ;

    fun allowedBy(allowances: Allowances): Boolean = when (this) {
        Read -> allowances.readOtherMaps
        Change -> allowances.changeOtherMaps
        Web -> allowances.web
        Private -> allowances.privateMaps
    }

    fun off(allowances: Allowances): Allowances = when (this) {
        Read -> allowances.copy(readOtherMaps = false)
        Change -> allowances.copy(changeOtherMaps = false)
        Web -> allowances.copy(web = false)
        Private -> allowances.copy(privateMaps = false)
    }
}

/**
 * What the person turns off in Settings while a turn runs is off for its
 * next call and its next request: each of the four, turned off during a
 * call, between two calls of one answer and between two answers, and while
 * a change waits for the person's yes. The turn never widens, and a private
 * conversation that loses private maps ends before anything more of it goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RevokedMidTurnTest {
    private val root: File = Files.createTempDirectory("orbit-revoked").toFile()
    private val maker = ScriptedMaker()
    private val makers = FakeMakers(client = maker)
    private val privateMaps = FakePrivateMaps()

    @Volatile
    private var allowed = everything.copy(privateMaps = true)

    private lateinit var session: AssistantSession
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        root.deleteRecursively()
    }

    /** The session, each tool offered only while what it needs is allowed, as Orbit's own are. */
    private fun TestScope.start(vararg tools: Pair<Permission, AssistantTool>) {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

        session = AssistantSession(
            scope = scope,
            makers = makers,
            tools = ToolSet { _, allowances -> tools.filter { (permission, _) -> permission.allowedBy(allowances) }.map { it.second } },
            instructions = ToolInstructions { _, allowances -> "Allowed: $allowances." },
            keepVersion = { mapId -> BeforeChange(mapId, "100.md", Revision("before-$mapId")) },
            allowances = { allowed },
            store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler)),
            privateMaps = privateMaps,
            language = { Locale.US },
        )
    }

    private fun ask(text: String): String {
        val id = session.begin("trip")
        assertTrue(session.send(id, text, where = onTrip))
        return id
    }

    private fun turn(id: String): Turn = session.state.value.conversations.getValue(id).turns.last()

    private fun results(request: TurnRequest): List<ToolResult> = request.messages.filterIsInstance<ChatMessage.ToolResults>().flatMap { it.results }

    /** A tool that turns `permission` off as it runs, as the person would in Settings while it reads. */
    private fun revoking(permission: Permission, private: Boolean = false): FakeTool = FakeTool(permission.tool, readOnly = permission != Permission.Change) { _, context ->
        if (private) {
            context.touched("secret", changed = false, private = true)
        }

        allowed = permission.off(allowed)
        ToolOutcome(true, if (private) "Secret contents" else "Done.", permission == Permission.Change, Step(StepKind.ReadMap))
    }

    @Test
    fun `read, change and web turned off during a call are off for the next call of the same answer, and for the next request`() {
        for (permission in listOf(Permission.Read, Permission.Change, Permission.Web)) {
            runTest {
                allowed = everything.copy(privateMaps = true)
                maker.requests.clear()
                val tool = revoking(permission)
                start(permission to tool)
                maker.calls(call("c1", permission.tool), call("c2", permission.tool)).answers("Done.")
                val id = ask("Twice")
                advanceUntilIdle()

                assertEquals(permission.name, 1, tool.ran.size)
                val second = results(maker.requests[1]).single { it.callId == "c2" }
                assertTrue(permission.name, second.isError && "turned it off in Settings" in second.text)
                assertEquals(StepFailure.NotAllowed, turn(id).steps.single { it.callId == "c2" }.step.failure)
                assertTrue(permission.name, maker.requests[0].tools.any { it.name == permission.tool })
                assertTrue(permission.name, maker.requests[1].tools.none { it.name == permission.tool })
                assertEquals(TurnEnd.Answered, turn(id).end)

                if (permission == Permission.Web) {
                    assertTrue(maker.requests[0].webSearch)
                    assertFalse(maker.requests[1].webSearch)
                }
            }
        }
    }

    @Test
    fun `each permission turned off between two answers keeps the second call from running`() {
        for (permission in Permission.entries) {
            runTest {
                allowed = everything.copy(privateMaps = true)
                maker.requests.clear()
                val tool = FakeTool(permission.tool, readOnly = permission != Permission.Change)
                start(permission to tool)

                // The person turns it off as the AI answers its first call, before it asks for the second.
                maker.calls(call("c1", permission.tool))
                    .then { request ->
                        allowed = permission.off(allowed)
                        kotlinx.coroutines.flow.flowOf(ScriptedMaker.finished(ChatMessage.Assistant("", listOf(call("c2", permission.tool)), ScriptedMaker.kept("calls", request.model)), StopReason.ToolCalls))
                    }
                    .answers("Done.")

                val id = ask("Twice")
                advanceUntilIdle()

                assertEquals(permission.name, 1, tool.ran.size)
                assertEquals(permission.name, 3, maker.requests.size)
                assertTrue(permission.name, results(maker.requests[2]).single { it.callId == "c2" }.text.contains("turned it off in Settings"))
                assertTrue(permission.name, maker.requests[2].tools.none { it.name == permission.tool })
            }
        }
    }

    @Test
    fun `private maps turned off while a private map is read end the turn before the next call or request`() = runTest {
        val tool = revoking(Permission.Private, private = true)
        start(Permission.Private to tool)
        maker.calls(call("c1", Permission.Private.tool), call("c2", Permission.Private.tool)).answers("Done.")
        val id = ask("Read the journal twice")
        advanceUntilIdle()

        assertEquals(1, tool.ran.size)
        assertEquals(1, maker.requests.size)
        assertTrue(maker.requests.none { request -> results(request).any { "Secret contents" in it.text } })
        assertEquals(TurnEnd.Failed, turn(id).end)
        assertEquals(AssistantError.PrivateMapsOff, turn(id).error)
        assertEquals(CALL_NOT_MADE, turn(id).messages.filterIsInstance<ChatMessage.ToolResults>().flatMap { it.results }.single { it.callId == "c2" }.text)

        // Its next question waits beside it: nothing of what it read goes while private maps are off.
        assertTrue(session.send(id, "Go on", where = onTrip))
        advanceUntilIdle()
        assertEquals(1, maker.requests.size)
        assertEquals(AssistantError.PrivateMapsOff, session.state.value.unsent[id]?.error)
    }

    @Test
    fun `a change turned off while its yes is awaited isn't made once the person says yes`() = runTest {
        val change = FakeTool(Permission.Change.tool, readOnly = false, asks = { Approval.ChangeOtherMap("budget", "Budget") })
        start(Permission.Change to change)
        maker.calls(call("c1", Permission.Change.tool, """{"map":"budget"}""")).answers("Done.")
        val id = ask("Change Budget")
        session.state.first { it.running[id]?.question != null }
        allowed = allowed.copy(changeOtherMaps = false)
        session.answer(id, yes = true)
        advanceUntilIdle()

        assertTrue(change.ran.isEmpty())
        assertTrue(results(maker.requests[1]).single().text.contains("turned it off in Settings"))
        assertTrue(maker.requests[1].tools.isEmpty())
    }

    @Test
    fun `tools made again for less keep what the turn counted and saw`() = runTest {
        val memories = mutableListOf<TurnMemory>()
        val change = revoking(Permission.Change)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

        val tools = object : ToolSet {
            override fun tools(place: TurnPlace, allowances: Allowances): List<AssistantTool> = if (allowances.changeOtherMaps) listOf(change) else emptyList()

            override fun tools(place: TurnPlace, allowances: Allowances, memory: TurnMemory): List<AssistantTool> {
                memories += memory
                return tools(place, allowances)
            }
        }

        session = AssistantSession(
            scope = scope,
            makers = makers,
            tools = tools,
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { mapId -> BeforeChange(mapId, "100.md", Revision("before-$mapId")) },
            allowances = { allowed },
            store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler)),
            privateMaps = privateMaps,
            language = { Locale.US },
        )

        maker.calls(call("c1", Permission.Change.tool)).answers("Done.")
        ask("Change it")
        advanceUntilIdle()

        assertEquals(1, change.ran.size)
        assertTrue(memories.size > 1)
        assertEquals(1, memories.distinct().size)
    }

    @Test
    fun `something turned on during a turn waits for the next turn`() = runTest {
        allowed = everything.copy(web = false)

        val read = FakeTool(Permission.Read.tool) { _, _ ->
            allowed = allowed.copy(web = true)
            ToolOutcome(true, "Done.", false, Step(StepKind.ReadMap))
        }

        start(Permission.Read to read, Permission.Web to FakeTool(Permission.Web.tool))
        maker.calls(call("c1", Permission.Read.tool)).answers("Done.").answers("Again.")
        val id = ask("Read")
        advanceUntilIdle()

        assertEquals(maker.requests[0].tools, maker.requests[1].tools)
        assertFalse(maker.requests[1].webSearch)

        assertTrue(session.send(id, "Now with the web", where = onTrip))
        advanceUntilIdle()
        assertTrue(maker.requests[2].tools.any { it.name == Permission.Web.tool })
    }

    /** On Orbit's own map tools: private maps turned off while the first of two reads of a private map runs, which holds it until they're off. */
    @Test
    fun `private maps turned off during a read of a private map stop the next read, and nothing of either reaches the maker`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val starters = object : StarterMaps {
            override fun samples() = emptyList<String>()

            override fun welcome(): StarterMap? = null
        }

        try {
            val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, FileWords(Locale.US)).also { it.load() }
            val mapId = maps.add("# Journal\n\n## Secret\n", isPrivate = true)
            val reading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var runs = 0

            val screen = object : ScreenMapTools {
                override suspend fun text() = maps.read(mapId)

                override suspend fun takesChanges() = true

                override suspend fun saveTyping() = true

                override suspend fun trial(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

                override suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer {
                    runs += 1

                    if (runs == 1) {
                        reading.complete(Unit)
                        release.await()
                    }

                    return MapToolAnswer(ok = true, text = "Secret contents")
                }
            }

            val catalog = lazyOf(MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText()))
            val view = MutableStateFlow(PrivateView(locked = false))
            val tools = MapTools(catalog, maps, view, MapToolsOnText(maps, MapToolRunner { _, _, _, _ -> error("The text path was not expected") }))
            tools.showing(mapId, screen)
            privateMaps.private += mapId
            val reads = ScriptedMaker().calls(call("c1", "read_map", """{"map":"$mapId"}"""), call("c2", "read_map", """{"map":"$mapId"}""")).answers("Done.")
            val running = AssistantSession(scope, FakeMakers(client = reads), tools, ToolInstructions { _, _ -> "" }, tools::keepVersion, { allowed }, ConversationStore(File(root, "assistant")), privateMaps)
            val id = running.begin(null)
            running.send(id, "Read the journal twice", where = Where(TurnPlace(null, null, null)))
            withTimeout(10_000) { reading.await() }
            allowed = allowed.copy(privateMaps = false)
            release.complete(Unit)
            withTimeout(10_000) { running.state.first { it.conversations[id]?.turns?.lastOrNull()?.end != null } }

            assertEquals(1, runs)
            assertEquals(1, reads.requests.size)
            assertTrue(reads.requests.flatMap { results(it) }.none { "Secret contents" in it.text })
            assertEquals(AssistantError.PrivateMapsOff, running.state.value.conversations.getValue(id).turns.last().error)
        } finally {
            scope.cancel()
        }
    }
}
