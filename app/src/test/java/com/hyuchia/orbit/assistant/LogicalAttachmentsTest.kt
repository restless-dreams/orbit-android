package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.assistant.ScriptedMaker.Companion.call
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** A model that sees pictures but doesn't read PDFs, as a maker's list can say of one chosen from "more models". */
private val picturesOnly = testConnection.copy(model = "claude-pictures-only", listed = ListedModel("claude-pictures-only", pictures = true, pdfs = false))

/** A model that reads neither pictures nor PDFs: text alone. */
private val textOnly = testConnection.copy(model = "claude-text-only", listed = ListedModel("claude-text-only", pictures = false, pdfs = false))

/**
 * The files people add to a conversation stay as they added them, whatever
 * model it goes on with, and each request takes of them what its model
 * reads: two PDFs keep their names, their pairs and their own aliases as
 * they go as pages to a model that doesn't read PDFs; a picture in the
 * history, or in a tool's result, never goes to a model switched to one
 * that doesn't see pictures. A question's `onKept` runs once it's kept, and
 * a conversation no screen shows leaves memory once it's idle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogicalAttachmentsTest {
    private val root: File = Files.createTempDirectory("orbit-logical-attachments").toFile()
    private val maker = ScriptedMaker()
    private val makers = FakeMakers(client = maker)
    private val privateMaps = FakePrivateMaps()
    private val scopes = mutableListOf<CoroutineScope>()
    private var allowed = everything

    /** How many times a PDF was drawn as pages. */
    private val drawn = AtomicInteger()

    /** Each PDF as one page of its own, named as Android's renderer names them. */
    private val pages = PdfPages { pdf ->
        drawn.incrementAndGet()
        listOf(Attachment("${pdf.name.substringBeforeLast('.')}, page 1.jpg", "image/jpeg", pdf.bytes.reversedArray()))
    }

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        root.deleteRecursively()
    }

    private fun TestScope.store() = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler))

    private fun TestScope.session(tools: List<AssistantTool> = emptyList(), store: ConversationStore = store()): AssistantSession {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

        return AssistantSession(
            scope = scope,
            makers = makers,
            tools = ToolSet { _, _ -> tools },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { mapId -> BeforeChange(mapId, "100.md", Revision("before")) },
            allowances = { allowed },
            store = store,
            privateMaps = privateMaps,
            pdfPages = pages,
        )
    }

    /** A PDF made ready as the panel makes one, once the person said yes to it. */
    private suspend fun pdf(name: String, bytes: String): PreparedFile =
        (AssistantFiles { _, _ -> null }.prepare(name, "application/pdf", bytes.toByteArray()) { true } as ForTheAi.AsItIs).file

    /** A picture made ready as the panel makes one: drawn again, as a JPEG. */
    private suspend fun picture(name: String): PreparedFile =
        (AssistantFiles { _, bytes -> Attachment("clean.jpg", "image/jpeg", bytes) }.prepare(name, "image/png", byteArrayOf(1, 2, 3)) { true } as ForTheAi.Ready).file

    private fun user(request: TurnRequest): List<ChatMessage.User> = request.messages.filterIsInstance<ChatMessage.User>()

    @Test
    fun `two PDFs sent as pages keep their own names, their pairs and their own aliases, each drawn once`() = runTest {
        makers.connection = picturesOnly
        val session = session()
        maker.answers("Read the first.").answers("Read the second.")

        val id = session.begin("trip")
        assertTrue(session.send(id, "Read the first", listOf(pdf("first.pdf", "%PDF-first")), onTrip))
        advanceUntilIdle()
        assertTrue(session.send(id, "Read the second", listOf(pdf("second.pdf", "%PDF-second")), onTrip))
        advanceUntilIdle()

        // The conversation keeps each PDF as the person added it, under a name of its own, paired with their file.
        val turns = session.state.value.conversations.getValue(id).turns
        assertEquals(listOf(listOf("Document 1.pdf"), listOf("Document 2.pdf")), turns.map { turn -> turn.asked.attachments.map { it.name } })
        assertEquals(listOf("first.pdf", "second.pdf"), turns.map { turn -> turn.asked.ownOf(turn.asked.attachments.single())?.name })
        assertEquals(listOf("Document 1.pdf", "Document 2.pdf"), turns.flatMap { turn -> turn.asked.added.map { it.name } })

        // Each request sends their pages, saying whose they are; the first PDF's are drawn once, however many requests send it.
        val second = user(maker.requests.last())
        assertEquals(listOf("Document 1, page 1.jpg", "Document 2, page 1.jpg"), second.flatMap { message -> message.attachments.map { it.name } })
        assertTrue(second.last().text.contains("“Document 2.pdf” goes as pictures of its first 1 pages"))
        assertTrue(second.flatMap { it.attachments }.none { it.isPdf })
        assertEquals(2, drawn.get())

        // Kept and read again, it's still the person's PDFs, which a model that reads PDFs gets as they are.
        val reopened = session(store = store())
        assertNotNull(reopened.open("trip", id))
        makers.connection = testConnection
        maker.answers("Both read.")
        assertTrue(reopened.send(id, "Compare them", where = onTrip))
        advanceUntilIdle()
        assertEquals(listOf("Document 1.pdf", "Document 2.pdf"), user(maker.requests.last()).flatMap { message -> message.attachments.map { it.name } })
        assertEquals(listOf("%PDF-first", "%PDF-second"), user(maker.requests.last()).flatMap { message -> message.attachments.map { it.bytes.decodeToString() } })
    }

    @Test
    fun `a PDF a version before this one left as its pages doesn't give its name to the next`() = runTest {
        val session = session()
        maker.answers("Read it.")
        val id = session.begin("trip")
        val pagesLeft = Turn(
            id = "earlier",
            asked = ChatMessage.User(
                "Read it",
                listOf(Attachment("Document 1, page 1.jpg", "image/jpeg", byteArrayOf(9))),
                listOf(Attachment("first.pdf", "application/pdf", "%PDF".toByteArray(), sentAs = "Document 1.pdf")),
            ),
            context = "",
            place = onTrip.place,
            started = 1_000,
            end = TurnEnd.Answered,
        )

        store().write(Conversation(id, "trip", 1_000, null, turns = listOf(pagesLeft)))
        val reopened = session(store = store())
        assertNotNull(reopened.open("trip", id))
        assertTrue(reopened.send(id, "And this one", listOf(pdf("second.pdf", "%PDF")), onTrip))
        advanceUntilIdle()

        val asked = reopened.state.value.conversations.getValue(id).turns.last().asked
        assertEquals(listOf("Document 2.pdf"), asked.attachments.map { it.name })
        assertEquals("second.pdf", asked.ownOf(asked.attachments.single())?.name)
    }

    @Test
    fun `switched to a model that doesn't see pictures, the history's pictures and a tool's stay behind, said in words`() = runTest {
        val look = FakeTool("look") { _, _ -> ToolOutcome(true, "Here it is.", false, Step(StepKind.ReadMap), attachments = listOf(Attachment("idea.png", "image/png", byteArrayOf(4)))) }
        val session = session(listOf(look))
        maker.calls(call("c1", "look")).answers("A beach.").answers("Without pictures.")

        val id = session.begin("trip")
        assertTrue(session.send(id, "What's this?", listOf(picture("beach.png")), onTrip))
        advanceUntilIdle()

        // While the model sees pictures, they go.
        assertEquals(listOf("Photo 1.jpg"), user(maker.requests.first()).single().attachments.map { it.name })
        assertEquals(listOf("idea.png"), (maker.requests.last().messages.last() as ChatMessage.ToolResults).results.single().attachments.map { it.name })

        // The model chip switches to one that doesn't: nothing of the pictures' bytes goes, and the AI is told they weren't sent.
        makers.connection = textOnly
        assertTrue(session.send(id, "And now?", where = onTrip))
        advanceUntilIdle()
        val request = maker.requests.last()
        assertTrue(request.messages.filterIsInstance<ChatMessage.User>().all { it.attachments.isEmpty() })
        assertTrue(request.messages.filterIsInstance<ChatMessage.ToolResults>().all { message -> message.results.all { it.attachments.isEmpty() } })
        assertTrue(user(request).first().text.contains("“Photo 1.jpg” (image/jpeg) wasn't sent"))
        assertTrue((request.messages.first { it is ChatMessage.ToolResults } as ChatMessage.ToolResults).results.single().text.contains("“idea.png” (image/png) wasn't sent"))

        // The conversation still has them, for the bubble, and for a model that sees pictures again.
        val turns = session.state.value.conversations.getValue(id).turns
        assertEquals(listOf("Photo 1.jpg"), turns.first().asked.attachments.map { it.name })
        assertEquals(listOf("beach.png"), turns.first().asked.originals.map { it.name })
    }

    @Test
    fun `a question's onKept runs once it's kept with its conversation, never for one given back unsent`() = runTest {
        val session = session()
        val kept = mutableListOf<String>()
        maker.answers("Done.")

        val id = session.begin("trip")
        assertTrue(session.send(id, "Fill it in", where = onTrip, onKept = { kept += "trip" }))
        assertTrue(kept.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("trip"), kept)
        assertTrue(store().summaries("trip").any { it.id == id })

        // On a private map, with private maps off, it's given back unsent: nothing is kept, and nothing follows.
        privateMaps.private += "secret"
        val unsent = session.begin("secret")
        assertTrue(session.send(unsent, "Fill it in", where = Where(TurnPlace("secret", null, null)), onKept = { kept += "secret" }))
        advanceUntilIdle()
        assertNotNull(session.state.value.unsent[unsent])
        assertEquals(listOf("trip"), kept)

        // Allowed, a private map's conversation is kept only in memory, which is as far as it's kept.
        allowed = everything.copy(privateMaps = true)
        maker.answers("Done privately.")
        val private = session.begin("secret")
        assertTrue(session.send(private, "Fill it in", where = Where(TurnPlace("secret", null, null)), onKept = { kept += "private" }))
        advanceUntilIdle()
        assertEquals(listOf("trip", "private"), kept)
    }

    @Test
    fun `a question whose conversation couldn't be written stays to be let go until it's written at its next turn`() = runTest {
        // Where the conversations go is a file, not a folder, as when storage fails: nothing is written.
        val blocked = File(root, "blocked").apply { writeText("") }
        val session = session(store = ConversationStore(File(blocked, "assistant"), StandardTestDispatcher(testScheduler)))
        val kept = mutableListOf<String>()
        maker.answers("Done.")

        val id = session.begin("trip")
        assertTrue(session.send(id, "Fill it in", where = onTrip, onKept = { kept += "first" }))
        advanceUntilIdle()
        assertEquals(TurnEnd.Answered, session.state.value.conversations[id]?.turns?.last()?.end)
        assertTrue("not written, so not kept", kept.isEmpty())

        // Storage back, the next turn writes the conversation, and both questions are kept with it.
        blocked.delete()
        maker.answers("Done again.")
        assertTrue(session.send(id, "And the rest", where = onTrip, onKept = { kept += "second" }))
        advanceUntilIdle()
        assertEquals(listOf("first", "second"), kept)
    }

    @Test
    fun `a conversation no screen shows leaves memory with its files once it's idle, and is read again when it's opened`() = runTest {
        val session = session()
        val panel = Any()
        val other = Any()
        val started = CompletableDeferred<Unit>()
        maker.hangs("Thinking", started)

        val id = session.begin("trip")
        session.showing(panel, id)
        assertTrue(session.send(id, "Look at this", listOf(picture("beach.png")), onTrip))
        runCurrent()
        started.await()

        // Its screen goes while its turn runs: it stays, until the turn ends.
        session.left(panel)
        assertNotNull(session.state.value.conversations[id])
        session.stop(id)
        advanceUntilIdle()
        assertNull(session.state.value.conversations[id])
        assertEquals(listOf(id), session.state.value.list("trip").map { it.id })

        // Opened again, it's read whole, its files with it; shown by two screens, it stays until both go.
        val again = session.reopen(id)
        assertEquals(listOf("beach.png"), again?.turns?.single()?.asked?.originals?.map { it.name })
        session.showing(panel, id)
        session.showing(other, id)
        session.left(panel)
        assertNotNull(session.state.value.conversations[id])
        session.showing(other, null)
        assertNull(session.state.value.conversations[id])

        // A private conversation lives only in memory: it stays until private maps lock.
        allowed = everything.copy(privateMaps = true)
        privateMaps.private += "secret"
        maker.answers("Done.")
        val private = session.begin("secret")
        session.showing(panel, private)
        assertTrue(session.send(private, "Read it", where = Where(TurnPlace("secret", null, null))))
        advanceUntilIdle()
        session.left(panel)
        assertFalse(session.state.value.conversations[private] == null)
    }
}
