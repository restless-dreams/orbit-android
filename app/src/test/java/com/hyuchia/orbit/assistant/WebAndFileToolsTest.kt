package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.MEDIA_DIRECTORY
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MediaRefusedException
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.Locale

/** Everything a person can let the assistant do. */
private val EVERYTHING = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = true)

/** The test's own web server, on this computer: the one address these tests let count as public. */
private val SERVER = InetAddress.getByName("127.0.0.1")

/**
 * The app's own tools for the web and files: a page read only when the
 * conversation brought its address, on the public internet, a few a turn,
 * and never once a conversation has read a private map; a map's pictures
 * and files shown to the AI, a file Orbit can't clean asked about first;
 * and files and pictures put on ideas as adding them by hand does.
 */
class WebAndFileToolsTest {
    private val files: File = Files.createTempDirectory("orbit-web-tools").toFile()
    private var now = 1_700_000_000_000L

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val words = FileWords(Locale.US)
    private val maps = MapRepository(File(files, "maps"), File(files, "trash"), starters, words, clock = { now }).also { runBlocking { it.load() } }
    private val view = MutableStateFlow(PrivateView(locked = false))
    private val catalog = MapToolCatalog.read(File("src/main/assets/map/map-tools.json").readText())
    private val server = httpsServer().also { it.start(SERVER, 0) }

    /** The spare page's run on a map of headings: update_node puts a picture on its last line; anything else reads. */
    private val runner = MapToolRunner { markdown, name, input, _ ->
        when (name) {
            "update_node" -> {
                val src = input["image"]?.jsonObject?.get("src")?.jsonPrimitive?.content
                MapToolAnswer(ok = true, text = "Changed #gate.", changed = true, nodes = listOf("gate"), names = listOf("Gate"), markdown = "$markdown![]($src)\n")
            }
            else -> MapToolAnswer(ok = true, text = "The map has 1 node.")
        }
    }

    private val tools = MapTools(lazyOf(catalog), maps, view, MapToolsOnText(maps, runner))

    /** What came into maps: pictures and files, by map. */
    private val pictures = mutableListOf<Pair<String, ByteArray>>()

    private val filed = mutableListOf<Pair<String, String>>()

    private val media = object : MapMediaIn {
        override suspend fun picture(mapId: String, bytes: ByteArray): String {
            pictures += mapId to bytes
            return "$MEDIA_DIRECTORY/picture-${pictures.size}.jpg"
        }

        override suspend fun file(mapId: String, name: String, type: String?, bytes: ByteArray): MapFile {
            filed += mapId to name
            return MapFile("$MEDIA_DIRECTORY/file-$name", name, type, bytes.size.toLong())
        }
    }

    /** Pictures for the AI, drawn again: here, marked as drawn. */
    private val drawn = PicturesForTheAi { name, bytes -> Attachment("drawn-$name", "image/jpeg", byteArrayOf(9) + bytes) }

    private val names = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = if (hostname == "public.example") listOf(SERVER) else Dns.SYSTEM.lookup(hostname)
    }
    private val web = WebPages(dns = names, isPublic = { it == SERVER || PublicAddresses.isPublic(it) }, seconds = 5, tls = TRUSTING)
    private val app = AppTools(tools, maps, view, null, runner, MapOpenings(), words, web = web, media = media, pictures = drawn, screenWait = 10)

    @After
    fun cleanUp() {
        server.shutdown()
        files.deleteRecursively()
    }

    private fun address(path: String) = "https://public.example:${server.port}$path"

    /** A turn's context: its place, what it may do, the addresses it saw, the conversation's files, and what it touched. */
    private inner class Turn(
        mapId: String?,
        override var allowances: Allowances = EVERYTHING,
        private val addresses: Set<String> = emptySet(),
        private val added: List<Attachment> = emptyList(),

        /** Files the conversation names otherwise than they're named, as it names every file now: "Document 1.pdf". */
        private val named: List<AddedFile> = emptyList(),

        /** What the turn's tools have counted, kept when they're made again for less. */
        val memory: TurnMemory = TurnMemory(),
    ) : ToolCallContext {
        override val place = TurnPlace(mapId, focusId = null, subjectId = null)
        val touched = mutableListOf<Triple<String, Boolean, Boolean>>()
        val offered = app.tools(place, allowances, memory)
        private val versions = TurnVersions(tools::keepVersion)

        override suspend fun beforeChanging(mapId: String) = versions.beforeChanging(mapId)

        override fun touched(mapId: String, changed: Boolean, private: Boolean) {
            touched += Triple(mapId, changed, private)
        }

        override fun seen(address: String): Boolean = address in addresses

        override fun files(): List<AddedFile> = added.map { AddedFile(it.name, it) } + named

        /** What the AI connected takes in a tool's result: here, pictures, PDFs and text, unless a test says otherwise. */
        var takes: (String) -> Boolean = { it.startsWith("image/") || it == "application/pdf" || it.startsWith("text/") }

        override fun reads(mediaType: String): Boolean = takes(mediaType)

        override var private = false

        override fun approved(mapId: String): Boolean = true

        fun names(): List<String> = offered.map { it.definition.name }

        fun tool(name: String): AssistantTool = offered.first { it.definition.name == name }

        suspend fun run(name: String, vararg fields: Pair<String, Any>): ToolOutcome = tool(name).run(input(*fields), this)
    }

    private fun input(vararg fields: Pair<String, Any>): JsonObject =
        JsonObject(fields.associate { (key, value) -> key to if (value is Int) JsonPrimitive(value) else JsonPrimitive(value.toString()) })

    private fun page(body: String, type: String = "text/html; charset=utf-8") = MockResponse().setHeader("Content-Type", type).setBody(body)

    /** A map with a picture and a PDF of its own, in its folder. */
    private fun trip(private: Boolean = false): String = runBlocking {
        val text = "# Trip\n\n## Gate\n![Gate](media/gate.jpg)\n\n## Tickets\n<!-- orbit\nfiles:\n  - src: media/file-boarding-pass.pdf\n    name: \"Boarding pass.pdf\"\n-->\n"
        val id = maps.add(text, isPrivate = private)
        File(maps.folder(id), "$MEDIA_DIRECTORY/gate.jpg").apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3))
        File(maps.folder(id), "$MEDIA_DIRECTORY/file-boarding-pass.pdf").writeBytes("%PDF-1.7".toByteArray())
        id
    }

    @Test
    fun `the web tools are offered only while the web is let in, so a conversation that reads a private map loses them`() {
        val trip = trip()
        val on = Turn(trip).names()
        assertTrue(on.containsAll(listOf("web_fetch", "picture_from_web", "look_at", "attach_to_idea")))

        val off = Turn(trip, EVERYTHING.copy(web = false)).names()
        assertFalse("web_fetch" in off || "picture_from_web" in off)
        assertTrue("look_at" in off && "attach_to_idea" in off)

        // On Home, with no map in reach, the web alone.
        assertEquals(listOf("web_fetch"), Turn(null, EVERYTHING.copy(readOtherMaps = false, changeOtherMaps = false)).names())
    }

    @Test
    fun `web_fetch reads only an address the conversation brought, exactly as written`() = runBlocking {
        val trip = trip()
        val unseen = Turn(trip).run("web_fetch", "url" to address("/guide"))

        assertFalse(unseen.ok)
        assertTrue(unseen.text, "didn't come from this conversation" in unseen.text)
        assertEquals(0, server.requestCount)

        server.enqueue(page("<title>Guide</title><main><h1>Oaxaca</h1><p>${"Mole. ".repeat(50)}</p><a href=\"/hotels\">Hotels</a></main>"))
        val read = Turn(trip, addresses = setOf(address("/guide"))).run("web_fetch", "url" to address("/guide"))

        assertTrue(read.text, read.ok)
        assertTrue(read.text, read.text.startsWith("Title: Guide\nAddress: ${address("/guide")}\n\n# Oaxaca"))
        // Its links come whole, so the conversation has them as the page has them.
        assertTrue(read.text, "[Hotels](${address("/hotels")})" in read.text)
        assertEquals(Step(StepKind.ReadPage, listOf("Guide")), read.step)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `web_fetch never reaches this phone or the local network, even an address the conversation brought`() = runBlocking {
        val local = listOf("http://192.168.1.1/admin", "http://127.0.0.2:${server.port}/", "http://[fd00::1]/")
        val turn = Turn(trip(), addresses = local.toSet())

        for (address in local) {
            val refused = turn.run("web_fetch", "url" to address)
            assertFalse(refused.ok)
            assertTrue(refused.text, "never reads" in refused.text)
        }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a turn reads at most a few pages, and goes on reading a long one without asking for it again`() = runBlocking {
        val addresses = (1..PAGES_A_TURN + 1).map { address("/page-$it") }
        val turn = Turn(trip(), addresses = addresses.toSet())
        server.enqueue(page("x".repeat(PAGE_CHARACTERS + 10), "text/plain"))
        repeat(PAGES_A_TURN - 1) { server.enqueue(page("<p>Page</p>")) }

        val long = turn.run("web_fetch", "url" to addresses[0])
        assertTrue(long.text, "start: $PAGE_CHARACTERS" in long.text)
        val rest = turn.run("web_fetch", "url" to addresses[0], "start" to PAGE_CHARACTERS)
        assertTrue(rest.text, rest.text.endsWith("xxxxxxxxxx"))

        addresses.drop(1).take(PAGES_A_TURN - 1).forEach { assertTrue(turn.run("web_fetch", "url" to it).ok) }
        val past = turn.run("web_fetch", "url" to addresses.last())

        assertFalse(past.ok)
        assertTrue(past.text, "ask the person" in past.text)
        assertEquals(PAGES_A_TURN, server.requestCount)
    }

    @Test
    fun `tools made again for less in the same turn go on counting its pages`() = runBlocking {
        val trip = trip()
        val addresses = (1..PAGES_A_TURN + 1).map { address("/page-$it") }
        val before = Turn(trip, addresses = addresses.toSet())
        repeat(PAGES_A_TURN) { server.enqueue(page("<p>Page</p>")) }
        addresses.take(PAGES_A_TURN).forEach { assertTrue(before.run("web_fetch", "url" to it).ok) }

        // The person turns off changing other maps: the turn's tools are made again, and keep what it read.
        val after = Turn(trip, allowances = EVERYTHING.copy(changeOtherMaps = false), addresses = addresses.toSet(), memory = before.memory)
        val past = after.run("web_fetch", "url" to addresses.last())

        assertFalse(past.ok)
        assertTrue(past.text, "ask the person" in past.text)
        assertEquals(PAGES_A_TURN, server.requestCount)
        assertTrue(after.run("web_fetch", "url" to addresses.first()).ok)
        assertEquals(PAGES_A_TURN, server.requestCount)
    }

    @Test
    fun `a picture from the web comes into the map cleaned, and onto the idea through Orbit's own update_node`() = runBlocking {
        val trip = trip()
        val picture = address("/market.png")
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(byteArrayOf(7, 7))))

        assertFalse(Turn(trip).run("picture_from_web", "node_id" to "gate", "url" to picture).ok)
        assertEquals(0, server.requestCount)

        val set = Turn(trip, addresses = setOf(picture)).run("picture_from_web", "node_id" to "gate", "url" to picture)
        assertTrue(set.text, set.ok)
        assertEquals(StepKind.SetPicture, set.step.kind)
        assertEquals(listOf(7.toByte(), 7.toByte()), pictures.single().second.toList())
        assertTrue(maps.read(trip).endsWith("![](media/picture-1.jpg)\n"))
        assertEquals(trip, set.changes.single().mapId)

        server.enqueue(page("<p>Not a picture</p>"))
        assertTrue(Turn(trip, addresses = setOf(address("/page"))).run("picture_from_web", "node_id" to "gate", "url" to address("/page")).text.contains("not a picture"))
    }

    @Test
    fun `a picture or a file goes on another map's idea only while the assistant may change other maps`() = runBlocking {
        val trip = trip()
        val budget = runBlocking { maps.add("# Budget\n\n## Gate\n") }
        val picture = address("/market.png")
        val photo = Attachment("market.jpg", "image/jpeg", byteArrayOf(4))

        for (allowed in listOf(EVERYTHING.copy(changeOtherMaps = false), EVERYTHING.copy(readOtherMaps = false, changeOtherMaps = false))) {
            val turn = Turn(trip, allowed, addresses = setOf(picture), added = listOf(photo))
            assertTrue(turn.run("picture_from_web", MAP_FIELD to budget, "node_id" to "gate", "url" to picture).text.contains("only this map"))
            assertTrue(turn.run("attach_to_idea", MAP_FIELD to budget, "node_id" to "gate", "file" to "market.jpg").text.contains("only this map"))
        }

        assertEquals(0, server.requestCount)
        assertTrue(pictures.isEmpty())
        assertEquals("# Budget\n\n## Gate\n", maps.read(budget))
        assertEquals(Approval.ChangeOtherMap(budget, "Budget"), Turn(trip).let { it.tool("attach_to_idea").approval(input(MAP_FIELD to budget, "node_id" to "gate", "file" to "market.jpg"), it) })
    }

    @Test
    fun `look_at shows a map's own picture drawn again, and asks before a file Orbit can't clean`() = runBlocking {
        val trip = trip()
        val turn = Turn(trip)

        assertNull(turn.tool("look_at").approval(input("file" to "media/gate.jpg"), turn))
        val picture = turn.run("look_at", "file" to "media/gate.jpg")
        assertTrue(picture.text, picture.ok)
        assertEquals("drawn-gate.jpg", picture.attachments.single().name)
        assertEquals(StepKind.LookedAtPicture, picture.step.kind)

        assertEquals(Approval.SendUncleaned("Boarding pass.pdf", UncleanedKind.Document), turn.tool("look_at").approval(input("file" to "media/file-boarding-pass.pdf"), turn))
        val pdf = turn.run("look_at", "file" to "media/file-boarding-pass.pdf")
        assertEquals("application/pdf", pdf.attachments.single().mediaType)
        assertEquals(StepKind.ReadFile, pdf.step.kind)

        // Only the map's own files, never another of the phone's.
        File(maps.folder(trip), "$MEDIA_DIRECTORY/unlisted.jpg").writeBytes(byteArrayOf(1))
        assertFalse(turn.run("look_at", "file" to "media/unlisted.jpg").ok)
        assertFalse(turn.run("look_at", "file" to "media/../map.md").ok)
    }

    @Test
    fun `look_at on another map, while the person lets the assistant read only this one, says it isn't allowed`() = runBlocking {
        val trip = trip()
        val budget = runBlocking { maps.add("# Budget\n\n## Gate\n") }

        val kept = Turn(budget, EVERYTHING.copy(readOtherMaps = false, changeOtherMaps = false)).run("look_at", MAP_FIELD to trip, "file" to "media/gate.jpg")

        assertFalse(kept.ok)
        assertEquals(StepFailure.NotAllowed, kept.step.failure)
        assertTrue(kept.attachments.isEmpty())
    }

    @Test
    fun `look_at answers for a private map out of reach exactly as for one that isn't here`() = runBlocking {
        val journal = trip(private = true)
        view.value = PrivateView(locked = true)
        val home = Turn(null)

        val locked = home.run("look_at", MAP_FIELD to journal, "file" to "media/gate.jpg")
        val missing = home.run("look_at", MAP_FIELD to "nowhere", "file" to "media/gate.jpg")
        assertEquals(missing.text.replace("nowhere", journal), locked.text)
        assertNull(locked.step.mapId)
        assertNull(home.tool("look_at").approval(input(MAP_FIELD to journal, "file" to "media/file-boarding-pass.pdf"), home))
        assertTrue(home.touched.isEmpty())
    }

    @Test
    fun `attach_to_idea puts the conversation's picture on an idea, and a file among an idea's files on screen`() = runBlocking {
        val trip = trip()
        val photo = Attachment("market.jpg", "image/jpeg", byteArrayOf(4))
        val plan = Attachment("plan.pdf", "application/pdf", "%PDF".toByteArray())
        val turn = Turn(trip, added = listOf(photo, plan))

        val set = turn.run("attach_to_idea", "node_id" to "gate", "file" to "market.jpg")
        assertTrue(set.text, set.ok)
        assertEquals(StepKind.SetPicture, set.step.kind)
        assertEquals(trip to listOf<Byte>(4), pictures.single().let { it.first to it.second.toList() })

        val offScreen = turn.run("attach_to_idea", "node_id" to "gate", "file" to "plan.pdf")
        assertTrue(offScreen.text, "open_map" in offScreen.text)
        assertTrue(filed.isEmpty())

        val attached = mutableListOf<Pair<String, MapFile>>()

        tools.showing(
            trip,
            object : ScreenMapTools {
                override suspend fun text() = maps.read(trip)

                override suspend fun takesChanges() = true

                override suspend fun saveTyping() = true

                override suspend fun trial(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

                override suspend fun run(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

                override suspend fun idea(given: String) = ScreenIdea("gate", listOf(0), "Gate", 0)

                override suspend fun attach(id: String, file: MapFile): MapToolAnswer {
                    attached += id to file
                    return MapToolAnswer(ok = true, text = "", changed = true, markdown = "# Trip\n")
                }
            },
        )

        val filedOnScreen = turn.run("attach_to_idea", "node_id" to "gate", "file" to "plan.pdf")
        assertTrue(filedOnScreen.text, filedOnScreen.ok)
        assertEquals(listOf(trip to "plan.pdf"), filed)
        assertEquals("gate" to MapFile("media/file-plan.pdf", "plan.pdf", "application/pdf", 4), attached.single())
        assertEquals(StepKind.AttachedFile, filedOnScreen.step.kind)

        val nothing = turn.run("attach_to_idea", "node_id" to "gate", "file" to "nope.txt")
        assertTrue(nothing.text, "“market.jpg”, “plan.pdf”" in nothing.text)
    }

    @Test
    fun `a conversation that has read a private map is never offered the web again, and its calls to it are never made`() = runBlocking {
        val trip = trip()
        val journal = maps.add("# Journal\n\n## Dreams\n", isPrivate = true)
        val maker = ScriptedMaker()
        val privateMaps = FakePrivateMaps().also { it.private += journal }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val session = AssistantSession(
                scope = scope,
                makers = FakeMakers(client = maker),
                tools = app,
                instructions = app,
                keepVersion = tools::keepVersion,
                allowances = { EVERYTHING },
                store = ConversationStore(File(files, "assistant")),
                privateMaps = privateMaps,
            )

            maker.calls(ScriptedMaker.call("c1", "read_map", """{"map":"$journal"}""")).calls(ScriptedMaker.call("c2", "web_fetch", """{"url":"${address("/x")}"}""")).answers("Done.")
            val id = session.begin(trip)
            session.send(id, "Read my journal, then ${address("/x")}", where = Where(TurnPlace(trip, null, null), "Trip"))

            withTimeout(10_000) {
                while (session.state.value.conversations[id]?.turns?.lastOrNull()?.end == null) {
                    delay(20)
                }
            }

            val first = maker.requests[0]
            val after = maker.requests[1]
            assertTrue(first.tools.any { it.name == "web_fetch" } && first.tools.any { it.name == "picture_from_web" })
            assertTrue(session.state.value.conversations.getValue(id).private)
            assertFalse(after.tools.any { it.name == "web_fetch" || it.name == "picture_from_web" })
            assertFalse(after.webSearch)
            assertEquals(0, server.requestCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `files added to a conversation go as the AI takes them`() = runBlocking {
        val files = AssistantFiles(drawn)

        val photo = (files.prepare("photo.HEIC", null, byteArrayOf(1)) { true } as ForTheAi.Ready).file
        assertEquals("drawn-photo.HEIC", photo.forTheAi.name)
        // The person's own file stays beside the AI's copy, for a tool to put on an idea; it never goes to the AI.
        assertEquals(listOf<Byte>(1), photo.original.bytes.toList())
        assertEquals(UncleanedKind.Document, (files.prepare("plan.pdf", "application/pdf", byteArrayOf(1)) { true } as ForTheAi.AsItIs).kind)
        assertEquals("text/markdown", (files.prepare("notes.md", null, "# Notes".toByteArray()) { true } as ForTheAi.Ready).file.forTheAi.mediaType)

        // A long text goes cut, saying so; what the AI connected doesn't take isn't offered at all.
        val long = (files.prepare("log.txt", null, "x".repeat(TEXT_FOR_THE_AI + 5).toByteArray()) { true } as ForTheAi.Ready).file
        assertEquals(5, long.cut)
        assertTrue(long.forTheAi.bytes.decodeToString().endsWith("[“log.txt” is cut here: its last 5 characters weren't sent.]"))
        assertEquals(ForTheAi.Refused(NotForTheAi.NotThisAi), files.prepare("plan.pdf", null, byteArrayOf(1)) { it.startsWith("text/") })
        assertEquals(ForTheAi.Refused(NotForTheAi.VideoOrSound), files.prepare("clip.mp4", "video/mp4", byteArrayOf(1)) { true })
        assertEquals(ForTheAi.Refused(NotForTheAi.TooBig), files.prepare("big.pdf", null, ByteArray((FILE_FOR_THE_AI + 1).toInt())) { true })
        assertEquals(ForTheAi.Refused(NotForTheAi.Unreadable), files.prepare("archive.zip", null, byteArrayOf(1)) { true })

        // A text file goes to every AI as its words.
        assertTrue(notSent(Attachment("notes.md", "text/markdown", "# Notes".toByteArray())).contains("# Notes"))
        assertTrue(notSent(Attachment("plan.docx", "application/msword", byteArrayOf(1))).contains("wasn't sent"))
    }

    @Test
    fun `an address is fetched once a turn, as a page or a picture, and counts once`() = runBlocking {
        val trip = trip()
        val picture = address("/market.png")
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(byteArrayOf(7, 7))))
        val turn = Turn(trip, addresses = setOf(picture))

        repeat(3) { assertTrue(turn.run("picture_from_web", "node_id" to "gate", "url" to picture).ok) }
        assertTrue(turn.run("web_fetch", "url" to picture).text.contains("not a page"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `look_at sends only what the AI takes, asking only before it does, and a long text cut`() = runBlocking {
        val trip = runBlocking { maps.add("# Trip\n\n## Notes\n<!-- orbit\nfiles:\n  - src: media/file-notes.txt\n  - src: media/file-plan.pdf\n  - src: media/file-sheet.docx\n-->\n") }
        File(maps.folder(trip), "$MEDIA_DIRECTORY/file-notes.txt").apply { parentFile?.mkdirs() }.writeText("y".repeat(TEXT_FOR_THE_AI + 3))
        File(maps.folder(trip), "$MEDIA_DIRECTORY/file-plan.pdf").writeBytes("%PDF".toByteArray())
        File(maps.folder(trip), "$MEDIA_DIRECTORY/file-sheet.docx").writeBytes(byteArrayOf(1))
        val turn = Turn(trip)

        val notes = turn.run("look_at", "file" to "media/file-notes.txt")
        assertNull(turn.tool("look_at").approval(input("file" to "media/file-notes.txt"), turn))
        assertEquals(3, notes.step.count)
        assertTrue(notes.text, "cut" in notes.text)
        assertEquals(TEXT_FOR_THE_AI, notes.attachments.single().bytes.decodeToString().substringBefore("\n\n[").length)

        assertFalse(turn.run("look_at", "file" to "media/file-sheet.docx").ok)
        assertNull(turn.tool("look_at").approval(input("file" to "media/file-sheet.docx"), turn))

        // An AI that takes neither PDFs nor pictures in a tool's result isn't asked about one, nor sent it.
        turn.takes = { it.startsWith("text/") }
        assertNull(turn.tool("look_at").approval(input("file" to "media/file-plan.pdf"), turn))
        assertTrue(turn.run("look_at", "file" to "media/file-plan.pdf").text.contains("can't take"))
    }

    @Test
    fun `each maker takes a file as its API carries it`() {
        fun takes(maker: Maker, type: String, inToolResult: Boolean = true) = Connection("c", maker.id, maker.recommended.first().id, maker.baseUrls.firstOrNull() ?: "https://example.com/v1").reads(type, inToolResult)

        for (maker in Makers.all.filter { it.recommended.isNotEmpty() }) {
            assertTrue(maker.id, takes(maker, "text/plain"))
            assertFalse(maker.id, takes(maker, "application/zip"))
            // A PDF the person sends goes as a document where the model reads PDFs, else as its pages' pictures where it sees them.
            assertEquals(maker.id, (maker.recommended.first().pdfs ?: maker.pdfs) || maker.pictures && maker.recommended.first().pictures, takes(maker, "application/pdf", inToolResult = false))
        }

        // Mistral sends no picture back from a tool, so neither a picture nor a PDF goes in one, though it reads both when the person sends them.
        assertFalse(takes(Makers.mistral, "image/jpeg"))
        assertFalse(takes(Makers.mistral, "application/pdf"))
        assertTrue(takes(Makers.mistral, "application/pdf", inToolResult = false))
        assertTrue(takes(Makers.anthropic, "application/pdf"))
        assertTrue(takes(Makers.gemini, "application/pdf"))
    }

    @Test
    fun `attach_to_idea puts the person's own file on an idea, never the AI's copy`() = runBlocking {
        val trip = trip()
        val maker = ScriptedMaker()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val session = AssistantSession(scope, FakeMakers(client = maker), app, app, tools::keepVersion, { EVERYTHING }, ConversationStore(File(files, "assistant")), FakePrivateMaps())
            val photo = (AssistantFiles(drawn).prepare("market.jpg", "image/jpeg", byteArrayOf(4, 4)) { true } as ForTheAi.Ready).file
            maker.calls(ScriptedMaker.call("c1", "attach_to_idea", """{"node_id":"gate","file":"Photo 1.jpg"}""")).answers("Done.")
            val id = session.begin(trip)
            session.send(id, "Put this on Gate", listOf(photo), Where(TurnPlace(trip, null, null), "Trip"))

            withTimeout(10_000) {
                while (session.state.value.conversations[id]?.turns?.lastOrNull()?.end == null) {
                    delay(20)
                }
            }

            // The AI saw the copy drawn again; the map got the person's own picture, which comes in cleaned as any.
            assertEquals(listOf<Byte>(9, 4, 4), maker.requests[0].messages.filterIsInstance<ChatMessage.User>().last().attachments.single().bytes.toList())
            assertEquals(listOf<Byte>(4, 4), pictures.single().second.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `files go to the AI by names Orbit gives them, never their own, and onto an idea with their own`() = runBlocking {
        val trip = trip()
        val maker = ScriptedMaker()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attached = mutableListOf<MapFile>()

        try {
            val session = AssistantSession(scope, FakeMakers(client = maker), app, app, tools::keepVersion, { EVERYTHING }, ConversationStore(File(files, "assistant")), FakePrivateMaps(), words = words)
            val where = Where(TurnPlace(trip, null, null), "Trip")
            tools.showing(trip, attaching(trip, attached))

            // A camera's photo is named by when it was taken, a file by what it is: none of those names goes to the AI.
            val first = (AssistantFiles(drawn).prepare("PXL_20261120_093012345.jpg", "image/jpeg", byteArrayOf(4, 4)) { true } as ForTheAi.Ready).file
            val second = (AssistantFiles(drawn).prepare("PXL_20261120_093012345.jpg", "image/jpeg", byteArrayOf(5, 5)) { true } as ForTheAi.Ready).file
            val notes = (AssistantFiles(drawn).prepare("Bank statement.txt", null, "Picnic".toByteArray()) { true } as ForTheAi.Ready).file
            val itinerary = (AssistantFiles(drawn).prepare("Trip itinerary.pdf", "application/pdf", "%PDF".toByteArray()) { true } as ForTheAi.AsItIs).file

            val id = session.begin(trip)

            suspend fun ask(text: String, files: List<PreparedFile>, file: String) {
                maker.calls(ScriptedMaker.call("c$text", "attach_to_idea", """{"node_id":"gate","file":"$file"}""")).answers("Done.")
                session.send(id, text, files, where)

                withTimeout(10_000) {
                    while (session.state.value.conversations[id]?.turns?.lastOrNull()?.end == null) {
                        delay(20)
                    }
                }
            }

            ask("Put this on Gate", listOf(first, notes, itinerary), "Photo 1.jpg")
            ask("Now this one", listOf(second), "Photo 2.jpg")
            ask("And the itinerary", emptyList(), "Document 2.pdf")

            val turns = session.state.value.conversations.getValue(id).turns
            val told = maker.requests.map { request -> request.messages.filterIsInstance<ChatMessage.User>().last().text }

            // What went to the AI has Orbit's names, kept as they went; the person's own files keep theirs beside them, on the phone.
            assertEquals(listOf(listOf("Photo 1.jpg", "Document 1.txt", "Document 2.pdf"), listOf("Photo 2.jpg"), emptyList()), turns.map { turn -> turn.asked.attachments.map { it.name } })
            assertEquals(listOf("PXL_20261120_093012345.jpg", "Bank statement.txt", "Trip itinerary.pdf"), turns[0].asked.originals.map { it.name })
            assertTrue(told[0], told[0].contains("“Photo 1.jpg” (a picture), “Document 1.txt” (a text file), “Document 2.pdf” (a PDF)"))
            assertTrue(told[2], told[2].contains("“Photo 2.jpg” (a picture)"))

            // No request any maker would get names a file as it was named: not the question, its files, a text file's heading, nor a tool's answer.
            val makers = listOf(Makers.anthropic, Makers.openAi, Makers.mistral, Makers.gemini).map { maker -> Connection("c-${maker.id}", maker.id, maker.recommended.first().id, maker.baseUrls.first()) }
            val clients = listOf<(Connection, TurnRequest) -> JsonObject>(AnthropicClient(MakerHttp())::body, ResponsesClient(MakerHttp())::body, ChatCompletionsClient(MakerHttp())::body, { connection, request -> GeminiClient(MakerHttp()).body(connection, request) })

            for (request in maker.requests) {
                makers.zip(clients).map { (connection, body) -> body(connection, request).toString() }.forEach { body ->
                    listOf("PXL_2026", "Bank statement", "Trip itinerary").forEach { name -> assertFalse("$name in $body", name in body) }
                }
            }

            assertTrue(maker.requests.last().messages.filterIsInstance<ChatMessage.ToolResults>().last().results.single().text.contains("“Document 2.pdf”"))

            // Each went on the idea as the person added it: the pictures cleaned, the PDF by its own name, and its step says so.
            assertEquals(listOf(listOf<Byte>(4, 4), listOf<Byte>(5, 5)), pictures.map { it.second.toList() })
            assertEquals(listOf(trip to "Trip itinerary.pdf"), filed)
            assertEquals("Trip itinerary.pdf", attached.single().name)
            assertEquals(listOf("PXL_20261120_093012345.jpg", "PXL_20261120_093012345.jpg", "Trip itinerary.pdf"), turns.map { turn -> turn.steps.single().step.names.first() })
            assertEquals(listOf(StepStatus.Done, StepStatus.Done, StepStatus.Done), turns.map { turn -> turn.steps.single().step.status })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `attach_to_idea finds a file by the name the conversation gives it, and puts it on the idea by its own`() = runBlocking {
        val trip = trip()
        val attached = mutableListOf<MapFile>()
        tools.showing(trip, attaching(trip, attached))
        val itinerary = Attachment("Trip itinerary.pdf", "application/pdf", "%PDF".toByteArray())
        val turn = Turn(trip, named = listOf(AddedFile("Document 1.pdf", itinerary)))

        val put = turn.run("attach_to_idea", "node_id" to "gate", "file" to "Document 1.pdf")
        val missing = turn.run("attach_to_idea", "node_id" to "gate", "file" to "Trip itinerary.pdf")

        assertTrue(put.text, put.ok)
        assertEquals("Put “Document 1.pdf” among “Gate”'s files.", put.text)
        assertEquals(listOf("Trip itinerary.pdf", "Gate"), put.step.names)
        assertEquals("Trip itinerary.pdf", attached.single().name)
        // Its own name isn't one the AI can use, and the files the AI is told of go by the conversation's names.
        assertEquals(StepFailure.NoSuchFile, missing.step.failure)
        assertEquals("“Document 1.pdf”.", missing.text.substringAfter(": it has "))
    }

    @Test
    fun `a file attach_to_idea puts on an idea on screen is a change of the turn's, from the text it was made on, what's typed saved first`() = runBlocking {
        val trip = trip()
        var text = maps.read(trip)
        val typed = text.replace("## Gate\n", "## Gate at 7\n")
        val filed = "$typed\n## Plan\n"

        tools.showing(
            trip,
            object : ScreenMapTools {
                override suspend fun text() = text

                override suspend fun takesChanges() = true

                // What's being typed on the map lands as it's saved.
                override suspend fun saveTyping(): Boolean {
                    text = typed
                    return true
                }

                override suspend fun trial(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

                override suspend fun run(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

                override suspend fun idea(given: String) = ScreenIdea("gate", listOf(0), "Gate", 0)

                override suspend fun attach(id: String, file: MapFile): MapToolAnswer {
                    text = filed
                    return MapToolAnswer(ok = true, text = "", changed = true, nodes = listOf(id), markdown = filed, base = typed)
                }
            },
        )

        val itinerary = Attachment("Trip itinerary.pdf", "application/pdf", "%PDF".toByteArray())
        val put = Turn(trip, named = listOf(AddedFile("Document 1.pdf", itinerary))).run("attach_to_idea", "node_id" to "gate", "file" to "Document 1.pdf")

        assertTrue(put.text, put.ok)
        // The turn's Undo checks it started where the version kept left the map, as the map tools' changes do.
        assertEquals(listOf(MapChange(trip, revisionOf(filed), revisionOf(typed))), put.changes)
        // The version kept before it holds what was typed, which the turn's Undo never takes back.
        val version = maps.versions(trip).single { it.reason == VersionReason.Assistant }
        assertEquals(typed, maps.readVersion(trip, version.time))
    }

    /** Map `trip`'s screen, as attaching a file to its idea Gate takes it: `attached` hears of each. */
    private fun attaching(trip: String, attached: MutableList<MapFile>) = object : ScreenMapTools {
        override suspend fun text() = maps.read(trip)

        override suspend fun takesChanges() = true

        override suspend fun saveTyping() = true

        override suspend fun trial(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

        override suspend fun run(name: String, input: JsonObject, allowed: List<String>) = MapToolAnswer(ok = true, text = "")

        override suspend fun idea(given: String) = ScreenIdea("gate", listOf(0), "Gate", 0)

        override suspend fun attach(id: String, file: MapFile): MapToolAnswer {
            attached += file
            return MapToolAnswer(ok = true, text = "", changed = true, markdown = "# Trip\n")
        }
    }

    @Test
    fun `the names Orbit gives files are in the person's language, numbered on from the conversation's, by kind`() = runBlocking {
        val spanish = FileWords(Locale.forLanguageTag("es"))
        suspend fun prepare(name: String, bytes: ByteArray) = (AssistantFiles(drawn).prepare(name, null, bytes) { true } as ForTheAi.Ready).file

        val before = listOf(Attachment("Foto 1.jpg", "image/jpeg", byteArrayOf(1)), Attachment("Documento 1.pdf", "application/pdf", byteArrayOf(1)))

        val named = namedByOrbit(
            listOf(prepare("IMG_2041.png", byteArrayOf(2)), prepare("notas.md", "# Notas".toByteArray()), prepare("Foto 2.jpg", byteArrayOf(3))),
            before,
            photo = { spanish.string(R.string.assistant_photo_numbered, it) },
            document = { spanish.string(R.string.assistant_document_numbered, it) },
        )

        assertEquals(listOf("Foto 2.jpg", "Documento 2.md", "Foto 3.jpg"), named.map { it.forTheAi.name })
        assertEquals(listOf("IMG_2041.png", "notas.md", "Foto 2.jpg"), named.map { it.original.name })
    }

    @Test
    fun `addresses in the person's text files, and in a map's text files read, count as brought`() {
        val links = Attachment("links.md", "text/markdown", "Read https://example.com/menu please".toByteArray())
        val asked = Conversation("c", null, 0, turns = listOf(Turn("t", ChatMessage.User("Read these", listOf(links), listOf(links)), "", TurnPlace(null, null, null), 0)))
        assertTrue(asked.brought("https://example.com/menu"))

        val read = ChatMessage.ToolResults(listOf(ToolResult("c1", "look_at", "Here is it.", listOf(Attachment("notes.txt", "text/plain", "See https://example.org/a".toByteArray())))))
        val looked = Conversation("c", null, 0, turns = listOf(Turn("t", ChatMessage.User("Look"), "", TurnPlace(null, null, null), 0, messages = listOf(ChatMessage.Assistant("", listOf(ToolCall("c1", "look_at", JsonObject(emptyMap()), "{}"))), read))))
        assertTrue(looked.brought("https://example.org/a"))
        assertFalse(looked.brought("https://example.org/b"))
    }

    @Test
    fun `a file put on an idea comes into the map's folder within its room`() = runBlocking {
        val trip = trip()
        val before = maps.mediaSizeNow(trip)
        val added = MapMediaIn.of(maps).file(trip, "Boarding pass.pdf", "application/pdf", ByteArray(100))

        assertTrue(added.src, added.src.startsWith("media/file-boarding-pass"))
        assertEquals(before + 100, maps.mediaSizeNow(trip))

        // A phone without room for it takes nothing.
        val full = MapRepository(File(files, "full/maps"), File(files, "full/trash"), starters, words, room = { 0L }).also { it.load() }
        val id = full.add("# Trip\n")

        try {
            MapMediaIn.of(full).file(id, "plan.pdf", "application/pdf", ByteArray(100))
            fail("A file came in without room for it")
        } catch (refused: MediaRefusedException) {
            assertTrue(File(full.folder(id), MEDIA_DIRECTORY).listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun `pictures go only to a model the maker's list says sees them`() {
        val blind = Makers.deepSeek.recommended.first { !it.pictures }
        val connection = Connection("c", Makers.deepSeek.id, blind.id, Makers.deepSeek.baseUrls.first())
        assertFalse(connection.reads("image/jpeg", inToolResult = true))
        assertFalse(connection.reads("application/pdf", inToolResult = true))

        // A model the list doesn't name is sent no picture.
        assertFalse(Connection("c", Makers.openAiCompatible.id, "some-model", "https://example.com/v1").reads("image/png"))
        assertTrue(Connection("c", Makers.anthropic.id, Makers.anthropic.recommended.first().id, Makers.anthropic.baseUrls.first()).reads("image/png", inToolResult = true))
    }

    @Test
    fun `a model from more models takes pictures and PDFs as its maker's list said when it was chosen, and as before where it said nothing`() {
        val claude = Connection("c", Makers.anthropic.id, "claude-haiku-4-5-20251001", Makers.anthropic.baseUrls.first())
        val haiku = claude.copy(listed = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, pictures = true, pdfs = true))
        assertTrue(haiku.reads("image/jpeg"))
        assertTrue(haiku.reads("image/png", inToolResult = true))
        assertTrue(haiku.readsPdfs)

        // Where the list said nothing (kept by an earlier version, or a maker whose list doesn't say), as before: no picture, PDFs as the maker reads them.
        val unsaid = claude.copy(listed = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false))
        assertFalse(unsaid.reads("image/jpeg"))
        assertTrue(unsaid.readsPdfs)
        assertFalse(Connection("c", Makers.gemini.id, "gemini-3.5-pro-exp", Makers.gemini.baseUrls.first(), listed = ListedModel("gemini-3.5-pro-exp", "Gemini 3.5 Pro Experimental")).reads("image/png"))

        // A model the list says reads no PDFs gets their pages as pictures; one that sees no pictures gets neither.
        val pagesOnly = claude.copy(listed = ListedModel("claude-haiku-4-5-20251001", pictures = true, pdfs = false))
        assertFalse(pagesOnly.readsPdfs)
        assertTrue(pagesOnly.reads("application/pdf"))
        val textOnly = Connection("c", Makers.openRouter.id, "some/text-model", Makers.openRouter.baseUrls.first(), listed = ListedModel("some/text-model", "Some text model", pictures = false))
        assertFalse(textOnly.reads("image/jpeg"))
        assertTrue(textOnly.readsPdfs)

        // A list never says more than the maker carries: xAI's API takes no PDFs, whatever a model of its reads.
        assertFalse(Connection("c", Makers.xAi.id, "grok-5-mini", Makers.xAi.baseUrls.first(), listed = ListedModel("grok-5-mini", pictures = true, pdfs = true)).readsPdfs)

        // What it said of another model says nothing of the one chosen now, as on the chip: Orbit's own line says it of a recommended one.
        val other = haiku.copy(model = "claude-fable-5-2")
        assertFalse(other.reads("image/jpeg"))
        assertTrue(haiku.copy(model = Makers.anthropic.recommended.first().id).reads("image/jpeg"))
    }

    @Test
    fun `web_fetch and picture_from_web check the web as they run, so a call beside a private map's read is refused`() = runBlocking {
        val trip = trip()
        val page = address("/page")
        val turn = Turn(trip, addresses = setOf(page))
        // The same response read a private map first: the engine has turned the web off since the tools were made.
        turn.allowances = EVERYTHING.copy(web = false)

        assertTrue(turn.run("web_fetch", "url" to page).text.contains("The web is off"))
        assertTrue(turn.run("picture_from_web", "node_id" to "gate", "url" to page).text.contains("The web is off"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a turn keeps only so much of what it read, and never asks again for what it let go`() = runBlocking {
        val pages = TurnPages(keeps = 300)
        val long = FromTheWeb.Page(ReadPage(null, "x".repeat(200)), null, null)
        var asked = 0

        assertTrue(pages.fetch("a") { asked++; long } === long)
        assertTrue(pages.fetch("a") { asked++; long } is FromTheWeb.LetGo)
        assertEquals(1, asked)

        val short = FromTheWeb.Page(ReadPage(null, "y".repeat(50)), null, null)
        pages.fetch("b") { short }
        assertTrue(pages.fetch("b") { error("asked again") } === short)
        assertEquals(2, pages.count())
    }
}
