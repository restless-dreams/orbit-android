package com.hyuchia.orbit.settings

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.TestMainThread
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.AssistantKeys
import com.hyuchia.orbit.assistant.FAKE_KEY
import com.hyuchia.orbit.assistant.FakeMaker
import com.hyuchia.orbit.assistant.MakerClients
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.MemoryCipher
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.backupFiles
import com.hyuchia.orbit.data.settingsStoreIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Another key no maker issued, for a key replaced. */
private const val REPLACEMENT_KEY = "sk-test-OTHERKEY9876543210zyxwvutsrqponm"

/** A key without a maker's beginning, as an OpenAI-compatible server's may be: only holding it tells it apart. */
private const val PLAIN_KEY = "q7Rt2Vx9Lm4Np8Ks3Hd6Fg1Jz5Bc0Wy"

/**
 * Settings → Assistant's model at each step where a key could land in the
 * settings every backup takes, or go to the wrong server, and where a write
 * that fails or is cut short could say one thing and leave another: a
 * server's list holding the key, Rename, a new address the settings
 * couldn't keep, disconnecting, a key's ending, and a list with nothing in it.
 */
class AssistantCredentialsModelTest {
    private val main = TestMainThread()
    private lateinit var root: File
    private lateinit var maker: FakeMaker
    private lateinit var elsewhere: FakeMaker
    private lateinit var viewModels: ViewModelStore
    private val made = mutableListOf<AssistantModel>()
    private val refuse = AtomicBoolean(false)

    /** Holds each settings write until it's let go, while set. */
    @Volatile
    private var hold: CompletableDeferred<Unit>? = null

    private val holding = CompletableDeferred<Unit>()

    private val settingsFile: File get() = File(root, "files/datastore/settings.preferences_pb")

    private val clipboard = object : KeyClipboard {
        override fun text(): String? = null

        override fun clearIfHolds(key: Secret): Boolean = false
    }

    private val conversations = object : AssistantConversations {
        override suspend fun any(): Boolean = false

        override suspend fun deleteAll() = Unit
    }

    private lateinit var settings: SettingsRepository
    private lateinit var connections: AssistantConnections

    @Before
    fun setUp() {
        main.start()
        root = Files.createTempDirectory("orbit-assistant-credentials").toFile()
        maker = FakeMaker()
        elsewhere = FakeMaker()
        viewModels = ViewModelStore()
        val inner = settingsStoreIn(settingsFile)

        val store = object : DataStore<Preferences> {
            override val data = inner.data

            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (refuse.get()) {
                    throw IOException("Refused for the test")
                }

                hold?.let { gate ->
                    holding.complete(Unit)
                    gate.await()
                }

                return inner.updateData(transform)
            }
        }

        settings = SettingsRepository(store)
        connections = AssistantConnections(settings, AssistantKeys(File(root, "no_backup/assistant/keys"), MemoryCipher()), MakerClients(maker.http), localServers = true)
    }

    @After
    fun cleanUp() {
        val working = made.map { it.viewModelScope.coroutineContext.job }

        try {
            viewModels.clear()
            main.end(working)
        } finally {
            maker.close()
            elsewhere.close()
            root.deleteRecursively()
        }
    }

    private fun model(): AssistantModel =
        ViewModelProvider.create(viewModels, viewModelFactory { initializer { AssistantModel(connections, settings, conversations, clipboard) } })[AssistantModel::class].also { made += it }

    /** Waits for what the model does on other threads to come back to the main thread and show. */
    private fun until(what: String, condition: () -> Boolean) = main.until(what, condition)

    private fun AssistantModel.typing(): KeyEntry {
        startConnecting()
        pick(Makers.openAiCompatible)
        val entry = connect!!.entry!!
        entry.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        entry.typedAddress.setTextAndPlaceCursorAtEnd(maker.baseUrl)
        return entry
    }

    /** Nothing of the key in the settings' bytes, which a backup takes. */
    private fun assertKeyNotBackedUp() {
        assertFalse(String(settingsFile.readBytes(), Charsets.ISO_8859_1).contains(FAKE_KEY))
        assertTrue(backupFiles(File(root, "files"), Long.MAX_VALUE, newPhone = false).contains(settingsFile))
    }

    private fun connected(): com.hyuchia.orbit.assistant.Connection = runBlocking { connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!) }

    @Test
    fun `a server listing the key as a model's id or name connects without it in the settings`() {
        maker.json("""{"data":[{"id":"$FAKE_KEY","name":"Faulty listing"},{"id":"safe-model","name":"$FAKE_KEY"}]}""")
        val model = model()
        model.typing()
        model.check()
        until("the models are offered") { model.connect?.offer != null }

        assertEquals(listOf("safe-model"), model.connect!!.offer!!.models.map { it.id })
        assertEquals("safe-model", model.connect!!.offer!!.chosen)
        model.connect()
        until("the connection is kept") { model.connect == null && model.connected.size == 1 }

        val kept = runBlocking { settings.settings.first().assistantConnections.single() }
        assertEquals("safe-model", kept.model)
        assertNull(kept.listed)
        assertKeyNotBackedUp()
    }

    @Test
    fun `a key pasted into Rename is cleared and refused, and the settings keep the name it had`() {
        val connection = connected()
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        model.open(connection)
        model.startRenaming()
        model.opened!!.name.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        model.rename()

        assertTrue(model.opened!!.nameHadAKey)
        assertEquals("", model.opened!!.name.text.toString())
        assertEquals(ConnectionStep.Rename, model.opened!!.step)

        // Saved again as it is, cleared, it keeps nothing until a name is typed again.
        model.rename()
        // A moment for anything it might write, the main thread running meanwhile.
        val moment = System.currentTimeMillis() + 100
        until("a moment passes") { System.currentTimeMillis() >= moment }
        assertEquals("", runBlocking { settings.settings.first().assistantConnections.single() }.name)
        assertKeyNotBackedUp()

        model.opened!!.nameHadAKey = false
        model.opened!!.name.setTextAndPlaceCursorAtEnd("Mi servidor")
        model.rename()
        until("the name is kept") { model.connected.single().connection.name == "Mi servidor" }
    }

    @Test
    fun `a new address the settings couldn't keep changes nothing, says so, and sends the new key to the old server never`() {
        val connection = connected()
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        model.open(connection)
        model.startReplacingKey()
        val entry = model.opened!!.entry!!
        entry.typedAddress.setTextAndPlaceCursorAtEnd(elsewhere.baseUrl)
        entry.key.setTextAndPlaceCursorAtEnd(REPLACEMENT_KEY)
        elsewhere.json("""{"data":[{"id":"safe-model"}]}""")
        refuse.set(true)
        model.replaceKey()
        until("the change is refused") { entry.problem != null }
        refuse.set(false)

        assertEquals(AssistantError.CantSaveChange, entry.problem)
        assertNull(model.opened!!.replaced)
        assertEquals("Bearer $REPLACEMENT_KEY", elsewhere.take().getHeader("Authorization"))

        val kept = runBlocking { settings.settings.first().assistantConnections.single() }
        assertEquals(maker.baseUrl, kept.baseUrl)
        assertEquals(Secret.of(FAKE_KEY), runBlocking { connections.use(kept) { it } })

        // Its next request goes with the key it had, to the server it had.
        maker.json("""{"data":[{"id":"safe-model"}]}""")
        runBlocking { connections.use(kept) { key -> connections.client(kept).models(kept, key) } }
        assertEquals("Bearer $FAKE_KEY", maker.take().getHeader("Authorization"))
        assertEquals(1, maker.server.requestCount)
    }

    @Test
    fun `a disconnect the settings couldn't finish says so and stays open, and Disconnect again finishes it`() {
        val connection = connected()
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        val said = CopyOnWriteArrayList<AssistantSaid>()
        model.viewModelScope.launch { model.said.collect { said += it } }
        model.open(connection)
        refuse.set(true)
        model.disconnect()
        until("the failure shows") { model.opened?.problem != null }

        assertEquals(AssistantError.CantDisconnect, model.opened!!.problem)
        assertTrue(said.isEmpty())
        assertFalse(connections.hasKey(connection))
        until("the sheet shows the key gone") { model.connected.single().hasKey == false }

        refuse.set(false)
        model.disconnect()
        until("it's disconnected") { model.opened == null && said.isNotEmpty() }
        assertEquals(AssistantSaid.Disconnected("safe-model"), said.single())
        assertTrue(runBlocking { settings.settings.first().assistantConnections }.isEmpty())
    }

    @Test
    fun `leaving Settings while it disconnects still finishes disconnecting`() {
        val connection = connected()
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        model.open(connection)
        hold = CompletableDeferred()
        model.disconnect()
        until("the settings' write is held") { holding.isCompleted }

        viewModels.clear()
        hold!!.complete(Unit)
        until("the model's work ends") { model.viewModelScope.coroutineContext.job.isCompleted }
        hold = null

        until("the connection is gone") { runBlocking { settings.settings.first().assistantConnections }.isEmpty() }
        assertFalse(connections.hasKey(connection))
    }

    @Test
    fun `a server whose list has nothing in it says the key works and asks for the model, and Back still works`() {
        maker.json("""{"data":[]}""")
        val model = model()
        model.typing()
        model.check()
        until("the empty list is offered") { model.connect?.offer != null }
        val flow = model.connect!!
        val offer = flow.offer!!

        assertFalse(offer.listed)
        assertTrue(offer.keyWorks)
        model.backToKey()
        assertNull(flow.offer)
        assertTrue(flow.entry != null)

        maker.json("""{"data":[]}""")
        model.check()
        until("the empty list is offered again") { model.connect?.offer != null }
        flow.typedModel.setTextAndPlaceCursorAtEnd("my-local-model")
        model.connect()
        until("the connection is kept") { model.connect == null && model.connected.size == 1 }
        assertEquals("my-local-model", model.connected.single().connection.model)
    }

    @Test
    fun `the connection's own key typed as its model, without a maker's beginning, is cleared and refused`() {
        val connection = runBlocking { connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(PLAIN_KEY)!!) }
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        model.open(connection)
        maker.json("""{"data":[]}""")
        model.showModels()
        until("the models are read") { model.opened?.models != null }
        model.opened!!.typedModel.setTextAndPlaceCursorAtEnd(PLAIN_KEY)
        model.chooseTypedModel()
        until("the key is refused") { model.opened!!.modelHadAKey }

        assertEquals("", model.opened!!.typedModel.text.toString())
        assertNull(model.opened!!.problem)
        assertEquals("safe-model", runBlocking { settings.settings.first().assistantConnections.single() }.model)
        assertFalse(String(settingsFile.readBytes(), Charsets.ISO_8859_1).contains(PLAIN_KEY.takeLast(16)))

        model.opened!!.modelHadAKey = false
        model.opened!!.typedModel.setTextAndPlaceCursorAtEnd("my-local-model")
        model.chooseTypedModel()
        until("the model is kept") { model.connected.single().connection.model == "my-local-model" }
    }

    @Test
    fun `a connection's models listing nothing open the typed model, starting from the one it has`() {
        val connection = connected()
        val model = model()
        until("the connection is listed") { model.connected.size == 1 }
        model.open(connection)
        maker.json("""{"data":[]}""")
        model.showModels()
        until("the models are read") { model.opened?.models != null }

        assertEquals(emptyList<Any>(), model.opened!!.models)
        assertEquals("safe-model", model.opened!!.typedModel.text.toString())
        model.backToConnection()
        assertEquals(ConnectionStep.Main, model.opened!!.step)
    }
}
