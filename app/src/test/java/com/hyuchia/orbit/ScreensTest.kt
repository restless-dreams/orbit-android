package com.hyuchia.orbit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.ThresholdValidator
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.AssistantKeys
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.FAKE_GOOGLE_KEY
import com.hyuchia.orbit.assistant.FAKE_KEY
import com.hyuchia.orbit.assistant.MakerClients
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.MemoryCipher
import com.hyuchia.orbit.assistant.ModelChoice
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.settingsStoreIn
import com.hyuchia.orbit.home.HomeScreen
import com.hyuchia.orbit.settings.AssistantConversations
import com.hyuchia.orbit.settings.AssistantModel
import com.hyuchia.orbit.settings.AssistantSettings
import com.hyuchia.orbit.settings.KeyClipboard
import com.hyuchia.orbit.settings.ModelOffer
import com.hyuchia.orbit.settings.SettingsScreen
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.CoroutineContext

/** A phone (Pixel 8's width and height in dp), each way up, at mdpi so its pictures stay small. */
private const val PHONE = "w411dp-h891dp-port-mdpi"
private const val PHONE_ON_ITS_SIDE = "w891dp-h411dp-land-mdpi"

/** A tablet (Pixel Tablet's), each way up. */
private const val TABLET = "w800dp-h1280dp-port-mdpi"
private const val TABLET_ON_ITS_SIDE = "w1280dp-h800dp-land-mdpi"

/** The phone in dark, and in Spanish and Brazilian Portuguese, whose words run longer. */
private const val PHONE_DARK = "w411dp-h891dp-port-night-mdpi"
private const val PHONE_SPANISH = "es-w411dp-h891dp-port-mdpi"
private const val PHONE_PORTUGUESE = "pt-rBR-w411dp-h891dp-port-mdpi"

/**
 * Every pixel has to match its picture, to within a little color: anti-aliased
 * edges can come out a few shades lighter or darker on another machine. A pixel
 * may be up to 0.1 away (black to white is 1.73), which a changed letter or a
 * flipped switch goes far beyond.
 */
private val Matching = RoborazziOptions(
    compareOptions = RoborazziOptions.CompareOptions(
        imageComparator = SimpleImageComparator(maxDistance = 0.1f),
        resultValidator = ThresholdValidator(0f),
    ),
)

/** No conversations, for the Assistant screen's pictures. */
private object NoConversations : AssistantConversations {
    override suspend fun any(): Boolean = false

    override suspend fun deleteAll() = Unit
}

/** An empty clipboard. */
private object NoClipboard : KeyClipboard {
    override fun text(): String? = null

    override fun clearIfHolds(key: Secret): Boolean = false
}

/** `Dispatchers.IO`, holding what it's given until `released` opens: work that a busy machine runs late. */
private class HeldIo(private val released: CountDownLatch) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        Dispatchers.IO.dispatch(context) {
            released.await()
            block.run()
        }
    }
}

/**
 * Home, Settings and Settings → Assistant drawn on a phone and a tablet, each both ways up, and on
 * the phone in dark, in Spanish and in Brazilian Portuguese ("Phones and
 * tablets, both ways up" in AGENTS.md), and Home's cards beside its
 * assistant on a phone on its side, and compared with their pictures in
 * src/test/screenshots/. The maps' own pictures, which WebViews draw, show
 * their placeholder here.
 * Both screens reach the app's container, so these start OrbitApplication
 * rather than robolectric.properties' plain Application.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = OrbitApplication::class)
class ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    /** Where the Assistant screen's models live, cleared after each picture. */
    private val viewModels = ViewModelStore()

    private val assistantFiles = mutableListOf<File>()

    @Test @Config(qualifiers = PHONE)
    fun homeOnAPhone() = home("phone")

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE)
    fun homeOnAPhoneOnItsSide() = home("phone-on-its-side")

    @Test @Config(qualifiers = TABLET)
    fun homeOnATablet() = home("tablet")

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun homeOnATabletOnItsSide() = home("tablet-on-its-side")

    @Test @Config(qualifiers = PHONE_DARK)
    fun homeInDark() = home("phone-dark")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun homeInSpanish() = home("phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun homeInPortuguese() = home("phone-portuguese")

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE)
    fun homeBesideTheAssistantOnAPhoneOnItsSide() {
        val container = ApplicationProvider.getApplicationContext<OrbitApplication>().container

        val claude = Connection("2f9c4a5e-0000-4000-8000-00000000000a", Makers.anthropic.id, "claude-opus-5-5", Makers.anthropic.baseUrls.first())

        // A map with a long title, pinned beside the welcome map and its progress, which the cards beside the assistant, narrower,
        // still fit; Claude connected, as the assistant shows only then.
        runBlocking {
            container.maps.load()
            container.maps.setPinned(container.maps.create("Day of the Dead in Oaxaca, with the family"), pinned = true)
            container.settings.update { it.copy(assistantConnections = listOf(claude), defaultConnection = claude.id) }
        }

        container.homeAssistantOpen.value = true

        draw(AppSettings(dynamicColor = false, assistantConnections = listOf(claude), defaultConnection = claude.id)) {
            HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {})
        }

        compose.waitUntil(timeoutMillis = 20_000) { compose.onAllNodesWithText("Day of the Dead", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(timeoutMillis = 20_000) { compose.onAllNodesWithText("Claude can find", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/home-beside-the-assistant-phone-on-its-side.png", roborazziOptions = Matching)
        container.homeAssistantOpen.value = false
    }

    @Test @Config(qualifiers = PHONE)
    fun settingsOnAPhone() = settings("phone")

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE)
    fun settingsOnAPhoneOnItsSide() = settings("phone-on-its-side")

    @Test @Config(qualifiers = TABLET)
    fun settingsOnATablet() = settings("tablet")

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun settingsOnATabletOnItsSide() = settings("tablet-on-its-side")

    @Test @Config(qualifiers = PHONE_DARK)
    fun settingsInDark() = settings("phone-dark")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun settingsInSpanish() = settings("phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun settingsInPortuguese() = settings("phone-portuguese")

    @Test @Config(qualifiers = PHONE)
    fun assistantWithNothingConnected() = assistant("empty-phone", connected = false)

    @Test @Config(qualifiers = PHONE)
    fun assistantOnAPhone() = assistant("phone")

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE)
    fun assistantOnAPhoneOnItsSide() = assistant("phone-on-its-side")

    /** Its connections read only once the screen is drawn, as on a busy machine: the same picture all the same. */
    @Test @Config(qualifiers = PHONE)
    fun assistantReadOnceDrawn() = assistant("phone", readOnceDrawn = true)

    @Test @Config(qualifiers = TABLET)
    fun assistantOnATablet() = assistant("tablet")

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun assistantOnATabletOnItsSide() = assistant("tablet-on-its-side")

    @Test @Config(qualifiers = PHONE_DARK)
    fun assistantInDark() = assistant("phone-dark")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun assistantInSpanish() = assistant("phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun assistantInPortuguese() = assistant("phone-portuguese")

    @Test @Config(qualifiers = PHONE)
    fun connectingPicksAMaker() = assistant("connect-makers-phone", connected = false) { it.startConnecting() }

    @Test @Config(qualifiers = PHONE)
    fun connectingSaysWhatWentWrong() = assistant("connect-key-refused-phone", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE)
    fun connectingSaysWhatWentWrongOnItsSide() = assistant("connect-key-refused-phone-on-its-side", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = TABLET)
    fun connectingSaysWhatWentWrongOnATablet() = assistant("connect-key-refused-tablet", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = PHONE_DARK)
    fun connectingSaysWhatWentWrongInDark() = assistant("connect-key-refused-phone-dark", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun connectingSaysWhatWentWrongInSpanish() = assistant("connect-key-refused-phone-spanish", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun connectingSaysWhatWentWrongInPortuguese() = assistant("connect-key-refused-phone-portuguese", connected = false, then = ::keyRefused)

    @Test @Config(qualifiers = PHONE)
    fun connectingOffersTheModels() = assistant("connect-models-phone", connected = false, then = ::modelsOffered)

    @Test @Config(qualifiers = PHONE)
    fun connectingKimiNamesItsModelsOrbitsWay() = assistant("connect-kimi-models-phone", connected = false, then = ::kimiModelsOffered)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun connectingKimiNamesItsModelsOrbitsWayInSpanish() = assistant("connect-kimi-models-phone-spanish", connected = false, then = ::kimiModelsOffered)

    @Test @Config(qualifiers = PHONE)
    fun aConnectionsSheet() = assistant("connection-phone") { model -> model.open(model.connected.first().connection) }

    @Test @Config(qualifiers = TABLET)
    fun aConnectionsSheetOnATablet() = assistant("connection-tablet") { model -> model.open(model.connected.first().connection) }

    @Test @Config(qualifiers = PHONE_DARK)
    fun aConnectionsSheetInDark() = assistant("connection-phone-dark") { model -> model.open(model.connected.first().connection) }

    @Test @Config(qualifiers = PHONE)
    fun addingTheKeyAgain() = assistant("add-the-key-again-phone") { model ->
        model.open(model.connected.first { it.connection.makerId == Makers.gemini.id }.connection)
        model.startReplacingKey()
    }

    @Test @Config(qualifiers = PHONE)
    fun replacingTheKeyClearsAKeyFromTheWorkspace() = assistant("replace-the-key-workspace-phone") { model ->
        model.open(model.connected.first { it.connection.makerId == Makers.anthropic.id }.connection)
        model.startReplacingKey()
        val entry = model.opened!!.entry!!
        entry.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        entry.workspaceShown = true
        entry.forgetWorkspace()
    }

    @Test @Config(qualifiers = PHONE)
    fun plainHttpIsRefused() = assistant("connect-plain-http-phone", connected = false, then = ::plainHttp)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun plainHttpIsRefusedInSpanish() = assistant("connect-plain-http-phone-spanish", connected = false, then = ::plainHttp)

    @Test @Config(qualifiers = PHONE)
    fun settingsAssistantRow() {
        draw { SettingsScreen(onAssistant = {}, onAbout = {}, onTrash = {}, onBack = {}) }
        compose.onNodeWithText("Connect your own AI").performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/settings-assistant-phone.png", roborazziOptions = Matching)
    }

    private fun home(shape: String) {
        // As Orbit starts: the maps are read, and the welcome map written the first time.
        runBlocking { ApplicationProvider.getApplicationContext<OrbitApplication>().container.maps.load() }
        draw { HomeScreen(onOpen = {}, onPresent = {}, onStudy = {}, onNewMap = {}, onImporting = {}, onSettings = {}, onTrash = {}, onSend = {}) }
        // Home reads them off the main thread: the welcome map's card comes once it has.
        compose.waitUntil(timeoutMillis = 20_000) { compose.onAllNodesWithText("Orbit", substring = true).fetchSemanticsNodes().size > 1 }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/home-$shape.png", roborazziOptions = Matching)
    }

    private fun settings(shape: String) {
        draw { SettingsScreen(onAssistant = {}, onAbout = {}, onTrash = {}, onBack = {}) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/settings-$shape.png", roborazziOptions = Matching)
    }

    /**
     * Settings → Assistant with its sheets over it, from what `then` does,
     * on the app's own connections and keys (sealed by a cipher in memory,
     * since Robolectric has no Keystore). Connected, Claude is the default
     * with its key, and Gemini has none on this device, as after moving to a
     * new phone, which also shows what its free tier means for private maps.
     * With `readOnceDrawn`, the model reads the connections only once the
     * screen is drawn and idle.
     */
    private fun assistant(shape: String, connected: Boolean = true, readOnceDrawn: Boolean = false, then: (AssistantModel) -> Unit = {}) {
        val files = Files.createTempDirectory("orbit-screens-assistant").toFile().also { assistantFiles += it }
        val settings = SettingsRepository(settingsStoreIn(File(files, "settings.preferences_pb")))
        val keys = AssistantKeys(File(files, "keys"), MemoryCipher())
        val connections = AssistantConnections(settings, keys, MakerClients(), localServers = false)

        if (connected) {
            runBlocking {
                connections.add(Makers.anthropic, "claude-opus-5-5", Makers.anthropic.baseUrls.first(), Secret.of(FAKE_KEY)!!)
                keys.forget(connections.add(Makers.gemini, "gemini-4-hydrogen", Makers.gemini.baseUrls.first(), Secret.of(FAKE_GOOGLE_KEY)!!))
            }
        }

        val drawn = CountDownLatch(if (readOnceDrawn) 1 else 0)
        val io = if (readOnceDrawn) HeldIo(drawn) else Dispatchers.IO
        val model = ViewModelProvider.create(viewModels, viewModelFactory { initializer { AssistantModel(connections, settings, NoConversations, NoClipboard, io) } })[AssistantModel::class]
        draw { AssistantSettings(model, onBack = {}) }
        drawn.countDown()

        // The model reads the connections in viewModelScope, whose work comes back to Android's main looper: drawing runs it
        // until the screen is idle, and what comes back later, as on a busy machine, the wait runs as it looks.
        compose.waitRunningMainUntil(timeoutMillis = 20_000) { model.loaded && model.connected.size == (if (connected) 2 else 0) }

        then(model)
        compose.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/assistant-$shape.png", roborazziOptions = Matching)
    }

    /** Claude's key, typed and refused, with Anthropic's own words. */
    private fun keyRefused(model: AssistantModel) {
        model.startConnecting()
        model.pick(Makers.anthropic)
        val entry = model.connect!!.entry!!
        entry.key.setTextAndPlaceCursorAtEnd(FAKE_KEY)
        entry.problem = AssistantError.KeyRefused("invalid x-api-key")
    }

    /** Another, OpenAI-compatible, at a plain `http://` address on the Wi-Fi: refused, saying why. */
    private fun plainHttp(model: AssistantModel) {
        model.startConnecting()
        model.pick(Makers.openAiCompatible)
        val entry = model.connect!!.entry!!
        entry.typedAddress.setTextAndPlaceCursorAtEnd("http://192.168.1.20:1234/v1")
        entry.problem = AssistantError.NotHttps
    }

    /** Claude's key checked: its models, the recommended one chosen, the clipboard cleared. */
    private fun modelsOffered(model: AssistantModel) {
        model.startConnecting()
        model.pick(Makers.anthropic)
        model.connect!!.offer = ModelOffer(Makers.anthropic.recommended.map { ModelChoice(it.id, it.name) }, "claude-opus-5-5", listed = true, clipboardCleared = true)
    }

    /** Kimi's key checked: its models as Kimi lists them, by their ids alone, the recommended one chosen. */
    private fun kimiModelsOffered(model: AssistantModel) {
        model.startConnecting()
        model.pick(Makers.kimi)
        val listed = listOf("kimi-k3.1-pro", "kimi-k3.1-pro-highspeed", "kimi-k3", "kimi-k2.6", "kimi-k2.7-code").map { ModelChoice(it, it) }
        model.connect!!.offer = ModelOffer(listed, "kimi-k3.1-pro", listed = true, clipboardCleared = true)
    }

    @After
    fun cleanUp() {
        viewModels.clear()
        assistantFiles.forEach { it.deleteRecursively() }
    }

    /** Draws `screen` alone, in Orbit's own colors rather than the wallpaper's (`settings`), dark where the device is. */
    private fun draw(settings: AppSettings = AppSettings(dynamicColor = false), screen: @Composable () -> Unit) {
        // The device's qualifiers say "notnight" in light: only "night" itself is dark.
        val dark = "night" in RuntimeEnvironment.getQualifiers().split("-")

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides settings) {
                OrbitTheme(dark = dark) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { screen() }
                }
            }
        }
    }
}
