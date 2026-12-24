package com.hyuchia.orbit.settings

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantKeys
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Connections
import com.hyuchia.orbit.assistant.MakerClients
import com.hyuchia.orbit.assistant.MemoryCipher
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * Settings, the app's own, kept in a file, whose writes wait until they're let
 * through: a phone whose storage is slow just as a choice is made.
 */
private class SlowSettings(file: File) : DataStore<Preferences> {
    private val inner = settingsStoreIn(file)

    /** Done as a write begins. */
    val writing = CompletableDeferred<Unit>()

    /** What lets the writes through. */
    val through = CompletableDeferred<Unit>()

    override val data: Flow<Preferences> = inner.data

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        writing.complete(Unit)
        through.await()
        return inner.updateData(transform)
    }

    /** Settings there before the screen opens, written at once. */
    fun seed(change: (MutablePreferences) -> Unit) = runBlocking { inner.updateData { it.toMutablePreferences().apply(change) } }

    /** Whether the settings' file says `key` is `value` within a few seconds. */
    fun holds(key: String, value: Boolean): Boolean = holds { it[booleanPreferencesKey(key)] == value }

    /** Whether the settings' file says what `says` looks for within a few seconds. */
    fun holds(says: (Preferences) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000

        while (System.currentTimeMillis() < end) {
            if (says(runBlocking { inner.data.first() })) {
                return true
            }

            Thread.sleep(20)
        }

        return false
    }
}

/** The clipboard, which nothing here reads. */
private object NoClipboard : KeyClipboard {
    override fun text(): String? = null

    override fun clearIfHolds(key: Secret): Boolean = false
}

/** Conversations, which nothing here keeps. */
private object NoConversations : AssistantConversations {
    override suspend fun any(): Boolean = false

    override suspend fun deleteAll() = Unit
}

/** A choice made in Settings, and in Settings → Assistant, is kept however soon the screen closes after it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class ChoicesKeptOnLeavingTest {
    @get:Rule
    val compose = createComposeRule()

    private val root: File = Files.createTempDirectory("orbit-choices").toFile()
    private val store = SlowSettings(File(root, "settings.preferences_pb"))

    @After
    fun cleanUp() {
        store.through.complete(Unit)
        root.deleteRecursively()
    }

    @Test
    fun `haptics turned off just before Back are kept off`() {
        val app = ApplicationProvider.getApplicationContext<OrbitApplication>()
        val settings = SettingsRepository(store)
        var open by mutableStateOf(true)

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = false) {
                    if (open) {
                        SettingsScreen(onAssistant = {}, onAbout = {}, onTrash = {}, onBack = { open = false }, repository = settings)
                    }
                }
            }
        }

        compose.onNodeWithText(app.getString(R.string.settings_haptics)).performClick()
        compose.waitRunningMainUntil(5_000) { store.writing.isCompleted }

        // Back, while the storage is still writing.
        compose.runOnUiThread { open = false }
        compose.waitForIdle()
        store.through.complete(Unit)

        assertEquals(true, store.holds("haptics", false))
    }

    @Test
    fun `the web allowed in Settings, Assistant just before Back stays allowed`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val viewModels = ViewModelStore()

        try {
            val settings = SettingsRepository(store)
            val connections = AssistantConnections(settings, AssistantKeys(File(root, "keys"), MemoryCipher()), MakerClients())

            val model = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AssistantModel(connections, settings, NoConversations, NoClipboard) } })[AssistantModel::class]
            model.allowTheWeb(false)

            runBlocking { store.writing.await() }
            // Back: the screen's model goes, while the storage is still writing.
            viewModels.clear()
            store.through.complete(Unit)

            assertEquals(true, store.holds("assistant_uses_web", false))
        } finally {
            viewModels.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `an AI made the default just before Back stays the default`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val viewModels = ViewModelStore()
        val first = Connection("2f9c4a5e-0000-4000-8000-000000000001", "openai-compatible", "model-1", "https://ai.example.com/v1")
        val second = first.copy(id = "2f9c4a5e-0000-4000-8000-000000000002")
        store.seed { it[stringPreferencesKey("assistant_connections")] = Connections.encode(listOf(first, second)) }

        try {
            val settings = SettingsRepository(store)
            val connections = AssistantConnections(settings, AssistantKeys(File(root, "keys"), MemoryCipher()), MakerClients())

            val model = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AssistantModel(connections, settings, NoConversations, NoClipboard) } })[AssistantModel::class]
            val end = System.currentTimeMillis() + 5_000

            while (model.current.assistantConnections.size < 2 && System.currentTimeMillis() < end) {
                Thread.sleep(10)
            }

            model.open(second)
            model.makeDefault()

            runBlocking { store.writing.await() }
            // Back: the screen's model goes, while the storage is still writing.
            viewModels.clear()
            store.through.complete(Unit)

            assertEquals(true, store.holds { it[stringPreferencesKey("assistant_default_connection")] == second.id })
        } finally {
            viewModels.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `an AI renamed just before Back keeps its new name`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val viewModels = ViewModelStore()
        val server = Connection("2f9c4a5e-0000-4000-8000-000000000001", "openai-compatible", "model-1", "https://ai.example.com/v1")
        store.seed { it[stringPreferencesKey("assistant_connections")] = Connections.encode(listOf(server)) }

        try {
            val settings = SettingsRepository(store)
            val connections = AssistantConnections(settings, AssistantKeys(File(root, "keys"), MemoryCipher()), MakerClients())

            val model = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AssistantModel(connections, settings, NoConversations, NoClipboard) } })[AssistantModel::class]
            val end = System.currentTimeMillis() + 5_000

            while (model.current.assistantConnections.isEmpty() && System.currentTimeMillis() < end) {
                Thread.sleep(10)
            }

            model.open(server)
            model.startRenaming()
            model.opened!!.name.setTextAndPlaceCursorAtEnd("Home server")
            model.rename()

            runBlocking { store.writing.await() }
            // Back: the screen's model goes, while the storage is still writing.
            viewModels.clear()
            store.through.complete(Unit)

            assertEquals(true, store.holds { Connections.decode(it[stringPreferencesKey("assistant_connections")]).singleOrNull()?.name == "Home server" })
        } finally {
            viewModels.clear()
            Dispatchers.resetMain()
        }
    }
}
