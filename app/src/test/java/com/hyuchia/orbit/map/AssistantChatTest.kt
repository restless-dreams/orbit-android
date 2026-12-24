package com.hyuchia.orbit.map

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.TestMainThread
import com.hyuchia.orbit.assistant.Allowances
import com.hyuchia.orbit.assistant.Approval
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.AssistantSession
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.BeforeChange
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.ConversationStore
import com.hyuchia.orbit.assistant.FakeMakers
import com.hyuchia.orbit.assistant.FakePrivateMaps
import com.hyuchia.orbit.assistant.FakeTool
import com.hyuchia.orbit.assistant.MapChange
import com.hyuchia.orbit.assistant.PickedModel
import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.assistant.ScriptedMaker
import com.hyuchia.orbit.assistant.ScriptedMaker.Companion.call
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.ToolInstructions
import com.hyuchia.orbit.assistant.ToolOutcome
import com.hyuchia.orbit.assistant.ToolSet
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnChange
import com.hyuchia.orbit.assistant.TurnEnd
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.TurnStep
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.Where
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.assistant.testConnection
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.WriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Another AI connected, for the model chip. */
private val otherConnection = testConnection.copy(id = "2f9c4a5e-0000-4000-8000-00000000000b", model = "claude-sonnet-5-5")

/** Where the panel's questions are asked: on the map "trip", its center in focus. */
private val onTrip = Where(TurnPlace("trip", "trip", null), "Trip", listOf("Trip"))

/**
 * The assistant's panel on a map, behind its screen: the conversation it
 * opens with, what the field sends and gives back, a question waiting as
 * the sparkle shows it, the AI picked before a conversation begins, and
 * when each turn's Undo is offered and what it puts back (S7), against a
 * session whose maker answers from a script.
 */
class AssistantChatTest {
    private val main = TestMainThread()
    private val root: File = Files.createTempDirectory("orbit-assistant-chat").toFile()
    private val maker = ScriptedMaker()
    private val privateMaps = FakePrivateMaps()
    private val settings = MutableStateFlow(AppSettings(assistantConnections = listOf(testConnection, otherConnection), defaultConnection = testConnection.id))
    private var allowed = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = ViewModelStore()
    private val made = mutableListOf<AssistantChat>()

    /** The maps' files, by id, as the panel reads them for another map's Undo. */
    private val files = mutableMapOf<String, String>()

    /** The versions kept, by map and time. */
    private val versions = mutableMapOf<Pair<String, Long>, String>()

    /** Private maps locking. */
    private val locks = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** What the panel wrote over other maps, as (map, text, base). */
    private val written = mutableListOf<Triple<String, String, String>>()

    /** What happens as the panel writes over map `id`: an edit elsewhere meanwhile, as the person makes one. */
    private var whileWriting: (String) -> Unit = {}

    /** What happens once the panel has read map `id`: an edit to it, as the person makes one just after. */
    private var whileReading: (String) -> Unit = {}

    /** The maps sent to the trash, as Home sends them: only while each is as the turn left it. */
    private val trashed = mutableListOf<String>()

    /** The map's revision as a version is kept of it before a turn's first change: what the person's edits change. */
    @Volatile
    private var revisionNow = Revision("before")

    private fun session(vararg tools: FakeTool) = AssistantSession(
        scope = scope,
        makers = FakeMakers(client = maker),
        tools = ToolSet { _, _ -> tools.toList() },
        instructions = ToolInstructions { _, _ -> "" },
        keepVersion = { mapId -> BeforeChange(mapId, "100.md", revisionNow) },
        allowances = { allowed },
        store = ConversationStore(File(root, "assistant")),
        privateMaps = privateMaps,
    )

    /** Pictures "drawn again" as a file of their own, so a test sees which copy went. */
    private val cleanFiles = AssistantFiles { name, _ -> Attachment("${name.substringBeforeLast('.')}.jpg", "image/jpeg", "clean".toByteArray()) }

    private fun chat(session: AssistantSession, mapId: String? = "trip", key: String = "chat-$mapId", preparing: AssistantFiles = cleanFiles): AssistantChat = ViewModelProvider.create(
        store,
        viewModelFactory {
            initializer {
                AssistantChat(
                    mapId,
                    session,
                    settings,
                    readMap = { id -> (files[id] ?: throw java.io.IOException("No map $id")).also { whileReading(id) } },
                    changeMap = { id, text, base ->
                        written += Triple(id, text, base)
                        files[id] = text
                        whileWriting(id)
                        WriteResult.Written
                    },
                    readVersion = { id, time -> versions[id to time] },
                    exists = { id -> id in files || id == mapId },
                    trash = { id, revision ->
                        val goes = files[id]?.let { revisionOf(it) == revision } == true

                        if (goes) {
                            files.remove(id)
                            trashed += id
                        }

                        goes
                    },
                    locks = locks,
                    mapIsPrivate = { mapId != null && mapId in privateMaps.private },
                    files = preparing,
                )
            }
        },
    )[key, AssistantChat::class].also { made += it }

    /** Adds a file as the panel does, failing on a file that isn't added. */
    private fun AssistantChat.adds(name: String, type: String?, bytes: ByteArray) = runBlocking {
        add(name, type, bytes) { file, why -> throw AssertionError("$file wasn't added: $why") }
    }

    /** Waits for what the session does on other threads to come back to the main thread and show. */
    private fun until(what: String, condition: () -> Boolean) = main.until(what, condition)

    @Before
    fun setUp() {
        main.start()
    }

    @After
    fun cleanUp() {
        val working = made.map { it.viewModelScope.coroutineContext.job }

        try {
            store.clear()
            main.end(working)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `the map's latest conversation opens with the panel, and a new one begins at its first question`() {
        val session = session()
        maker.answers("Hello.").answers("Again.")
        val earlier = session.begin("trip")
        session.send(earlier, "Hi", where = onTrip)
        // Ended, and no longer running: a map with a turn running sends nothing.
        until("answered") { session.state.value.conversations[earlier]?.turns?.lastOrNull()?.end == TurnEnd.Answered && session.state.value.running.isEmpty() }

        val chat = chat(session)
        until("loaded") { chat.view.value.loaded }
        assertEquals(earlier, chat.view.value.conversation?.id)
        assertEquals(testConnection, chat.view.value.connection)

        chat.startOver()
        until("a new one") { chat.view.value.conversation == null }
        chat.field.setTextAndPlaceCursorAtEnd("Next")
        chat.adds("notes.txt", "text/plain", "Flights".toByteArray())
        assertTrue(chat.send(onTrip))

        // What was sent leaves the field, with its files; the new conversation is on show, and both are in the menu.
        assertEquals("", chat.field.text.toString())
        assertTrue(chat.added.isEmpty())
        // Ended, and no longer running: while a turn runs on the map, it's the one on show, whichever is opened.
        until("answered again") { chat.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered && !chat.view.value.mapWorking }
        assertNotEquals(earlier, chat.view.value.conversation?.id)
        assertEquals("Next", chat.view.value.conversation?.turns?.single()?.asked?.text)
        assertEquals(listOf("Document 1.txt"), chat.view.value.conversation?.turns?.single()?.asked?.attachments?.map { it.name })
        assertEquals(2, chat.view.value.earlier.size)

        // An earlier one opens from the menu.
        chat.open(earlier)
        until("the earlier one") { chat.view.value.conversation?.id == earlier }
    }

    @Test
    fun `files go to the AI only as they're made ready for it, a PDF only once the person says yes`() {
        val chat = chat(session())
        until("loaded") { chat.view.value.loaded }
        val refused = mutableListOf<Pair<String, NotAdded>>()
        val add = { name: String, type: String?, bytes: ByteArray -> runBlocking { chat.add(name, type, bytes) { file, why -> refused += file to why } } }

        add("beach.png", "image/png", "photo with its place".toByteArray())
        add("notes.md", null, "# Flights".toByteArray())
        add("plan.pdf", "application/pdf", "%PDF".toByteArray())
        add("trip.mp4", "video/mp4", byteArrayOf(0))
        add("tool.exe", "application/x-msdownload", byteArrayOf(0))

        // The picture as drawn again, the text as its words; the PDF waits for a yes, and the rest are refused, saying why.
        assertEquals(listOf("beach.png", "notes.md"), chat.added.map { it.name })
        assertEquals(listOf("beach.jpg", "notes.md"), chat.added.map { it.file.forTheAi.name })
        assertEquals(listOf("plan.pdf"), chat.askFirst.map { it.name })
        assertEquals(UncleanedKind.Document, chat.askFirst.single().uncleaned)
        assertEquals(listOf("trip.mp4" to NotAdded.VideoOrSound, "tool.exe" to NotAdded.Kind), refused)

        chat.addUncleaned(chat.askFirst.single(), yes = false)
        assertTrue(chat.askFirst.isEmpty())
        assertEquals(2, chat.added.size)
        add("plan.pdf", "application/pdf", "%PDF".toByteArray())
        chat.addUncleaned(chat.askFirst.single(), yes = true)
        assertEquals(listOf("beach.png", "notes.md", "plan.pdf"), chat.added.map { it.name })

        // The AI gets the copies; the person's own files are kept beside them, never sent.
        chat.field.setTextAndPlaceCursorAtEnd("Plan the trip")
        maker.answers("Planned.")
        assertTrue(chat.send(onTrip))
        until("sent") { chat.view.value.conversation?.turns?.singleOrNull() != null }
        val asked = chat.view.value.conversation!!.turns.single().asked

        // What goes to the AI goes by the names Orbit gives it; the person's own files keep theirs, on the phone.
        assertEquals(listOf("Photo 1.jpg", "Document 1.md", "Document 2.pdf"), asked.attachments.map { it.name })
        assertEquals("clean", asked.attachments.first().bytes.decodeToString())
        assertEquals(listOf("beach.png", "notes.md", "plan.pdf"), asked.originals.map { it.name })

        // A model the maker doesn't list sees no pictures: one isn't added for it.
        settings.value = settings.value.copy(assistantConnections = listOf(testConnection.copy(model = "claude-unknown")))
        until("the other model") { chat.view.value.connection?.model == "claude-unknown" }
        add("beach.png", "image/png", "photo".toByteArray())
        assertEquals("beach.png" to NotAdded.NotThisAi, refused.last())
    }

    @Test
    fun `on Home a conversation is Home's, and the map its turn opened shows it, going on there with the map's place`() {
        val session = session()
        maker.answers("Made “Oaxaca”.").answers("Added more.")
        val home = chat(session, mapId = null)
        until("loaded") { home.view.value.loaded }

        home.field.setTextAndPlaceCursorAtEnd("Make a map about Oaxaca")
        assertTrue(home.send(Where(TurnPlace(null, null, null))))
        until("answered") { home.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered && !home.working.value }
        val id = home.view.value.conversation!!.id
        assertNull(home.view.value.conversation?.mapId)
        assertEquals(listOf(id), home.view.value.earlier.map { it.id })

        // The map the turn opened shows the conversation in its panel; a question there goes with the map's place, and it stays Home's.
        val trip = chat(session)
        trip.show(id)
        until("shown") { trip.view.value.loaded && trip.view.value.conversation?.id == id }
        trip.field.setTextAndPlaceCursorAtEnd("More ideas")
        assertTrue(trip.send(onTrip))
        until("answered there") { trip.view.value.conversation?.turns?.size == 2 && trip.view.value.conversation?.turns?.last()?.end == TurnEnd.Answered }
        assertEquals("trip", trip.view.value.conversation!!.turns.last().place.mapId)
        assertNull(session.state.value.conversations[id]?.mapId)
        assertTrue(trip.view.value.earlier.none { it.id == id })
    }

    @Test
    fun `a map just made asks its question in a new conversation as the panel opens, with its files, saying the map is new`() {
        val session = session()
        maker.answers("Filled it in.")
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }
        trip.adds("notes.md", "text/markdown", "# Flights".toByteArray())
        val files = trip.added.toList()
        trip.attachments.clear()
        trip.starting.value = AssistantStart("trip", "A trip to Oaxaca, with flights and food", files)

        assertTrue(trip.start(Where(TurnPlace("trip", null, null), "A trip to Oaxaca", newMap = true), trip.starting.value!!))
        assertNull(trip.starting.value)
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered }
        val turn = trip.view.value.conversation!!.turns.single()
        assertEquals("A trip to Oaxaca, with flights and food", turn.asked.text)
        assertEquals(listOf("Document 1.md"), turn.asked.attachments.map { it.name })
        assertTrue(turn.context.contains("This map was just made for this question"))
    }

    /** add_nodes on "trip", leaving it at `after`, from the map as a version was kept of it; `typed` is what the person types just before. */
    private fun adding(after: String = "after", typed: (() -> Unit)? = null) = FakeTool("add_nodes", readOnly = false, kind = StepKind.AddedIdeas) { _, context ->
        typed?.invoke()
        val before = context.beforeChanging("trip")
        revisionNow = Revision(after)
        ToolOutcome(true, "Added 3 ideas.", true, Step(StepKind.AddedIdeas, listOf("Trip"), count = 3, mapId = "trip"), changes = listOf(MapChange("trip", Revision(after), before.revision)))
    }

    @Test
    fun `the map New map made for its question goes to the trash with Undo, through its screen, as a map the turn made`() = runBlocking {
        val session = session(adding())
        maker.calls(call("c1", "add_nodes", "{}")).answers("Filled it in.")
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }
        assertTrue(trip.start(Where(TurnPlace("trip", null, null), "A trip to Oaxaca", newMap = true), AssistantStart("trip", "A trip to Oaxaca", emptyList(), made = Revision("before"))))
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered }
        val id = trip.view.value.conversation!!.id
        val turn = trip.view.value.conversation!!.turns.single()
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true, made = true)), turn.changes)

        // Changed since, it stays, its history from before the turn offered instead.
        assertEquals(UndoOffer(TurnUndo.ChangedSince, "trip"), trip.undoOf(turn, AssistantMapView(Revision("typed"))))

        // As the turn left it, its screen sends it to the trash: nothing is put back on it.
        val screen = AssistantMapView(Revision("after"))
        var trashed = 0
        assertEquals(UndoOffer(TurnUndo.Offered, "trip"), trip.undoOf(turn, screen))
        assertEquals(UndoneTurn(all = true), trip.undo(id, turn, screen, trashHere = { trashed += 1; true }) { error("Put back rather than trashed") })
        assertEquals(1, trashed)
        until("taken back") { session.state.value.conversations[id]?.turns?.single()?.takenBack == true }
    }

    @Test
    fun `New map's map the person typed in after the turn began, before its first change, isn't made by the turn, and Undo puts their words back`() = runBlocking {
        val session = session(adding(typed = { revisionNow = Revision("typed") }))
        maker.calls(call("c1", "add_nodes", "{}")).answers("Filled it in.")
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }
        assertTrue(trip.start(Where(TurnPlace("trip", null, null), "A trip to Oaxaca", newMap = true), AssistantStart("trip", "A trip to Oaxaca", emptyList(), made = Revision("before"))))
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered }
        val id = trip.view.value.conversation!!.id
        val turn = trip.view.value.conversation!!.turns.single()

        // The version kept has their typing: Undo goes back to it, as on any map, and nothing goes to the trash.
        assertEquals(listOf(TurnChange("trip", "100.md", Revision("typed"), Revision("after"), unbroken = true)), turn.changes)
        var putBack = 0
        assertEquals(UndoneTurn(all = true), trip.undo(id, turn, AssistantMapView(Revision("after")), trashHere = { error("Trashed the person's words") }) { putBack += 1; true })
        assertEquals(1, putBack)
    }

    @Test
    fun `New map's question offered again goes as a map it made only while the map is as New map made it`() = runBlocking {
        val session = session(adding())
        maker.calls(call("c1", "add_nodes", "{}")).answers("Filled it in.").calls(call("c2", "add_nodes", "{}")).answers("Filled it in.")

        // As New map made it: the turn makes it.
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }
        trip.offer("A trip to Oaxaca", made = Revision("before"))
        assertTrue(trip.send(onTrip))
        // Ended, and no longer running: the turn's end is written before it stops running, and a map with one running sends nothing.
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered && session.state.value.running.isEmpty() }
        assertTrue(trip.view.value.conversation!!.turns.single().changes.single().made)

        // The person had changed it since Orbit stopped: a change of theirs to put back, not a map to trash.
        revisionNow = Revision("edited")
        val again = chat(session, key = "again")
        until("loaded again") { again.view.value.loaded }
        again.startOver()
        again.offer("A trip to Oaxaca", made = Revision("before"))
        assertTrue(again.send(onTrip))
        until("answered again") { again.view.value.conversation?.turns?.size == 1 && again.view.value.conversation?.turns?.single()?.end == TurnEnd.Answered }
        val change = again.view.value.conversation!!.turns.single().changes.single()
        assertFalse(change.made)
        assertEquals(Revision("edited"), change.before)
    }

    @Test
    fun `New map's question offered again, sent after a suggestion that changed the map, doesn't make the map`() = runBlocking {
        val session = session(adding(after = "after-suggestion"))
        maker.calls(call("c1", "add_nodes", "{}")).answers("Added them.").calls(call("c2", "add_nodes", "{}")).answers("Filled it in.")
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }
        trip.offer("A trip to Oaxaca", made = Revision("before"))

        // A suggestion first: it changes the map, and the question stays in the field, still offered.
        assertTrue(trip.send(onTrip, "More ideas for Trip"))
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered && session.state.value.running.isEmpty() }
        assertFalse(trip.view.value.conversation!!.turns.single().changes.single().made)
        assertEquals("A trip to Oaxaca", trip.field.text.toString())

        // Then what was offered: the map isn't as New map made it any more, so the turn changes it as any other.
        assertTrue(trip.send(onTrip))
        until("answered again") { trip.view.value.conversation?.turns?.size == 2 && trip.view.value.conversation?.turns?.last()?.end == TurnEnd.Answered }
        val last = trip.view.value.conversation!!.turns.last()
        assertTrue(last.context.contains("This map was just made for this question"))
        assertFalse(last.changes.single().made)
        assertEquals(Revision("after-suggestion"), last.changes.single().before)
    }

    @Test
    fun `nothing is sent while a turn runs, or with nothing typed`() {
        val chat = chat(session())
        until("loaded") { chat.view.value.loaded }

        assertFalse(chat.send(onTrip, "   "))
        assertNull(chat.view.value.conversation)
    }

    @Test
    fun `a question waiting shows on the sparkle, and the answer goes on with the turn`() {
        val update = FakeTool("update_node", readOnly = false, asks = { Approval.ChangeOtherMap("budget", "Budget") })
        val session = session(update)
        maker.calls(call("c1", "update_node", """{"map":"budget"}""")).answers("Changed Budget.")
        val chat = chat(session)
        until("loaded") { chat.view.value.loaded }

        assertTrue(chat.send(onTrip, "Change Budget"))
        // The sparkle's flows and the panel's follow the session each on its own: each is waited for.
        until("asking") { chat.asking.value && chat.working.value && chat.view.value.running?.question != null }
        assertEquals(Approval.ChangeOtherMap("budget", "Budget"), chat.view.value.running?.question?.approval)

        chat.answer(yes = true)
        until("answered") { chat.view.value.conversation?.turns?.single()?.end == TurnEnd.Answered && !chat.asking.value && !chat.working.value }
        assertEquals(1, update.ran.size)
    }

    @Test
    fun `a question that can't be sent gives its words and files back to the field, with why`() {
        privateMaps.private += "diary"
        val chat = chat(session(), mapId = "diary")
        until("loaded") { chat.view.value.loaded }
        chat.field.setTextAndPlaceCursorAtEnd("My secret plans")
        chat.adds("plan.txt", "text/plain", "Plans".toByteArray())

        assertTrue(chat.send(Where(TurnPlace("diary", null, null), "Diary")))

        // Given back on the session's thread: the test waits for the words and the files both.
        until("given back") { chat.view.value.unsent != null && chat.field.text.toString() == "My secret plans" && chat.added.isNotEmpty() }
        assertEquals(AssistantError.PrivateMapsOff, chat.view.value.unsent?.error)
        assertEquals(listOf("plan.txt"), chat.added.map { it.name })
        assertTrue(chat.view.value.conversation?.turns.orEmpty().isEmpty())
    }

    @Test
    fun `the AI picked before a conversation begins is the one it begins with`() {
        val session = session()
        maker.answers("Hello.")
        val chat = chat(session)
        until("loaded") { chat.view.value.loaded }

        chat.choose(otherConnection)
        until("picked") { chat.view.value.connection == otherConnection }
        assertTrue(chat.send(onTrip, "Hi"))

        until("begun") { chat.view.value.conversation != null }
        assertEquals(otherConnection.id, chat.view.value.conversation?.connectionId)
    }

    @Test
    fun `another model of an AI connected goes on with the conversation, the chip naming it, and its own model is no pick`() {
        val session = session()
        maker.answers("Hello.").answers("Again.")
        val chat = chat(session)
        until("loaded") { chat.view.value.loaded }

        // Before the conversation begins, it begins with the model picked.
        chat.choose(testConnection, "claude-haiku-5-5")
        until("picked") { chat.view.value.picked == "claude-haiku-5-5" }
        assertEquals(testConnection.copy(model = "claude-haiku-5-5"), chat.view.value.connection)
        assertTrue(chat.send(onTrip, "Hi"))
        // Ended, and no longer running: a map with a turn running sends nothing.
        until("answered") { chat.view.value.conversation?.turns?.lastOrNull()?.end != null && !chat.view.value.mapWorking }
        assertEquals("claude-haiku-5-5", maker.requests.last().model)
        assertEquals(PickedModel(testConnection.id, "claude-haiku-5-5"), chat.view.value.conversation?.model)

        // Its connection's own model is no pick: the chip names the connection again.
        chat.choose(testConnection, testConnection.model)
        until("its own") { chat.view.value.picked == null && chat.view.value.conversation?.model == null }
        assertEquals(testConnection, chat.view.value.connection)
        assertTrue(chat.send(onTrip, "Again"))
        until("answered again") { maker.requests.size == 2 && chat.view.value.conversation?.turns?.lastOrNull()?.end != null }
        assertEquals(testConnection.model, maker.requests.last().model)
    }

    @Test
    fun `as private maps lock, a draft goes with a private map's conversation, and stays on a public map's`() {
        privateMaps.private += "diary"
        val diary = chat(session(), mapId = "diary")
        val trip = chat(session(), mapId = "trip")
        until("loaded") { diary.view.value.loaded && trip.view.value.loaded }
        diary.field.setTextAndPlaceCursorAtEnd("secret draft words")
        diary.adds("plan.txt", "text/plain", "Plans".toByteArray())
        trip.field.setTextAndPlaceCursorAtEnd("flights next week")

        locks.tryEmit(Unit)

        until("forgotten") { diary.field.text.isEmpty() && diary.added.isEmpty() }
        assertEquals("flights next week", trip.field.text.toString())
    }

    @Test
    fun `a question given back unsent as private maps lock doesn't come back into the draft, its files made ready after the lock`() {
        privateMaps.private += "diary"
        val pictures = AtomicInteger()
        val drawingAgain = CompletableDeferred<Unit>()
        val drawnAgain = CompletableDeferred<Unit>()

        // The first picture is drawn at once, as it's added; the second time, as the question comes back, only once the lock is in.
        val slowFiles = AssistantFiles { name, _ ->
            if (pictures.incrementAndGet() > 1) {
                drawingAgain.complete(Unit)
                drawnAgain.await()
            }

            Attachment("${name.substringBeforeLast('.')}.jpg", "image/jpeg", "clean".toByteArray())
        }

        val diary = chat(session(), mapId = "diary", preparing = slowFiles)
        until("loaded") { diary.view.value.loaded }
        diary.field.setTextAndPlaceCursorAtEnd("My secret plans")
        diary.adds("plans.png", "image/png", byteArrayOf(1))
        assertTrue(diary.send(Where(TurnPlace("diary", null, null), "Diary")))
        // Made ready again on the panel's thread, which waits as the test does.
        until("drawing it again") { drawingAgain.isCompleted }

        // Private maps lock while its picture is made ready again: the draft goes, and what was coming back with it.
        privateMaps.lock()
        locks.tryEmit(Unit)
        until("forgotten") { diary.view.value.unsent == null }
        // On the panel's thread, as the test's: done, the picture made ready has come back or not by the time this returns.
        drawnAgain.complete(Unit)

        assertTrue(diary.field.text.isEmpty())
        assertTrue(diary.added.isEmpty())
        assertTrue(diary.askFirst.isEmpty())
    }

    @Test
    fun `one turn at a time on a map, which is the one on show while it runs, and nothing else is sent`() {
        val session = session()
        val running = CompletableDeferred<Unit>()
        maker.hangs("Thinking it over", running)
        val chat = chat(session)
        until("loaded") { chat.view.value.loaded }
        assertTrue(chat.send(onTrip, "Organize Flights"))
        until("it runs, on show") { running.isCompleted && chat.view.value.conversation != null }
        val first = chat.view.value.conversation!!.id

        chat.startOver()
        until("back on the running one") { chat.view.value.conversation?.id == first }
        assertTrue(chat.view.value.mapWorking)
        chat.field.setTextAndPlaceCursorAtEnd("And Food")
        assertFalse(chat.send(onTrip))
        assertEquals("And Food", chat.field.text.toString())

        chat.stop()
        until("stopped") { !chat.view.value.mapWorking }
        assertTrue(chat.send(onTrip, "Now Food"))
    }

    /** A turn that changed `changes` (and made `made`), asked at `started`, ended unless `end` says otherwise. */
    private fun turn(vararg changes: TurnChange, started: Long = 1_000, end: TurnEnd? = TurnEnd.Answered, made: List<String> = emptyList(), takenBack: Boolean = false) = Turn(
        "t1",
        ChatMessage.User("Tidy it"),
        "",
        TurnPlace("trip", null, null),
        started,
        steps = made.mapIndexed { index, id -> TurnStep("c$index", 0, Step(StepKind.MadeMap, listOf("Packing"), mapId = id)) },
        changes = changes.toList(),
        end = end,
        takenBack = takenBack,
    )

    @Test
    fun `Undo is offered while every map the turn changed is as it left it, and nothing else changed it between the turn's changes`() = runBlocking {
        val chat = chat(session())
        val before = revisionOf("# Trip\n")
        val after = revisionOf("# Trip\n\n## Flights\n")
        val onScreen = TurnChange("trip", "100.md", before, after, unbroken = true)
        files["budget"] = "# Budget\n\n## Seats\n"
        val elsewhere = TurnChange("budget", "200.md", revisionOf("# Budget\n"), revisionOf("# Budget\n\n## Seats\n"), unbroken = true)
        val screen = AssistantMapView(after)

        assertEquals(UndoOffer(TurnUndo.Offered, "trip"), chat.undoOf(turn(onScreen, elsewhere), screen))
        // Something changed this map between the turn's changes: Undo would take it back too.
        assertEquals(UndoOffer(TurnUndo.ChangedSince, "trip"), chat.undoOf(turn(onScreen.copy(unbroken = false)), screen))
        // Not known, as for a turn kept before it was recorded: the history, never Undo.
        assertEquals(TurnUndo.ChangedSince, chat.undoOf(turn(onScreen.copy(unbroken = null)), screen).state)
        // Another map changed since: its history is the one offered when this map isn't among the changes.
        files["budget"] = "# Budget\n\n## Seats\n\n## Snacks\n"
        assertEquals(UndoOffer(TurnUndo.ChangedSince, "trip"), chat.undoOf(turn(onScreen, elsewhere), screen))
        assertEquals(UndoOffer(TurnUndo.ChangedSince, "budget"), chat.undoOf(turn(elsewhere), screen))
        // Taken back with its Undo, it says so whatever the maps hold later.
        assertEquals(TurnUndo.Undone, chat.undoOf(turn(onScreen, takenBack = true), screen).state)
        // No version was kept: only the history's own.
        assertEquals(TurnUndo.NoVersion, chat.undoOf(turn(onScreen.copy(version = null)), screen).state)
        // Nothing changed, or the turn still runs.
        assertEquals(TurnUndo.None, chat.undoOf(turn(), screen).state)
        assertEquals(TurnUndo.None, chat.undoOf(turn(onScreen, end = null), screen).state)
    }

    @Test
    fun `Undo puts another map back as its version had it, only while it's still the turn's, and this map through its screen`() = runBlocking {
        val chat = chat(session())
        val now = "# Budget\n\n## Seats\n"
        files["budget"] = now
        versions["budget" to 200L] = "# Budget\n"
        val elsewhere = TurnChange("budget", "200.md", revisionOf("# Budget\n"), revisionOf(now), unbroken = true)
        val onScreen = TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true)
        val screened = mutableListOf<TurnChange>()

        val undone = chat.undo("c", turn(onScreen, elsewhere), AssistantMapView(Revision("after"))) { change ->
            screened += change
            true
        }

        assertTrue(undone.all)
        assertEquals(listOf(onScreen), screened)
        assertEquals(listOf(Triple("budget", "# Budget\n", now)), written)

        // Changed since: nothing is written there, and the screen hears of no other map.
        written.clear()
        files["budget"] = "# Budget\n\n## Seats\n\n## Snacks\n"
        val refused = chat.undo("c", turn(elsewhere), null) { true }
        assertFalse(refused.all)
        assertEquals(listOf("budget"), refused.notBack)
        assertTrue(written.isEmpty())
    }

    @Test
    fun `Undo of a turn that made an idea a map of its own puts the branch back and trashes the new map`() = runBlocking {
        val chat = chat(session())
        files["flights"] = "# Flights\n\n## Outbound\n"
        // As a split records it now, with the text it was made on: its chain holds.
        val source = TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true)
        val made = TurnChange("flights", version = null, before = null, after = revisionOf("# Flights\n\n## Outbound\n"), unbroken = true, made = true)
        val screen = AssistantMapView(Revision("after"))
        val putBack = mutableListOf<TurnChange>()

        assertEquals(TurnUndo.Offered, chat.undoOf(turn(source, made, made = listOf("flights")), screen).state)
        assertEquals(UndoneTurn(all = true), chat.undo("c", turn(source, made, made = listOf("flights")), screen) { putBack += it; true })
        assertEquals(listOf(source), putBack)
        assertEquals(listOf("flights"), trashed)
        // Without it, as a split was recorded before, nothing could be taken back.
        assertEquals(TurnUndo.ChangedSince, chat.undoOf(turn(source.copy(unbroken = null), made, made = listOf("flights")), screen).state)
    }

    @Test
    fun `a made map edited as the rest of its turn is taken back stays, on its screen and from Home`() = runBlocking {
        val now = "# Budget\n\n## Seats\n"
        files["budget"] = now
        versions["budget" to 200L] = "# Budget\n"
        val elsewhere = TurnChange("budget", "200.md", revisionOf("# Budget\n"), revisionOf(now), unbroken = true)

        // On its own screen: edited as the other map goes back, after the Undo looked at it.
        val packing = chat(session(), mapId = "packing")
        val asMade = Revision("as made")
        var onScreen = asMade
        val made = TurnChange("packing", version = null, before = null, after = asMade, unbroken = true, made = true)

        whileWriting = { id ->
            if (id == "budget") {
                onScreen = Revision("edited")
                files["packing"] = "# Packing\n\n## Socks\n"
            }
        }

        val here = packing.undo("c", turn(made, elsewhere, made = listOf("packing")), AssistantMapView(asMade), trashHere = { revision -> onScreen == revision }) { error("Not on screen") }

        assertEquals(UndoneTurn(all = false, stays = listOf("packing")), here)
        assertEquals("# Budget\n", files["budget"])

        // From Home, read from its file: edited just after the Undo read it.
        whileWriting = {}
        files["packing"] = "# Packing\n"
        var reads = 0

        whileReading = { id ->
            if (id == "packing" && ++reads == 2) {
                files["packing"] = "# Packing\n\n## Socks\n"
            }
        }

        val home = chat(session(), mapId = null)
        val fromHome = home.undo("c", turn(made.copy(after = revisionOf("# Packing\n")), made = listOf("packing")), screen = null) { false }

        assertEquals(UndoneTurn(all = false, stays = listOf("packing")), fromHome)
        assertEquals("# Packing\n\n## Socks\n", files["packing"])
        assertTrue(trashed.isEmpty())
    }

    @Test
    fun `a map the turn made goes to the trash with the rest of its Undo, and stays when it changed since, saying so`() = runBlocking {
        val chat = chat(session())
        files["packing"] = "# Packing\n"
        val packing = TurnChange("packing", version = null, before = null, after = revisionOf("# Packing\n"), unbroken = true, made = true)
        val onScreen = TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true)
        val screen = AssistantMapView(Revision("after"))

        // Made, with nothing to go back to: not a missing version.
        assertEquals(TurnUndo.Offered, chat.undoOf(turn(packing, made = listOf("packing")), screen).state)
        assertEquals(UndoneTurn(all = true), chat.undo("c", turn(packing, made = listOf("packing")), screen) { true })
        assertFalse("packing" in files)

        // Changed since the turn made it: it stays, and the rest goes back.
        files["packing"] = "# Packing\n\n## Socks\n"
        assertEquals(TurnUndo.Offered, chat.undoOf(turn(onScreen, packing, made = listOf("packing")), screen).state)
        assertEquals(TurnUndo.ChangedSince, chat.undoOf(turn(packing, made = listOf("packing")), screen).state)
        assertEquals(UndoneTurn(all = false, stays = listOf("packing")), chat.undo("c", turn(onScreen, packing, made = listOf("packing")), screen) { true })
        assertTrue("packing" in files)

        // A map with no version that the turn didn't make is one no version could be kept of.
        assertEquals(TurnUndo.NoVersion, chat.undoOf(turn(packing.copy(made = false)), screen).state)
    }

    @Test
    fun `Undo of a turn that made a map trashes it from Home, and from its own panel through its screen, and only a turn taken back whole says so`() = runBlocking {
        val made = MapChange("packing", Revision("after"), made = true)
        val tool = FakeTool("create_map", readOnly = false) { _, _ -> ToolOutcome(true, "Made it.", true, Step(StepKind.MadeMap, mapId = "packing"), changes = listOf(made)) }

        // A turn on Home made "packing": two turns, one to take back from each place.
        val session = session(tool)
        maker.calls(call("c1", "create_map", "{}")).answers("Made it.").calls(call("c2", "create_map", "{}")).answers("Made it again.")
        val id = session.begin(null)
        assertTrue(session.send(id, "Make a packing list", where = Where(TurnPlace(null, null, null))))
        // Ended, and no longer running: a conversation with a turn running sends nothing.
        until("answered") { session.state.value.conversations[id]?.turns?.lastOrNull()?.end == TurnEnd.Answered && session.state.value.running.isEmpty() }
        assertTrue(session.send(id, "And again", where = Where(TurnPlace(null, null, null))))
        until("answered again") { session.state.value.conversations[id]?.turns?.size == 2 && session.state.value.conversations[id]?.turns?.last()?.end == TurnEnd.Answered }
        val (first, second) = session.state.value.conversations.getValue(id).turns

        // In the made map's own panel, as its screen has it: offered, and the map goes through its screen, not as changed.
        val packing = chat(session, mapId = "packing")
        until("loaded") { packing.view.value.loaded }
        val screen = AssistantMapView(Revision("after"))
        var trashedHere = 0
        assertEquals(TurnUndo.Offered, packing.undoOf(first, screen).state)
        assertEquals(UndoneTurn(all = true), packing.undo(id, first, screen, trashHere = { trashedHere += 1; true }) { error("Not on screen") })
        assertEquals(1, trashedHere)
        until("taken back") { session.state.value.conversations[id]?.turns?.first()?.takenBack == true }

        // A screen that couldn't trash it: it stays, saying so, and the turn isn't taken back.
        assertEquals(UndoneTurn(all = false, notTrashed = listOf("packing")), packing.undo(id, second, screen, trashHere = { false }) { true })
        assertFalse(session.state.value.conversations[id]!!.turns.last().takenBack)

        // From Home, the map is read from its file, and goes to the trash as it is.
        files["packing"] = "# Packing\n"
        val home = chat(session, mapId = null)
        val asLeft = second.copy(changes = second.changes.map { it.copy(after = revisionOf("# Packing\n")) })
        assertEquals(TurnUndo.Offered, home.undoOf(asLeft, screen = null).state)
        assertEquals(UndoneTurn(all = true), home.undo(id, asLeft, screen = null) { false })
        assertFalse("packing" in files)
    }

    @Test
    fun `a turn carried to the map it made is that map's, its question on the map's sparkle, on show there, one turn at a time`() {
        val ask = FakeTool("add_nodes", readOnly = false, asks = { Approval.ChangeOtherMap("trip", "Trip") })
        val session = session(ask)
        maker.calls(call("c1", "add_nodes", """{"map":"trip"}""")).answers("Added them.")
        val home = chat(session, mapId = null)
        until("loaded") { home.view.value.loaded }
        assertTrue(home.send(Where(TurnPlace(null, null, null)), "Make a trip map"))
        until("asking on Home") { home.asking.value }
        val id = home.view.value.conversation!!.id

        // The turn opened "trip": its conversation goes there, the question with it, the panel closed.
        session.carry(id, "trip")
        val trip = chat(session)
        until("asking on the map") { trip.asking.value && trip.working.value && !home.asking.value && !home.working.value }
        until("on show there") { trip.view.value.loaded && trip.view.value.conversation?.id == id && trip.view.value.mapWorking }

        // One turn at a time on the map: nothing else is sent there while it runs.
        trip.startOver()
        assertFalse(trip.send(onTrip, "Something else"))
        until("back on show") { trip.view.value.conversation?.id == id }

        trip.answer(yes = true)
        until("answered") { session.state.value.conversations[id]?.turns?.single()?.end == TurnEnd.Answered && !trip.working.value }
        assertNull(session.state.value.conversations[id]?.mapId)
    }

    @Test
    fun `a map whose change from a conversation deleted meanwhile still lands says it's being changed, and sends nothing until it has landed`() {
        val sent = CompletableDeferred<Unit>()
        val lands = CompletableDeferred<Unit>()

        val add = FakeTool("add_nodes", readOnly = false, asks = { Approval.ChangeOtherMap("trip", "Trip") }) { _, context ->
            context.beforeChanging("trip")
            sent.complete(Unit)
            lands.await()
            ToolOutcome(true, "Added Seats.", true, Step(StepKind.AddedIdeas, mapId = "trip"), changes = listOf(MapChange("trip", Revision("after"))))
        }

        val session = session(add)
        maker.calls(call("c1", "add_nodes", """{"map":"trip"}""")).answers("Here.")
        val home = chat(session, mapId = null)
        until("loaded") { home.view.value.loaded }
        assertTrue(home.send(Where(TurnPlace(null, null, null)), "Add seats to the trip"))
        until("asking on Home") { home.asking.value }
        home.answer(yes = true)
        until("landing") { sent.isCompleted }

        // Deleted while its change lands, as Settings' Delete all, the lock or the map deleted for good do (the panel's own
        // Delete waits for the turn to end): Home is free, the trip isn't.
        home.deleteShown()
        until("deleted") { session.state.value.conversations.isEmpty() && !home.view.value.mapWorking }
        val trip = chat(session)
        until("the trip's field saying it's being changed") { trip.view.value.loaded && trip.view.value.mapWorking && trip.working.value }
        trip.field.setTextAndPlaceCursorAtEnd("What's in it?")
        assertFalse(trip.send(onTrip))
        assertEquals("What's in it?", trip.field.text.toString())

        lands.complete(Unit)
        until("landed") { !trip.view.value.mapWorking && !trip.working.value }
        assertTrue(trip.send(onTrip))
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered }
        assertTrue(session.state.value.list(null).isEmpty())
    }

    @Test
    fun `New map's question that was never asked is offered again in the field, and goes saying the map was just made`() {
        val session = session()
        maker.answers("Filled it in.")
        val trip = chat(session)
        until("loaded") { trip.view.value.loaded }

        trip.offer("A trip to Oaxaca, with flights and food")
        assertEquals("A trip to Oaxaca, with flights and food", trip.field.text.toString())
        assertTrue(trip.send(onTrip))
        until("answered") { trip.view.value.conversation?.turns?.singleOrNull()?.end == TurnEnd.Answered }
        assertTrue(trip.view.value.conversation!!.turns.single().context.contains("This map was just made for this question"))

        // Kept on the device until it's let go, read as often as it's offered.
        val kept = KeptStarts(File(root, "starts"))

        runBlocking {
            kept.keep("trip", "A trip")
            assertEquals("A trip", kept.read("trip")?.text)
            assertEquals("A trip", kept.read("trip")?.text)
            kept.forget("trip")
            assertNull(kept.read("trip"))

            // With the map as New map made it, beside the question, which a version before this one reads as it always did.
            kept.keep("trip", "A trip\nwith food", made = Revision("as-made"))
            assertEquals(setOf("trip"), kept.mapIds())
            assertEquals("trip\nA trip\nwith food", File(root, "starts").listFiles()!!.single { it.name.endsWith(".txt") }.readText())
            val taken = kept.read("trip")!!
            assertEquals("A trip\nwith food", taken.text)
            assertEquals(Revision("as-made"), taken.made)
            kept.forget("trip")
            assertTrue(File(root, "starts").listFiles().orEmpty().isEmpty())
            kept.keep("trip", "A trip", made = Revision("as-made"))
            kept.forget("trip")
            assertTrue(File(root, "starts").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun `after leaving the map or Orbit closing, Undo still knows the person changed the map between the turn's changes, and that it was taken back`() = runBlocking {
        val tool = FakeTool("update_node", readOnly = false) { input, context ->
            context.beforeChanging("trip")
            val step = (input["step"] as? JsonPrimitive)?.content?.toInt() ?: 0
            // The second change didn't start where the first left the map: the person renamed an idea in between.
            val change = if (step == 0) MapChange("trip", Revision("a1"), Revision("before")) else MapChange("trip", Revision("a2"), Revision(if (interleaved) "a1 and a rename" else "a1"))
            ToolOutcome(true, "Changed.", true, Step(StepKind.ChangedIdea, mapId = "trip"), changes = listOf(change))
        }

        for (edited in listOf(true, false)) {
            interleaved = edited
            val first = session(tool)
            maker.calls(call("c1", "update_node", """{"step":"0"}""")).calls(call("c2", "update_node", """{"step":"1"}""")).answers("Done.")
            val id = first.begin("trip")
            assertTrue(first.send(id, "Tidy it", where = onTrip))
            until("answered") { first.state.value.conversations[id]?.turns?.lastOrNull()?.end == TurnEnd.Answered }

            // Kept as it ended, the first session's last write: Orbit has one session, and one written after the Undo below
            // would put the turn back as not taken back.
            until("kept as answered") { runBlocking { ConversationStore(File(root, "assistant")).read("trip", id) }?.turns?.lastOrNull()?.end == TurnEnd.Answered }

            // A new session and panel, as after the map was left, or Android closed Orbit.
            val reopened = session(tool)
            val chat = chat(reopened, mapId = "trip", key = "reopened-$edited")
            until("loaded") { chat.view.value.conversation?.id == id }
            val turn = chat.view.value.conversation!!.turns.single()
            val screen = AssistantMapView(Revision("a2"))

            if (edited) {
                assertEquals(UndoOffer(TurnUndo.ChangedSince, "trip"), chat.undoOf(turn, screen))
                // Undo is refused, never taking the rename back.
                assertFalse(chat.undo(id, turn, screen) { error("Not to be taken back") }.all)
            } else {
                assertEquals(TurnUndo.Offered, chat.undoOf(turn, screen).state)
                assertTrue(chat.undo(id, turn, screen) { true }.all)

                // Taken back, it's kept so: read again, it says so, even with the map as the turn left it again.
                val again = chat(session(tool), mapId = "trip", key = "again")
                until("loaded again") { again.view.value.conversation?.id == id }
                assertEquals(TurnUndo.Undone, again.undoOf(again.view.value.conversation!!.turns.single(), screen).state)
            }

            root.resolve("assistant").deleteRecursively()
        }
    }

    /** Whether the person changed the map between the turn's changes, in the test that reopens. */
    private var interleaved = false
}
