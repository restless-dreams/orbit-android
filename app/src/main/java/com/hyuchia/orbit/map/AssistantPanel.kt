package com.hyuchia.orbit.map

import android.Manifest
import android.content.pm.PackageManager
import android.icu.text.CompactDecimalFormat
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.Approval
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.Citation
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.MAX_TOOL_CALLS
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Shown
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepStatus
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnEnd
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.WebSearch
import com.hyuchia.orbit.assistant.Where
import com.hyuchia.orbit.assistant.modelName
import com.hyuchia.orbit.assistant.shortModelName
import com.hyuchia.orbit.assistant.total
import com.hyuchia.orbit.home.timeAgo
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.privacy.LocalMapLocked
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.settings.MakerMark
import com.hyuchia.orbit.settings.connectionName
import com.hyuchia.orbit.settings.makersWords
import com.hyuchia.orbit.settings.modelLine
import com.hyuchia.orbit.settings.problemText
import com.hyuchia.orbit.settings.whoAnswered
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.MarkdownNote
import com.hyuchia.orbit.ui.openLink
import com.hyuchia.orbit.voice.Hearing
import com.hyuchia.orbit.voice.Listening
import com.hyuchia.orbit.voice.Recognizer
import com.hyuchia.orbit.voice.hearing
import com.hyuchia.orbit.voice.listeningScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.text.NumberFormat
import kotlin.math.roundToInt

/** How far from the conversation's foot, in pixels, a scroll that stops still counts as at it. */
private const val FOLLOWING_SLACK = 24

/** How many of a map's earlier conversations its menu lists. */
private const val EARLIER_LISTED = 8

/** How long nothing at all comes from the AI before the panel says Orbit is waiting for it. */
internal const val WAITING_AFTER_MILLIS = 20_000L

/**
 * What the assistant's panel needs from the map's screen, besides the map:
 * its conversations, whether the screen is short, and the ways out of the
 * map, to Settings → Assistant and to another map a step names.
 */
@Immutable
class AssistantPlace(
    val chat: AssistantChat,
    val short: Boolean,
    val onSettings: () -> Unit,

    /** Opens map `mapId` at idea `idea`, or at the idea at place `at`, by its name. */
    val onFollow: (mapId: String, idea: String?, at: IdeaPlace?) -> Unit,

    val mapTitle: (String) -> String?,

    /** Opens map `id` with its version history. */
    val onHistory: (String) -> Unit = {},
)

/**
 * What the panel can do, for its content: the screen's, or a picture's
 * stand-ins in a test.
 */
@Immutable
class AssistantActions(
    /** Asks `text`, or what the field holds when it's null. */
    val send: (String?) -> Unit = {},

    val stop: () -> Unit = {},
    val answer: (Boolean) -> Unit = {},
    val retry: () -> Unit = {},

    /** The conversation goes on with an AI connected, and a model of its (its own for null). */
    val choose: (Connection, String?) -> Unit = { _, _ -> },

    val startOver: () -> Unit = {},
    val open: (String) -> Unit = {},
    val delete: () -> Unit = {},
    val settings: () -> Unit = {},

    /** Opens map `id`'s version history: this map's here, another's on that map. */
    val history: (String) -> Unit = {},

    val undo: (Turn) -> Unit = {},
    val undoOf: suspend (Turn) -> UndoOffer = { UndoOffer(TurnUndo.None) },
    val showStep: (Step) -> Unit = {},
    val nodeLink: (String) -> Unit = {},
    val mapLink: (String) -> Unit = {},

    /** The conversation's map, which steps don't name. */
    val thisMap: String? = null,

    val mapTitle: (String) -> String? = { null },
    val addPhotos: () -> Unit = {},
    val addFiles: () -> Unit = {},
    val removeFile: (Added) -> Unit = {},
    val removeSubject: () -> Unit = {},
    val listen: () -> Unit = {},
    val focused: (Boolean) -> Unit = {},

    /** Puts `text` in the field for the person to go on with: a suggestion that ends in "…". */
    val fill: (String) -> Unit = {},

    /** The time now, in milliseconds since 1970: how long the AI has been thinking is counted from it. */
    val now: () -> Long = System::currentTimeMillis,
)

/** Where the conversation is, as the panel words it: the map's title, the idea it's about, and what the map lets it do. */
@Immutable
data class AssistantContext(
    val mapTitle: String,

    /** The idea the suggestions name: the subject, else the idea in focus, unless that's the map's center. */
    val idea: String?,

    /** The idea "Ask the assistant" opened it about, for its chip. */
    val subject: MapNode?,

    val readOnly: Boolean,
    val private: Boolean,

    /** On Home, over the maps, with no map of its own. */
    val home: Boolean = false,
)

/**
 * The assistant on the map: a sheet resting at half height on a phone, the
 * map gliding into the room above it, or beside the map where the other
 * panels go. Its conversation streams as the assistant works, each step a
 * row, a tap on a change flying the map there; its field asks, with files
 * and photos, by voice, about the map or the idea it was opened on.
 */
@Composable
fun AssistantPanel(model: MapViewModel, ui: MapUi, panel: Panel.Assistant, place: AssistantPlace, sheet: Boolean) {
    val chat = place.chat
    val view by chat.view.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The sheet's own ways to rise and settle, which only its content hears.
    val sheetMoves = remember { SheetMoves() }
    val title = ui.map?.title?.takeIf { it.isNotBlank() } ?: model.summary()?.title.orEmpty()
    val subject = panel.subject?.let { ui.nodes[it] }
    val inFocus = ui.sun?.takeIf { ui.focused && !it.isRoot }
    val keyboardUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // What the actions read as they run, rather than as they were made.
    val latest by rememberUpdatedState(Latest(ui, subject, title, keyboardUp))

    /** Where the question is asked: the map, the idea in focus and the subject, by their ways from the center. */
    fun where(): Where = latest.let { now ->
        Where(
            TurnPlace(model.id, focusId = now.ui.sun?.id, subjectId = now.subject?.id),
            mapTitle = now.title,
            focus = now.ui.path.map { it.text },
            subject = now.subject?.let { pathTo(now.ui, it) }.orEmpty(),
        )
    }

    val photo = stringResource(R.string.assistant_photo)
    val onNotAdded = { name: String, why: NotAdded -> model.say(ShownText.Resource(why.words, listOf(if (unnamedPhoto(name, null)) photo else name, aiName(chat.view.value.connection)))) }
    val covered = LocalMapLocked.current
    val pickers = rememberAssistantPickers({ chat.attachments.clears }, covered = covered, draftGone = chat.draftGone) { uris -> chat.add(uris, context.contentResolver, onNotAdded) }
    val voice = rememberAssistantVoice(chat.field, covered = covered, draftGone = chat.draftGone, onMessage = { model.say(ShownText.Plain(it)) })

    // A file the AI the question goes to now doesn't take comes off it, as the model chip switched to one that doesn't see pictures.
    LaunchedEffect(chat) {
        chat.takenOff.collect { name ->
            model.say(ShownText.Resource(R.string.assistant_taken_off_this_ai, listOf(if (unnamedPhoto(name, null)) photo else name, aiName(chat.view.value.connection))))
        }
    }

    val actions = remember(chat, model, place) {
        AssistantActions(
            send = { text ->
                if (chat.send(where(), text)) {
                    voice.stop()

                    // The keyboard goes, and the sheet settles at half height: the map shows the answer changing it.
                    if (latest.keyboardUp) {
                        sheetMoves.clearFocus()
                    }

                    sheetMoves.lower()
                }
            },
            stop = chat::stop,
            answer = chat::answer,
            retry = chat::retry,
            choose = chat::choose,
            startOver = chat::startOver,
            open = chat::open,
            delete = chat::deleteShown,
            settings = place.onSettings,
            history = { id -> if (id == model.id) model.openHistory() else place.onHistory(id) },
            undo = { turn ->
                scope.launch {
                    val conversation = chat.view.value.conversation?.id ?: return@launch

                    // A map the turn made goes to the trash, this one too, its screen closing as a map deleted here does.
                    val undone = chat.undo(conversation, turn, model.assistantView(), trashHere = model::trashForAssistant) { change ->
                        change.version?.let { model.undoAssistant(it, change.after) } ?: false
                    }

                    // A map that changed meanwhile isn't taken back, saying which, and where it is from before the turn.
                    undone.notBack.forEach { id -> model.say(ShownText.Resource(R.string.assistant_undo_changed_meanwhile, listOf(place.mapTitle(id).orEmpty()))) }

                    // A map the turn made stays when it changed since, or couldn't go to the trash, saying so.
                    undone.stays.forEach { id -> model.say(ShownText.Resource(R.string.assistant_made_map_stays, listOf(place.mapTitle(id).orEmpty()))) }
                    undone.notTrashed.forEach { id -> model.say(ShownText.Resource(R.string.assistant_made_map_not_trashed, listOf(place.mapTitle(id).orEmpty()))) }
                }
            },
            undoOf = { turn -> chat.undoOf(turn, model.assistantView()) },
            showStep = { step -> showStep(model, place, step, scope, sheetMoves.lower) },
            nodeLink = { id ->
                model.focus(id, point = true)
                sheetMoves.lower()
            },
            mapLink = { url -> model.linking.follow(url, null, url) },
            thisMap = model.id,
            mapTitle = place.mapTitle,
            addPhotos = pickers::addPhotos,
            addFiles = pickers::addFiles,
            removeFile = chat::remove,
            removeSubject = { model.show(Panel.Assistant(subject = null)) },
            listen = voice::toggle,
            focused = { focused ->
                if (focused) {
                    sheetMoves.raise()
                }
            },
        )
    }

    val where = AssistantContext(
        mapTitle = title,
        idea = (subject ?: inFocus)?.text,
        subject = subject,
        readOnly = ui.readOnly != null,
        private = view.conversation?.private == true || model.isPrivate(),
    )

    // A conversation that read a private map is as private on screen as the map: Recents gets no picture of it, nor of a draft
    // begun beside one.
    PrivateOnScreen(view.conversation?.private == true || chat.draftPrivate)

    // New map's question goes as the panel opens on the map just made for it, the ideas flying in as they're added.
    LaunchedEffect(chat) {
        chat.starting.filterNotNull().collect { start -> chat.start(where().copy(newMap = true), start) }
    }

    // A file Orbit can't clean is added only once the person says yes, as sharing one asks.
    chat.askFirst.firstOrNull()?.let { file ->
        AskUncleaned(file.name, file.uncleaned ?: UncleanedKind.Other, aiName(view.connection)) { yes -> chat.addUncleaned(file, yes) }
    }

    // Beside the map on a screen that isn't short, the chip has a row of its own; on a phone's sheet, or on its side, it shares the title's.
    AssistantFrame(sheet, onDismiss = { model.show(null) }, view = view, actions = actions, chipBelow = !sheet && !place.short) {
        sheetMoves.raise = LocalSheetRaise.current
        sheetMoves.lower = LocalSheetLower.current
        sheetMoves.focus = LocalFocusManager.current

        AssistantPane(
            view = view,
            where = where,
            actions = actions,
            field = chat.field,
            added = chat.added,
            adding = chat.adding > 0,
            preparing = chat.preparing,
            listening = voice.listening,
            heard = voice.words,
            revision = ui.map,
            keptAboveKeyboard = place.short && !sheet,
        )
    }
}

/** Asks whether file `name`, of a `kind` Orbit can't clean, goes to `ai` as it is, saying what it may carry. */
@Composable
internal fun AskUncleaned(name: String, kind: UncleanedKind, ai: String, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.assistant_ask_send_uncleaned, name, ai)) },
        text = { Text(stringResource(uncleanedLine(kind))) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.assistant_send_it)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.assistant_not_now)) } },
    )
}

/**
 * The panel's frame: a sheet that stops at half height, or a panel beside
 * the map, titled Assistant, with its chip and menu. With `chipBelow`, the
 * chip has a row of its own under the title, for a panel beside the map on
 * a screen tall enough to spare it: there, the title, the menu and the
 * close button leave too little room for a model's whole name. It's always
 * there, whatever the name, so the header never changes height as another
 * model is picked.
 */
@Composable
internal fun AssistantFrame(
    sheet: Boolean,
    onDismiss: () -> Unit,
    view: AssistantView,
    actions: AssistantActions,
    scrim: Boolean = false,
    partial: Boolean = true,
    chipBelow: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val menu = remember { ModelMenu() }

    CompositionLocalProvider(LocalModelMenu provides menu) {
        if (chipBelow) {
            PanelFrame(
                title = stringResource(R.string.assistant_title),
                sheet = sheet,
                onDismiss = onDismiss,
                partial = partial,
                scrim = scrim,
                actions = { ConversationMenu(view, actions) },
            ) {
                // Its edge on the title's start, the name's whole room before its menu's.
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, bottom = 8.dp)) { ModelChip(view, actions, menu) }
                content()
            }
        } else {
            // "Assistant" stays whole beside the map: the model chip gives way first.
            PanelFrame(
                title = stringResource(R.string.assistant_title),
                sheet = sheet,
                onDismiss = onDismiss,
                partial = partial,
                scrim = scrim,
                actionsLeast = ModelChipLeast + MenuButtonWidth,
                actions = { AssistantHeaderActions(view, actions, menu) },
                content = content,
            )
        }
    }
}

/** The sheet's own ways to rise to its full height and settle back at half, as its content hears them; nothing beside the map. */
internal class SheetMoves {
    var raise: () -> Unit = {}
    var lower: () -> Unit = {}

    /** The focus in the panel's own window: a sheet's is its own. */
    var focus: FocusManager? = null

    fun clearFocus() {
        focus?.clearFocus()
    }
}

/** What the panel's actions read as they run: the map as it is then, the idea asked about, its title, and whether the keyboard is up. */
private data class Latest(val ui: MapUi, val subject: MapNode?, val title: String, val keyboardUp: Boolean)

/** The AI as sentences name it: its product ("Claude"), or for a server of the person's own, the name they gave it or its model's. */
internal fun aiName(connection: Connection?): String =
    connection?.let { ai -> ai.maker?.takeUnless { it.customAddress }?.product ?: connectionName(ai) }.orEmpty()

/** The way from the map's center to `node`, by the ideas' titles. */
private fun pathTo(ui: MapUi, node: MapNode): List<String> {
    val path = mutableListOf<String>()
    var at: MapNode? = node

    while (at != null && path.size < 64) {
        path.add(0, at.text)
        at = at.parentId?.let { ui.nodes[it] }
    }

    return path
}

/**
 * A tap on a step: the map flies to where what it changed or showed here
 * shows ([shownAround]), as the map follows a turn's changes, or another map
 * it names opens there, around the idea its ideas are under now as its text
 * says ([AssistantChat.placeAround]), else at its idea.
 */
private fun showStep(model: MapViewModel, place: AssistantPlace, step: Step, scope: CoroutineScope, lower: () -> Unit) {
    val mapId = step.mapId

    if (mapId != null && mapId != model.id) {
        scope.launch {
            val around = place.chat.placeAround(step)
            place.onFollow(mapId, step.nodeIds.firstOrNull().takeIf { around == null }, around)
        }

        return
    }

    shownAround(step, model.ui.value)?.let { shown ->
        model.focus(shown.idea, point = true)
        lower()
    }
}

/** Whether the model chip's menu is open: the header's, which a turn whose model is gone opens from its footer. */
@Stable
internal class ModelMenu {
    var open by mutableStateOf(false)
}

/** The panel's model chip's menu, for what's under the header to open. */
internal val LocalModelMenu = staticCompositionLocalOf<ModelMenu?> { null }

/** The panel's header: the AI the conversation goes on with, and its menu. */
@Composable
private fun RowScope.AssistantHeaderActions(view: AssistantView, actions: AssistantActions, menu: ModelMenu) {
    ModelChip(view, actions, menu)
    ConversationMenu(view, actions)
}

/** The model a turn found gone, of the connection it asked, when the conversation's last turn failed so: the chip's menu marks it. */
internal fun goneModel(view: AssistantView): Pair<String?, String>? {
    val turn = view.conversation?.turns?.lastOrNull()?.takeIf { it.end == TurnEnd.Failed } ?: return null
    val error = turn.error as? AssistantError.ModelNotFound ?: return null
    return turn.connectionId to error.model
}

/** The most room the model chip's name takes, where there's room for it all. */
private val ModelChipNameMost = 180.dp

/** The least room the model chip's name keeps beside the map, as the title stays whole: a few letters, then an ellipsis. */
private val ModelChipNameLeast = 48.dp

/** The model chip at its narrowest: its maker's mark, its name at its least, its arrow, and the room around them. */
private val ModelChipLeast = 6.dp + 22.dp + 8.dp + ModelChipNameLeast + 24.dp + 4.dp

/** The conversation's menu button beside the chip. */
private val MenuButtonWidth = 48.dp

/**
 * What the model chip calls the model `connection` is on, beside its maker's
 * mark: the short name its maker's entry gives it ([Model.short]: "K3.1 Pro
 * Highspeed", "Opus 5.5", but "Mistral Small 4" whole), one chosen from
 * "more models" by its maker's name, short as those ("Fable 5.2"), and a
 * model Orbit has no name for by its id.
 */
internal fun chipName(connection: Connection): String {
    val model = connection.model.ifBlank { return connectionName(connection) }
    return connection.shortModelName(model)
}

/**
 * The model the conversation is on, by its name ([chipName]), beside its
 * maker's mark, as a chip that switches it, for the conversation alone:
 * its menu lists each AI connected with its maker's recommended models,
 * the one in use marked. TalkBack hears the AI and the model ("Kimi, K3.1
 * Pro Highspeed"), as its hint shows them. It names the model picked, which
 * the next question goes to: a turn already running goes on with its own,
 * whose AI its waiting line and what went wrong name. Short of room beside
 * the title, on a phone on its side, its name ends with an ellipsis before
 * the panel's title does.
 */
@Composable
private fun RowScope.ModelChip(view: AssistantView, actions: AssistantActions, menu: ModelMenu) {
    val connection = view.connection ?: return
    var open by menu::open
    val choose = stringResource(R.string.assistant_choose_the_ai)
    val name = chipName(connection)
    // The AI and the model, as one, when a server of the person's own is named by its model.
    val described = listOf(view.names[connection.id] ?: connectionName(connection), name).distinct().joinToString(", ")
    val gone = goneModel(view)

    Box(Modifier.weight(1f, fill = false)) {
        // Held, or under the mouse, it names the AI and the model whole, as beside the map a long name ends with an ellipsis.
        Hint(described) {
            Surface(
                onClick = { open = true },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                // The menu button beside it keeps its icon clear of the chip on its own.
                modifier = Modifier.semantics {
                    contentDescription = described
                    // What a double tap does, as TalkBack says it: the chip's own click, with these words.
                    onClick(label = choose, action = null)
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 6.dp, end = 4.dp).height(32.dp)) {
                    MakerMark(connection.maker, size = 22.dp)
                    Text(
                        name,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false).widthIn(max = ModelChipNameMost),
                    )
                    Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
                }
            }
        }

        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 240.dp, max = 320.dp)) {
            view.connections.forEachIndexed { index, ai ->
                if (index > 0) {
                    HorizontalDivider()
                }

                // Each AI by the name it was given, else its own ("Kimi"), then its models: another of them goes on with the same conversation.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)) {
                    MakerMark(ai.maker, size = 20.dp)
                    Text(
                        view.names[ai.id] ?: connectionName(ai),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp).semantics { heading() },
                    )
                }

                modelsOf(ai, connection).forEach { model ->
                    val inUse = ai.id == connection.id && model == connection.model
                    // The model the last turn found gone says so, and isn't asked again from here.
                    val isGone = gone != null && gone.first == ai.id && gone.second == model
                    val line = if (isGone) stringResource(R.string.assistant_model_gone) else ai.maker?.let { modelLine(it, model) }

                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(ai.modelName(model), maxLines = 1, overflow = TextOverflow.Ellipsis)

                                line?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (isGone) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        trailingIcon = if (inUse) ({ Icon(Icons.Outlined.Check, contentDescription = stringResource(R.string.map_current)) }) else null,
                        enabled = !isGone,
                        onClick = {
                            open = false
                            actions.choose(ai, model)
                        },
                    )
                }
            }

            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.assistant_your_ais)) },
                leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                onClick = {
                    open = false
                    actions.settings()
                },
            )
        }
    }
}

/**
 * The models the chip offers of `ai`: its own first when its maker doesn't
 * recommend it, as one typed in, then its maker's recommended ones, and
 * the one `inUse` has, if it's another.
 */
internal fun modelsOf(ai: Connection, inUse: Connection): List<String> {
    val recommended = ai.maker?.recommended.orEmpty().map { it.id }
    val own = listOf(ai.model, inUse.model.takeIf { inUse.id == ai.id }).filterNotNull().filter { it.isNotBlank() && it !in recommended }
    return (own + recommended).distinct()
}

/** The conversation's menu: a new one, deleting this one, and the map's earlier ones. */
@Composable
private fun ConversationMenu(view: AssistantView, actions: AssistantActions) {
    var open by remember { mutableStateOf(false) }
    val more = stringResource(R.string.map_more)
    val resources = LocalResources.current
    val shown = view.conversation?.id
    val earlier = view.earlier.filter { it.id != shown }.take(EARLIER_LISTED)
    var deleting by remember { mutableStateOf(false) }

    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.assistant_delete_this_conversation_question)) },
            text = { Text(stringResource(R.string.assistant_delete_this_conversation_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        actions.delete()
                    },
                ) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    Box {
        Hint(more) {
            IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = more) }
        }

        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 220.dp, max = 320.dp)) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.assistant_new_conversation)) },
                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                // One turn at a time on a map: another conversation waits for this one's.
                enabled = view.conversation?.turns?.isNotEmpty() == true && !view.mapWorking,
                onClick = {
                    open = false
                    actions.startOver()
                },
            )

            if (view.conversation?.turns?.isNotEmpty() == true) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.assistant_delete_this_conversation)) },
                    leadingIcon = { Icon(Icons.Outlined.Close, contentDescription = null) },
                    enabled = !view.mapWorking,
                    onClick = {
                        open = false
                        deleting = true
                    },
                )
            }

            if (earlier.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    stringResource(R.string.assistant_earlier_conversations),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )

                earlier.forEach { summary ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(summary.title.ifBlank { stringResource(R.string.assistant_new_conversation) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(timeAgo(resources, summary.changed).text.replaceFirstChar { it.titlecase() }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        enabled = !view.mapWorking,
                        onClick = {
                            open = false
                            actions.open(summary.id)
                        },
                    )
                }
            }
        }
    }
}

/**
 * The conversation and its field: what's been asked and answered, each
 * step as it runs, a question waiting, and how each turn ended, over the
 * field, which stays at the panel's visible foot: above the keyboard, and
 * at the screen's foot while the sheet rests at half height.
 */
@Composable
fun ColumnScope.AssistantPane(
    view: AssistantView,
    where: AssistantContext,
    actions: AssistantActions,
    field: TextFieldState,
    added: List<Added>,
    adding: Boolean,

    /** Files are still being made ready, or wait for a yes ([AssistantChat.preparing]): nothing is sent until they are. */
    preparing: Boolean = adding,

    listening: Boolean,
    heard: String,

    /** The map as it's drawn, which a turn's Undo is worked out again for as it changes. */
    revision: Any?,

    keptAboveKeyboard: Boolean,

    /** The field's focus, for a suggestion that fills it to bring the keyboard up. */
    fieldFocus: FocusRequester? = null,
) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.height
    val below = WindowInsets.navigationBars.union(WindowInsets.ime).getBottom(density)
    // How far the pane reaches below what shows of it: under the keyboard, or below the screen's foot on a sheet at half height.
    var covered by remember { mutableIntStateOf(0) }
    var composerHeight by remember { mutableIntStateOf(0) }
    // The panel's messages come up above the field, never over it.
    val clearance = LocalMessagesClearance.current

    DisposableEffect(clearance) {
        onDispose { clearance?.height = 0 }
    }

    val list = rememberLazyListState()
    val conversation = view.conversation
    val turns = conversation?.turns.orEmpty()
    // The panel's own color, on a sheet and beside the map.
    val backdrop = MaterialTheme.colorScheme.surfaceContainerLow

    // The list is laid out from its foot, the newest at the field, and keeps to it as rows come and the answer streams,
    // unless the person scrolls up to read: where their own scroll stops says which. A question asked, or another
    // conversation opened, comes back down.
    var following by remember { mutableStateOf(true) }

    LaunchedEffect(list) {
        var dragged = false

        launch {
            list.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) {
                    dragged = true
                }
            }
        }

        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                dragged = false
                following = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < FOLLOWING_SLACK
            }
        }
    }

    LaunchedEffect(conversation?.id, turns.size) {
        following = true
        list.scrollToItem(0)
    }

    Box(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val bottom = coordinates.positionInWindow().y + coordinates.size.height
                covered = if (keptAboveKeyboard) 0 else (bottom - (window - below)).roundToInt().coerceAtLeast(0)
            },
    ) {
        val bottomRoom = with(density) { (composerHeight + covered).toDp() } + 16.dp

        val rows = rowsOf(view, where, actions, revision, preparing)
        val newest = rows.size to rows.lastOrNull()?.key

        LaunchedEffect(newest, view.running?.answer?.length) {
            if (following) {
                list.scrollToItem(0)
            }
        }

        if (turns.isEmpty()) {
            // A conversation not begun: its greeting just above the field, or, where it doesn't all fit, from its title down.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Short of room, as beside the map on a phone on its side, it draws tighter, closer to the field.
                val compact = maxHeight - with(density) { covered.toDp() } < CompactGreetingRoom

                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight)
                        .padding(start = 16.dp, end = 16.dp, top = if (compact) 0.dp else 4.dp, bottom = if (compact) bottomRoom - 12.dp else bottomRoom),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                ) {
                    CompositionLocalProvider(LocalCompactGreeting provides compact) {
                        rows.forEach { row -> key(row.key) { row.content() } }
                    }
                }
            }
        } else {
            LazyColumn(
                state = list,
                reverseLayout = true,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomRoom),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(rows.asReversed(), key = { it.key }) { row -> row.content() }
            }
        }

        // What scrolls under the field is hidden there, down to the panel's foot.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(with(density) { (composerHeight + covered).toDp() } + 12.dp)
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.12f to backdrop, 1f to backdrop)),
        )

        Composer(
            view = view,
            where = where,
            actions = actions,
            field = field,
            added = added,
            adding = adding,
            preparing = preparing,
            listening = listening,
            heard = heard,
            focus = fieldFocus,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset { IntOffset(0, -covered) }
                .onSizeChanged { size ->
                    composerHeight = size.height
                    clearance?.height = size.height
                }
                .then(if (keptAboveKeyboard) Modifier.keptAboveKeyboard(LocalKeptField.current, atFoot = true) else Modifier),
        )
    }
}

/** The words for why a question wasn't sent. */
@Composable
private fun unsentText(error: AssistantError): String = when (error) {
    AssistantError.PrivateMapsOff -> stringResource(R.string.assistant_private_maps_off)
    else -> stringResource(R.string.assistant_error_unexpected)
}

/** A row of the conversation, by its key. */
private class ConversationRow(val key: String, val content: @Composable () -> Unit)

/**
 * The conversation's rows, in order: the greeting before it begins (its
 * questions to start from waiting while files are `preparing`), then each
 * turn's, then a question that wasn't sent.
 */
private fun rowsOf(view: AssistantView, where: AssistantContext, actions: AssistantActions, revision: Any?, preparing: Boolean): List<ConversationRow> = buildList {
    val turns = view.conversation?.turns.orEmpty()

    if (turns.isEmpty()) {
        add(ConversationRow("greeting") { Greeting(view, where, actions, preparing) })
    }

    turns.forEachIndexed { index, turn ->
        addAll(turnRows(turn, if (index == turns.lastIndex) view.running else null, view, actions, revision, last = index == turns.lastIndex))
    }

    view.unsent?.let { unsent ->
        add(ConversationRow("unsent") { Problem(unsentText(unsent.error), stringResource(R.string.common_settings), actions.settings) })
    }
}

/** A turn's rows: its question, then what the assistant said and did, then how it ended. */
private fun turnRows(turn: Turn, running: Running?, view: AssistantView, actions: AssistantActions, revision: Any?, last: Boolean): List<ConversationRow> = buildList {
    add(ConversationRow("asked-${turn.id}") { Asked(turn.asked) })

    turn.shown().forEachIndexed { index, shown ->
        add(
            ConversationRow("shown-${turn.id}-$index") {
                when (shown) {
                    is Shown.Answer -> Answer(remember(shown) { shown.markdown }, shown.citations, actions)
                    is Shown.Did -> StepRow(shown.step, actions)
                }
            },
        )
    }

    if (running != null && running.turnId == turn.id) {
        if (running.answer.isNotBlank()) {
            add(ConversationRow("streaming-${turn.id}") { Answer(running.answer, emptyList(), actions, streaming = true) })
        }

        // Nothing to show yet but that it's working: thinking, or between steps.
        if (running.answer.isBlank() && running.question == null && turn.steps.none { it.step.status == StepStatus.Running }) {
            add(ConversationRow("working-${turn.id}") { Working(running, aiName(connectionOf(running, turn, view)), actions) })
        }

        running.question?.let { question ->
            add(ConversationRow("question-${turn.id}") { QuestionCard(question.approval, aiName(connectionOf(running, turn, view)), actions) })
        }

        if (running.stopping) {
            add(ConversationRow("stopping-${turn.id}") { Working(running, aiName(connectionOf(running, turn, view)), actions, stopping = true) })
        }
    }

    if (turn.end != null) {
        add(ConversationRow("end-${turn.id}") { TurnFooter(turn, view, actions, revision, last) })
    }
}

/** What the person asked: a tonal bubble at the end, with the files they added. */
@Composable
private fun Asked(asked: ChatMessage.User) {
    val colors = MaterialTheme.colorScheme

    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.CenterEnd) {
        BoxWithConstraints(contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp),
                modifier = Modifier.widthIn(max = maxWidth * 0.85f),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (asked.attachments.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            asked.attachments.forEach { file ->
                                val picture = file.mediaType.startsWith("image/")

                                // The person's own file's name, which stays on the phone, paired by the name Orbit gave the AI: "Photo" for a photo named by its number.
                                val own = asked.ownOf(file)?.name ?: file.name

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .background(colors.surfaceContainerLowest.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                        .padding(start = if (picture) 4.dp else 8.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                                ) {
                                    // A picture shows itself, small; any other file, its kind.
                                    if (picture) {
                                        Thumbnail(file, 24.dp, RoundedCornerShape(6.dp))
                                    } else {
                                        Icon(fileIcon(file.mediaType), contentDescription = null, modifier = Modifier.size(16.dp))
                                    }

                                    Text(
                                        shownFileName(own, file.mediaType),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 6.dp).widthIn(max = 160.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (asked.text.isNotBlank()) {
                        Text(asked.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

private fun fileIcon(type: String) = when {
    type.startsWith("image/") -> Icons.Outlined.Image
    else -> Icons.Outlined.Description
}

/**
 * The assistant's words, as markdown on the panel: `#idea` links fly the map
 * there, `orbit:` links open the map they name, and web pictures show as
 * links, never loading on their own. The pages it drew on follow, as their
 * makers ask. An answer cut short comes without markdown left open where
 * it stops ([Shown.Answer.markdown]).
 */
@Composable
private fun Answer(text: String, citations: List<Citation>, actions: AssistantActions, streaming: Boolean = false) {
    val context = LocalContext.current

    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MarkdownNote(
            text,
            plain = false,
            onNodeLink = actions.nodeLink,
            onMapLink = actions.mapLink,
            webPictures = false,
        )

        if (citations.isNotEmpty()) {
            Text(stringResource(R.string.assistant_sources), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                citations.distinctBy { it.url }.forEach { citation ->
                    SuggestionChip(
                        onClick = { openLink(context, citation.url) },
                        label = { Text(citation.title?.takeIf { it.isNotBlank() } ?: hostOf(citation.url), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp)) },
                        icon = { Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
            }
        }
    }
}

/** An address's host, for a source without a title. */
private fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').removePrefix("www.")

/** A step the assistant took: an icon and its sentence, the app's loading indicator while it runs; a tap flies to what it changed. */
@Composable
private fun StepRow(step: Step, actions: AssistantActions) {
    val colors = MaterialTheme.colorScheme
    val sentence = stepSentence(step, actions.thisMap, actions.mapTitle)
    val flies = step.status == StepStatus.Done && (step.nodeIds.isNotEmpty() || step.mapId != null && step.kind in OPENS)

    val status = when (step.status) {
        StepStatus.Failed -> failedStepLine(step.failure)
        StepStatus.Declined -> stringResource(R.string.assistant_step_declined)
        StepStatus.Stopped -> stringResource(R.string.assistant_step_stopped)
        else -> null
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .then(if (flies) Modifier.clickable(onClickLabel = stringResource(R.string.assistant_show_on_the_map)) { actions.showStep(step) } else Modifier)
            .padding(vertical = 4.dp),
    ) {
        Box(Modifier.size(32.dp).background(if (step.status == StepStatus.Failed) colors.errorContainer else colors.surfaceContainerHighest, CircleShape), contentAlignment = Alignment.Center) {
            if (step.status == StepStatus.Running) {
                LoadingIndicator(Modifier.size(28.dp))
            } else {
                Icon(
                    stepIcon(step),
                    contentDescription = null,
                    tint = if (step.status == StepStatus.Failed) colors.onErrorContainer else colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                sentence,
                style = MaterialTheme.typography.bodyMedium,
                color = if (step.status == StepStatus.Done || step.status == StepStatus.Running) colors.onSurface else colors.onSurfaceVariant,
            )

            status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = if (step.status == StepStatus.Failed) colors.error else colors.onSurfaceVariant) }
        }
    }
}

/**
 * It's working, with nothing else to show yet: thinking, with the summary
 * the maker gives, else for how long it has been thinking (raw reasoning,
 * as Kimi and DeepSeek send it, is never shown), or stopping. While nothing
 * at all has come from `ai` on the request under way for
 * [WAITING_AFTER_MILLIS], it says Orbit is waiting for it, and for how long
 * since the request went, until anything does: a busy model can keep a
 * request a minute or more before its first word. A stream that stalls
 * after it began keeps what it showed, a summary's pauses included.
 */
@Composable
private fun Working(running: Running, ai: String, actions: AssistantActions, stopping: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val thinking = running.thinking.trim().lines().lastOrNull { it.isNotBlank() }?.trim()
    val since = running.thinkingSince
    val sent = running.waitingSince.takeUnless { stopping }
    val quiet = sent != null && quietFor(sent, secondsNow(actions.now))

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(32.dp)) }

        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                when {
                    stopping -> stringResource(R.string.assistant_stopping)
                    quiet -> stringResource(R.string.assistant_waiting_for, ai)
                    else -> stringResource(R.string.assistant_thinking)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )

            when {
                stopping -> Text(stringResource(R.string.assistant_stopping_line), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                quiet && sent != null -> ForHowLong(sent, actions.now)
                thinking != null -> Text(thinking, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                since != null -> ForHowLong(since, actions.now)
            }
        }
    }
}

/** Whether a request that went at `sent`, with nothing back, has waited [WAITING_AFTER_MILLIS], by the time now in whole seconds (`seconds`). */
internal fun quietFor(sent: Long, seconds: Long): Boolean = seconds * 1_000 - sent >= WAITING_AFTER_MILLIS

/**
 * The time now by `now`, in whole seconds since 1970, as it goes: read on
 * the frames the loading indicator beside it draws anyway, it changes, and
 * draws what reads it again, once a second.
 */
@Composable
private fun secondsNow(now: () -> Long): Long {
    var seconds by remember(now) { mutableLongStateOf(now() / 1_000) }

    LaunchedEffect(now) {
        while (true) {
            withInfiniteAnimationFrameMillis { }
            seconds = now() / 1_000
        }
    }

    return seconds
}

/**
 * The whole seconds since `since`, by `now`, as they go: a second at a time,
 * on the frames the loading indicator beside it draws anyway.
 */
@Composable
private fun secondsSince(since: Long, now: () -> Long): Long {
    var seconds by remember(since) { mutableLongStateOf(((now() - since) / 1_000).coerceAtLeast(0)) }

    LaunchedEffect(since, now) {
        while (true) {
            withInfiniteAnimationFrameMillis { }
            seconds = ((now() - since) / 1_000).coerceAtLeast(0)
        }
    }

    return seconds
}

/**
 * For how long since `since`, by `now`, as it goes: how long the AI has
 * been thinking, or Orbit waiting for it. "For 12 seconds", "For 1 min 5 s".
 * TalkBack hears only the row's words over it, not every second of it.
 */
@Composable
private fun ForHowLong(since: Long, now: () -> Long) {
    val seconds = secondsSince(since, now)

    val words = if (seconds < 60) {
        pluralStringResource(R.plurals.assistant_thinking_for, seconds.toInt(), seconds.toInt())
    } else {
        stringResource(R.string.assistant_thinking_for_minutes, (seconds / 60).toInt(), (seconds % 60).toInt())
    }

    Text(words, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
}

/** A question waiting for the person, in the conversation: what it's about, and the two answers; `ai` names the AI its turn goes to. */
@Composable
private fun QuestionCard(approval: Approval, ai: String, actions: AssistantActions) {
    val colors = MaterialTheme.colorScheme

    val (title, body) = when (approval) {
        is Approval.ChangeOtherMap -> stringResource(R.string.assistant_ask_change_other_map, approval.mapTitle) to stringResource(R.string.assistant_ask_change_other_map_line)
        is Approval.SendUncleaned -> stringResource(R.string.assistant_ask_send_uncleaned, approval.fileName, ai) to stringResource(uncleanedLine(approval.kind))
        is Approval.GoOn -> stringResource(R.string.assistant_ask_go_on, tokens(approval.tokens)) to stringResource(R.string.assistant_ask_go_on_line)
    }

    val (yes, no) = when (approval) {
        is Approval.ChangeOtherMap -> R.string.assistant_allow to R.string.assistant_not_now
        is Approval.SendUncleaned -> R.string.assistant_send_it to R.string.assistant_not_now
        is Approval.GoOn -> R.string.assistant_go_on to R.string.assistant_stop
    }

    Surface(color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 8.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, end = 8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                TextButton(onClick = { actions.answer(false) }) { Text(stringResource(no)) }
                Button(onClick = { actions.answer(true) }) { Text(stringResource(yes)) }
            }
        }
    }
}

/** What a file Orbit can't clean may say, by its kind. */
private fun uncleanedLine(kind: UncleanedKind): Int = when (kind) {
    UncleanedKind.Picture -> R.string.assistant_uncleaned_picture
    UncleanedKind.Video -> R.string.assistant_uncleaned_video
    UncleanedKind.Audio -> R.string.assistant_uncleaned_audio
    UncleanedKind.Document -> R.string.assistant_uncleaned_document
    UncleanedKind.Other -> R.string.assistant_uncleaned_other
}

/** A count of tokens as people read it: 812, 12K, 1.2M, in the app's language. */
@Composable
internal fun tokens(count: Long): String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(count, locale) { if (count < 1_000) NumberFormat.getIntegerInstance(locale).format(count) else CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).format(count) }
}

/**
 * How a turn ended: the ideas it changed, with Undo while the maps are as it
 * left them (otherwise the way to the history), the tokens it took, and why
 * it stopped short, with what puts it right.
 */
@Composable
private fun TurnFooter(turn: Turn, view: AssistantView, actions: AssistantActions, revision: Any?, last: Boolean) {
    val colors = MaterialTheme.colorScheme
    // Who answered: the turn's own AI, whichever the chip has picked since.
    val asked = connectionOf(turn, view)
    val ai = aiName(asked)
    val undo by produceState(UndoOffer(TurnUndo.None), turn.changes, turn.end, turn.takenBack, revision) { value = actions.undoOf(turn) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // How it ended, when it stopped short: a line of its own, or what puts it right.
        val note = when (turn.end) {
            TurnEnd.Failed -> if (last) {
                val error = turn.error
                val menu = LocalModelMenu.current
                // A model gone is chosen again in the chip's menu, which marks it: Settings would pick it again for a conversation that picked it.
                val fix = error?.let { fixFor(it) }?.takeUnless { it == Fix.ChooseModel && menu == null } ?: if (error is AssistantError.ModelNotFound || error == AssistantError.NoModel) Fix.Settings else Fix.TryAgain
                // Too many requests, or a busy AI: another model in the chip's menu often goes on where waiting doesn't.
                val another = menu != null && (error is AssistantError.RateLimited || error is AssistantError.Busy) && hasAnotherModel(view)

                Problem(
                    error?.let { errorText(it, asked, another) } ?: stringResource(R.string.assistant_did_not_finish),
                    stringResource(
                        when (fix) {
                            Fix.Settings -> R.string.common_settings
                            Fix.ChooseModel -> R.string.assistant_choose_a_model_button
                            Fix.TryAgain -> R.string.assistant_try_again
                        },
                    ),
                    when (fix) {
                        Fix.Settings -> actions.settings
                        Fix.ChooseModel -> ({ menu?.open = true })
                        Fix.TryAgain -> actions.retry
                    },
                    other = if (another) stringResource(R.string.assistant_choose_a_model_button) else null,
                    onOther = { menu?.open = true },
                    // Why the AI refused it, in its own words: a request it would refuse again, say.
                    said = (error as? AssistantError.Refused)?.let { makersSaid(it, asked) },
                )

                null
            } else {
                stringResource(R.string.assistant_did_not_finish)
            }
            TurnEnd.Stopped -> stringResource(R.string.assistant_stopped)
            TurnEnd.Refused -> stringResource(R.string.assistant_refused, ai)
            TurnEnd.OutOfRoom -> stringResource(R.string.assistant_out_of_room)
            TurnEnd.ContextFull -> {
                Problem(stringResource(R.string.assistant_context_full, ai), stringResource(R.string.assistant_new_conversation), actions.startOver)
                null
            }
            TurnEnd.Limit -> stringResource(R.string.assistant_limit, MAX_TOOL_CALLS)
            TurnEnd.Answered, null -> null
        }

        // What the turn left on the maps: none when it changed nothing, or only ideas it added, then removed, which leave nothing to take back.
        val changedMaps = turn.changes.isNotEmpty() && !turn.leftNothing

        // With nothing changed, the note takes the footer's line, the tokens at its end ("Stopped · 2.1K tokens"); with changes, it goes over them.
        val noteInLine = note != null && !changedMaps

        if (note != null && !noteInLine) {
            Note(note)
        }

        if (!noteInLine && !changedMaps && turn.usage.total == 0L) {
            return@Column
        }

        val history = undo.history

        // The line's words: how it ended, when it changed nothing; else the maps it made, then the ideas it changed elsewhere,
        // "Made 1 map · Changed 2 ideas".
        val summary = when {
            note != null && noteInLine -> note
            changedMaps -> {
                val made = turn.changes.count { it.made }
                val changed = turn.changedIdeas

                listOfNotNull(
                    if (made > 0) pluralStringResource(R.plurals.assistant_made_maps, made, made) else null,
                    if (changed > 0 || made == 0) pluralStringResource(R.plurals.assistant_changed_ideas, changed.coerceAtLeast(1), changed.coerceAtLeast(1)) else null,
                ).joinToString(" · ")
            }
            else -> null
        }

        val summaryStyle = if (noteInLine) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge
        val measurer = rememberTextMeasurer()

        Layout(
            content = {
                summary?.let { words ->
                    Text(words, style = summaryStyle, color = colors.onSurfaceVariant, modifier = Modifier.layoutId(FooterPart.Changed))
                }

                when (undo.state) {
                    TurnUndo.Offered -> TextButton(onClick = { actions.undo(turn) }, modifier = Modifier.layoutId(FooterPart.Action)) { Text(stringResource(R.string.common_undo)) }
                    // Where Undo was, its words where the button's were.
                    TurnUndo.Undone -> Text(
                        stringResource(R.string.assistant_taken_back),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.layoutId(FooterPart.Action).padding(horizontal = FooterActionInset),
                    )
                    // The history of the map that changed: this one's, or another's, named.
                    TurnUndo.ChangedSince, TurnUndo.NoVersion -> if (history != null) {
                        TextButton(onClick = { actions.history(history) }, modifier = Modifier.layoutId(FooterPart.Action)) {
                            Text(
                                if (history == actions.thisMap) stringResource(R.string.common_version_history) else stringResource(R.string.assistant_history_of, actions.mapTitle(history).orEmpty()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TurnUndo.None -> Unit
                }

                if (turn.usage.total > 0) {
                    val total = turn.usage.total
                    // A request stopped before its maker said what it used is Orbit's estimate: "about 12K tokens".
                    val words = if (turn.usage.estimated) R.plurals.assistant_tokens_about else R.plurals.assistant_tokens

                    Text(
                        pluralStringResource(words, total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), tokens(total)),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.layoutId(FooterPart.Tokens),
                    )
                }
            },
            measurePolicy = remember(summary, summaryStyle, measurer) { footerLine(FooterActionInset, 8.dp, summary, summaryStyle, measurer) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
        )
    }
}

/** How far a text button's words are from its edge: the action under a turn's footer moves left by it, so its words line up with the line above. */
private val FooterActionInset = 12.dp

/** The parts of a turn's footer. */
private enum class FooterPart { Changed, Action, Tokens }

/**
 * A turn's footer: what it changed, then the action on it (Undo, the version
 * history, or that it was taken back), and the tokens it took at the line's
 * end. When the three don't fit on one line, as when the history names
 * another map, the action goes on a line of its own under the other two,
 * its words lined up with theirs (`inset`, the button's own padding), so no
 * words break across lines, in any language; and its words, past the
 * line, end with an ellipsis. What it changed, `summary` in `style`, may
 * wrap, as a long note does: the tokens stay on its first line, which
 * `measurer` measures as its Text does, rather than asking for baselines,
 * which a lookahead pass beside the map on a tablet can't give.
 */
private fun footerLine(inset: Dp, gap: Dp, summary: String?, style: TextStyle, measurer: TextMeasurer) = MeasurePolicy { measurables, constraints ->
    val part = { which: FooterPart -> measurables.firstOrNull { it.layoutId == which } }
    val tokens = part(FooterPart.Tokens)?.measure(Constraints(maxWidth = constraints.maxWidth))
    val tokensRoom = tokens?.let { it.width + gap.roundToPx() } ?: 0
    val changedRoom = (constraints.maxWidth - tokensRoom).coerceAtLeast(0)
    val changed = part(FooterPart.Changed)?.measure(Constraints(maxWidth = changedRoom))
    // The first of its lines' height, when it wraps: the tokens go in its middle.
    val firstLine = summary?.let { measurer.measure(it, style, constraints = Constraints(maxWidth = changedRoom)) }?.takeIf { it.lineCount > 1 }?.getLineBottom(0)?.roundToInt()
    val action = part(FooterPart.Action)
    val besideRoom = constraints.maxWidth - (changed?.width ?: 0) - tokensRoom
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (changed?.width ?: 0) + (action?.maxIntrinsicWidth(Constraints.Infinity) ?: 0) + tokensRoom

    if (action == null || action.maxIntrinsicWidth(Constraints.Infinity) <= besideRoom) {
        val beside = action?.measure(Constraints(maxWidth = besideRoom.coerceAtLeast(0)))
        val height = maxOf(constraints.minHeight, changed?.height ?: 0, beside?.height ?: 0, tokens?.height ?: 0)
        val changedTop = changed?.let { (height - it.height) / 2 } ?: 0

        layout(width, height) {
            changed?.placeRelative(0, changedTop)
            beside?.placeRelative(changed?.width ?: 0, (height - beside.height) / 2)
            tokens?.placeRelative(width - tokens.width, tokensTop(tokens.height, firstLine, changedTop, height))
        }
    } else {
        val insetPx = inset.roundToPx()
        val under = action.measure(Constraints(maxWidth = width + insetPx))
        val top = maxOf(constraints.minHeight, changed?.height ?: 0, tokens?.height ?: 0)
        val changedTop = changed?.let { (top - it.height) / 2 } ?: 0

        layout(width, top + under.height) {
            changed?.placeRelative(0, changedTop)
            tokens?.placeRelative(width - tokens.width, tokensTop(tokens.height, firstLine, changedTop, top))
            under.placeRelative(-insetPx, top)
        }
    }
}

/**
 * Where tokens `tokens` tall go in a footer's line `height` tall: in its
 * middle, or in the middle of the first line of what's beside them, placed
 * at `changedTop`, when that wraps (`firstLine`, that line's height).
 */
internal fun tokensTop(tokens: Int, firstLine: Int?, changedTop: Int, height: Int): Int {
    val top = if (firstLine == null) (height - tokens) / 2 else changedTop + (firstLine - tokens) / 2
    return top.coerceIn(0, (height - tokens).coerceAtLeast(0))
}

/** What puts an error right. */
private enum class Fix { Settings, ChooseModel, TryAgain }

private fun fixFor(error: AssistantError): Fix = when (error) {
    is AssistantError.ModelNotFound, AssistantError.NoModel -> Fix.ChooseModel
    is AssistantError.KeyRefused, AssistantError.KeyMissing, AssistantError.KeyGone, is AssistantError.WorkspaceNeeded,
    is AssistantError.OutOfCredits, AssistantError.NotConnected, AssistantError.PrivateMapsOff, AssistantError.Untrusted, is AssistantError.Redirected,
    AssistantError.NotHttps, AssistantError.NotTheApi,
    -> Fix.Settings
    else -> Fix.TryAgain
}

/**
 * What went wrong, in the words Settings uses, naming the AI that answered
 * (`connection`, the turn's own); too many requests, or a busy AI, say
 * `another` model can be chosen instead, when the chip's menu has one.
 */
@Composable
private fun errorText(error: AssistantError, connection: Connection?, another: Boolean = false): String {
    val maker = connection?.maker

    return when {
        error == AssistantError.NotConnected -> stringResource(R.string.assistant_not_connected)
        error == AssistantError.PrivateMapsOff -> stringResource(R.string.assistant_private_maps_off)
        maker == null || connection == null -> stringResource(R.string.assistant_error_unexpected)
        another && error is AssistantError.RateLimited -> stringResource(R.string.assistant_error_rate_limited_other_model)
        another && error is AssistantError.Busy -> stringResource(R.string.assistant_error_busy_other_model, whoAnswered(maker, connection.baseUrl))
        else -> problemText(error, maker, connection.baseUrl)
    }
}

/**
 * The AI `turn` went to, by its own connection, as the chip may have picked
 * another for the conversation since: with the model picked, when it's the
 * conversation's AI still; the conversation's when the turn doesn't say.
 */
internal fun connectionOf(turn: Turn, view: AssistantView): Connection? {
    val id = turn.connectionId ?: return view.connection
    return view.connection?.takeIf { it.id == id } ?: view.connections.firstOrNull { it.id == id } ?: view.connection
}

/**
 * The AI running `turn` goes to: the one it began with, as it was then
 * ([Running.connection]), even once the chip picked another for the
 * conversation's next turn, or it was disconnected; by the turn's own
 * connection before it has found it.
 */
internal fun connectionOf(running: Running, turn: Turn, view: AssistantView): Connection? = running.connection ?: connectionOf(turn, view)

/** Whether the model chip's menu has a model besides the one the conversation is on: another of its AI's, or of another AI connected. */
internal fun hasAnotherModel(view: AssistantView): Boolean {
    val inUse = view.connection ?: return false
    return view.connections.any { ai -> modelsOf(ai, inUse).any { model -> ai.id != inUse.id || model != inUse.model } }
}

/** The maker's own words about why it refused a request, as Settings' sheets show them under what went wrong: "Claude said: “…”". */
@Composable
private fun makersSaid(error: AssistantError, connection: Connection?): String? {
    val maker = connection?.maker ?: return null
    val words = error.makersWords ?: return null
    return stringResource(R.string.assistant_maker_said, whoAnswered(maker, connection.baseUrl), words)
}

/** A line saying how a turn ended. */
@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * What went wrong, with what its maker `said` of it under it, where it did,
 * and the thing that puts it right (`action`), at the end; with an `other`
 * way, as choosing another model, before it. Short of room, as in Spanish
 * beside the map, the two go on lines of their own, each at the end.
 */
@Composable
private fun Problem(text: String, action: String, onAction: () -> Unit, other: String? = null, onOther: () -> Unit = {}, said: String? = null) {
    val colors = MaterialTheme.colorScheme

    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(20.dp))

                Column(Modifier.padding(start = 12.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text, style = MaterialTheme.typography.bodyMedium)

                    if (said != null) {
                        Text(said, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                other?.let { words -> TextButton(onClick = onOther) { Text(words) } }
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

/**
 * The start of a conversation: what the assistant can do here, what goes to
 * the AI, and questions to start from that fit the map and the idea in focus.
 */
@Composable
private fun Greeting(view: AssistantView, where: AssistantContext, actions: AssistantActions, preparing: Boolean) {
    val ai = aiName(view.connection)
    val search = view.allowances.web && !where.private && view.connection?.maker?.webSearch?.let { it != WebSearch.None } == true

    if (where.home) {
        HomeGreeting(view, actions)
        return
    }

    val suggestions = buildList {
        add(stringResource(R.string.assistant_suggest_summarize))

        if (where.readOnly) {
            add(stringResource(R.string.assistant_suggest_missing, where.idea ?: where.mapTitle))
        } else {
            add(stringResource(R.string.assistant_suggest_more_ideas, where.idea ?: where.mapTitle))
            add(stringResource(R.string.assistant_suggest_organize, where.idea ?: where.mapTitle))

            if (search) {
                add(stringResource(R.string.assistant_suggest_sources, where.idea ?: where.mapTitle))
            }

            add(stringResource(R.string.assistant_suggest_plan))
        }
    }

    GreetingColumn(
        title = stringResource(R.string.assistant_greeting, where.mapTitle.ifBlank { stringResource(R.string.common_untitled_map) }),
        line = stringResource(if (where.readOnly) R.string.assistant_greeting_read_only else R.string.assistant_greeting_line, ai),
        private = where.private,
    ) {
        // A question to start from goes with the files added, so it waits for them as Send does.
        Suggestions(suggestions, enabled = !view.mapWorking && !preparing, onClick = { actions.send(it) })
    }
}

/** How little room the greeting has, the field's own left out, when it draws tighter ([LocalCompactGreeting]). */
private val CompactGreetingRoom = 300.dp

/** The greeting has little room, as beside the map on a phone on its side: it draws tighter, so it all fits. */
private val LocalCompactGreeting = staticCompositionLocalOf { false }

/**
 * A greeting's parts, close enough together to fit at half height on a
 * phone, and, drawn tighter ([LocalCompactGreeting]), beside the map on a
 * phone on its side: the sparkle and its title, what the assistant does
 * here, that a private map's conversation isn't kept, and below them
 * `below`, the questions to start from.
 */
@Composable
private fun GreetingColumn(title: String, line: String, private: Boolean, below: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val compact = LocalCompactGreeting.current

    Column(Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 4.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if (compact) 32.dp else 40.dp).background(colors.primaryContainer, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(if (compact) 18.dp else 22.dp))
            }

            Text(
                title,
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = if (compact) 12.dp else 16.dp).weight(1f).semantics { heading() },
            )
        }

        Text(line, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)

        if (private) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.assistant_private_line), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
        }

        below()
    }
}

/** How far the questions to start from reach past the conversation's sides, to the panel's edges, as they scroll. */
private val SuggestionsBleed = 16.dp

/**
 * Questions to start from, in one row that scrolls sideways to the panel's
 * edges: however many there are, and however long in Spanish or
 * Portuguese, they take one line.
 */
@Composable
private fun Suggestions(suggestions: List<String>, enabled: Boolean, onClick: (String) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .layout { measurable, constraints ->
                // As wide as the conversation and its sides together; where it has no width of its own, as wide as the chips.
                val bleed = if (constraints.hasBoundedWidth) SuggestionsBleed.roundToPx() else 0
                val wider = if (constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.maxWidth + 2 * bleed, maxWidth = constraints.maxWidth + 2 * bleed) else constraints
                val row = measurable.measure(wider)
                layout(row.width - 2 * bleed, row.height) { row.placeRelative(-bleed, 0) }
            }
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = SuggestionsBleed),
    ) {
        suggestions.forEach { suggestion ->
            SuggestionChip(onClick = { onClick(suggestion) }, label = { Text(suggestion, maxLines = 1) }, enabled = enabled)
        }
    }
}

/**
 * The start of a conversation on Home: what the assistant can do with the
 * maps, as Settings lets it, and questions to start from. "Make a map
 * about…" and the others end where the person goes on: a tap puts them in
 * the field rather than asking them.
 */
@Composable
private fun HomeGreeting(view: AssistantView, actions: AssistantActions) {
    val ai = aiName(view.connection)
    val reads = view.allowances.readOtherMaps
    val makes = reads && view.allowances.changeOtherMaps

    val suggestions = buildList {
        if (makes) {
            add(stringResource(R.string.assistant_suggest_make_a_map))
        }

        if (reads) {
            add(stringResource(R.string.assistant_suggest_what_did_i_plan))
            add(stringResource(R.string.assistant_suggest_find_the_map))
        }
    }

    val line = stringResource(
        when {
            makes -> R.string.assistant_greeting_home_line
            reads -> R.string.assistant_greeting_home_reads
            else -> R.string.assistant_greeting_home_this_map_only
        },
        ai,
    )

    GreetingColumn(title = stringResource(R.string.assistant_greeting_home), line = line, private = false) {
        if (!reads) {
            TextButton(onClick = actions.settings, modifier = Modifier.offset(x = (-12).dp)) { Text(stringResource(R.string.common_settings)) }
        }

        Suggestions(suggestions, enabled = !view.working, onClick = { actions.fill(it.removeSuffix("…").trimEnd() + " ") })
    }
}

/**
 * The field: what's asked, the idea it's about and the files with it as
 * chips over it, adding files and photos, speaking, and Send, which turns
 * into Stop while the assistant works.
 */
@Composable
private fun Composer(
    view: AssistantView,
    where: AssistantContext,
    actions: AssistantActions,
    field: TextFieldState,
    added: List<Added>,
    adding: Boolean,
    preparing: Boolean,
    listening: Boolean,
    heard: String,
    modifier: Modifier = Modifier,
    focus: FocusRequester? = null,
) {
    val colors = MaterialTheme.colorScheme
    val ownFocus = remember { FocusRequester() }
    val focus = focus ?: ownFocus
    var attaching by remember { mutableStateOf(false) }
    val text = field.text
    // While a file is made ready, or waits for a yes, the question waits for it: Send, Ctrl+Enter and a suggestion alike. So does
    // one while another conversation's turn changes this map, as one turn at a time works on a map.
    val canSend = text.isNotBlank() && !view.working && !view.mapWorking && view.connection != null && !preparing

    Surface(
        color = colors.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
    ) {
        Column(Modifier.padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
            val chips = where.subject != null || added.isNotEmpty() || adding

            AnimatedVisibility(chips, enter = fadeIn(), exit = fadeOut()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    where.subject?.let { idea ->
                        InputChip(
                            selected = true,
                            onClick = actions.removeSubject,
                            label = { Text(stringResource(R.string.assistant_about, idea.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) },
                            avatar = { NodeDot(idea, InputChipDefaults.AvatarSize) },
                            trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.assistant_not_about, idea.text), modifier = Modifier.size(InputChipDefaults.IconSize)) },
                        )
                    }

                    added.forEach { file ->
                        val name = shownFileName(file.name, file.file.original.mediaType)
                        val picture = file.file.forTheAi.mediaType.startsWith("image/")

                        // A picture shows itself, small, where the chip's avatar goes; any other file, its kind.
                        InputChip(
                            selected = false,
                            onClick = { actions.removeFile(file) },
                            label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                            avatar = if (picture) ({ Thumbnail(file.file.forTheAi, InputChipDefaults.AvatarSize, CircleShape) }) else null,
                            leadingIcon = if (picture) null else ({ Icon(fileIcon(file.file.original.mediaType), contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize)) }),
                            trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.assistant_remove_file, name), modifier = Modifier.size(InputChipDefaults.IconSize)) },
                        )
                    }

                    if (adding) {
                        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
                    }
                }
            }

            // A long text goes cut to what an AI takes at once: the field says so before it goes.
            added.filter { it.file.cut != null }.forEach { file ->
                Text(
                    stringResource(R.string.assistant_text_cut, shownFileName(file.name, file.file.original.mediaType)),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }

            Row(verticalAlignment = Alignment.Bottom) {
                Box {
                    val add = stringResource(R.string.assistant_add_files)

                    Hint(add) {
                        IconButton(onClick = { attaching = true }, enabled = view.connection != null) { Icon(Icons.Outlined.Add, contentDescription = add) }
                    }

                    DropdownMenu(expanded = attaching, onDismissRequest = { attaching = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.assistant_add_photos)) },
                            leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                            onClick = {
                                attaching = false
                                actions.addPhotos()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.assistant_add_a_file)) },
                            leadingIcon = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
                            onClick = {
                                attaching = false
                                actions.addFiles()
                            },
                        )
                    }
                }

                val placeholder = when {
                    listening && heard.isNotBlank() -> heard
                    listening -> stringResource(R.string.assistant_listening)
                    view.mapWorking && !view.working -> stringResource(R.string.assistant_field_map_busy)
                    where.subject != null -> stringResource(R.string.assistant_field_about_idea, where.subject.text)
                    where.home -> stringResource(R.string.assistant_field_home)
                    else -> stringResource(R.string.assistant_field)
                }

                BasicTextField(
                    state = field,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 6),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                    decorator = { inner ->
                        Box(Modifier.padding(vertical = 12.dp)) {
                            if (field.text.isEmpty()) {
                                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }

                            inner()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                        .focusRequester(focus)
                        .onFocusChanged { actions.focused(it.isFocused) }
                        .onPreviewKeyEvent { event ->
                            // Ctrl+Enter asks, as Enter starts a new line.
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && event.isCtrlPressed && canSend) {
                                actions.send(null)
                                true
                            } else {
                                false
                            }
                        },
                )

                // One action at the field's end: the microphone while it's empty, Send once it holds a question, and Stop
                // while the assistant works. The hint has the room of the others, so it takes one line in every language.
                val action = when {
                    view.working -> FieldAction.Stop
                    listening || text.isEmpty() -> FieldAction.Speak
                    else -> FieldAction.Send
                }

                Crossfade(action, label = "fieldAction") { shown ->
                    when (shown) {
                        FieldAction.Speak -> {
                            val speak = stringResource(if (listening) R.string.assistant_stop_listening else R.string.assistant_speak)

                            Hint(speak) {
                                if (listening) {
                                    FilledTonalIconButton(onClick = actions.listen) { Icon(Icons.Outlined.Mic, contentDescription = speak, modifier = Modifier.alpha(pulse())) }
                                } else {
                                    IconButton(onClick = actions.listen, enabled = view.connection != null) { Icon(Icons.Outlined.Mic, contentDescription = speak) }
                                }
                            }
                        }

                        FieldAction.Send -> {
                            val send = stringResource(R.string.assistant_send)

                            Hint(send) {
                                FilledIconButton(onClick = { actions.send(null) }, enabled = canSend, shapes = IconButtonDefaults.shapes()) {
                                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = send)
                                }
                            }
                        }

                        FieldAction.Stop -> {
                            val stop = stringResource(if (view.running?.stopping == true) R.string.assistant_stopping else R.string.assistant_stop)

                            Hint(stop) {
                                FilledTonalIconButton(onClick = actions.stop, enabled = view.running?.stopping != true, shapes = IconButtonDefaults.shapes()) {
                                    Icon(Icons.Outlined.Stop, contentDescription = stop)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The action at the end of the assistant's field. */
private enum class FieldAction { Speak, Send, Stop }

/** A gentle pulse, for the microphone while it listens. */
@Composable
private fun pulse(): Float {
    val transition = rememberInfiniteTransition(label = "pulse")
    val value by transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    return value
}

/**
 * Speaking a question into the field: through the phone's speech service, or
 * another app's listening screen. `answerAwaited` is whether a screen it asked
 * for, the permission's or the listening one, has yet to answer: kept as
 * Android brings Orbit back.
 */
class AssistantVoice internal constructor(private val field: TextFieldState, answerAwaited: MutableState<Boolean> = mutableStateOf(false)) {
    var listening by mutableStateOf(false)
        internal set

    /** The words being said, before they're in the field. */
    var words by mutableStateOf("")
        internal set

    internal var listener: Listening? = null
    internal var begin: () -> Unit = {}

    /** A screen asked for, the permission's or the listening one, is still to answer: its answer counts unless the voice was closed since. */
    internal var waiting by answerAwaited

    fun toggle() {
        if (listening) {
            stop()
        } else {
            begin()
        }
    }

    fun stop() {
        listener?.stop()
    }

    /**
     * Stops at once, as private maps lock with the draft about one: the
     * words being said are left out, the speech service and the microphone
     * go, and nothing heard after, from it or another app's listening
     * screen, joins the field, nor does it listen again by itself.
     */
    fun close() {
        waiting = false
        listener?.close()
        listening = false
        words = ""
    }

    /**
     * Orbit left the screen: listening through the speech service stops at
     * once, as on [close]. A screen it asked for, in front of Orbit now,
     * still answers.
     */
    internal fun left() {
        if (!waiting) {
            close()
        }
    }

    /** The screen asked for answered: whether its answer counts, as the voice wasn't closed since; it waits for none now. */
    internal fun answered(): Boolean = waiting.also { waiting = false }

    /** What another app's listening screen heard, `said`, after what the field holds: nothing once the voice was closed since it was asked for. */
    internal fun heardOnScreen(said: String?) {
        listening = false

        if (answered() && !said.isNullOrBlank()) {
            heard(listOf(said))
        }
    }

    /** What was said, as sentences, after what the field holds. */
    internal fun heard(sentences: List<String>) {
        if (sentences.isEmpty()) {
            return
        }

        val said = sentences.joinToString(" ") { if (it.last() in ".!?…") it else "$it." }
        val before = field.text.toString().trimEnd()
        field.setTextAndPlaceCursorAtEnd(if (before.isEmpty()) said else "$before $said")
    }
}

/**
 * The microphone of the assistant's field, as Talk hears ideas: the phone's
 * speech service where it has one, asking for the microphone first; else
 * another app's listening screen; else, as on many phones without Google,
 * the keyboard's microphone, which `onMessage` says. It stops at once,
 * nothing heard after joining the field, as Orbit leaves the screen, as the
 * map is `covered` by its lock, and each time the draft goes as private
 * maps lock (`draftGone`, [AssistantChat.draftGone]). `recognizers` makes
 * the speech services, in tests.
 */
@Composable
internal fun rememberAssistantVoice(
    field: TextFieldState,
    covered: Boolean,
    draftGone: Flow<Unit>,
    onMessage: (String) -> Unit,
    recognizers: ((RecognitionListener) -> Recognizer)? = null,
): AssistantVoice {
    val context = LocalContext.current
    val waiting = rememberSaveable { mutableStateOf(false) }
    val voice = remember(field) { AssistantVoice(field, waiting) }
    val needsTheMicrophone = stringResource(R.string.assistant_needs_the_microphone)
    val noSpeechService = stringResource(R.string.present_talk_no_speech_service)
    val coveredNow by rememberUpdatedState(covered)

    val listening = remember(voice) {
        val onFinished: (String?) -> Unit = { problem ->
            voice.listening = false
            voice.words = ""
            problem?.let(onMessage)
        }

        val made = if (recognizers == null) {
            Listening(context.applicationContext, onIdeas = { sentences -> voice.heard(sentences) }, onFinished = onFinished)
        } else {
            Listening(context.applicationContext, onIdeas = { sentences -> voice.heard(sentences) }, onFinished = onFinished, recognizers = recognizers)
        }

        made.also { voice.listener = it }
    }

    val heard by listening.heard.collectAsState()

    LaunchedEffect(heard) {
        voice.words = heard.words
    }

    DisposableEffect(listening) { onDispose { listening.close() } }
    // Leaving the app stops listening: the microphone isn't kept open in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { voice.left() }

    // The map locking, or private maps locking with the draft about one, stops it there and then.
    LaunchedEffect(voice, covered) {
        if (covered) {
            voice.close()
        }
    }

    LaunchedEffect(voice, draftGone) {
        draftGone.collect { voice.close() }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            !voice.answered() || coveredNow -> Unit
            granted -> {
                voice.listening = true
                listening.start()
            }
            else -> onMessage(needsTheMicrophone)
        }
    }

    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        voice.heardOnScreen(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeUnless { coveredNow })
    }

    voice.begin = {
        when (hearing(context)) {
            Hearing.Service -> if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                voice.listening = true
                listening.start()
            } else {
                voice.waiting = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
            Hearing.Screen -> {
                voice.listening = true
                voice.waiting = true
                screen.launch(listeningScreen(context))
            }
            Hearing.None -> onMessage(noSpeechService)
        }
    }

    return voice
}
