package com.hyuchia.orbit.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.ThresholdValidator
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.hyuchia.orbit.assistant.Allowances
import com.hyuchia.orbit.assistant.Approval
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.Citation
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Conversation
import com.hyuchia.orbit.assistant.ListedModel
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.PreparedFile
import com.hyuchia.orbit.assistant.Question
import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepFailure
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.StepStatus
import com.hyuchia.orbit.assistant.ToolCall
import com.hyuchia.orbit.assistant.ToolResult
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnChange
import com.hyuchia.orbit.assistant.TurnEnd
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.TurnStep
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.Usage
import com.hyuchia.orbit.assistant.testConnection
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

private const val PHONE = "w411dp-h891dp-port-mdpi"
private const val TABLET_ON_ITS_SIDE = "w1280dp-h800dp-land-mdpi"
private const val PHONE_DARK = "w411dp-h891dp-port-night-mdpi"
private const val PHONE_SPANISH = "es-w411dp-h891dp-port-mdpi"
private const val PHONE_PORTUGUESE = "pt-rBR-w411dp-h891dp-port-mdpi"
private const val PHONE_ON_ITS_SIDE_SPANISH = "es-w891dp-h411dp-land-mdpi"
private const val PHONE_ON_ITS_SIDE_PORTUGUESE = "pt-rBR-w891dp-h411dp-land-mdpi"

/** Kimi, connected with its fast model, whose name is longer than the room beside the map gives it. */
private val kimi = Connection("2f9c4a5e-0000-4000-8000-00000000000c", Makers.kimi.id, "kimi-k3.1-pro-highspeed", "https://api.moonshot.ai/v1")

/** The room a panel has on a phone, as the device's bars leave it, which Robolectric doesn't draw. */
private enum class Room {
    /** As much as the test's screen has. */
    Whole,

    /** A sheet resting at half height, its drag handle over its header, the navigation bar under its field. */
    HalfHeight,

    /** Beside the map or the list on a phone on its side, under the status bar and the top bar, over the navigation bar. */
    OnItsSide,
}

/** The status bar's height, the top bar's and the navigation bar's on the device, which Robolectric doesn't draw. */
private val StatusBar = 24.dp
private val TopBar = 64.dp
private val NavigationBar = 24.dp

/** Where Material rests a sheet stopped partway on a phone 914 dp tall, as the device is, its bars counted. */
private val HalfHeight = 457.dp

/** Every pixel has to match its picture, to within a little color, as in ScreensTest. */
private val Matching = RoborazziOptions(
    compareOptions = RoborazziOptions.CompareOptions(
        imageComparator = SimpleImageComparator(maxDistance = 0.1f),
        resultValidator = ThresholdValidator(0f),
    ),
)

/** What a conversation says, in the language a picture is in: the person's words and the AI's, as each would write them. */
private class Words(
    val map: String,
    val asked: String,
    val reading: String,
    val adding: String,
    val answer: String,
    val other: String,
    val otherAsked: String,

    /** Another map's title in full, as long as titles get, and the answer that changed it. */
    val otherInFull: String,

    val reminded: String,

    /** An answer cut short, as Stop or a dropped connection leaves it. */
    val cut: String,

    /** Renaming an idea, as asked and as answered, with its title before and after. */
    val renameAsked: String,

    val oldTitle: String,
    val newTitle: String,
    val renamed: String,
)

private val ENGLISH = Words(
    map = "Trip to Oaxaca",
    asked = "More ideas for Trip to Oaxaca",
    reading = "Let me read the map first.",
    adding = "I'll add a few ideas.",
    answer = "Done: I added **Getting there**, **Where to stay**, **Food** and **Día de Muertos**.\n\n- [Food](#food) has the market's *tlayudas*.\n\n![A picture of Oaxaca](https://x.example/oaxaca.jpg)",
    other = "The city library",
    otherAsked = "Add a reminder to the library map",
    otherInFull = "The city library",
    reminded = "I added **Return the books** to “The city library”.",
    cut = "Here's what the map has so far: four branches, each with",
    renameAsked = "Add the hotel to the library map, and give Hotels a clearer title",
    oldTitle = "Hotels",
    newTitle = "Where to stay",
    renamed = "I left the library map as it was, and gave **Where to stay** a clearer title.",
)

private val SPANISH = Words(
    map = "Viaje a Oaxaca",
    asked = "Más ideas para Viaje a Oaxaca",
    reading = "Primero leo el mapa.",
    adding = "Agrego unas ideas.",
    answer = "Listo: agregué **Cómo llegar**, **Dónde dormir**, **Comida** y **Día de Muertos**.\n\n- [Comida](#comida) tiene las *tlayudas* del mercado.\n\n![Una foto de Oaxaca](https://x.example/oaxaca.jpg)",
    other = "La biblioteca",
    otherAsked = "Agrega un recordatorio al mapa de la biblioteca",
    otherInFull = "La biblioteca de la ciudad",
    reminded = "Agregué **Devolver los libros** a “La biblioteca de la ciudad”.",
    cut = "Esto es lo que tiene el mapa hasta ahora: cuatro ramas, cada una con",
    renameAsked = "Agrega el hotel al mapa de la biblioteca y dale a Hoteles un título más claro",
    oldTitle = "Hoteles",
    newTitle = "Dónde dormir",
    renamed = "Dejé el mapa de la biblioteca como estaba, y le di a **Dónde dormir** un título más claro.",
)

private val PORTUGUESE = Words(
    map = "Viagem a Oaxaca",
    asked = "Mais ideias para Viagem a Oaxaca",
    reading = "Primeiro vou ler o mapa.",
    adding = "Vou adicionar algumas ideias.",
    answer = "Pronto: adicionei **Como chegar**, **Onde ficar**, **Comida** e **Día de Muertos**.\n\n- [Comida](#comida) tem as *tlayudas* do mercado.\n\n![Uma foto de Oaxaca](https://x.example/oaxaca.jpg)",
    other = "A biblioteca",
    otherAsked = "Adicione um lembrete ao mapa da biblioteca",
    otherInFull = "A biblioteca da cidade",
    reminded = "Adicionei **Devolver os livros** a “A biblioteca da cidade”.",
    cut = "Isto é o que o mapa tem até agora: quatro ramos, cada um com",
    renameAsked = "Adicione o hotel ao mapa da biblioteca e dê a Hotéis um título mais claro",
    oldTitle = "Hotéis",
    newTitle = "Onde ficar",
    renamed = "Deixei o mapa da biblioteca como estava, e dei a **Onde ficar** um título mais claro.",
)

/**
 * The assistant's panel in its states, drawn on a phone (as its sheet shows
 * it expanded) and beside the map on a tablet, on the phone in dark and in
 * Spanish and Brazilian Portuguese, and compared with their pictures in
 * src/test/screenshots/: a conversation not begun, one that added ideas with
 * its Undo and tokens, a question waiting while a change runs on another
 * map, a turn offering another map's version history beside its tokens,
 * asking before a PDF goes as it is, a key refused, a request refused with
 * Claude's words under it, a conversation too long for Claude, a model from
 * "more models" thinking beside the map, Orbit waiting for an AI that says
 * nothing, too many requests offering another model, and a turn whose failed
 * step says why, which marked an idea done and removed the ideas it added,
 * counting one idea changed; on
 * Home, its greeting, and a turn that made a map, on a phone and beside the
 * list.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantPanelScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val words: Words
        get() = when {
            RuntimeEnvironment.getQualifiers().startsWith("es") -> SPANISH
            RuntimeEnvironment.getQualifiers().startsWith("pt") -> PORTUGUESE
            else -> ENGLISH
        }

    @Test @Config(qualifiers = PHONE)
    fun greeting() = picture("greeting-phone", view(null))

    @Test @Config(qualifiers = PHONE)
    fun answerCutShortShowsWithoutMarkdownLeftOpen() {
        picture(null, view(conversation(stoppedInBold())))

        // The heading cut short is bold, with no asterisks of its own.
        compose.onNodeWithText("2. Day 1: Check off your first to-d", substring = true).assertExists()
        assertTrue(compose.onAllNodes(hasText("**", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test @Config(qualifiers = PHONE)
    fun conversationOnAPhone() = picture("conversation-phone", view(conversation(answered())))

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun conversationOnATablet() = picture("conversation-tablet-on-its-side", view(conversation(answered())), beside = true)

    @Test @Config(qualifiers = PHONE_DARK)
    fun conversationInDark() = picture("conversation-phone-dark", view(conversation(answered())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun conversationInSpanish() = picture("conversation-phone-spanish", view(conversation(answered())))

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun conversationInPortuguese() = picture("conversation-phone-portuguese", view(conversation(answered())))

    @Test @Config(qualifiers = PHONE)
    fun questionWaiting() = asking("question-phone")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun questionWaitingInSpanish() = asking("question-phone-spanish")

    @Test @Config(qualifiers = PHONE)
    fun historyOfAnotherMap() = history("history-phone")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun historyOfAnotherMapInSpanish() = history("history-phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun historyOfAnotherMapInPortuguese() = history("history-phone-portuguese")

    @Test @Config(qualifiers = PHONE)
    fun askingAboutAPdf() = picture("pdf-phone", view(conversation(answered()))) { AskUncleaned("Plan.pdf", UncleanedKind.Document, "Claude") {} }

    @Test @Config(qualifiers = PHONE)
    fun homeGreeting() = picture("home-greeting-phone", view(null), home = true)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun homeGreetingInSpanish() = picture("home-greeting-phone-spanish", view(null), home = true)

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun homeGreetingInPortuguese() = picture("home-greeting-phone-portuguese", view(null), home = true)

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun homeOnATablet() = picture("home-made-a-map-tablet-on-its-side", view(Conversation("h", null, 0, turns = listOf(madeAMap()))), beside = true, home = true)

    @Test @Config(qualifiers = PHONE_DARK)
    fun homeInDark() = picture("home-made-a-map-phone-dark", view(Conversation("h", null, 0, turns = listOf(madeAMap()))), home = true)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun greetingAtHalfHeightOnAPrivateMap() = picture("greeting-half-height-private-phone-spanish", view(null), private = true, room = Room.HalfHeight)

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE_SPANISH)
    fun greetingOnItsSideOnAPrivateMap() = picture("greeting-private-phone-on-its-side-spanish", view(null), beside = true, private = true, room = Room.OnItsSide)

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE_PORTUGUESE)
    fun homeGreetingOnItsSide() = picture("home-greeting-phone-on-its-side-portuguese", view(null), beside = true, home = true, room = Room.OnItsSide)

    @Test @Config(qualifiers = PHONE)
    fun stepsNotDoneAndARename() = picture("steps-phone", view(conversation(stopped(), declinedAndRenamed())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun stepsNotDoneAndARenameInSpanish() = picture("steps-phone-spanish", view(conversation(stopped(), declinedAndRenamed())))

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun stepsNotDoneAndARenameInPortuguese() = picture("steps-phone-portuguese", view(conversation(stopped(), declinedAndRenamed())))

    @Test @Config(qualifiers = PHONE)
    fun thinkingWithoutShowingRawReasoning() = thinking("thinking-raw-phone")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun thinkingWithoutShowingRawReasoningInPortuguese() = thinking("thinking-raw-phone-portuguese")

    @Test @Config(qualifiers = PHONE)
    fun waitingForTheAi() = waiting("waiting-phone")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun waitingForTheAiInSpanish() = waiting("waiting-phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun waitingForTheAiInPortuguese() = waiting("waiting-phone-portuguese")

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun waitingForTheAiOnATablet() = waiting("waiting-tablet-on-its-side", beside = true)

    @Test @Config(qualifiers = PHONE)
    fun tooManyRequestsOffersAnotherModel() = tooManyRequests("too-many-requests-phone")

    @Test @Config(qualifiers = PHONE_DARK)
    fun tooManyRequestsOffersAnotherModelInDark() = tooManyRequests("too-many-requests-phone-dark")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun tooManyRequestsOffersAnotherModelInSpanish() = tooManyRequests("too-many-requests-phone-spanish")

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun tooManyRequestsOffersAnotherModelInPortuguese() = tooManyRequests("too-many-requests-phone-portuguese")

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE_SPANISH)
    fun aBusyAiOffersAnotherModelOnItsSide() = tooManyRequests("busy-phone-on-its-side-spanish", AssistantError.Busy(null), beside = true, room = Room.OnItsSide)

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun aBusyAiOffersAnotherModelOnATablet() = tooManyRequests("busy-tablet-on-its-side", AssistantError.Busy(null), beside = true)

    @Test @Config(qualifiers = PHONE)
    fun stoppedWithAnEstimate() = picture("stopped-estimate-phone", view(conversation(answered(), stoppedEstimated())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun stoppedWithAnEstimateInSpanish() = picture("stopped-estimate-phone-spanish", view(conversation(answered(), stoppedEstimated())))

    @Test @Config(qualifiers = PHONE)
    fun anIconAndAPlaceForOneIdea() = picture("icon-and-place-phone", view(conversation(iconAndPlace())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun anIconAndAPlaceForOneIdeaInSpanish() = picture("icon-and-place-phone-spanish", view(conversation(iconAndPlace())))

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun anIconAndAPlaceForOneIdeaInPortuguese() = picture("icon-and-place-phone-portuguese", view(conversation(iconAndPlace())))

    @Test @Config(qualifiers = PHONE)
    fun aStatusSaidAndIdeasThatCameAndWent() = picture("marked-and-counted-phone", view(conversation(markedAndCounted())))

    @Test @Config(qualifiers = PHONE_DARK)
    fun aStatusSaidAndIdeasThatCameAndWentInDark() = picture("marked-and-counted-phone-dark", view(conversation(markedAndCounted())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun aStatusSaidAndIdeasThatCameAndWentInSpanish() = picture("marked-and-counted-phone-spanish", view(conversation(markedAndCounted())))

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun aStatusSaidAndIdeasThatCameAndWentInPortuguese() = picture("marked-and-counted-phone-portuguese", view(conversation(markedAndCounted())))

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun aStatusSaidAndIdeasThatCameAndWentOnATablet() = picture("marked-and-counted-tablet-on-its-side", view(conversation(markedAndCounted())), beside = true)

    @Test @Config(qualifiers = PHONE)
    fun aPhotoPutOnAnIdea() = picture("photo-put-on-an-idea-phone", view(conversation(photoPutOnAnIdea())))

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun aPhotoPutOnAnIdeaInSpanish() = picture("photo-put-on-an-idea-phone-spanish", view(conversation(photoPutOnAnIdea())))

    @Test @Config(qualifiers = PHONE)
    fun photosShowThemselves() = photos("photos-phone")

    @Test @Config(qualifiers = PHONE_DARK)
    fun photosShowThemselvesInDark() = photos("photos-phone-dark")

    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun theTitleStaysWholeBesideTheMap() = picture("title-whole-tablet-on-its-side", view(conversation(answered()), ai = kimi), beside = true)

    @Test @Config(qualifiers = PHONE_ON_ITS_SIDE_SPANISH)
    fun theTitleStaysWholeOnItsSide() = picture("title-whole-phone-on-its-side-spanish", view(conversation(answered()), ai = kimi), beside = true, room = Room.OnItsSide)

    @Test @Config(qualifiers = PHONE)
    fun aModelGone() {
        val failed = Turn("t3", ChatMessage.User(words.asked), "", TurnPlace("trip", null, null), 3_000, connectionId = kimi.id, end = TurnEnd.Failed, error = AssistantError.ModelNotFound("kimi-k3"))
        picture("model-gone-phone", view(conversation(answered(), failed), ai = kimi))
    }

    @Test @Config(qualifiers = PHONE)
    fun failedStepsSayWhy() = picture("failed-steps-home-phone", view(Conversation("h", null, 0, turns = listOf(failedOnHome()))), home = true)

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun failedStepsSayWhyInSpanish() = picture("failed-steps-home-phone-spanish", view(Conversation("h", null, 0, turns = listOf(failedOnHome()))), home = true)

    @Test @Config(qualifiers = PHONE_PORTUGUESE)
    fun failedStepsSayWhyInPortuguese() = picture("failed-steps-home-phone-portuguese", view(Conversation("h", null, 0, turns = listOf(failedOnHome()))), home = true)

    @Test @Config(qualifiers = PHONE)
    fun keyRefused() {
        val failed = Turn("t3", ChatMessage.User(words.asked), "", TurnPlace("trip", null, null), 3_000, end = TurnEnd.Failed, error = AssistantError.KeyRefused("invalid x-api-key"))
        picture("key-refused-phone", view(conversation(answered(), failed)))
    }

    @Test @Config(qualifiers = PHONE)
    fun aRefusedRequestSaysWhyInClaudesWords() = refused("refused-phone")

    @Test @Config(qualifiers = PHONE_SPANISH)
    fun aRefusedRequestSaysWhyInClaudesWordsInSpanish() = refused("refused-phone-spanish")

    /** A conversation too long for Claude now, as its "prompt is too long" says: a new conversation, never a Try again that can't work. */
    @Test @Config(qualifiers = PHONE)
    fun aConversationTooLongStartsANewOne() {
        val full = Turn("t3", ChatMessage.User(words.asked), "", TurnPlace("trip", null, null), 3_000, end = TurnEnd.ContextFull)
        picture("context-full-phone", view(conversation(answered(), full)))
    }

    /** Claude Fable 5.2, chosen from "more models", by its name beside the map, thinking for 4 seconds with no summary yet. */
    @Test @Config(qualifiers = TABLET_ON_ITS_SIDE)
    fun aModelFromMoreModelsGoesByItsName() {
        val fable = testConnection.copy(model = "claude-fable-5-2", listed = ListedModel("claude-fable-5-2", "Claude Fable 5.2", adaptiveThinking = true))
        val asking = Turn("t2", ChatMessage.User(words.asked), "", TurnPlace("trip", "trip", null), 2_000)
        picture("fable-thinking-tablet-on-its-side", view(conversation(answered(), asking), Running("t2", thinkingSince = 1_000_000), ai = fable), beside = true, now = 1_004_400)
    }

    /** Claude refused the request, as it does a picture it can't read: what went wrong, then its own words under it. */
    private fun refused(name: String) {
        val failed = Turn("t3", ChatMessage.User(words.asked), "", TurnPlace("trip", null, null), 3_000, end = TurnEnd.Failed, error = AssistantError.Refused(400, "messages.0.content.1: Could not process image"))
        picture(name, view(conversation(answered(), failed)))
    }

    private fun asking(name: String) {
        val running = Turn(
            "t2",
            ChatMessage.User(words.otherAsked),
            "",
            TurnPlace("trip", null, null),
            2_000,
            messages = listOf(ChatMessage.Assistant("", listOf(call("c3", "read_map"))), ChatMessage.ToolResults(listOf(ToolResult("c3", "read_map", "…"))), ChatMessage.Assistant("", listOf(call("c4", "add_nodes")))),
            steps = listOf(
                TurnStep("c3", 0, Step(StepKind.ReadMap, mapId = "library")),
                TurnStep("c4", 2, Step(StepKind.AddedIdeas, mapId = "library", status = StepStatus.Running)),
            ),
        )

        picture(name, view(conversation(answered(), running), Running("t2", question = Question("c4", Approval.ChangeOtherMap("library", words.other)))))
    }

    /** A turn that added an idea to another map, which changed since: its footer names that map's history, beside its tokens. */
    private fun history(name: String) {
        val changed = Turn(
            "t2",
            ChatMessage.User(words.otherAsked),
            "",
            TurnPlace("trip", null, null),
            2_000,
            messages = listOf(
                ChatMessage.Assistant("", listOf(call("c3", "add_nodes"))),
                ChatMessage.ToolResults(listOf(ToolResult("c3", "add_nodes", "…"))),
                ChatMessage.Assistant(words.reminded),
            ),
            steps = listOf(TurnStep("c3", 0, Step(StepKind.AddedIdeas, listOf(words.otherInFull), count = 1, mapId = "library", nodeIds = listOf("return-the-books")))),
            changes = listOf(TurnChange("library", "200.md", Revision("before"), Revision("after"), unbroken = true)),
            usage = Usage(input = 3_000, output = 100),
            end = TurnEnd.Answered,
        )

        val undo = { turn: Turn -> if (turn.id == changed.id) UndoOffer(TurnUndo.ChangedSince, "library") else UndoOffer(TurnUndo.Offered) }
        picture(name, view(conversation(answered(), changed)), undoOf = undo, other = words.otherInFull)
    }

    private fun call(id: String, name: String) = ToolCall(id, name, JsonObject(emptyMap()), "{}")

    /** Kimi, whose raw reasoning is never shown: thinking for 12 seconds, with nothing to show yet. */
    private fun thinking(name: String) {
        val asking = Turn("t2", ChatMessage.User(words.asked), "", TurnPlace("trip", "trip", null), 2_000)
        picture(name, view(conversation(answered(), asking), Running("t2", thinkingSince = 1_000_000, received = 4_000), ai = kimi), now = 1_012_400)
    }

    /** Nothing at all from Kimi for 48 seconds since the request went: Orbit says it's waiting for it, and for how long. */
    private fun waiting(name: String, beside: Boolean = false) {
        val asking = Turn("t2", ChatMessage.User(words.asked), "", TurnPlace("trip", "trip", null), 2_000, connectionId = kimi.id)
        picture(name, view(conversation(answered(), asking), Running("t2", waitingSince = 1_000_000), ai = kimi), beside = beside, now = 1_048_400)
    }

    /**
     * Kimi's fast model answered too many requests (or was busy): its message
     * offers the chip's other models, beside Try again. On a phone on its
     * side, the turn alone, as the one before scrolls out of view.
     */
    private fun tooManyRequests(name: String, error: AssistantError = AssistantError.RateLimited(null), beside: Boolean = false, room: Room = Room.Whole) {
        val failed = Turn("t3", ChatMessage.User(words.asked), "", TurnPlace("trip", null, null), 3_000, connectionId = kimi.id, end = TurnEnd.Failed, error = error)
        val turns = if (room == Room.OnItsSide) listOf(failed) else listOf(answered(), failed)
        picture(name, view(conversation(*turns.toTypedArray()), ai = kimi), beside = beside, room = room)
    }

    /** Photos the picker named by their numbers, as they go: in the field, and in the bubble of a question asked with one. */
    private fun photos(name: String) {
        val bytes = twoColors(0xFF3F7F5F.toInt(), 0xFFF2C14E.toInt())
        val photo = runBlocking { PreparedFile.of("1000000023.jpg", "image/jpeg", bytes) { file, picture -> Attachment(file, "image/png", picture) }!! }
        val asked = Turn(
            "t1",
            ChatMessage.User(words.asked, listOf(Attachment("1000000017.jpg", "image/png", twoColors(0xFF5B6FB5.toInt(), 0xFFE8E2D0.toInt())))),
            "",
            TurnPlace("trip", "trip", null),
            1_000,
            messages = listOf(ChatMessage.Assistant(words.reading)),
            usage = Usage(input = 2_100, output = 40),
            end = TurnEnd.Answered,
        )

        picture(name, view(conversation(asked)), added = listOf(Added(photo)))
    }

    /**
     * A photo from the picker and a PDF put on an idea by the names Orbit
     * gave the AI ("Photo 1.jpg", "Document 1.pdf"), never their own: the
     * bubble and the steps say the person's own, the photo, named by its
     * number, as "Photo".
     */
    private fun photoPutOnAnIdea(): Turn {
        val (asked, idea, answer, photoName) = when (words) {
            SPANISH -> listOf("Pon esta foto y el itinerario en Planes y metas", "Planes y metas", "Puse tu foto y el itinerario en Planes y metas.", "Foto 1.jpg")
            PORTUGUESE -> listOf("Coloque esta foto e o roteiro em Planos e metas", "Planos e metas", "Coloquei sua foto e o roteiro em Planos e metas.", "Foto 1.jpg")
            else -> listOf("Put this photo and the itinerary on Plans and goals", "Plans and goals", "I put your photo and the itinerary on Plans and goals.", "Photo 1.jpg")
        }

        val pdfName = if (words == ENGLISH) "Document 1.pdf" else "Documento 1.pdf"
        val bytes = twoColors(0xFFF2C14E.toInt(), 0xFF3F7F5F.toInt())
        val forTheAi = listOf(Attachment(photoName, "image/png", bytes), Attachment(pdfName, "application/pdf", byteArrayOf(1)))
        val own = listOf(Attachment("1000000019.jpg", "image/jpeg", bytes, sentAs = photoName), Attachment("Trip itinerary.pdf", "application/pdf", byteArrayOf(1), sentAs = pdfName))
        val calls = listOf(call("c1", "attach_to_idea"), call("c2", "attach_to_idea"))

        return Turn(
            "t1",
            ChatMessage.User(asked, forTheAi, own),
            "",
            TurnPlace("trip", "trip", null),
            1_000,
            messages = listOf(
                ChatMessage.Assistant("", calls),
                ChatMessage.ToolResults(calls.map { ToolResult(it.id, it.name, "…") }),
                ChatMessage.Assistant(answer),
            ),
            steps = listOf(
                TurnStep("c1", 0, Step(StepKind.SetPicture, listOf("1000000019.jpg", idea), mapId = "trip", nodeIds = listOf("plans"))),
                TurnStep("c2", 0, Step(StepKind.AttachedFile, listOf("Trip itinerary.pdf", idea), mapId = "trip", nodeIds = listOf("plans"))),
            ),
            changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true)),
            usage = Usage(input = 23_000, output = 60),
            end = TurnEnd.Answered,
        )
    }

    /** A picture of two colors, half and half, as a photo's bytes. */
    private fun twoColors(top: Int, bottom: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(top)
        canvas.drawRect(0f, 48f, 96f, 96f, Paint().apply { color = bottom })
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** A turn stopped as Kimi thought, before it said what it used: about how many tokens it took. */
    private fun stoppedEstimated() = Turn(
        "t2",
        ChatMessage.User(words.asked),
        "",
        TurnPlace("trip", "trip", null),
        2_000,
        usage = Usage(input = 11_800, output = 600, estimated = true),
        end = TurnEnd.Stopped,
    )

    /** A turn that put an idea first under its own and gave it an icon: one idea changed. */
    private fun iconAndPlace() = Turn(
        "t1",
        ChatMessage.User(words.asked),
        "",
        TurnPlace("trip", "trip", null),
        1_000,
        messages = listOf(
            ChatMessage.Assistant("", listOf(call("c1", "move_node"), call("c2", "update_node"))),
            ChatMessage.ToolResults(listOf(ToolResult("c1", "move_node", "…"), ToolResult("c2", "update_node", "…"))),
            ChatMessage.Assistant(words.reading),
        ),
        steps = listOf(
            TurnStep("c1", 0, Step(StepKind.PlacedIdea, listOf(words.newTitle, words.map), 0, "trip", listOf("where-to-stay"))),
            TurnStep("c2", 0, Step(StepKind.ChangedIcon, listOf(words.newTitle, "🏨"), mapId = "trip", nodeIds = listOf("where-to-stay"))),
        ),
        changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"))),
        usage = Usage(input = 29_000, output = 300),
        end = TurnEnd.Answered,
    )

    /**
     * A turn as Claude took one: its first try at adding ideas named an idea
     * that isn't on the map, which its step says; then it added four ideas,
     * marked one done and removed the other three, which leaves one idea
     * changed.
     */
    private fun markedAndCounted(): Turn {
        val (asked, plans, ideas, answer) = when (words) {
            SPANISH -> listOf(
                "Agrega lo que hice hoy en Hierve el Agua y márcalo como hecho",
                "Planes y metas",
                "Nadar en Hierve el Agua|Caminar a las cascadas|Comer en San Lorenzo|Comprar mezcal",
                "Dejé **Nadar en Hierve el Agua** en Planes y metas, marcada como hecha; las otras tres eran para días que aún no vives.",
            )
            PORTUGUESE -> listOf(
                "Adicione o que fiz hoje em Hierve el Agua e marque como concluído",
                "Planos e metas",
                "Nadar em Hierve el Agua|Caminhar até as cascatas|Almoçar em San Lorenzo|Comprar mezcal",
                "Deixei **Nadar em Hierve el Agua** em Planos e metas, marcada como concluída; as outras três eram para dias que você ainda não viveu.",
            )
            else -> listOf(
                "Add what I did at Hierve el Agua today, and mark it done",
                "Plans and goals",
                "Swim at Hierve el Agua|Hike to the falls|Lunch in San Lorenzo|Buy mezcal",
                "I kept **Swim at Hierve el Agua** under Plans and goals and marked it done; the other three were for days you haven't had yet.",
            )
        }

        val titles = ideas.split("|")
        val ids = listOf("swim", "hike", "lunch", "mezcal")
        val calls = listOf("add_nodes", "add_nodes", "update_node", "remove_node", "remove_node", "remove_node").mapIndexed { index, name -> call("c$index", name) }

        return Turn(
            "t1",
            ChatMessage.User(asked),
            "",
            TurnPlace("trip", "plans", null),
            1_000,
            messages = listOf(
                ChatMessage.Assistant("", calls),
                ChatMessage.ToolResults(calls.map { ToolResult(it.id, it.name, "…") }),
                ChatMessage.Assistant(answer),
            ),
            steps = listOf(
                TurnStep("c0", 0, Step(StepKind.AddedIdeas, mapId = "trip", status = StepStatus.Failed, failure = StepFailure.NoSuchIdea)),
                TurnStep("c1", 0, Step(StepKind.AddedIdeas, listOf(plans), 4, "trip", ids)),
                TurnStep("c2", 0, Step(StepKind.MarkedIdea, listOf(titles[0], "done", ""), mapId = "trip", nodeIds = listOf("swim"))),
            ) + (1..3).map { index -> TurnStep("c${index + 2}", 0, Step(StepKind.RemovedIdea, listOf(titles[index]), 1, "trip", listOf("plans"), removed = listOf(ids[index]))) },
            changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"), unbroken = true)),
            usage = Usage(input = 113_000, output = 900),
            end = TurnEnd.Answered,
        )
    }

    /**
     * A turn on Home whose steps on other maps didn't work, each saying why
     * under it: the page took too long, the map isn't here, and the person
     * doesn't let the assistant change other maps; one that failed for a
     * reason the AI is told to fix says only that it didn't work.
     */
    private fun failedOnHome(): Turn {
        val (asked, answer) = when (words) {
            SPANISH -> "Encuentra el mapa donde tengo que reservar un salón" to "No pude revisar “La biblioteca” ahora: inténtalo de nuevo en un momento."
            PORTUGUESE -> "Encontre o mapa onde preciso reservar um salão" to "Não consegui olhar “A biblioteca” agora: tente de novo daqui a pouco."
            else -> "Find the map where I need to book a venue" to "I couldn't look through “The city library” just now: try again in a moment."
        }

        return Turn(
            "t1",
            ChatMessage.User(asked),
            "",
            TurnPlace(null, null, null),
            1_000,
            messages = listOf(
                ChatMessage.Assistant("", listOf(call("c1", "find_nodes"), call("c2", "read_map"), call("c3", "add_nodes"), call("c4", "update_node"))),
                ChatMessage.ToolResults(listOf(ToolResult("c1", "find_nodes", "…"), ToolResult("c2", "read_map", "…"), ToolResult("c3", "add_nodes", "…"), ToolResult("c4", "update_node", "…"))),
                ChatMessage.Assistant(answer),
            ),
            steps = listOf(
                TurnStep("c1", 0, Step(StepKind.FoundIdeas, listOf("venue"), mapId = "library", status = StepStatus.Failed, failure = StepFailure.TookTooLong)),
                TurnStep("c2", 0, Step(StepKind.ReadMap, status = StepStatus.Failed, failure = StepFailure.MapNotHere)),
                TurnStep("c3", 0, Step(StepKind.AddedIdeas, mapId = "library", status = StepStatus.Failed, failure = StepFailure.NotAllowed)),
                TurnStep("c4", 0, Step(StepKind.ChangedIdea, mapId = "trip", status = StepStatus.Failed)),
            ),
            usage = Usage(input = 15_000, output = 120),
            end = TurnEnd.Answered,
        )
    }

    /** A turn stopped in the middle of a bold heading, as Claude's was. */
    private fun stoppedInBold() = Turn(
        "t1",
        ChatMessage.User(words.asked),
        "",
        TurnPlace("trip", "trip", null),
        1_000,
        messages = listOf(ChatMessage.Assistant("Here's the plan:\n\n**2. Day 1: Check off your first to-d")),
        usage = Usage(input = 2_000, output = 140),
        end = TurnEnd.Stopped,
    )

    /** A turn stopped as its answer streamed, with nothing changed: "Stopped", and its tokens on that line. */
    private fun stopped() = Turn(
        "t1",
        ChatMessage.User(words.asked),
        "",
        TurnPlace("trip", "trip", null),
        1_000,
        messages = listOf(
            ChatMessage.Assistant(words.reading, listOf(call("c1", "read_map"))),
            ChatMessage.ToolResults(listOf(ToolResult("c1", "read_map", "…"))),
            ChatMessage.Assistant(words.cut),
        ),
        steps = listOf(TurnStep("c1", 0, Step(StepKind.ReadMap, mapId = "trip"))),
        usage = Usage(input = 2_000, output = 140),
        end = TurnEnd.Stopped,
    )

    /** A turn the person said no to on another map, whose removal of ideas didn't work, and that renamed an idea here. */
    private fun declinedAndRenamed() = Turn(
        "t2",
        ChatMessage.User(words.renameAsked),
        "",
        TurnPlace("trip", "trip", null),
        2_000,
        messages = listOf(
            ChatMessage.Assistant("", listOf(call("c2", "read_map"), call("c3", "add_nodes"), call("c4", "remove_node"), call("c5", "update_node"))),
            ChatMessage.ToolResults(listOf(ToolResult("c2", "read_map", "…"), ToolResult("c3", "add_nodes", "…"), ToolResult("c4", "remove_node", "…"), ToolResult("c5", "update_node", "…"))),
            ChatMessage.Assistant(words.renamed),
        ),
        steps = listOf(
            TurnStep("c2", 0, Step(StepKind.ReadMap, mapId = "library")),
            TurnStep("c3", 0, Step(StepKind.AddedIdeas, mapId = "library", status = StepStatus.Declined)),
            TurnStep("c4", 0, Step(StepKind.RemovedIdea, mapId = "trip", status = StepStatus.Failed)),
            TurnStep("c5", 0, Step(StepKind.ChangedIdea, listOf(words.newTitle, words.oldTitle), mapId = "trip", nodeIds = listOf("where-to-stay"))),
        ),
        changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"))),
        usage = Usage(input = 7_300, output = 300),
        end = TurnEnd.Answered,
    )

    /** A turn on Home that made a map and added ideas to it, in English. */
    private fun madeAMap() = Turn(
        "t1",
        ChatMessage.User("Make a map about my trip to Oaxaca"),
        "",
        TurnPlace(null, null, null),
        1_000,
        messages = listOf(
            ChatMessage.Assistant("I'll make the map, then add ideas to it.", listOf(call("c1", "create_map"))),
            ChatMessage.ToolResults(listOf(ToolResult("c1", "create_map", "…"))),
            ChatMessage.Assistant(words.adding, listOf(call("c2", "add_nodes"))),
            ChatMessage.ToolResults(listOf(ToolResult("c2", "add_nodes", "…"))),
            ChatMessage.Assistant(words.answer),
        ),
        steps = listOf(
            TurnStep("c1", 0, Step(StepKind.MadeMap, listOf(words.map), mapId = "trip")),
            TurnStep("c2", 2, Step(StepKind.AddedIdeas, listOf(words.map), count = 10, mapId = "trip", nodeIds = (1..10).map { "idea-$it" })),
        ),
        changes = listOf(TurnChange("trip", null, null, Revision("after"), unbroken = true, made = true)),
        usage = Usage(input = 12_400, output = 610),
        end = TurnEnd.Answered,
    )

    /** A turn that read the map, added ten ideas under its center, and answered with sources. */
    private fun answered() = Turn(
        "t1",
        ChatMessage.User(words.asked),
        "",
        TurnPlace("trip", "trip", null),
        1_000,
        messages = listOf(
            ChatMessage.Assistant(words.reading, listOf(call("c1", "read_map"))),
            ChatMessage.ToolResults(listOf(ToolResult("c1", "read_map", "…"))),
            ChatMessage.Assistant(words.adding, listOf(call("c2", "add_nodes"))),
            ChatMessage.ToolResults(listOf(ToolResult("c2", "add_nodes", "…"))),
            ChatMessage.Assistant(words.answer, citations = listOf(Citation("https://www.oaxaca.gob.mx/turismo/", "Oaxaca turismo"))),
        ),
        steps = listOf(
            TurnStep("c1", 0, Step(StepKind.ReadMap, mapId = "trip")),
            TurnStep("c2", 2, Step(StepKind.AddedIdeas, listOf(words.map), count = 10, mapId = "trip", nodeIds = (1..10).map { "idea-$it" })),
        ),
        changes = listOf(TurnChange("trip", "100.md", Revision("before"), Revision("after"))),
        usage = Usage(input = 9_300, output = 412),
        end = TurnEnd.Answered,
    )

    private fun conversation(vararg turns: Turn) = Conversation("c", "trip", 0, turns = turns.toList())

    private fun view(conversation: Conversation?, running: Running? = null, ai: Connection = testConnection) = AssistantView(
        loaded = true,
        conversation = conversation,
        running = running,
        connections = listOf(ai),
        connection = ai,
        allowances = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = false),
    )

    /** Draws the panel with `view` alone, or beside a map's place on a tablet, and compares it with its picture `name`, if any. */
    private fun picture(
        name: String?,
        view: AssistantView,
        beside: Boolean = false,
        // As the panel works it out: a turn that changed nothing offers nothing.
        undoOf: (Turn) -> UndoOffer = { turn -> UndoOffer(if (turn.changes.isEmpty()) TurnUndo.None else TurnUndo.Offered) },
        other: String = words.other,
        home: Boolean = false,
        private: Boolean = false,
        room: Room = Room.Whole,
        added: List<Added> = emptyList(),
        now: Long = 0,
        over: @Composable () -> Unit = {},
    ) {
        // The device's qualifiers say "notnight" in light: only "night" itself is dark.
        val dark = "night" in RuntimeEnvironment.getQualifiers().split("-")
        val where = AssistantContext(if (home) "" else words.map, idea = null, subject = null, readOnly = false, private = private, home = home)

        val actions = AssistantActions(
            undoOf = { turn -> undoOf(turn) },
            thisMap = if (home) null else "trip",
            mapTitle = { id -> if (id == "library") other else words.map },
            now = { now },
        )

        val panel = @Composable {
            // A sheet's drag handle over its header takes as much room as the close button and the room over it beside the map.
            if (room == Room.HalfHeight) {
                Spacer(Modifier.height(36.dp))
            }

            // Beside the map on a tall screen, as the map's screen has it, the chip has a row of its own; Home's pane is wide enough for one row.
            AssistantFrame(sheet = false, onDismiss = {}, view = view, actions = actions, chipBelow = beside && !home && room != Room.OnItsSide) {
                AssistantPane(view, where, actions, TextFieldState(), added, adding = false, listening = false, heard = "", revision = null, keptAboveKeyboard = false)
            }

            if (room != Room.Whole) {
                Spacer(Modifier.height(NavigationBar))
            }

            over()
        }

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings(dynamicColor = false)) {
                OrbitTheme(dark = dark) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        if (beside) {
                            Row(Modifier.fillMaxSize().padding(top = if (room == Room.OnItsSide) StatusBar + TopBar else 0.dp)) {
                                Box(Modifier.weight(1f).fillMaxHeight())
                                VerticalDivider()

                                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.width(SidePanelWidth).fillMaxHeight()) {
                                    Column { panel() }
                                }
                            }
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = if (room == Room.HalfHeight) MaterialTheme.shapes.extraLarge else RectangleShape,
                                // At half height, as Material rests a sheet: half the screen's height, the device's bars counted.
                                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).then(if (room == Room.HalfHeight) Modifier.height(HalfHeight) else Modifier.fillMaxHeight()),
                            ) {
                                Column { panel() }
                            }
                        }
                    }
                }
            }
        }

        // Markdown is read off the main thread: the picture waits for the answers' words.
        view.conversation?.turns.orEmpty().mapNotNull { turn -> turn.messages.filterIsInstance<ChatMessage.Assistant>().lastOrNull { it.text.isNotBlank() }?.text }.forEach { answer ->
            compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(hasText(answer.substringBefore("**").substringBefore(":"), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        }

        compose.waitForIdle()

        if (name != null) {
            captureScreenRoboImage("src/test/screenshots/assistant-panel-$name.png", roborazziOptions = Matching)
        }
    }
}
