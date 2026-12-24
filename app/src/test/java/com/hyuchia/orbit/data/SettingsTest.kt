package com.hyuchia.orbit.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyuchia.orbit.assistant.Connection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Modifier
import java.nio.file.Files

/**
 * Settings whose reads fail as `failing` says, by read (the first is 1),
 * before or after giving what `held` holds: a disk that fails now and then.
 */
private class FlakyStore(private val failing: (read: Int) -> Failing?) : DataStore<Preferences> {
    enum class Failing { Before, After }

    val held = MutableStateFlow(preferencesOf())

    var reads = 0
        private set

    override val data: Flow<Preferences> = flow {
        reads++
        val failure = failing(reads)

        if (failure == Failing.Before) {
            throw IOException("The disk failed")
        }

        if (failure == Failing.After) {
            emit(held.value)
            throw IOException("The disk failed")
        }

        emitAll(held)
    }

    /** Whether writes fail, as on a full storage. */
    var full = false

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        if (full) {
            throw IOException("No space left on device")
        }

        return transform(held.value).also { held.value = it }
    }
}

/**
 * The settings' file as the app writes it, with its writes held halfway
 * until [release]: the store has counted each as the next version, and the
 * file doesn't hold it yet, as while it goes to the disk.
 */
private class HeldWrites : Serializer<Preferences> {
    /** A write is held. */
    val writing = CompletableDeferred<Unit>()

    /** Lets the writes held go on to the disk. */
    val release = CompletableDeferred<Unit>()

    override val defaultValue: Preferences get() = PreferencesFileSerializer.defaultValue

    override suspend fun readFrom(input: InputStream): Preferences = PreferencesFileSerializer.readFrom(input)

    override suspend fun writeTo(t: Preferences, output: OutputStream) {
        writing.complete(Unit)
        release.await()
        PreferencesFileSerializer.writeTo(t, output)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTest {
    private val folder: File = Files.createTempDirectory("orbit-settings").toFile()
    private val store = settingsStoreIn(File(folder, "settings.preferences_pb"))

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `private maps lock again after a minute until another time is chosen, which is kept by its name`() = runTest {
        val settings = SettingsRepository(store)
        assertEquals(PrivateLockDelay.OneMinute, settings.settings.first().lockPrivateMapsAfter)

        settings.update { it.copy(lockPrivateMapsAfter = PrivateLockDelay.RightAway) }
        assertEquals(PrivateLockDelay.RightAway, settings.settings.first().lockPrivateMapsAfter)

        // A choice a newer version added reads as the default here.
        store.edit { it[stringPreferencesKey("lock_private_maps_after")] = "AfterAnHour" }
        assertEquals(PrivateLockDelay.OneMinute, settings.settings.first().lockPrivateMapsAfter)
    }

    @Test
    fun `reminders are on until turned off, and Orbit asks for notifications once`() = runTest {
        val settings = SettingsRepository(store)
        assertEquals(true, settings.settings.first().reminders)
        assertEquals(false, settings.settings.first().notificationsAsked)

        settings.update { it.copy(reminders = false, notificationsAsked = true) }
        assertEquals(false, settings.settings.first().reminders)
        assertEquals(true, settings.settings.first().notificationsAsked)
    }

    @Test
    fun `a choice a newer version made stays as it was while other settings change here`() = runTest {
        val settings = SettingsRepository(store)
        store.edit { it[stringPreferencesKey("theme_mode")] = "Sepia" }
        assertEquals(ThemeMode.System, settings.settings.first().themeMode)

        settings.update { it.copy(haptics = false) }
        assertEquals("Sepia", store.data.first()[stringPreferencesKey("theme_mode")])
        assertEquals(false, settings.settings.first().haptics)

        // Chosen here, it's this version's choice.
        settings.update { it.copy(themeMode = ThemeMode.Dark) }
        assertEquals("Dark", store.data.first()[stringPreferencesKey("theme_mode")])
    }

    @Test
    fun `a setting a newer version keeps as another type reads as the default, and stays as it was`() = runTest {
        val settings = SettingsRepository(store)
        store.edit { it[stringPreferencesKey("presentation_seconds")] = "slow" }
        assertEquals(AppSettings().presentationSeconds, settings.settings.first().presentationSeconds)

        settings.update { it.copy(snapPlanets = !it.snapPlanets) }
        assertEquals("slow", store.data.first()[stringPreferencesKey("presentation_seconds")])
    }

    @Test
    fun `a map brings 20 new cards a day until the learner chooses how many, and a number that makes no sense reads as 20`() = runTest {
        val settings = SettingsRepository(store)
        assertEquals(20, settings.settings.first().newCardsADay)

        settings.update { it.copy(newCardsADay = 5) }
        assertEquals(5, settings.settings.first().newCardsADay)
        // Other settings changing leave it as chosen.
        settings.update { it.copy(haptics = false) }
        assertEquals(5, settings.settings.first().newCardsADay)

        // A number another version chose, Settings' choices or not, is kept as it is.
        store.edit { it[intPreferencesKey("new_cards_a_day")] = 15 }
        assertEquals(15, settings.settings.first().newCardsADay)

        store.edit { it[intPreferencesKey("new_cards_a_day")] = 0 }
        assertEquals(20, settings.settings.first().newCardsADay)
    }

    @Test
    fun `locked private maps keep their place on Home until they're chosen to hide`() = runTest {
        val settings = SettingsRepository(store)
        assertEquals(false, settings.settings.first().hideLockedPrivateMaps)

        settings.update { it.copy(hideLockedPrivateMaps = true) }
        assertEquals(true, settings.settings.first().hideLockedPrivateMaps)
        assertEquals(true, SettingsRepository(store).settings.first().hideLockedPrivateMaps)

        // Settings another version wrote keep this one as it was.
        settings.update { it.copy(haptics = false) }
        assertEquals(true, settings.settings.first().hideLockedPrivateMaps)
    }

    @Test
    fun `every setting chosen is kept, and read back as it was chosen`() = runTest {
        val chosen = AppSettings(
            themeMode = ThemeMode.Dark,
            dynamicColor = false,
            haptics = false,
            snapPlanets = false,
            newMapStyle = "night",
            sortOrder = SortOrder.Title,
            presentationSeconds = 8,
            receiveFromNearby = false,
            nearbyName = "Ana's tablet",
            captureMapId = "lisbon",
            syncFolder = "content://com.android.externalstorage.documents/tree/primary%3AMaps",
            presentAskNames = false,
            presentRequirePin = true,
            presentLimit = 12,
            shareRequirePin = true,
            shareLimit = 3,
            checkForUpdates = false,
            lockPrivateMapsAfter = PrivateLockDelay.FifteenMinutes,
            hideLockedPrivateMaps = true,
            storageNoteDismissed = true,
            folderNoticesDismissed = setOf("older:pixel:5:1"),
            newCardsADay = 30,
            reminders = false,
            notificationsAsked = true,
            assistantConnections = listOf(
                Connection("2f9c4a5e-0000-4000-8000-000000000001", "anthropic", "claude-opus-5-5", "https://api.anthropic.com/v1", "Claude", "wrkspc_01"),
                Connection("2f9c4a5e-0000-4000-8000-000000000002", "openai-compatible", "llama", "https://ai.example.com/v1"),
            ),
            defaultConnection = "2f9c4a5e-0000-4000-8000-000000000002",
            assistantReadsOtherMaps = false,
            assistantChangesOtherMaps = false,
            assistantUsesWeb = false,
            assistantPrivateMaps = true,
        )

        // Each one other than its default, so a setting added without its line in update() or read() fails here.
        val defaults = AppSettings()

        AppSettings::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.forEach { field ->
            field.isAccessible = true
            assertNotEquals("${field.name} is chosen here as its default", field.get(defaults), field.get(chosen))
        }

        val settings = SettingsRepository(store)
        settings.update { chosen }
        assertEquals(chosen, settings.settings.first())
        assertEquals(chosen, SettingsRepository(store).settings.first())

        // Changing one leaves the others as they were chosen.
        settings.update { it.copy(haptics = true) }
        assertEquals(chosen.copy(haptics = true), settings.settings.first())
    }

    @Test
    fun `a first read that fails shows the defaults, and the one following the settings sees them once they're read`() = runTest {
        val store = FlakyStore { read -> if (read == 1) FlakyStore.Failing.Before else null }
        store.held.value = preferencesOf(booleanPreferencesKey("haptics") to false)
        val settings = SettingsRepository(store)
        val seen = mutableListOf<AppSettings>()
        backgroundScope.launch { settings.settings.collect { seen += it } }

        runCurrent()
        assertEquals(listOf(AppSettings()), seen)

        advanceTimeBy(1_001)
        assertEquals(listOf(AppSettings(), AppSettings(haptics = false)), seen)

        // And it goes on following them.
        settings.update { it.copy(snapPlanets = false) }
        runCurrent()
        assertEquals(AppSettings(haptics = false, snapPlanets = false), seen.last())
    }

    @Test
    fun `a read that fails after the settings were read keeps them, and tries again, waiting longer each time`() = runTest {
        val store = FlakyStore { read ->
            when (read) {
                1 -> FlakyStore.Failing.After
                2 -> FlakyStore.Failing.Before
                else -> null
            }
        }

        store.held.value = preferencesOf(booleanPreferencesKey("haptics") to false)
        val settings = SettingsRepository(store)
        val seen = mutableListOf<AppSettings>()
        backgroundScope.launch { settings.settings.collect { seen += it } }

        runCurrent()
        // Read, then failed: what was read stays, rather than the defaults.
        assertEquals(listOf(AppSettings(haptics = false)), seen)
        store.held.value = preferencesOf(booleanPreferencesKey("haptics") to false, booleanPreferencesKey("snap_planets") to false)

        advanceTimeBy(1_001)
        assertEquals(2, store.reads)
        assertEquals(listOf(AppSettings(haptics = false)), seen)

        // Failed twice in a row, it waits twice as long.
        advanceTimeBy(1_998)
        assertEquals(2, store.reads)
        advanceTimeBy(3)
        assertEquals(3, store.reads)
        assertEquals(listOf(AppSettings(haptics = false), AppSettings(haptics = false, snapPlanets = false)), seen)
    }

    @Test
    fun `one that starts following the settings while a choice is being written sees it once it's written`() = runTest {
        val writes = HeldWrites()

        val store = PreferenceDataStoreFactory.create(
            storage = FileStorage(writes, produceFile = { File(folder, "settings.preferences_pb") }),
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = backgroundScope,
        )

        val settings = SettingsRepository(store, backgroundScope)

        settings.choose { it.copy(notificationsAsked = true) }
        runCurrent()
        assertTrue(writes.writing.isCompleted)

        // A screen made now, say after a rotation, starts following them halfway through the write.
        val seen = mutableListOf<AppSettings>()
        backgroundScope.launch { settings.settings.collect { seen += it } }
        runCurrent()
        assertEquals(listOf(AppSettings()), seen)

        // Written, it's what a fresh read finds, and what the one following them sees.
        writes.release.complete(Unit)
        runCurrent()
        assertTrue(settings.settings.first().notificationsAsked)
        assertEquals(listOf(AppSettings(), AppSettings(notificationsAsked = true)), seen)
    }

    @Test
    fun `quick choices join the writes in the order they were made, before choose returns`() = runTest {
        val store = FlakyStore { null }
        val settings = SettingsRepository(store, CoroutineScope(SupervisorJob() + Dispatchers.Default))

        settings.choose { it.copy(haptics = false) }
        settings.choose { it.copy(haptics = true, snapPlanets = false) }

        assertEquals(preferencesOf(booleanPreferencesKey("haptics") to true, booleanPreferencesKey("snap_planets") to false), store.held.value)
    }

    @Test
    fun `a choice the storage couldn't keep says so`() = runTest {
        val store = FlakyStore { null }.apply { full = true }
        val settings = SettingsRepository(store, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val failed = CompletableDeferred<Unit>()

        settings.choose(onFailed = { failed.complete(Unit) }) { it.copy(haptics = false) }

        withContext(Dispatchers.Default) { withTimeout(5_000) { failed.await() } }
        assertEquals(AppSettings(), settings.settings.first())
    }
}
