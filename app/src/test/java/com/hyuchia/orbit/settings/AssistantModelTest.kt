package com.hyuchia.orbit.settings

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.TestMainThread
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.AssistantFailure
import com.hyuchia.orbit.assistant.AssistantKeys
import com.hyuchia.orbit.assistant.FAKE_KEY
import com.hyuchia.orbit.assistant.FakeMaker
import com.hyuchia.orbit.assistant.ListedModel
import com.hyuchia.orbit.assistant.Maker
import com.hyuchia.orbit.assistant.MakerClients
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.MemoryCipher
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.assistant.keyInWorkspace
import com.hyuchia.orbit.assistant.modelName
import com.hyuchia.orbit.assistant.reads
import com.hyuchia.orbit.assistant.shortModelName
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.settingsStoreIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Another key no maker issued, for a key replaced. */
private const val OTHER_KEY = "sk-test-OTHERKEY9876543210zyxwvutsrqponm"

/** The clipboard, as a test holds it: what it has, and whether anything read it. */
private class FakeClipboard(var held: String? = null) : KeyClipboard {
    var read = false

    override fun text(): String? {
        read = true
        return held
    }

    override fun clearIfHolds(key: Secret): Boolean {
        read = true

        if (held?.let(Secret::of) != key) {
            return false
        }

        held = null
        return true
    }
}

private class FakeConversations : AssistantConversations {
    var kept = true
    var deleted = 0

    override suspend fun any(): Boolean = kept

    override suspend fun deleteAll() {
        deleted++
        kept = false
    }
}

/**
 * Settings → Assistant's model, on the app's own connections and keys (in
 * a cipher held in memory) and a fake maker on this machine: each step of
 * connecting, each failure, the default, renaming, models, replacing and
 * adding a key again, disconnecting, the clipboard, and the key kept out of
 * everything the model shows and of any saved state.
 */
class AssistantModelTest {
    private val main = TestMainThread()
    private val root: File = Files.createTempDirectory("orbit-assistant-settings").toFile()
    private val settings = SettingsRepository(settingsStoreIn(File(root, "files/datastore/settings.preferences_pb")))
    private val cipher = MemoryCipher()
    private val keys = AssistantKeys(File(root, "no_backup/assistant/keys"), cipher)
    private val maker = FakeMaker()
    private val clipboard = FakeClipboard()
    private val conversations = FakeConversations()
    private val store = ViewModelStore()

    private fun connections(localServers: Boolean = true) = AssistantConnections(settings, keys, MakerClients(maker.http), localServers)

    private val connections = connections()

    /** The models made, whose work ends before the test's Main dispatcher goes. */
    private val made = mutableListOf<AssistantModel>()

    private fun model(of: AssistantConnections = connections): AssistantModel =
        ViewModelProvider.create(store, viewModelFactory { initializer { AssistantModel(of, settings, conversations, clipboard) } })[AssistantModel::class].also { made += it }

    /** Waits for what the model does on other threads (the fake maker's answers, the settings' writes) to come back to the main thread and show. */
    private fun until(what: String, condition: () -> Boolean) = main.until(what, condition)

    /** Connecting begun, with `maker` picked and `key` typed. */
    private fun AssistantModel.typing(maker: Maker = Makers.openAiCompatible, key: String = FAKE_KEY, address: String = this@AssistantModelTest.maker.baseUrl): KeyEntry {
        startConnecting()
        pick(maker)
        val entry = connect!!.entry!!
        entry.key.setTextAndPlaceCursorAtEnd(key)

        if (maker.customAddress) {
            entry.typedAddress.setTextAndPlaceCursorAtEnd(address)
        }

        return entry
    }

    /** What the model says, as the screen hears it, until the test ends. */
    private fun heard(model: AssistantModel): MutableList<AssistantSaid> = CopyOnWriteArrayList<AssistantSaid>().also { said -> model.viewModelScope.launch { model.said.collect { said += it } } }

    /** Everything the model shows, as text: none of it may hold the key. */
    private fun AssistantModel.shown(): String = listOf(connected, connect?.offer, connect?.problem, connect?.entry, opened?.models, opened?.problem, current.assistantConnections).joinToString()

    private fun assertNoKeyIn(text: String, key: String = FAKE_KEY) {
        assertFalse(text, text.contains(key))
        assertFalse(text, text.contains(key.takeLast(8)))
    }

    @Before
    fun setUp() {
        main.start()
    }

    @After
    fun cleanUp() {
        // What a model was doing on other threads comes back to Main as it ends, even cancelled: it ends first.
        val working = made.map { it.viewModelScope.coroutineContext.job }

        try {
            store.clear()
            main.end(working)
        } finally {
            maker.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun `connecting checks the key by listing its models, offers the recommended one chosen, and keeps it without the key in anything shown`() {
        maker.json("""{"data":[{"id":"kimi-k3"},{"id":"kimi-k2.6"},{"id":"kimi-k3.1-pro"}]}""")
        val kimi = Makers.kimi.copy(baseUrls = listOf(maker.baseUrl))
        val model = model()
        val said = heard(model)
        model.typing(kimi)
        assertNoKeyIn(model.shown())

        model.check()
        until("the models are offered") { model.connect?.offer != null }
        val offer = model.connect!!.offer!!
        assertEquals(listOf("kimi-k3.1-pro", "kimi-k3", "kimi-k2.6"), offer.models.map { it.id })
        assertEquals("kimi-k3.1-pro", offer.chosen)
        assertEquals("Bearer $FAKE_KEY", maker.take().getHeader("Authorization"))
        assertNoKeyIn(model.shown())

        model.connect()
        until("it's connected") { model.connect == null && model.connected.isNotEmpty() }
        val connected = model.connected.single()
        assertEquals("kimi-k3.1-pro", connected.connection.model)
        assertTrue(connected.hasKey)
        assertTrue(connected.isDefault)
        assertEquals("sk-…mnop", connected.shownKey)
        assertNoKeyIn(model.shown())
        until("it says so") { said.isNotEmpty() }
        // Named by Orbit, it goes by its maker's name, whatever model it's on.
        assertEquals(AssistantSaid.Connected("Kimi"), said.single())
        assertEquals(Secret.of(FAKE_KEY), runBlocking { connections.use(connected.connection) { it } })
    }

    @Test
    fun `a model chosen from more models keeps its maker's name and how it thinks, at connecting and in its sheet`() {
        maker.json(FakeMaker.resource("anthropic/models.json"))
        val claude = Makers.anthropic.copy(baseUrls = listOf(maker.baseUrl))
        val model = model()
        model.typing(claude)
        model.check()
        until("the models are offered") { model.connect?.offer != null }

        // Orbit's three, then the newest first: Fable 5.2 before 5.1.
        assertEquals(listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5", "claude-fable-5-2", "claude-fable-5-1"), model.connect!!.offer!!.models.take(5).map { it.id })
        model.choose("claude-fable-5-2")
        model.connect()
        until("it's connected") { model.connect == null && model.connected.isNotEmpty() }
        val connection = model.connected.single().connection
        assertEquals(ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true, pictures = true, pdfs = true), connection.listed)
        assertEquals("Claude Fable 5.2", connection.modelName())
        assertEquals("Fable 5.2", connection.shortModelName())

        maker.json(FakeMaker.resource("anthropic/models.json"))
        model.open(connection)
        model.showModels()
        until("its models are listed") { model.opened!!.models != null }
        model.chooseModel("claude-haiku-4-5-20251001")
        until("its model changed") { model.connected.single().connection.model == "claude-haiku-4-5-20251001" }
        assertEquals(ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, pictures = true, pdfs = true), model.connected.single().connection.listed)
        assertEquals("Claude Haiku 4.5", model.connected.single().connection.modelName())
        // It takes a photo, as its maker's list says.
        assertTrue(model.connected.single().connection.reads("image/jpeg"))
    }

    @Test
    fun `choosing the same model again takes what its maker lists now, keeping what a newer version added`() {
        val claude = Makers.anthropic.copy(baseUrls = listOf(maker.baseUrl))

        // As an earlier version kept it, nothing said of what it reads, beside a field a newer version added.
        val kept = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, rest = JsonObject(mapOf("prices" to JsonPrimitive(8))))
        val connection = runBlocking { connections.add(claude, kept.id, maker.baseUrl, Secret.of(FAKE_KEY)!!, listed = kept) }
        val model = model()
        until("it's listed") { model.connected.isNotEmpty() }
        assertFalse(model.connected.single().connection.reads("image/jpeg"))

        maker.json(FakeMaker.resource("anthropic/models.json"))
        model.open(connection)
        model.showModels()
        until("its models are listed") { model.opened!!.models != null }
        model.chooseModel(kept.id)
        until("what it reads is kept") { model.connected.single().connection.listed?.pictures != null }

        assertEquals(kept.copy(pictures = true, pdfs = true), model.connected.single().connection.listed)
        assertTrue(model.connected.single().connection.reads("image/jpeg"))
    }

    @Test
    fun `a refused key says so with the maker's words masked, and keeps what was typed to fix it`() {
        maker.json("""{"error":{"message":"Incorrect API key provided: $FAKE_KEY","type":"invalid_request_error"}}""", status = 401)
        val model = model()
        val entry = model.typing()

        model.check()
        until("the check fails") { entry.problem != null }
        val problem = entry.problem as AssistantError.KeyRefused
        assertFalse(problem.message.orEmpty().contains(FAKE_KEY))
        assertFalse(entry.checking)
        assertNull(model.connect!!.offer)
        assertEquals(FAKE_KEY, entry.key.text.toString())
        assertNoKeyIn(model.shown())

        // Typing in the field again puts the problem away.
        model.typed(entry, 1)
        assertNull(entry.problem)
    }

    @Test
    fun `a web page where the API should be isn't that kind of server, and no server at all is no connection`() {
        maker.server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html><body>Sign in</body></html>"))
        val model = model()
        val entry = model.typing()

        model.check()
        until("the check fails") { entry.problem != null }
        assertEquals(AssistantError.NotTheApi, entry.problem)

        model.dismissConnecting()
        val nowhere = model.typing(address = "http://localhost:1/v1")
        model.check()
        until("the check fails") { nowhere.problem != null }
        assertEquals(AssistantError.NoConnection, nowhere.problem)
    }

    @Test
    fun `a plain http address is refused before anything is sent, saying why`() {
        val model = model(connections(localServers = false))
        val entry = model.typing(address = "http://192.168.1.20:1234/v1")

        model.check()
        until("it's refused") { entry.problem != null }
        assertEquals(AssistantError.NotHttps, entry.problem)
        assertEquals(0, maker.server.requestCount)
    }

    @Test
    fun `an address typed without its scheme is taken as https`() {
        val entry = KeyEntry(Makers.openAiCompatible)
        entry.typedAddress.setTextAndPlaceCursorAtEnd("  api.groq.com/openai/v1 ")
        assertEquals("https://api.groq.com/openai/v1", entry.address)

        entry.typedAddress.setTextAndPlaceCursorAtEnd("http://localhost:8080/v1")
        assertEquals("http://localhost:8080/v1", entry.address)
    }

    @Test
    fun `a server that lists no models lets its model be typed`() {
        maker.json("""{"error":"no such route"}""", status = 404)
        val model = model()
        model.typing()

        model.check()
        until("a model can be typed") { model.connect?.offer != null }
        val flow = model.connect!!
        assertFalse(flow.offer!!.listed)

        // Nothing typed, nothing connects.
        model.connect()
        assertFalse(flow.connecting)

        flow.typedModel.setTextAndPlaceCursorAtEnd(" llama-4-scout ")
        model.connect()
        until("it's connected") { model.connected.isNotEmpty() }
        assertEquals("llama-4-scout", model.connected.single().connection.model)
    }

    @Test
    fun `a connection to a server that lists no models has its model typed`() {
        val connection = runBlocking { connections.add(Makers.openAiCompatible, "llama-4-scout", maker.baseUrl, Secret.of(FAKE_KEY)!!) }
        maker.json("""{"error":"no such route"}""", status = 404)
        val model = model()
        until("it's listed") { model.connected.isNotEmpty() }

        model.open(connection)
        model.showModels()
        until("its models are asked for") { !model.opened!!.modelsLoading && model.opened!!.modelsProblem != null }
        assertEquals(AssistantError.NoModelList, model.opened!!.modelsProblem)
        assertEquals("llama-4-scout", model.opened!!.typedModel.text.toString())

        model.opened!!.typedModel.setTextAndPlaceCursorAtEnd(" qwen-4-coder ")
        model.chooseTypedModel()
        until("its model changed") { model.connected.single().connection.model == "qwen-4-coder" }
    }

    @Test
    fun `a key in a model's field is never kept as a model's id, at connecting or after`() {
        maker.json("""{"error":"no such route"}""", status = 404)
        val model = model()
        model.typing()
        model.check()
        until("a model can be typed") { model.connect?.offer != null }
        val flow = model.connect!!
        val sent = maker.server.requestCount

        flow.typedModel.setTextAndPlaceCursorAtEnd("sk-test-MODELMARK0123456789abcdefghijk")
        model.connect()
        assertEquals("", flow.typedModel.text.toString())
        assertTrue(flow.modelHadAKey)
        assertFalse(flow.connecting)
        assertTrue(runBlocking { settings.settings.first() }.assistantConnections.isEmpty())
        assertEquals(sent, maker.server.requestCount)

        flow.typedModel.setTextAndPlaceCursorAtEnd("Qwen/Qwen3-235B-A22B-Instruct-2507")
        model.connect()
        // Done connecting, and not only listed: opening it meanwhile would cancel connecting, which disconnects it again.
        until("it's connected") { model.connect == null && model.connected.isNotEmpty() }
        val connection = model.connected.single().connection
        assertEquals("Qwen/Qwen3-235B-A22B-Instruct-2507", connection.model)

        maker.json("""{"error":"no such route"}""", status = 404)
        model.open(connection)
        model.showModels()
        until("its models are asked for") { !model.opened!!.modelsLoading && model.opened!!.modelsProblem != null }
        model.opened!!.typedModel.setTextAndPlaceCursorAtEnd("AIzaSyMODELMARK0123456789abcdef")
        model.chooseTypedModel()
        assertEquals("", model.opened!!.typedModel.text.toString())
        assertTrue(model.opened!!.modelHadAKey)
        assertEquals("Qwen/Qwen3-235B-A22B-Instruct-2507", runBlocking { settings.settings.first() }.assistantConnections.single().model)
    }

    @Test
    fun `a server that takes no key connects without one`() {
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        val model = model()
        model.typing(key = "")

        model.check()
        until("the models are offered") { model.connect?.offer != null }
        assertEquals("Bearer $NO_KEY", maker.take().getHeader("Authorization"))

        model.connect()
        until("it's connected") { model.connected.isNotEmpty() }
        assertEquals("…", model.connected.single().shownKey)
    }

    @Test
    fun `a key that can't be one is said so, and nothing is sent`() {
        val model = model()
        val entry = model.typing(key = "sk-test with a space")

        model.check()
        assertTrue(entry.malformed)
        assertFalse(entry.checking)
        assertEquals(0, maker.server.requestCount)
    }

    @Test
    fun `an Anthropic key that spans workspaces asks for one, and its field shows`() {
        maker.json("""{"type":"error","error":{"type":"authentication_error","message":"This key spans several workspaces: send the anthropic-workspace-id header."}}""", status = 401)
        val anthropic = Makers.anthropic.copy(baseUrls = listOf(maker.baseUrl))
        val model = model()
        val entry = model.typing(anthropic)
        assertFalse(entry.workspaceShown)

        model.check()
        until("the check fails") { entry.problem != null }
        assertTrue(entry.problem is AssistantError.WorkspaceNeeded)
        assertTrue(entry.workspaceShown)

        // A key pasted in the workspace's field is refused as one, before anything is sent.
        val sent = maker.server.requestCount
        entry.workspace.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        model.check()
        until("it's refused") { entry.problem == AssistantError.LooksLikeAKey }
        assertEquals(sent, maker.server.requestCount)
        // And it doesn't stay in that plain field.
        assertEquals("", entry.workspace.text.toString())
        assertTrue(entry.workspaceHadAKey)
    }

    @Test
    fun `the workspace's field takes for a key just what the engine refuses as one`() {
        val anthropic = Makers.anthropic.copy(baseUrls = listOf(maker.baseUrl))
        val samples = listOf(
            "sk-ant-api03-abcdefghijklmnop", "AIzaSyFAKEKEY0123456789", "xai-FAKEKEY0123456789abcd", "gsk_FAKEKEY0123456789abcd",
            "FAKEKEY0123456789abcdefghij", "wrkspc_01AbCdEfGhIjKlMnOpQrStUvWxYz", "wrkspc_1", "my workspace", "default", "",
        )

        samples.forEach { sample ->
            maker.json("""{"data":[]}""")

            val refused = try {
                runBlocking { connections.check(anthropic, maker.baseUrl, Secret.of(FAKE_KEY)!!, sample) }
                false
            } catch (failure: AssistantFailure) {
                failure.error == AssistantError.LooksLikeAKey
            }

            assertEquals(sample, refused, keyInWorkspace(sample))
        }
    }

    @Test
    fun `a pasted key is cleared from the clipboard once it's checked, only while the clipboard still holds it`() {
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        clipboard.held = "  $FAKE_KEY\n"
        val model = model()
        val entry = model.typing(key = "")

        model.paste(entry)
        assertEquals(FAKE_KEY, entry.key.text.toString())
        assertTrue(entry.pasted)

        model.check()
        until("the models are offered") { model.connect?.offer != null }
        assertTrue(model.connect!!.offer!!.clipboardCleared)
        assertNull(clipboard.held)

        // Something else copied since: it stays.
        model.backToKey()
        clipboard.held = "a shopping list"
        model.check()
        until("the models are offered") { model.connect?.offer != null }
        assertFalse(model.connect!!.offer!!.clipboardCleared)
        assertEquals("a shopping list", clipboard.held)
    }

    @Test
    fun `a key typed by hand never has the clipboard read, and the keyboard's paste counts as a paste`() {
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        val model = model()
        val entry = model.typing()

        model.typed(entry, 1)
        assertFalse(entry.pasted)
        model.check()
        until("the models are offered") { model.connect?.offer != null }
        assertFalse(clipboard.read)

        model.typed(entry, FAKE_KEY.length)
        assertTrue(entry.pasted)
    }

    @Test
    fun `leaving the key or the sheet forgets what was typed`() {
        val model = model()
        val entry = model.typing()

        model.backToMakers()
        assertEquals("", entry.key.text.toString())
        assertNull(model.connect!!.entry)

        val again = model.typing()
        model.dismissConnecting()
        assertEquals("", again.key.text.toString())
        assertNull(model.connect)
    }

    @Test
    fun `the default, a name, another model, and disconnecting, which deletes its key`() {
        val first = runBlocking { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, Secret.of(FAKE_KEY)!!) }
        val second = runBlocking { connections.add(Makers.openAiCompatible, "other-model", maker.baseUrl, Secret.of(OTHER_KEY)!!) }
        val model = model()
        val said = heard(model)
        until("both are listed") { model.connected.size == 2 }
        assertTrue(model.connected.first { it.connection.id == first.id }.isDefault)

        model.open(second)
        model.makeDefault()
        until("the second is the default") { model.connected.first { it.connection.id == second.id }.isDefault }
        assertEquals(second.id, runBlocking { settings.settings.first().defaultConnection })

        model.startRenaming()
        assertEquals(ConnectionStep.Rename, model.opened!!.step)
        model.opened!!.name.setTextAndPlaceCursorAtEnd("  Home server ")
        model.rename()
        // The settings hold the new name before the sheet goes back to its first step: the rename has ended once both have.
        until("it's renamed") { model.connected.any { it.connection.name == "Home server" } && model.opened!!.step == ConnectionStep.Main }

        maker.json("""{"data":[{"id":"fake-model"},{"id":"other-model"},{"id":"third-model"}]}""")
        model.showModels()
        until("its models are listed") { model.opened!!.models != null }
        assertEquals("Bearer $OTHER_KEY", maker.take().getHeader("Authorization"))
        model.chooseModel("third-model")
        until("its model changed") { model.connected.any { it.connection.model == "third-model" } }
        assertNoKeyIn(model.shown(), OTHER_KEY)

        model.askToDisconnect(true)
        assertTrue(model.opened!!.disconnecting)
        model.disconnect()
        until("it's gone") { model.connected.size == 1 && model.opened == null }
        assertFalse(connections.hasKey(second))
        assertTrue(model.connected.single().isDefault)
        until("it says so") { said.isNotEmpty() }
        assertEquals(AssistantSaid.Disconnected("Home server"), said.single())
    }

    @Test
    fun `a key is replaced only once the new one is checked, and the clipboard cleared after`() {
        val connection = runBlocking { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, Secret.of(FAKE_KEY)!!) }
        val model = model()
        until("it's listed") { model.connected.isNotEmpty() }

        model.open(connection)
        model.startReplacingKey()
        val entry = model.opened!!.entry!!
        assertEquals(ConnectionStep.Key, model.opened!!.step)
        assertFalse(model.opened!!.adding)
        assertEquals(maker.baseUrl, entry.address)

        // A key refused stays out: the old one is kept.
        maker.json("""{"error":{"message":"Incorrect API key"}}""", status = 401)
        entry.key.setTextAndPlaceCursorAtEnd(OTHER_KEY)
        model.replaceKey()
        until("it's refused") { entry.problem != null }
        assertEquals(Secret.of(FAKE_KEY), runBlocking { connections.use(connection) { it } })

        maker.json("""{"data":[{"id":"fake-model"}]}""")
        clipboard.held = OTHER_KEY
        model.typed(entry, OTHER_KEY.length)
        model.replaceKey()
        until("it's replaced") { model.opened?.replaced != null }
        assertEquals(true, model.opened!!.replaced)
        assertEquals(ConnectionStep.Main, model.opened!!.step)
        assertNull(model.opened!!.entry)
        assertEquals("", entry.key.text.toString())
        assertEquals(Secret.of(OTHER_KEY), runBlocking { connections.use(connection) { it } })
        until("it shows the new key's end") { model.connected.single().shownKey == "sk-…ponm" }
    }

    @Test
    fun `a server's new address asks for its key again, which is held to the new address`() {
        val connection = runBlocking { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, Secret.of(FAKE_KEY)!!) }
        val elsewhere = FakeMaker()

        try {
            elsewhere.json("""{"data":[{"id":"fake-model"}]}""")
            val model = model()
            until("it's listed") { model.connected.isNotEmpty() }
            model.open(connection)
            model.startReplacingKey()
            val entry = model.opened!!.entry!!
            entry.typedAddress.setTextAndPlaceCursorAtEnd(elsewhere.baseUrl + "/")
            entry.key.setTextAndPlaceCursorAtEnd(OTHER_KEY)

            model.replaceKey()
            until("it's replaced") { model.opened?.replaced != null }
            val moved = runBlocking { settings.settings.first().assistantConnections.single() }
            assertEquals(elsewhere.baseUrl, moved.baseUrl)
            assertEquals("Bearer $OTHER_KEY", elsewhere.take().getHeader("Authorization"))
            assertEquals(0, maker.server.requestCount)

            val held = runBlocking { connections.use(moved) { it } }
            assertEquals(Secret.of(OTHER_KEY), held)
        } finally {
            elsewhere.close()
        }
    }

    @Test
    fun `a connection without its key on this device offers it again, and lists no models until then`() {
        val connection = runBlocking { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, Secret.of(FAKE_KEY)!!) }
        runBlocking { keys.forget(connection) }
        val model = model()
        until("it's listed") { model.connected.isNotEmpty() }
        assertFalse(model.connected.single().hasKey)
        assertNull(model.connected.single().shownKey)

        model.open(connection)
        model.showModels()
        assertEquals(AssistantError.KeyMissing, model.opened!!.modelsProblem)
        assertEquals(0, maker.server.requestCount)

        maker.json("""{"data":[{"id":"fake-model"}]}""")
        model.backToConnection()
        model.startReplacingKey()
        assertTrue(model.opened!!.adding)
        model.opened!!.entry!!.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        model.replaceKey()
        until("it has its key again") { model.connected.single().hasKey }
    }

    @Test
    fun `what it may do, and deleting every conversation`() {
        val model = model()
        val said = heard(model)
        until("it's read") { model.loaded && model.hasConversations }

        model.allowPrivateMaps(true)
        model.allowTheWeb(false)
        model.allowReadingOtherMaps(false)
        until("they're kept") { runBlocking { settings.settings.first() }.let { it.assistantPrivateMaps && !it.assistantUsesWeb && !it.assistantReadsOtherMaps } }
        until("they show") { model.current.assistantPrivateMaps }

        model.deleteConversations()
        until("they're deleted") { !model.hasConversations }
        assertEquals(1, conversations.deleted)
        until("it says so") { said.isNotEmpty() }
        assertEquals(AssistantSaid.ConversationsDeleted, said.single())
    }

    @Test
    fun `no key ever goes into saved state`() {
        val model = model()
        val entry = model.typing()
        assertNoKeyIn(entry.toString())
        assertNoKeyIn(model.connect.toString())

        // The model takes no SavedStateHandle, and none of the screens where a key is typed saves state.
        assertTrue(AssistantModel::class.java.constructors.flatMap { it.parameterTypes.toList() }.none { it == SavedStateHandle::class.java })
        val screens = File("src/main/java/com/hyuchia/orbit/settings").listFiles { file -> file.name.startsWith("Assistant") || file.name == "KeyField.kt" }.orEmpty()
        assertEquals(5, screens.size)

        screens.forEach { file ->
            val text = file.readText()

            listOf("rememberSaveable", "rememberTextFieldState", "SavedStateHandle", "onSaveInstanceState", "Bundle").forEach { saving ->
                assertFalse("${file.name} uses $saving", text.contains(saving))
            }
        }
    }

    @Test
    fun `nothing the settings keep has the key`() {
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        val model = model()
        model.typing()
        model.check()
        until("the models are offered") { model.connect?.offer != null }
        model.connect()
        until("it's connected") { model.connected.isNotEmpty() }

        val written = String(File(root, "files/datastore/settings.preferences_pb").readBytes(), Charsets.ISO_8859_1)
        assertNoKeyIn(written)
        assertTrue(written.contains(model.connected.single().connection.id))
    }
}
