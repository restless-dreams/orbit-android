package com.hyuchia.orbit.settings

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantKeys
import com.hyuchia.orbit.assistant.FAKE_KEY
import com.hyuchia.orbit.assistant.FakeMaker
import com.hyuchia.orbit.assistant.MakerClients
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.MemoryCipher
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.settingsStoreIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Cancel, Back or a swipe down while "Connecting…" never leaves a key on the
 * phone that no connection names: its sealed file, its shown form, and with
 * the last of them the Keystore's key (PLAN §1b.7). The settings' write is
 * held, so the cancel lands right after the key's file is written and before
 * the connection is kept, the window the review of !343 found with this probe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectingCancelledTest {
    private val root: File = Files.createTempDirectory("orbit-connecting-cancelled").toFile()
    private val inner = settingsStoreIn(File(root, "files/datastore/settings.preferences_pb"))
    private val gate = CompletableDeferred<Unit>()

    @Volatile
    private var holding = false

    /**
     * The settings' store, whose writes wait for the gate while `holding`, and once it has opened, take a while, as on
     * a busy phone: a cancelled connect's own disconnect then drops the connection a while after it forgot the key.
     */
    private val slow = object : DataStore<Preferences> {
        override val data = inner.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (holding) {
                gate.await()
            } else if (gate.isCompleted) {
                delay(SLOW_WRITE_MILLISECONDS)
            }

            return inner.updateData(transform)
        }
    }

    private val settings = SettingsRepository(slow)
    private val keyFolder = File(root, "no_backup/assistant/keys")
    private val cipher = MemoryCipher()
    private val keys = AssistantKeys(keyFolder, cipher)
    private val maker = FakeMaker()
    private val store = ViewModelStore()
    private val connections = AssistantConnections(settings, keys, MakerClients(maker.http), localServers = true)

    private val clipboard = object : KeyClipboard {
        override fun text(): String? = null

        override fun clearIfHolds(key: Secret): Boolean = false
    }

    private val conversations = object : AssistantConversations {
        override suspend fun any(): Boolean = false

        override suspend fun deleteAll() = Unit
    }

    private val model = ViewModelProvider.create(store, viewModelFactory { initializer { AssistantModel(connections, settings, conversations, clipboard) } })[AssistantModel::class]

    /**
     * Waits until `condition` holds. The keys and the settings are written on threads of their own: the limit is for
     * what never comes, long past what a machine that swaps takes.
     */
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000

        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Never: $what" }
            Thread.sleep(10)
        }
    }

    private fun keyFiles(): List<String> = keyFolder.listFiles().orEmpty().map { it.name }.sorted()

    /** The models offered for a key to the fake maker, the connect sheet on its last page. */
    private fun offered() {
        maker.json("""{"data":[{"id":"fake-model"}]}""")
        model.startConnecting()
        model.pick(Makers.openAiCompatible)
        val entry = model.connect!!.entry!!
        entry.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        entry.typedAddress.setTextAndPlaceCursorAtEnd(maker.baseUrl)
        model.check()
        until("the models are offered") { model.connect?.offer != null }
    }

    /**
     * Connect, then `cancel` once the key's file is written and the settings' write waits; then waits until the
     * connect has run to its end, as it does once begun. Cancelled, its end disconnects again: the key goes first, then
     * the settings drop the connection, so a key already gone says nothing yet of the settings.
     */
    private fun connectThen(cancel: () -> Unit) {
        offered()
        val flow = model.connect!!
        holding = true
        model.connect()
        until("the key's file is written") { keyFiles().any { it.endsWith(".key") } }
        cancel()
        holding = false
        gate.complete(Unit)
        until("the connect has run to its end") { !flow.connecting }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun cleanUp() {
        gate.complete(Unit)
        // A save that runs to its end comes back to Main as it does, after the cancel: it ends before Main goes.
        val working = model.viewModelScope.coroutineContext.job
        store.clear()
        runBlocking { withTimeout(10_000) { working.join() } }
        Dispatchers.resetMain()
        maker.close()
        root.deleteRecursively()
    }

    @Test
    fun `closing the sheet while Connecting leaves no key, file or Keystore key, that nothing names`() {
        connectThen { model.dismissConnecting() }

        until("the key is forgotten") { keyFiles().isEmpty() && cipher.keys.isEmpty() }
        assertEquals(emptyList<Any>(), runBlocking { settings.settings.first().assistantConnections })
        assertEquals(null, model.connect)
    }

    @Test
    fun `Back while Connecting leaves no key that nothing names either`() {
        connectThen { model.backToKey() }

        until("the key is forgotten") { keyFiles().isEmpty() && cipher.keys.isEmpty() }
        assertEquals(emptyList<Any>(), runBlocking { settings.settings.first().assistantConnections })
    }

    @Test
    fun `a connect that isn't cancelled keeps the connection, which names its key`() {
        connectThen {}

        until("it's connected") { model.connect == null }
        val kept = runBlocking { settings.settings.first().assistantConnections }.single()
        assertEquals(listOf("${kept.id}.key", "${kept.id}.shown"), keyFiles())
        assertTrue(connections.hasKey(kept))
    }

    @Test
    fun `cancelled during the key's check, nothing is kept at all`() {
        maker.server.enqueue(MockResponse().setBody("""{"data":[]}""").setHeadersDelay(2, TimeUnit.SECONDS))
        model.startConnecting()
        model.pick(Makers.openAiCompatible)
        val entry = model.connect!!.entry!!
        entry.typedAddress.setTextAndPlaceCursorAtEnd(maker.baseUrl)
        model.check()
        until("the check is under way") { maker.server.requestCount == 1 }
        model.dismissConnecting()

        until("the check has stopped") { !entry.checking }
        assertEquals(emptyList<String>(), keyFiles())
        assertTrue(cipher.keys.isEmpty())
    }

    private companion object {
        /** How long a settings' write takes once the held one is let go. */
        const val SLOW_WRITE_MILLISECONDS = 500L
    }
}
