package com.hyuchia.orbit.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.FolderSync
import com.hyuchia.orbit.data.Importer
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.media.SoundPlayback
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPictures
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.privacy.PrivateLock
import com.hyuchia.orbit.reminders.IdeaToShow
import com.hyuchia.orbit.study.StudyWrites
import com.hyuchia.orbit.theme.OrbitTheme
import com.hyuchia.orbit.ui.TimeWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.DeserializationStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * The map's dialogs as Android brings a map's screen back after stopping
 * Orbit: its map isn't read yet as the screen is made again, and the day
 * being picked, or the idea being linked, waits for it rather than closing,
 * then closes only if the map read has no such idea.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS")
class MapDialogsRestoreTest {
    @get:Rule
    val compose = createComposeRule()

    private val restoration = StateRestorationTester(compose)
    private val root: File = Files.createTempDirectory("orbit-map-dialogs").toFile()
    private val words = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    private val maps = MapRepository(File(root, "maps"), File(root, "trash"), starters, words)
    private val settings = SettingsRepository(settingsStoreIn(File(root, "settings.preferences_pb")))
    private val app = RestoringApp(words)
    private val model = MapViewModel("plans", maps, settings, app)

    private val trip = MapNode("trip", "Trip", parentId = "plans", depth = 1, due = "2026-11-20")

    private fun read(vararg ideas: MapNode): MapUi = MapUi(map = MapState("Plans", listOf(MapNode("plans", "Plans", childCount = ideas.size)) + ideas))

    private fun shows(text: String): Boolean = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @After
    fun cleanUp() {
        model.viewModelScope.cancel()
        app.applicationScope.cancel()
        root.deleteRecursively()
    }

    @Test
    fun `a day being picked comes back with its map, and an idea being linked closes if the map read has no such idea`() {
        var ui by mutableStateOf(MapUi())
        lateinit var dialogs: MapDialogsState

        restoration.setContent {
            dialogs = rememberMapDialogs()
            OrbitTheme(dark = false) { MapDialogs(model, ui, dialogs, "Plans") }
        }

        compose.runOnIdle {
            dialogs.pickingDate = DatePick("trip", DatePart.Day)
            dialogs.linkingToMap = "flight"
        }

        // Android stopped Orbit and brings the screen back, its map not read yet.
        restoration.emulateSavedInstanceStateRestore()

        compose.runOnIdle {
            assertEquals(DatePick("trip", DatePart.Day), dialogs.pickingDate)
            assertEquals("flight", dialogs.linkingToMap)
        }

        // The map read: the trip is there, and its day picker shows; the flight isn't, and its link closes.
        ui = read(trip)
        compose.waitUntil(timeoutMillis = 10_000) { shows("Done") }

        compose.runOnIdle {
            assertEquals(DatePick("trip", DatePart.Day), dialogs.pickingDate)
            assertNull(dialogs.linkingToMap)
        }
    }
}

/** A page that draws nothing and answers nothing: the dialogs need none. */
private class RestoringPage : MapPage {
    override var listener: ((MapMessage) -> Unit)? = null
    override var incognito = false

    override fun send(command: MapCommand) = Unit

    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T = awaitCancellation()

    override suspend fun drawn() = Unit
}

/** The rest of the app, as far as the map's dialogs reach for it. */
private class RestoringApp(override val words: Words) : MapApp {
    override val privateLock = PrivateLock(clock = { 0L })
    override val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val studyWrites = StudyWrites(applicationScope, { _, _, _ -> error("Nothing is studied in these tests") })
    override val deletedMaps = Channel<TrashedMap>(Channel.CONFLATED)
    override val ideaToShow = MutableStateFlow<IdeaToShow?>(null)

    override fun takePage(): MapPage = RestoringPage()

    override fun givePage(page: MapPage) = Unit

    override fun soundPlayback(scope: CoroutineScope, resolve: (String) -> Any?) = SoundPlayback(scope, resolve) { error("No sound plays in these tests") }

    override fun timeWords(): TimeWords = TimeWords(Locale.US, is24Hour = false)

    override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000

    override val clipboard: IdeasClipboard get() = error("Nothing is copied in these tests")
    override val pictures: MapPictures get() = error("No picture is drawn in these tests")
    override val importer: Importer get() = error("No file is let go on the map in these tests")
    override val folderSync: FolderSync get() = error("No folder syncs in these tests")
}
