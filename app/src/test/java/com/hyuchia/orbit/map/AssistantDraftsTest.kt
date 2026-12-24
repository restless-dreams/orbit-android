package com.hyuchia.orbit.map

import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.assistant.Allowances
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.AssistantSession
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.BeforeChange
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.ConversationStore
import com.hyuchia.orbit.assistant.FakeMakers
import com.hyuchia.orbit.assistant.FakePrivateMaps
import com.hyuchia.orbit.assistant.FakeTool
import com.hyuchia.orbit.assistant.ForTheAi
import com.hyuchia.orbit.assistant.ListedModel
import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.assistant.ScriptedMaker
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.ToolInstructions
import com.hyuchia.orbit.assistant.ToolOutcome
import com.hyuchia.orbit.assistant.ToolSet
import com.hyuchia.orbit.assistant.TurnEnd
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.Where
import com.hyuchia.orbit.assistant.testConnection
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.WriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Another AI connected, whose model reads text alone. */
private val textOnly = testConnection.copy(id = "2f9c4a5e-0000-4000-8000-00000000000c", model = "claude-text-only", listed = ListedModel("claude-text-only", pictures = false, pdfs = false))

/** On Home. */
private val onHome = Where(TurnPlace(null, null, null))

/** On the map "trip". */
private val onTrip = Where(TurnPlace("trip", "trip", null), "Trip", listOf("Trip"))

/**
 * What's about to be asked, in the panel, as files are made ready and the
 * AI changes: Send and the questions to start from wait for a file still
 * being made ready or waiting for a yes; a file the AI switched to doesn't
 * take comes off, saying so; a draft begun beside a private conversation
 * stays as private through New and Delete; New map's question stays kept
 * until it's asked and kept; and a question's files have a total.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantDraftsTest {
    private val root: File = Files.createTempDirectory("orbit-assistant-drafts").toFile()
    private val maker = ScriptedMaker()
    private val privateMaps = FakePrivateMaps()
    private val settings = MutableStateFlow(AppSettings(assistantConnections = listOf(testConnection, textOnly), defaultConnection = testConnection.id))
    private var allowed = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = true)
    private val store = ViewModelStore()
    private val scopes = mutableListOf<CoroutineScope>()
    private var chats = 0

    /** New map's questions kept, by map, as [KeptStarts] keeps them, on the test's clock ([starts]). */
    private lateinit var kept: KeptStarts

    /** Pictures drawn again as a JPEG of their own. */
    private val cleanFiles = AssistantFiles { name, _ -> Attachment("${name.substringBeforeLast('.')}.jpg", "image/jpeg", byteArrayOf(9)) }

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun cleanUp() {
        store.clear()
        scopes.forEach { it.cancel() }
        Dispatchers.resetMain()
        root.deleteRecursively()
    }

    private fun TestScope.starts() {
        kept = KeptStarts(File(root, "starts"), StandardTestDispatcher(testScheduler))
    }

    /**
     * What the screen's next frame does: Compose tells what changed in the
     * field and the files (`Snapshot.sendApplyNotifications`, as Android's
     * Compose does after a change), and what follows runs.
     */
    private fun TestScope.frame() {
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
    }

    /** Whether a question is kept for a map now, as the files say, read at once. */
    private fun keptNow(): Boolean = File(root, "starts").listFiles().orEmpty().any { it.name.endsWith(".txt") }

    private fun TestScope.session(vararg tools: FakeTool): AssistantSession {
        starts()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

        return AssistantSession(
            scope = scope,
            makers = FakeMakers(client = maker),
            tools = ToolSet { _, _ -> tools.toList() },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { mapId -> BeforeChange(mapId, "100.md", Revision("before")) },
            allowances = { allowed },
            store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler)),
            privateMaps = privateMaps,
        )
    }

    private fun chat(session: AssistantSession, mapId: String? = "trip", files: AssistantFiles = cleanFiles): AssistantChat = ViewModelProvider.create(
        store,
        viewModelFactory {
            initializer {
                AssistantChat(
                    mapId = mapId,
                    session = session,
                    settings = settings,
                    readMap = { id -> throw IOException("No map $id") },
                    changeMap = { _, _, _ -> WriteResult.Written },
                    readVersion = { _, _ -> null },
                    locks = privateMaps.newlyLocked,
                    mapIsPrivate = { mapId != null && mapId in privateMaps.private },
                    files = files,
                    forgetStart = { id -> kept.forget(id) },
                )
            }
        },
    )["drafts-${chats++}", AssistantChat::class]

    @Test
    fun `Send, Ctrl+Enter and a suggestion wait for a file still being made ready, and for one waiting for a yes`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val slow = AssistantFiles { _, _ ->
            started.complete(Unit)
            release.await()
            Attachment("clean.jpg", "image/jpeg", byteArrayOf(9))
        }

        val chat = chat(session(), files = slow)
        advanceUntilIdle()
        maker.answers("I see the beach.")
        val preparing = launch { chat.add("beach.png", "image/png", byteArrayOf(1)) { name, why -> throw AssertionError("$name: $why") } }
        runCurrent()
        started.await()
        chat.field.setTextAndPlaceCursorAtEnd("Look at this")

        // The picture is still being drawn again: nothing goes, the question stays in the field, and so does a suggestion's.
        assertTrue(chat.preparing)
        assertFalse(chat.send(onTrip))
        assertFalse(chat.send(onTrip, suggestion = "Summarize this map"))
        assertEquals("Look at this", chat.field.text.toString())
        advanceUntilIdle()
        assertTrue(maker.requests.isEmpty())

        // Once it's ready, it goes with the question, and nothing is left for the next one.
        release.complete(Unit)
        preparing.join()
        assertFalse(chat.preparing)
        assertTrue(chat.send(onTrip))
        advanceUntilIdle()
        assertEquals(listOf("Photo 1.jpg"), maker.requests.single().messages.filterIsInstance<ChatMessage.User>().single().attachments.map { it.name })
        assertTrue(chat.added.isEmpty())

        // A PDF waiting for the person's yes holds the question back too, until they answer.
        maker.answers("Read it.")
        chat.add("plan.pdf", "application/pdf", "%PDF".toByteArray()) { name, why -> throw AssertionError("$name: $why") }
        chat.field.setTextAndPlaceCursorAtEnd("And this")
        assertFalse(chat.send(onTrip))
        chat.addUncleaned(chat.askFirst.single(), yes = true)
        assertTrue(chat.send(onTrip))
        advanceUntilIdle()
        assertEquals(listOf("Document 1.pdf"), maker.requests.last().messages.filterIsInstance<ChatMessage.User>().last().attachments.map { it.name })
    }

    @Test
    fun `switched to a model that doesn't see pictures, the draft's pictures come off, saying so, and its text stays`() = runTest {
        val chat = chat(session())
        val takenOff = mutableListOf<String>()
        val collecting = launch { chat.takenOff.collect { takenOff += it } }
        advanceUntilIdle()

        chat.add("beach.png", "image/png", byteArrayOf(1)) { name, why -> throw AssertionError("$name: $why") }
        chat.add("notes.md", "text/markdown", "# Flights".toByteArray()) { name, why -> throw AssertionError("$name: $why") }
        chat.add("plan.pdf", "application/pdf", "%PDF".toByteArray()) { name, why -> throw AssertionError("$name: $why") }
        assertEquals(listOf("beach.png", "notes.md"), chat.added.map { it.name })
        assertEquals(listOf("plan.pdf"), chat.askFirst.map { it.name })

        chat.choose(textOnly)
        advanceUntilIdle()

        assertEquals(textOnly.model, chat.view.value.connection?.model)
        assertEquals(listOf("notes.md"), chat.added.map { it.name })
        assertTrue(chat.askFirst.isEmpty())
        assertEquals(listOf("beach.png", "plan.pdf"), takenOff)
        collecting.cancel()
    }

    @Test
    fun `a picture made ready for one model and done after a switch to one that doesn't see pictures isn't added`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val slow = AssistantFiles { _, _ ->
            started.complete(Unit)
            release.await()
            Attachment("clean.jpg", "image/jpeg", byteArrayOf(9))
        }

        val chat = chat(session(), files = slow)
        advanceUntilIdle()
        val refused = mutableListOf<Pair<String, NotAdded>>()
        val adding = launch { chat.add("dunes.png", "image/png", byteArrayOf(2)) { name, why -> refused += name to why } }
        runCurrent()
        started.await()

        chat.choose(textOnly)
        advanceUntilIdle()
        release.complete(Unit)
        adding.join()

        assertTrue(chat.added.isEmpty())
        assertEquals(listOf("dunes.png" to NotAdded.NotThisAi), refused)
    }

    @Test
    fun `a draft begun beside a private conversation stays private through New and Delete until it's sent or emptied`() = runTest {
        val readsPrivate = FakeTool("read_private") { _, context ->
            context.touched("secret", changed = false, private = true)
            ToolOutcome(true, "Read.", changed = false, Step(StepKind.ReadMap))
        }

        val session = session(readsPrivate)
        val home = chat(session, mapId = null)
        advanceUntilIdle()

        for (leave in listOf(AssistantChat::startOver, AssistantChat::deleteShown)) {
            maker.calls(ScriptedMaker.call("c1", "read_private")).answers("Read it.")
            home.startOver()
            home.field.setTextAndPlaceCursorAtEnd("Read the private map")
            assertTrue(home.send(onHome))
            advanceUntilIdle()
            assertEquals(true, home.view.value.conversation?.private)

            // A draft about it, then New (or Delete): the conversation goes from the screen, the draft stays, as private as it was.
            home.field.setTextAndPlaceCursorAtEnd("What the private map says about my salary")
            frame()
            leave(home)
            frame()
            assertNull(home.view.value.conversation)
            assertTrue("Recents gets no picture of it", home.draftPrivate)

            // Private maps lock: it goes with the conversation it was begun beside.
            privateMaps.lock()
            advanceUntilIdle()
            assertEquals("", home.field.text.toString())
            assertFalse(home.draftPrivate)
            privateMaps.locked = false
        }

        // Emptied by the person, the next draft is one of its own; and one begun after New with nothing in the field never was private.
        maker.calls(ScriptedMaker.call("c1", "read_private")).answers("Read it.")
        home.field.setTextAndPlaceCursorAtEnd("Read the private map")
        assertTrue(home.send(onHome))
        advanceUntilIdle()
        home.field.setTextAndPlaceCursorAtEnd("About it")
        frame()
        home.startOver()
        frame()
        assertTrue(home.draftPrivate)
        home.field.clearText()
        frame()
        assertFalse(home.draftPrivate)
        home.field.setTextAndPlaceCursorAtEnd("A trip to Oaxaca")
        frame()
        assertFalse(home.draftPrivate)
    }

    @Test
    fun `New map's question stays kept until it's asked and kept, whether it went as the panel opened or was offered again`() = runTest {
        val session = session()
        kept.keep("trip", "A trip to Oaxaca")

        // Asked as the panel opens: kept on the device until the turn is kept with its conversation.
        maker.answers("Filled it in.")
        val trip = chat(session)
        advanceUntilIdle()
        assertTrue(trip.start(onTrip.copy(newMap = true), AssistantStart("trip", "A trip to Oaxaca", emptyList())))
        assertTrue("not yet kept with its conversation", keptNow())
        advanceUntilIdle()
        assertFalse(keptNow())

        // Couldn't be asked, as a turn runs on the map: offered in the field, with its files, and still kept.
        val started = CompletableDeferred<Unit>()
        maker.hangs("Working", started)
        kept.keep("trip", "A packing list")
        val busy = chat(session)
        advanceUntilIdle()
        busy.field.setTextAndPlaceCursorAtEnd("Something else")
        assertTrue(busy.send(onTrip))
        runCurrent()
        started.await()
        val other = chat(session)
        advanceUntilIdle()
        val picture = (cleanFiles.prepare("bag.png", "image/png", byteArrayOf(1)) { true } as ForTheAi.Ready).file
        assertFalse(other.start(onTrip.copy(newMap = true), AssistantStart("trip", "A packing list", listOf(Added(picture)))))
        assertEquals("A packing list", other.field.text.toString())
        assertEquals(listOf("bag.png"), other.added.map { it.name })
        assertTrue(keptNow())
        busy.stop()
        advanceUntilIdle()

        // As after Orbit stopped: the panel made again offers it, once, and it's kept until the person sends it.
        val again = chat(session)
        advanceUntilIdle()
        again.offer(kept.read("trip")!!.text)
        frame()
        assertEquals("A packing list", again.field.text.toString())
        assertTrue("offered, not yet asked", keptNow())
        again.field.clearText()
        again.offer("A packing list")
        assertEquals("offered once while the panel lives", "", again.field.text.toString())
        frame()
        assertFalse("emptied by the person, it's let go", keptNow())

        kept.keep("trip", "A reading list")
        val recreated = chat(session)
        advanceUntilIdle()
        recreated.offer("A reading list")
        frame()
        maker.answers("Made the reading list.")
        assertTrue(recreated.send(onTrip))
        Snapshot.sendApplyNotifications()
        assertTrue("not yet kept with its conversation", keptNow())
        advanceUntilIdle()
        assertEquals(TurnEnd.Answered, recreated.view.value.conversation?.turns?.last()?.end)
        assertFalse(keptNow())
    }

    @Test
    fun `New map's question offered stays kept through a suggestion asked beside it, and one not put in the field isn't let go by another question`() = runTest {
        val session = session()
        kept.keep("trip", "A trip to Oaxaca")

        // Offered in the field, a question to start from is asked instead: it's kept with its conversation, and the offered one stays.
        val trip = chat(session)
        advanceUntilIdle()
        assertTrue(trip.offer(kept.read("trip")!!.text))
        frame()
        maker.answers("Here's the map.")
        assertTrue(trip.send(onTrip, suggestion = "Summarize this map"))
        frame()
        assertEquals(TurnEnd.Answered, trip.view.value.conversation?.turns?.last()?.end)
        assertEquals("A trip to Oaxaca", trip.field.text.toString())
        assertTrue("never asked, it stays kept", keptNow())

        // A panel whose field holds something else doesn't offer it, nor open for it: the question asked there leaves it kept.
        val busy = chat(session)
        advanceUntilIdle()
        busy.field.setTextAndPlaceCursorAtEnd("Something else")
        assertFalse(busy.offer("A trip to Oaxaca"))
        assertEquals("Something else", busy.field.text.toString())
        maker.answers("Done.")
        assertTrue(busy.send(onTrip))
        frame()
        assertEquals(TurnEnd.Answered, busy.view.value.conversation?.turns?.last()?.end)
        assertTrue(keptNow())
    }
}
