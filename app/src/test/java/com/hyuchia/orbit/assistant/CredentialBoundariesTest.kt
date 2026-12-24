package com.hyuchia.orbit.assistant

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.backupFiles
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.data.writeAtomically
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/** Another key no maker issued, for a key replaced. */
private const val NEW_KEY = "sk-test-NEWKEY9876543210zyxwvutsrqponmlk"

/** A key without a maker's beginning, as an OpenAI-compatible server's may be: only holding it tells it apart. */
private const val PLAIN_KEY = "q7Rt2Vx9Lm4Np8Ks3Hd6Fg1Jz5Bc0Wy"

/** The settings' store, refusing every write while `refuse` is set: storage that's full or gone. */
private class RefusingStore(private val inner: DataStore<Preferences>) : DataStore<Preferences> {
    val refuse = AtomicBoolean(false)

    override val data = inner.data

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        if (refuse.get()) {
            throw IOException("Refused for the test")
        }

        return inner.updateData(transform)
    }
}

/**
 * Where a key may and may not go: nothing of one in the settings every
 * backup takes, whether a server's list, a name or an earlier version put
 * it there; a new key only ever at the address it was checked at, the old
 * one kept until a new address is; and settings writes that fail leaving
 * nothing half done.
 */
class CredentialBoundariesTest {
    private val root: File = Files.createTempDirectory("orbit-credentials").toFile()
    private val settingsFile = File(root, "files/datastore/settings.preferences_pb")
    private val store = RefusingStore(settingsStoreIn(settingsFile))
    private val settings = SettingsRepository(store)
    private val cipher = MemoryCipher()
    private val keysFolder = File(root, "no_backup/assistant/keys")
    private val failMove = AtomicBoolean(false)
    private val failShown = AtomicBoolean(false)

    private val keys = AssistantKeys(
        keysFolder,
        cipher,
        write = { file, bytes ->
            if (failShown.get() && file.name.endsWith(".shown")) {
                throw IOException("Refused for the test")
            }

            writeAtomically(file, bytes)
        },
        move = { from, to ->
            if (failMove.get()) {
                throw IOException("Refused for the test")
            }

            Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        },
    )

    private val maker = FakeMaker()
    private val elsewhere = FakeMaker()
    private val connections = AssistantConnections(settings, keys, MakerClients(maker.http), localServers = true)

    @After
    fun cleanUp() {
        maker.close()
        elsewhere.close()
        root.deleteRecursively()
    }

    private fun failure(block: suspend () -> Unit): AssistantError = runBlocking {
        try {
            block()
            fail("It didn't fail")
            error("")
        } catch (failure: AssistantFailure) {
            failure.error
        }
    }

    private fun settingsText(): String = String(settingsFile.readBytes(), Charsets.ISO_8859_1)

    /** Nothing of `key` in the settings' bytes, nor in what a backup takes; and the settings are what it takes. */
    private fun assertNotBackedUp(key: String) {
        val backedUp = backupFiles(File(root, "files"), Long.MAX_VALUE, newPhone = true)
        assertTrue(settingsFile in backedUp)

        backedUp.filter { it.isFile }.forEach { file ->
            val text = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse("${file.name} holds the key", text.contains(key) || text.contains(key.takeLast(16)))
        }

        assertTrue(backedUp.none { it.path.startsWith(keysFolder.path) })
    }

    private suspend fun stored(id: String): Connection = settings.settings.first().assistantConnections.single { it.id == id }

    @Test
    fun `a model the server lists with the key as its id, or holding a piece of it, isn't offered, and one named with it goes by its id`() = runBlocking {
        maker.json(
            """{"data":[
                {"id":"$FAKE_KEY","name":"Faulty listing"},
                {"id":"model-${FAKE_KEY.substring(10, 30)}"},
                {"id":"sk-proj-ANOTHERKEYSHAPE0123456789"},
                {"id":"safe-model","name":"$FAKE_KEY"},
                {"id":"gpt-5","name":"GPT-5"},
                {"id":"Qwen3-235B-A22B-Instruct-2507"},
                {"id":"llama-3.1-8b-instruct-q4_k_m.gguf","name":"Llama 3.1 8B"}
            ]}""",
        )

        val models = connections.check(Makers.openAiCompatible, maker.baseUrl, Secret.of(FAKE_KEY)!!)

        assertEquals(setOf("safe-model", "gpt-5", "Qwen3-235B-A22B-Instruct-2507", "llama-3.1-8b-instruct-q4_k_m.gguf"), models.map { it.id }.toSet())
        assertEquals("safe-model", models.single { it.id == "safe-model" }.name)
        assertNull(models.single { it.id == "safe-model" }.listed())
        assertEquals("GPT-5", models.single { it.id == "gpt-5" }.name)
        assertEquals("Llama 3.1 8B", models.single { it.id == "llama-3.1-8b-instruct-q4_k_m.gguf" }.name)
    }

    @Test
    fun `a key without a maker's beginning is still found in a server's list, and a short one finds nothing`() = runBlocking {
        maker.json("""{"data":[{"id":"$PLAIN_KEY"},{"id":"local-model","name":"Local $PLAIN_KEY"}]}""")
        val listed = connections.check(Makers.openAiCompatible, maker.baseUrl, Secret.of(PLAIN_KEY)!!)
        assertEquals(listOf(ModelChoice("local-model", "local-model")), listed.map { it.copy(created = null) })

        maker.json("""{"data":[{"id":"no-key-model"}]}""")
        assertEquals(listOf("no-key-model"), connections.check(Makers.openAiCompatible, maker.baseUrl, Secret.of("no-key")!!).map { it.id })
    }

    @Test
    fun `a connection whose model, name or listing is a key is refused before anything is kept`() {
        val key = Secret.of(FAKE_KEY)!!

        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, FAKE_KEY, maker.baseUrl, key) })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "model-${FAKE_KEY.drop(8)}", maker.baseUrl, key) })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, key, name = FAKE_KEY) })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, key, listed = ListedModel("safe-model", FAKE_KEY)) })

        assertTrue(runBlocking { settings.settings.first().assistantConnections }.isEmpty())
        assertTrue(keysFolder.listFiles().orEmpty().none { it.name.endsWith(".key") })
    }

    @Test
    fun `the connection's own key, without a maker's beginning, is refused as its model or in its name, and other models are kept`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(PLAIN_KEY)!!)

        for (model in listOf(PLAIN_KEY, "local-${PLAIN_KEY.substring(4, 24)}")) {
            assertEquals(model, AssistantError.LooksLikeAKey, failure { connections.change(connection.copy(model = model)) })
            assertNotBackedUp(PLAIN_KEY)
        }

        assertEquals(AssistantError.LooksLikeAKey, failure { connections.change(connection.copy(name = "Local ${PLAIN_KEY.substring(2, 20)}")) })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.change(connection.copy(listed = ListedModel("safe-model", PLAIN_KEY))) })
        assertEquals(connection, stored(connection.id))

        connections.change(connection.copy(model = "my-local-model"))
        assertEquals("my-local-model", stored(connection.id).model)
    }

    @Test
    fun `a connection whose saved model an earlier version let its own key into is renamed, and the model goes`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(PLAIN_KEY)!!, listed = ListedModel("safe-model", "Safe"))

        // As 0.5.x could keep it, before the key was next opened.
        val earlier = connection.copy(model = PLAIN_KEY, listed = ListedModel(PLAIN_KEY, "Faulty listing"))
        settings.update { current -> current.copy(assistantConnections = listOf(earlier)) }

        connections.change(earlier.copy(name = "Mi servidor"))

        val kept = stored(connection.id)
        assertEquals("Mi servidor", kept.name)
        assertEquals("", kept.model)
        assertNull(kept.listed)
        assertNotBackedUp(PLAIN_KEY)
    }

    @Test
    fun `models named for their owner and themselves are offered and kept, those whose owner starts as xAI's keys do too`() = runBlocking {
        maker.json("""{"data":[{"id":"xai-org/grok-1"},{"id":"xai-org/grok-2","name":"Grok 2"}]}""")
        val models = connections.check(Makers.openAiCompatible, maker.baseUrl, Secret.of(FAKE_KEY)!!)
        assertEquals(setOf("xai-org/grok-1", "xai-org/grok-2"), models.map { it.id }.toSet())

        val connection = connections.add(Makers.openAiCompatible, "xai-org/grok-2", maker.baseUrl, Secret.of(FAKE_KEY)!!, listed = ListedModel("xai-org/grok-2", "Grok 2"))
        connections.scrub()
        assertEquals(connection, stored(connection.id))
        assertEquals("xai-org/grok-2", connections.use(connection) { stored(connection.id).model })
    }

    @Test
    fun `a key given as a connection's name is refused, and names of words, accents and emoji are kept`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)

        for (key in listOf(FAKE_KEY, "Ab3dEf6hIj9kLm2nOp5qRs8tUv1wXy4z", "hf_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789")) {
            assertEquals(key, AssistantError.LooksLikeAKey, failure { connections.change(connection.copy(name = key)) })
            assertNotBackedUp(key)
        }

        for (name in listOf("Mi Claude del trabajo", "Pesquisa 🔭", "Supercalifragilisticexpialidocious", "Qwen3-235B-A22B-Instruct-2507")) {
            connections.change(connection.copy(name = name))
            assertEquals(name, stored(connection.id).name)
        }
    }

    @Test
    fun `an address the settings couldn't keep sends the new key nowhere but its check, and the old key stays for the old address`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        store.refuse.set(true)

        assertEquals(AssistantError.CantSaveChange, failure { connections.move(connection, elsewhere.baseUrl, "", Secret.of(NEW_KEY)!!) })
        store.refuse.set(false)

        val kept = stored(connection.id)
        assertEquals(maker.baseUrl, kept.baseUrl)
        assertEquals("sk-…mnop", connections.shownKey(kept))
        assertTrue(keysFolder.listFiles().orEmpty().none { it.name.endsWith(".next") })

        // The old server hears the old key, as before; never the new one.
        maker.json("""{"data":[{"id":"safe-model"}]}""")
        connections.use(kept) { key -> connections.client(kept).models(kept, key) }
        assertEquals("Bearer $FAKE_KEY", maker.take().getHeader("Authorization"))
        assertEquals(1, maker.server.requestCount)
        assertEquals(0, elsewhere.server.requestCount)
    }

    @Test
    fun `a new address kept moves the key with it, and only then does the old one go`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        val moved = connections.move(connection, elsewhere.baseUrl, "", Secret.of(NEW_KEY)!!)

        assertEquals(elsewhere.baseUrl, stored(connection.id).baseUrl)
        assertEquals(Secret.of(NEW_KEY), connections.use(moved) { it })
        assertEquals("sk-…nmlk", connections.shownKey(moved))
        assertEquals(listOf("${connection.id}.key", "${connection.id}.shown"), keysFolder.list()!!.sorted())

        // Held to where it was checked: the old address refuses it.
        val opened = connections.use(moved) { it }
        assertEquals(AssistantError.KeyForAnotherAddress, failure { connections.client(moved).models(moved.copy(baseUrl = maker.baseUrl), opened) })
        assertEquals(0, maker.server.requestCount)

        // A turn begun before the move asks with the connection as it was: its key doesn't open there, and the new one stays.
        assertEquals(AssistantError.KeyGone, failure { connections.use(connection) { error("Not reached") } })
        assertEquals(Secret.of(NEW_KEY), connections.use(moved) { it })
    }

    @Test
    fun `a key the Keystore couldn't seal for the new address changes nothing`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        cipher.sealFails = { PhoneLockedException() }

        assertEquals(AssistantError.PhoneLocked, failure { connections.move(connection, elsewhere.baseUrl, "", Secret.of(NEW_KEY)!!) })
        cipher.sealFails = { null }

        assertEquals(connection, stored(connection.id))
        assertEquals(Secret.of(FAKE_KEY), connections.use(connection) { it })
    }

    @Test
    fun `a new key that couldn't take the old one's place leaves neither, at the new address`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        failMove.set(true)

        assertEquals(AssistantError.KeyLostInMove, failure { connections.move(connection, elsewhere.baseUrl, "", Secret.of(NEW_KEY)!!) })

        val kept = stored(connection.id)
        assertEquals(elsewhere.baseUrl, kept.baseUrl)
        assertFalse(connections.hasKey(kept))
        assertTrue(keysFolder.listFiles().orEmpty().none { it.name.endsWith(".key") || it.name.endsWith(".next") })
        assertTrue(cipher.keys.isEmpty())
    }

    @Test
    fun `a move a process death cut short after its key was staged keeps the old address and key`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        keys.stage(connection.copy(baseUrl = elsewhere.baseUrl), Secret.of(NEW_KEY)!!)

        // The staged key's Keystore key stays while it's there, and is no backup's.
        assertTrue(File(keysFolder, "${connection.id}.next").isFile)
        assertNotBackedUp(NEW_KEY)

        assertEquals(Secret.of(FAKE_KEY), connections.use(connection) { it })
        assertFalse(File(keysFolder, "${connection.id}.next").exists())
    }

    @Test
    fun `a move a process death cut short after the address was kept finishes with the new key`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        val moved = connection.copy(baseUrl = elsewhere.baseUrl)
        keys.stage(moved, Secret.of(NEW_KEY)!!)
        settings.update { current -> current.copy(assistantConnections = listOf(moved)) }

        assertEquals(Secret.of(NEW_KEY), connections.use(moved) { it })
        assertEquals(listOf("${connection.id}.key"), keysFolder.list()!!.sorted())
    }

    @Test
    fun `a change of workspace a process death cut short keeps the key the workspace had, or finishes once the workspace was kept`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        val moved = connection.copy(workspace = "wrkspc_NextWorkspace1")

        // Cut short before the settings kept the workspace: the key stays the one it had.
        keys.stage(moved, Secret.of(NEW_KEY)!!)
        assertEquals(Secret.of(FAKE_KEY), connections.use(connection) { it })
        assertEquals(listOf("${connection.id}.key", "${connection.id}.shown"), keysFolder.list()!!.sorted())

        // Cut short after: the new key takes its place.
        keys.stage(moved, Secret.of(NEW_KEY)!!)
        settings.update { current -> current.copy(assistantConnections = listOf(moved)) }
        assertEquals(Secret.of(NEW_KEY), connections.use(moved) { it })
        assertEquals(listOf("${connection.id}.key"), keysFolder.list()!!.sorted())
    }

    @Test
    fun `an address changed without a key keeps the old key until the settings keep the change`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        store.refuse.set(true)

        assertEquals(AssistantError.CantSaveChange, failure { connections.change(connection.copy(baseUrl = elsewhere.baseUrl)) })
        assertTrue(connections.hasKey(connection))

        store.refuse.set(false)
        connections.change(connection.copy(baseUrl = elsewhere.baseUrl))
        assertFalse(connections.hasKey(stored(connection.id)))
    }

    @Test
    fun `disconnecting deletes the key even when the settings can't be written, says so, and finishes when tried again`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        store.refuse.set(true)

        assertEquals(AssistantError.CantDisconnect, failure { connections.remove(connection) })
        assertFalse(connections.hasKey(connection))
        assertEquals(1, settings.settings.first().assistantConnections.size)

        store.refuse.set(false)
        connections.remove(connection)
        assertTrue(settings.settings.first().assistantConnections.isEmpty())
    }

    @Test
    fun `a key's ending that couldn't be written shows as the generic one, never the old key's`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(FAKE_KEY)!!)
        assertEquals("sk-…mnop", connections.shownKey(connection))

        failShown.set(true)
        connections.replaceKey(connection, Secret.of(NEW_KEY)!!)
        assertEquals("…", connections.shownKey(connection))
        assertEquals(Secret.of(NEW_KEY), connections.use(connection) { it })

        failShown.set(false)
        connections.replaceKey(connection, Secret.of(NEW_KEY)!!)
        assertEquals("sk-…nmlk", connections.shownKey(connection))
    }

    @Test
    fun `what an earlier version kept of a key in the settings goes from them, and the connection asks for a model`() = runBlocking {
        val key = Secret.of(FAKE_KEY)!!
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, key)

        // As 0.5.1 wrote them, from a server that listed the key as a model's id, and a name pasted over.
        store.edit { preferences ->
            preferences[stringPreferencesKey("assistant_connections")] =
                """[{"id":"${connection.id}","maker":"${Makers.openAiCompatible.id}","model":"$FAKE_KEY","baseUrl":"${maker.baseUrl}","name":"$FAKE_KEY","workspace":"","listedModel":{"id":"$FAKE_KEY","name":"$FAKE_KEY"},"newer":"kept"}]"""
        }

        assertTrue(settingsText().contains(FAKE_KEY))

        connections.scrub()
        assertNotBackedUp(FAKE_KEY)
        val scrubbed = stored(connection.id)
        assertEquals("", scrubbed.model)
        assertEquals("", scrubbed.name)
        assertNull(scrubbed.listed)
        assertEquals("kept", (scrubbed.rest["newer"] as kotlinx.serialization.json.JsonPrimitive).content)

        // Asked to answer, it says to choose a model, before the key goes anywhere.
        assertEquals(AssistantError.NoModel, failure { connections.withKey(scrubbed) { error("Not reached") } })
        assertEquals(0, maker.server.requestCount)

        // One chosen, it works again.
        connections.change(scrubbed.copy(model = "safe-model"))
        maker.json("""{"data":[{"id":"safe-model"}]}""")
        val chosen = stored(connection.id)
        assertEquals(listOf("safe-model"), connections.withKey(chosen) { opened -> connections.client(chosen).models(chosen, opened).map { it.id } })
    }

    @Test
    fun `a model an earlier version kept that holds the key without its shape goes the first time the key is opened`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "safe-model", maker.baseUrl, Secret.of(PLAIN_KEY)!!)
        settings.update { current -> current.copy(assistantConnections = listOf(connection.copy(model = "m-$PLAIN_KEY", listed = ListedModel("m-$PLAIN_KEY", "Named $PLAIN_KEY")))) }

        // Its shape says nothing: Orbit's start leaves it.
        connections.scrub()
        assertEquals("m-$PLAIN_KEY", stored(connection.id).model)

        assertEquals(AssistantError.NoModel, failure { connections.withKey(stored(connection.id)) { error("Not reached") } })
        assertEquals("", stored(connection.id).model)
        assertNotBackedUp(PLAIN_KEY)
        assertEquals(0, maker.server.requestCount)
    }
}
