package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.settingsStoreIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AssistantConnectionsTest {
    private val root: File = Files.createTempDirectory("orbit-connections").toFile()
    private val settingsFile = File(root, "files/datastore/settings.preferences_pb")
    private val settings = SettingsRepository(settingsStoreIn(settingsFile))
    private val cipher = MemoryCipher()
    private val keys = AssistantKeys(File(root, "no_backup/assistant/keys"), cipher)
    private val maker = FakeMaker()
    private val connections = AssistantConnections(settings, keys, MakerClients(maker.http), localServers = true)
    private val key = Secret.of(FAKE_KEY)!!

    @After
    fun cleanUp() {
        maker.close()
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

    @Test
    fun `connections go into the settings without their keys, and come back as they went`() = runBlocking {
        val first = connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, name = "My server")
        val second = connections.add(Makers.openAiCompatible, "other-model", maker.baseUrl, key)
        val read = settings.settings.first()

        assertEquals(listOf(first, second), read.assistantConnections)
        assertEquals(first, read.assistant)
        assertTrue(connections.hasKey(first))
        assertEquals("sk-…mnop", connections.shownKey(first))
        assertFalse(String(settingsFile.readBytes(), Charsets.ISO_8859_1).contains(FAKE_KEY))
        assertFalse(String(settingsFile.readBytes(), Charsets.ISO_8859_1).contains(FAKE_KEY.takeLast(8)))

        connections.setDefault(second)
        assertEquals(second, settings.settings.first().assistant)
    }

    @Test
    fun `a key is checked by listing the models it can use, the maker's recommended ones first`() = runBlocking {
        maker.json("""{"data":[{"id":"kimi-k3"},{"id":"kimi-k2.6"},{"id":"kimi-k3.1-pro"}]}""")
        val kimi = Makers.kimi.copy(baseUrls = listOf(maker.baseUrl))
        val models = AssistantConnections(settings, keys, MakerClients(maker.http), localServers = true).check(kimi, maker.baseUrl, key)

        assertEquals(listOf("kimi-k3.1-pro", "kimi-k3", "kimi-k2.6"), models.map { it.id })
    }

    @Test
    fun `more models come newest first where the maker says when each was made, else in the maker's order`() = runBlocking {
        // OpenAI's list isn't in any order, but says when each was made.
        maker.json("""{"data":[{"id":"gpt-5","created":1754000000},{"id":"gpt-6.2-astra","created":1790000000},{"id":"gpt-6.2-sol","created":1791000000},{"id":"gpt-5.5","created":1770000000}]}""")
        val openAi = Makers.openAi.copy(baseUrls = listOf(maker.baseUrl))
        assertEquals(listOf("gpt-6.2-sol", "gpt-6.2-astra", "gpt-5.5", "gpt-5"), connections.check(openAi, maker.baseUrl, key).map { it.id })

        // DeepSeek says nothing of when: its own order stays.
        maker.json("""{"data":[{"id":"deepseek-v3"},{"id":"deepseek-reasoner"},{"id":"deepseek-chat"}]}""")
        val deepSeek = Makers.deepSeek.copy(baseUrls = listOf(maker.baseUrl))
        assertEquals(listOf("deepseek-v3", "deepseek-reasoner", "deepseek-chat"), connections.check(deepSeek, maker.baseUrl, key).map { it.id })
    }

    @Test
    fun `a connection keeps what its maker listed of its model, and lets it go with that model`() = runBlocking {
        val fable = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true)
        val connection = connections.add(Makers.anthropic, "claude-fable-5-2", maker.baseUrl, key, listed = fable)
        assertEquals(fable, settings.settings.first().assistantConnections.single().listed)

        // Listed for another model, it isn't kept.
        assertNull(connections.add(Makers.anthropic, "claude-opus-4-8", maker.baseUrl, key, listed = fable).listed)

        connections.change(connection.copy(model = "claude-opus-5-5"))
        assertNull(settings.settings.first().assistantConnections.first { it.id == connection.id }.listed)
    }

    @Test
    fun `the computer's fake is no address of any maker's unless local servers are allowed, as release builds never allow them`() {
        assertTrue(Addresses.fake("http://10.0.2.2:8677/v1", localServers = true))
        assertFalse(Addresses.fake("http://10.0.2.2:8677/v1", localServers = false))
        assertFalse(Addresses.fake("http://localhost:8677/v1", localServers = false))
        assertFalse(Addresses.fake("https://api.moonshot.ai/v1", localServers = true))
    }

    @Test
    fun `a maker's connection takes a fake on the computer only in a debug build, for device checks`() {
        assertEquals("http://10.0.2.2:8677/v1", runBlocking { connections.add(Makers.kimi, "kimi-k3", "http://10.0.2.2:8677/v1", key) }.baseUrl)
        assertEquals(AssistantError.NotHttps, failure { AssistantConnections(settings, keys, MakerClients(maker.http), localServers = false).add(Makers.kimi, "kimi-k3", "http://10.0.2.2:8677/v1", key) })
        assertEquals(AssistantError.NotHttps, failure { connections.add(Makers.kimi, "kimi-k3", "http://my-server.example/v1", key) })
    }

    @Test
    fun `a maker's connection takes only the maker's own addresses, and another server only an https one`() {
        assertEquals(AssistantError.NotHttps, failure { connections.add(Makers.anthropic, "claude-opus-5-5", "https://api.anthropic.example/v1", key) })
        assertEquals(AssistantError.NotHttps, failure { AssistantConnections(settings, keys, MakerClients(maker.http), localServers = false).add(Makers.openAiCompatible, "m", "http://my-server.example/v1", key) })
        assertEquals(emptyList<Connection>(), runBlocking { settings.settings.first().assistantConnections })
    }

    @Test
    fun `changing a connection's address forgets its key, which belonged to the old one, changing its model doesn't`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key)

        connections.change(connection.copy(model = "other-model", name = "Renamed"))
        assertTrue(connections.hasKey(connection))
        assertEquals("other-model", settings.settings.first().assistantConnections.single().model)

        connections.change(connection.copy(baseUrl = "https://elsewhere.example/v1"))
        assertFalse(connections.hasKey(connection))
        assertEquals("https://elsewhere.example/v1", settings.settings.first().assistantConnections.single().baseUrl)
    }

    @Test
    fun `disconnecting the last one deletes its key and the Keystore's key, and the default with it`() = runBlocking {
        val connection = connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key)
        connections.setDefault(connection)
        connections.remove(connection)
        val read = settings.settings.first()

        assertEquals(emptyList<Connection>(), read.assistantConnections)
        assertNull(read.defaultConnection)
        assertFalse(connections.hasKey(connection))
        assertTrue(cipher.keys.isEmpty())
    }

    @Test
    fun `a turn gets the key, held to its address, renewed first after an upgrade to Android 15`() = runBlocking {
        cipher.android15 = false
        val connection = connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key)
        cipher.android15 = true

        val opened = connections.use(connection) { it }
        assertEquals(key, opened)
        assertEquals(maker.baseUrl, opened.address.toString().trimEnd('/'))
        assertEquals(listOf("orbit-assistant-keys-1"), cipher.forgotten)
        assertEquals(setOf("orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
        assertEquals(key, connections.use(connection) { it })
    }

    @Test
    fun `a workspace is an Anthropic workspace id, and a key typed in its field is refused as one`() {
        assertEquals(AssistantError.NotAWorkspace, failure { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, workspace = "my workspace") })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, workspace = FAKE_KEY) })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, workspace = "sk-ant-api03-${"Ab1".repeat(12)}") })
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, workspace = "Ab1Cd2Ef3Gh4Ij5Kl6Mn7Op8Qr9") })
        assertEquals(emptyList<Connection>(), runBlocking { settings.settings.first().assistantConnections })
        assertTrue(cipher.keys.isEmpty())

        val connection = runBlocking { connections.add(Makers.openAiCompatible, "fake-model", maker.baseUrl, key, name = "Work", workspace = " wrkspc_01JwQvzr7rXLA5AGx3HKfFUJ ") }
        assertEquals("wrkspc_01JwQvzr7rXLA5AGx3HKfFUJ", connection.workspace)
        assertEquals(AssistantError.LooksLikeAKey, failure { connections.change(connection.copy(workspace = FAKE_KEY)) })
    }

    @Test
    fun `models of every shape servers list are taken, mixed case and long ones too`() = runBlocking {
        val ids = listOf(
            "Qwen/Qwen3-235B-A22B-Instruct-2507",
            "moonshotai/Kimi-K2-Instruct-0905",
            "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            "mistralai/Mistral-Small-3.2-24B-Instruct-2506",
            "NousResearch/Hermes-3-Llama-3.1-405B",
            "claude-haiku-4-5-20251001",
        )

        for (id in ids) {
            val connection = connections.add(Makers.openAiCompatible, id, maker.baseUrl, key, name = "Llama-3.3-70B-Instruct-Turbo on my server")
            assertEquals(id, connection.model)
            connections.change(connection.copy(model = id, name = "Renamed"))
            assertEquals(id, settings.settings.first().assistantConnections.first { it.id == connection.id }.model)
        }
    }

    @Test
    fun `what a newer version wrote in a connection, or a maker it added, is kept`() {
        val written = """[{"id":"a","maker":"a-newer-maker","model":"m","baseUrl":"https://new.example/v1","name":"","color":"teal"}]"""
        val read = Connections.decode(written)

        assertNull(read.single().maker)
        assertEquals(JsonPrimitive("teal"), read.single().rest["color"])
        val again = Json.parseToJsonElement(Connections.encode(read.map { it.copy(name = "Mine") })).jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("teal"), again["color"])
        assertEquals(JsonPrimitive("a-newer-maker"), again["maker"])
        assertEquals(JsonPrimitive("Mine"), again["name"])
    }

    @Test
    fun `a listed model goes into the settings and comes back, and one this version can't read stays as it was`() {
        val listed = Connection("a", Makers.anthropic.id, "claude-fable-5-2", "https://api.anthropic.com/v1", listed = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true, pictures = true, pdfs = false))
        assertEquals(listOf(listed), Connections.decode(Connections.encode(listOf(listed))))
        val fields = Json.parseToJsonElement(Connections.encode(listOf(listed))).jsonArray.single().jsonObject["listedModel"]!!.jsonObject
        assertEquals(JsonPrimitive(true), fields["pictures"])
        assertEquals(JsonPrimitive(false), fields["pdfs"])

        // Kept by an earlier version, it says nothing of what the model reads, and nothing of it is written.
        val earlier = Connections.decode("""[{"id":"a","maker":"anthropic","model":"claude-fable-5-2","baseUrl":"https://api.anthropic.com/v1","name":"","listedModel":{"id":"claude-fable-5-2","name":"Claude Fable 5.2","adaptiveThinking":true}}]""").single()
        assertEquals(ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true), earlier.listed)
        assertEquals(setOf("id", "name", "adaptiveThinking"), Json.parseToJsonElement(Connections.encode(listOf(earlier))).jsonArray.single().jsonObject["listedModel"]!!.jsonObject.keys)
        val unknown = listed.copy(listed = ListedModel("claude-x", "Claude X"))
        assertEquals(listOf(unknown), Connections.decode(Connections.encode(listOf(unknown))))

        val written = """[{"id":"a","maker":"anthropic","model":"claude-fable-5-2","baseUrl":"https://api.anthropic.com/v1","name":"","listedModel":"Claude Fable 5.2"}]"""
        val read = Connections.decode(written).single()
        assertNull(read.listed)
        assertEquals(JsonPrimitive("Claude Fable 5.2"), Json.parseToJsonElement(Connections.encode(listOf(read))).jsonArray.single().jsonObject["listedModel"])
    }

    @Test
    fun `a listing refreshed takes the list's fields, keeping only what a newer version added that the list doesn't set`() {
        val newer = JsonObject(mapOf("prices" to JsonPrimitive(8), "pictures" to JsonPrimitive("yes"), "pdfs" to JsonPrimitive("maybe")))
        val kept = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, rest = newer)
        val fresh = ListedModel("claude-haiku-4-5-20251001", "Claude Haiku 4.5", adaptiveThinking = false, pictures = true)

        assertEquals(fresh.copy(rest = JsonObject(mapOf("prices" to JsonPrimitive(8), "pdfs" to JsonPrimitive("maybe")))), refreshedListing(kept, fresh))
        assertEquals(kept, refreshedListing(kept, null))
        assertEquals(fresh, refreshedListing(null, fresh))
    }

    @Test
    fun `what a newer version wrote inside a listed model, or gave another shape, survives a save`() = runBlocking {
        val inside = """{"id":"claude-fable-5-2","name":"Claude Fable 5.2","adaptiveThinking":"yes","pictures":"yes","display":"updates","prices":{"input":8}}"""
        val written = """[{"id":"a","maker":"anthropic","model":"claude-fable-5-2","baseUrl":"${maker.baseUrl}","name":"","workspace":"","listedModel":$inside}]"""
        val read = Connections.decode(written).single()
        assertEquals("Claude Fable 5.2", read.listed?.name)
        assertNull(read.listed?.adaptiveThinking)
        assertNull(read.listed?.pictures)

        // Saved by this version, renamed through the settings as Settings does it: the newer fields, and the one it couldn't read, stay.
        settings.update { it.copy(assistantConnections = listOf(read)) }
        connections.change(read.copy(name = "Mine"))
        val saved = Json.parseToJsonElement(Connections.encode(settings.settings.first().assistantConnections)).jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("Mine"), saved["name"])
        assertEquals(Json.parseToJsonElement(inside), saved["listedModel"])

        // A name of another shape stays as it came, too.
        val otherName = """{"id":"claude-fable-5-2","name":{"en":"Claude Fable 5.2"}}"""
        val again = Connections.decode(written.replace(inside, otherName)).single()
        assertEquals("", again.listed?.name)
        assertEquals(Json.parseToJsonElement(otherName), Json.parseToJsonElement(Connections.encode(listOf(again))).jsonArray.single().jsonObject["listedModel"])
    }

    @Test
    fun `connections that can't be read are none, and the other settings stay`() {
        assertEquals(emptyList<Connection>(), Connections.decode("not json"))
        assertEquals(emptyList<Connection>(), Connections.decode("""{"id":"a"}"""))
        assertEquals(emptyList<Connection>(), Connections.decode("""[{"maker":"anthropic"}]"""))
        assertEquals(emptyList<Connection>(), Connections.decode(null))
    }
}
