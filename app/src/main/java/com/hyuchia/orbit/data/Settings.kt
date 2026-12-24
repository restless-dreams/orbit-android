package com.hyuchia.orbit.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Connections
import com.hyuchia.orbit.study.NEW_CARDS_A_DAY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** How long after a read of the settings fails they're read again, the first time. */
private val READ_AGAIN_AFTER = 1.seconds

/** How many times that wait doubles as reads go on failing, to about a minute. */
private const val READ_AGAIN_DOUBLINGS = 6

enum class ThemeMode { System, Light, Dark }

/** How the home screen orders maps. */
enum class SortOrder { Edited, Opened, Created, Title }

/** How long Orbit can be off screen before private maps lock again. */
enum class PrivateLockDelay(val seconds: Long) {
    RightAway(0),
    OneMinute(60),
    FiveMinutes(5 * 60),
    FifteenMinutes(15 * 60),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.System,

    /** Material You: the wallpaper's colors, on Android 12 and later. */
    val dynamicColor: Boolean = true,

    val haptics: Boolean = true,

    /** A flicked orbit brings the nearest planet to the top as it stops. */
    val snapPlanets: Boolean = true,

    /** The style new maps pick, or null for the app's colors. */
    val newMapStyle: String? = null,

    val sortOrder: SortOrder = SortOrder.Edited,

    /** Seconds a presentation stays on each idea before moving on; 0 waits for a tap. */
    val presentationSeconds: Int = 0,

    /** Other devices with Orbit open on the same Wi-Fi can offer maps here; each still has to be accepted. */
    val receiveFromNearby: Boolean = true,

    /** What devices on the same Wi-Fi see this one called, or null for the device's own name. */
    val nearbyName: String? = null,

    /** The map ideas were last caught into, from the tile or another app: where the next ones go. */
    val captureMapId: String? = null,

    /** The folder the maps are kept in as markdown files (see [FolderSync]), as the system's address for it. */
    val syncFolder: String? = null,

    /** Joining a presentation in browsers asks for a name; the last choice is the next presentation's. */
    val presentAskNames: Boolean = true,

    /** Joining a presentation in browsers takes a PIN besides the code. */
    val presentRequirePin: Boolean = false,

    /** How many browsers may follow a presentation at once; 0 for no limit. */
    val presentLimit: Int = 0,

    /** Opening a map on a computer takes a PIN besides the code. */
    val shareRequirePin: Boolean = false,

    /** How many devices may open a shared map at once; 0 for no limit. */
    val shareLimit: Int = 0,

    /** Copies no store updates (the APK from the website and GitHub) look for new versions once a day: see [Updates]. */
    val checkForUpdates: Boolean = true,

    /** How long Orbit can be off screen before private maps lock again; the screen turning off locks them at once. */
    val lockPrivateMapsAfter: PrivateLockDelay = PrivateLockDelay.OneMinute,

    /** Locked, private maps are left out of Home altogether, rather than keeping their place there locked. */
    val hideLockedPrivateMaps: Boolean = false,

    /** Home's card saying the maps stay on this device, unless a folder syncs them, was put away. */
    val storageNoteDismissed: Boolean = false,

    /** The notices about other devices in the folder that were put away (see [FolderNotice.key]), so only new ones show. */
    val folderNoticesDismissed: Set<String> = emptySet(),

    /** How many new cards a map brings into each day's study, after the ones that are due: the learner's choice. */
    val newCardsADay: Int = NEW_CARDS_A_DAY,

    /** Ideas' dates remind on this device when they come (see [com.hyuchia.orbit.reminders.Reminders]). */
    val reminders: Boolean = true,

    /**
     * Orbit asked to post notifications, the first time a date was set on
     * Android 13 or later: it asks once, and Settings offers it again.
     */
    val notificationsAsked: Boolean = false,

    /**
     * The AIs connected for the assistant (Settings → Assistant), without
     * their keys: only this phone's Keystore opens those
     * ([com.hyuchia.orbit.assistant.AssistantKeys]), so a phone restored
     * from a backup lists these with "Add the key again".
     */
    val assistantConnections: List<Connection> = emptyList(),

    /** The connection the assistant uses unless a conversation picks another, by its id; null for the first one. */
    val defaultConnection: String? = null,

    /** What the assistant may do (Settings → Assistant): read maps other than the conversation's. */
    val assistantReadsOtherMaps: Boolean = true,

    /** Change maps other than the conversation's, and make new ones: each change asked first once a conversation, and undoable. */
    val assistantChangesOtherMaps: Boolean = true,

    /** Search and read the web, where the AI connected can. */
    val assistantUsesWeb: Boolean = true,

    /** Private maps, while they're unlocked: such a conversation is never kept. */
    val assistantPrivateMaps: Boolean = false,
)

// A settings file that can't be read starts over instead of stopping the app: settings are quick to choose
// again, and no map is in them.
private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** The settings in `file` (`datastore/settings.preferences_pb` in the app's files), as the app reads them: for tests. */
internal fun settingsStoreIn(file: File): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    produceFile = { file },
)

private object Keys {
    val themeMode = stringPreferencesKey("theme_mode")
    val dynamicColor = booleanPreferencesKey("dynamic_color")
    val haptics = booleanPreferencesKey("haptics")
    val snapPlanets = booleanPreferencesKey("snap_planets")
    val newMapStyle = stringPreferencesKey("new_map_style")
    val sortOrder = stringPreferencesKey("sort_order")
    val presentationSeconds = intPreferencesKey("presentation_seconds")
    val receiveFromNearby = booleanPreferencesKey("receive_from_nearby")
    val nearbyName = stringPreferencesKey("nearby_name")
    val captureMapId = stringPreferencesKey("capture_map_id")
    val syncFolder = stringPreferencesKey("sync_folder")
    val presentAskNames = booleanPreferencesKey("present_ask_names")
    val presentRequirePin = booleanPreferencesKey("present_require_pin")
    val presentLimit = intPreferencesKey("present_limit")
    val shareRequirePin = booleanPreferencesKey("share_require_pin")
    val shareLimit = intPreferencesKey("share_limit")
    val checkForUpdates = booleanPreferencesKey("check_for_updates")
    val lockPrivateMapsAfter = stringPreferencesKey("lock_private_maps_after")
    val hideLockedPrivateMaps = booleanPreferencesKey("hide_locked_private_maps")
    val storageNoteDismissed = booleanPreferencesKey("storage_note_dismissed")
    val folderNoticesDismissed = stringSetPreferencesKey("folder_notices_dismissed")
    val newCardsADay = intPreferencesKey("new_cards_a_day")
    val reminders = booleanPreferencesKey("reminders")
    val notificationsAsked = booleanPreferencesKey("notifications_asked")
    val assistantConnections = stringPreferencesKey("assistant_connections")
    val defaultConnection = stringPreferencesKey("assistant_default_connection")
    val assistantReadsOtherMaps = booleanPreferencesKey("assistant_reads_other_maps")
    val assistantChangesOtherMaps = booleanPreferencesKey("assistant_changes_other_maps")
    val assistantUsesWeb = booleanPreferencesKey("assistant_uses_web")
    val assistantPrivateMaps = booleanPreferencesKey("assistant_private_maps")
}

/** The value at `key`; null without one, or with one of another type. */
private inline fun <reified T> Preferences.valueOf(key: Preferences.Key<T>): T? = asMap()[key] as? T

class SettingsRepository internal constructor(
    private val store: DataStore<Preferences>,

    /** Where [choose] writes: one that outlives every screen, the app's own. */
    private val choices: CoroutineScope = CoroutineScope(SupervisorJob()),
) {
    constructor(context: Context, choices: CoroutineScope) : this(context.settingsStore, choices)

    /**
     * The settings, as they change. A read that fails (the disk, say)
     * shows the defaults if nothing was read yet, or keeps what was, and
     * reads again after a while, longer each time it fails again: the one
     * following them sees the settings come back, however long it follows.
     */
    val settings: Flow<AppSettings> = flow {
        var shown = false
        var failures = 0

        val preferences = store.data
            .onEach { failures = 0 }
            .retryWhen { failure, _ ->
                if (failure !is IOException) {
                    return@retryWhen false
                }

                if (failures == 0) {
                    Logs.warn("Settings", "Couldn't read the settings", failure)
                }

                if (!shown) {
                    emit(emptyPreferences())
                }

                delay(READ_AGAIN_AFTER * (1 shl failures.coerceAtMost(READ_AGAIN_DOUBLINGS)))
                failures++
                true
            }
            .onEach { shown = true }

        emitAll(preferences.map(::read))
    }

    /**
     * Makes a choice the settings keep, as [update] does, whatever becomes
     * of the screen it was made on: leaving it at once doesn't undo it. It
     * joins the writes in line before this returns, so quick choices are
     * kept in the order they were made. `onFailed` hears when the storage
     * couldn't keep it (full, say), on whichever thread found that out.
     */
    fun choose(onFailed: () -> Unit = {}, change: (AppSettings) -> AppSettings) {
        choices.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!update(change)) {
                onFailed()
            }
        }
    }

    /**
     * Changes the settings. Only the keys whose value changes are written:
     * one holding a choice this version can't read, which reads as the
     * default, stays as the newer version that chose it left it. Storage
     * that's full or gone leaves them as they were, which the log says,
     * rather than stopping Orbit: true when the settings hold the change
     * now (written, or nothing to write), false when they couldn't be
     * written, for a change that must not go on without it.
     */
    suspend fun update(change: (AppSettings) -> AppSettings): Boolean = try {
        write(change)
        true
    } catch (failed: IOException) {
        Logs.warn("Settings", "Couldn't write the settings", failed)
        false
    }

    private suspend fun write(change: (AppSettings) -> AppSettings) {
        store.edit { preferences ->
            val current = read(preferences)
            val next = change(current)

            fun <T> keep(key: Preferences.Key<T>, value: (AppSettings) -> T) {
                if (value(next) != value(current)) {
                    preferences[key] = value(next)
                }
            }

            keep(Keys.themeMode) { it.themeMode.name }
            keep(Keys.dynamicColor) { it.dynamicColor }
            keep(Keys.haptics) { it.haptics }
            keep(Keys.snapPlanets) { it.snapPlanets }
            keep(Keys.newMapStyle) { it.newMapStyle.orEmpty() }
            keep(Keys.sortOrder) { it.sortOrder.name }
            keep(Keys.presentationSeconds) { it.presentationSeconds }
            keep(Keys.receiveFromNearby) { it.receiveFromNearby }
            keep(Keys.nearbyName) { it.nearbyName.orEmpty() }
            keep(Keys.captureMapId) { it.captureMapId.orEmpty() }
            keep(Keys.syncFolder) { it.syncFolder.orEmpty() }
            keep(Keys.presentAskNames) { it.presentAskNames }
            keep(Keys.presentRequirePin) { it.presentRequirePin }
            keep(Keys.presentLimit) { it.presentLimit }
            keep(Keys.shareRequirePin) { it.shareRequirePin }
            keep(Keys.shareLimit) { it.shareLimit }
            keep(Keys.checkForUpdates) { it.checkForUpdates }
            keep(Keys.lockPrivateMapsAfter) { it.lockPrivateMapsAfter.name }
            keep(Keys.hideLockedPrivateMaps) { it.hideLockedPrivateMaps }
            keep(Keys.storageNoteDismissed) { it.storageNoteDismissed }
            keep(Keys.folderNoticesDismissed) { it.folderNoticesDismissed }
            keep(Keys.newCardsADay) { it.newCardsADay }
            keep(Keys.reminders) { it.reminders }
            keep(Keys.notificationsAsked) { it.notificationsAsked }
            keep(Keys.assistantConnections) { Connections.encode(it.assistantConnections) }
            keep(Keys.defaultConnection) { it.defaultConnection.orEmpty() }
            keep(Keys.assistantReadsOtherMaps) { it.assistantReadsOtherMaps }
            keep(Keys.assistantChangesOtherMaps) { it.assistantChangesOtherMaps }
            keep(Keys.assistantUsesWeb) { it.assistantUsesWeb }
            keep(Keys.assistantPrivateMaps) { it.assistantPrivateMaps }
        }
    }

    /** The settings `preferences` hold: a key missing, or holding a value of another type (a newer version's, say), reads as its default. */
    private fun read(preferences: Preferences): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            themeMode = preferences.valueOf(Keys.themeMode)?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: defaults.themeMode,
            dynamicColor = preferences.valueOf(Keys.dynamicColor) ?: defaults.dynamicColor,
            haptics = preferences.valueOf(Keys.haptics) ?: defaults.haptics,
            snapPlanets = preferences.valueOf(Keys.snapPlanets) ?: defaults.snapPlanets,
            newMapStyle = preferences.valueOf(Keys.newMapStyle)?.ifEmpty { null },
            sortOrder = preferences.valueOf(Keys.sortOrder)?.let { name -> SortOrder.entries.firstOrNull { it.name == name } } ?: defaults.sortOrder,
            presentationSeconds = preferences.valueOf(Keys.presentationSeconds) ?: defaults.presentationSeconds,
            receiveFromNearby = preferences.valueOf(Keys.receiveFromNearby) ?: defaults.receiveFromNearby,
            nearbyName = preferences.valueOf(Keys.nearbyName)?.ifEmpty { null },
            captureMapId = preferences.valueOf(Keys.captureMapId)?.ifEmpty { null },
            syncFolder = preferences.valueOf(Keys.syncFolder)?.ifEmpty { null },
            presentAskNames = preferences.valueOf(Keys.presentAskNames) ?: defaults.presentAskNames,
            presentRequirePin = preferences.valueOf(Keys.presentRequirePin) ?: defaults.presentRequirePin,
            presentLimit = preferences.valueOf(Keys.presentLimit) ?: defaults.presentLimit,
            shareRequirePin = preferences.valueOf(Keys.shareRequirePin) ?: defaults.shareRequirePin,
            shareLimit = preferences.valueOf(Keys.shareLimit) ?: defaults.shareLimit,
            checkForUpdates = preferences.valueOf(Keys.checkForUpdates) ?: defaults.checkForUpdates,
            lockPrivateMapsAfter = preferences.valueOf(Keys.lockPrivateMapsAfter)?.let { name -> PrivateLockDelay.entries.firstOrNull { it.name == name } }
                ?: defaults.lockPrivateMapsAfter,
            hideLockedPrivateMaps = preferences.valueOf(Keys.hideLockedPrivateMaps) ?: defaults.hideLockedPrivateMaps,
            storageNoteDismissed = preferences.valueOf(Keys.storageNoteDismissed) ?: defaults.storageNoteDismissed,
            folderNoticesDismissed = (preferences.asMap()[Keys.folderNoticesDismissed] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: defaults.folderNoticesDismissed,
            newCardsADay = preferences.valueOf(Keys.newCardsADay)?.takeIf { it > 0 } ?: defaults.newCardsADay,
            reminders = preferences.valueOf(Keys.reminders) ?: defaults.reminders,
            notificationsAsked = preferences.valueOf(Keys.notificationsAsked) ?: defaults.notificationsAsked,
            assistantConnections = Connections.decode(preferences.valueOf(Keys.assistantConnections)),
            defaultConnection = preferences.valueOf(Keys.defaultConnection)?.ifEmpty { null },
            assistantReadsOtherMaps = preferences.valueOf(Keys.assistantReadsOtherMaps) ?: defaults.assistantReadsOtherMaps,
            assistantChangesOtherMaps = preferences.valueOf(Keys.assistantChangesOtherMaps) ?: defaults.assistantChangesOtherMaps,
            assistantUsesWeb = preferences.valueOf(Keys.assistantUsesWeb) ?: defaults.assistantUsesWeb,
            assistantPrivateMaps = preferences.valueOf(Keys.assistantPrivateMaps) ?: defaults.assistantPrivateMaps,
        )
    }
}
