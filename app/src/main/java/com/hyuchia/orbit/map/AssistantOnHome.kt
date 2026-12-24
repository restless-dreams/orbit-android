package com.hyuchia.orbit.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.Where
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.ui.OrbitSnackbarHost
import kotlinx.coroutines.launch

/** How wide the conversation goes beside the list, at most: wider lines are hard to read. */
private val PANE_READING_WIDTH = 720.dp

/**
 * What the assistant on Home needs from Home: its conversations, and the
 * ways to the maps a conversation names, to Settings → Assistant, and to a
 * map's version history; and where its messages go.
 */
@Immutable
class HomeAssistantPlace(
    val chat: AssistantChat,
    val onSettings: () -> Unit,

    /**
     * Opens map `mapId`, at its idea `idea` (an Orbit id or anchor) when one
     * is named, else at the idea at place `at`, by its name, when one is, with
     * conversation `conversation` going on in its panel.
     */
    val onOpen: (mapId: String, idea: String?, at: IdeaPlace?, conversation: String?) -> Unit,

    /** Opens map `id` with its version history. */
    val onHistory: (String) -> Unit,

    val mapTitle: (String) -> String?,

    /** Where a link to a map an answer has leads: the map, at its idea, or nowhere. */
    val resolve: (String) -> LinkTarget,

    val say: (String) -> Unit,
)

/**
 * The assistant on Home, over the maps, with conversations of its own: a
 * sheet on a phone, resting at half height over the list, or a pane beside
 * the list on a tablet. It finds, reads and makes maps; a map it opens or
 * makes opens on screen, the conversation going on in that map's panel, as
 * a tap on a step that names a map does. Its field asks about the maps,
 * with files and photos, by voice. `revision` is the maps as they are, for
 * a turn's Undo to be worked out again as they change.
 */
@Composable
fun HomeAssistant(place: HomeAssistantPlace, sheet: Boolean, onDismiss: () -> Unit, revision: Any?, messages: SnackbarHostState, keptAboveKeyboard: Boolean = false) {
    val chat = place.chat
    val view by chat.view.collectAsState()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val fieldFocus = remember { FocusRequester() }
    val sheetMoves = remember { SheetMoves() }
    val conversation by rememberUpdatedState(view.conversation?.id)
    val where = remember { Where(TurnPlace(null, null, null)) }
    val photo = stringResource(R.string.assistant_photo)
    val onNotAdded = { name: String, why: NotAdded -> place.say(resources.getString(why.words, if (unnamedPhoto(name, null)) photo else name, aiName(chat.view.value.connection))) }
    val pickers = rememberAssistantPickers({ chat.attachments.clears }, covered = false, draftGone = chat.draftGone) { uris -> chat.add(uris, context.contentResolver, onNotAdded) }
    val voice = rememberAssistantVoice(chat.field, covered = false, draftGone = chat.draftGone, onMessage = { place.say(it) })
    val keyboardUp by rememberUpdatedState(WindowInsets.ime.getBottom(LocalDensity.current) > 0)

    // A file the AI the question goes to now doesn't take comes off it, as the model chip switched to one that doesn't see pictures.
    LaunchedEffect(chat) {
        chat.takenOff.collect { name -> place.say(resources.getString(R.string.assistant_taken_off_this_ai, if (unnamedPhoto(name, null)) photo else name, aiName(chat.view.value.connection))) }
    }

    val actions = remember(chat, place) {
        AssistantActions(
            send = { text ->
                if (chat.send(where, text)) {
                    voice.stop()

                    // The keyboard goes, and the sheet settles at half height, as on a map: the answer shows as it comes.
                    if (keyboardUp) {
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
            history = place.onHistory,
            undo = { turn ->
                scope.launch {
                    val id = chat.view.value.conversation?.id ?: return@launch
                    // No map is on screen here: every map the turn changed goes back from the version kept before it.
                    val undone = chat.undo(id, turn, screen = null) { false }

                    undone.notBack.forEach { map -> place.say(resources.getString(R.string.assistant_undo_changed_meanwhile, place.mapTitle(map).orEmpty())) }
                    undone.stays.forEach { map -> place.say(resources.getString(R.string.assistant_made_map_stays, place.mapTitle(map).orEmpty())) }
                    undone.notTrashed.forEach { map -> place.say(resources.getString(R.string.assistant_made_map_not_trashed, place.mapTitle(map).orEmpty())) }
                }
            },
            undoOf = { turn -> chat.undoOf(turn, screen = null) },
            // A step names the map it read or changed: it opens there, around the idea its ideas are under now when it
            // added or moved ideas, as on the map itself, the conversation going on in its panel.
            showStep = { step ->
                step.mapId?.let { map ->
                    scope.launch {
                        val around = chat.placeAround(step)
                        place.onOpen(map, step.nodeIds.firstOrNull().takeIf { around == null }, around, conversation)
                    }
                }
            },
            mapLink = { url ->
                when (val target = place.resolve(url)) {
                    is LinkTarget.Found -> place.onOpen(target.mapId, target.fragment, null, null)
                    is LinkTarget.Locked -> place.onOpen(target.mapId, null, null, null)
                    else -> Unit
                }
            },
            thisMap = null,
            mapTitle = place.mapTitle,
            addPhotos = pickers::addPhotos,
            addFiles = pickers::addFiles,
            removeFile = chat::remove,
            listen = voice::toggle,
            focused = { focused ->
                if (focused) {
                    sheetMoves.raise()
                }
            },
            fill = { text ->
                chat.field.setTextAndPlaceCursorAtEnd(text)
                fieldFocus.requestFocus()
            },
        )
    }

    val shown = AssistantContext(mapTitle = "", idea = null, subject = null, readOnly = false, private = view.conversation?.private == true, home = true)

    // A conversation that read a private map is as private on screen as the map: Recents gets no picture of it, nor of a draft
    // begun beside one.
    PrivateOnScreen(view.conversation?.private == true || chat.draftPrivate)

    // A file Orbit can't clean is added only once the person says yes, as sharing one asks.
    chat.askFirst.firstOrNull()?.let { file ->
        AskUncleaned(file.name, file.uncleaned ?: UncleanedKind.Other, aiName(view.connection)) { yes -> chat.addUncleaned(file, yes) }
    }

    CompositionLocalProvider(LocalSheetMessages provides if (sheet) messages else null) {
        AssistantFrame(sheet, onDismiss = onDismiss, view = view, actions = actions, scrim = true) {
            sheetMoves.raise = LocalSheetRaise.current
            sheetMoves.lower = LocalSheetLower.current
            sheetMoves.focus = LocalFocusManager.current

            val pane: @Composable ColumnScope.() -> Unit = {
                AssistantPane(
                    view = view,
                    where = shown,
                    actions = actions,
                    field = chat.field,
                    added = chat.added,
                    adding = chat.adding > 0,
                    preparing = chat.preparing,
                    listening = voice.listening,
                    heard = voice.words,
                    revision = revision,
                    keptAboveKeyboard = keptAboveKeyboard,
                    fieldFocus = fieldFocus,
                )
            }

            if (sheet) {
                pane()
            } else {
                // Beside the list, the conversation keeps to a width that reads well, however wide the pane, and the pane's
                // messages show over its own foot, above its field.
                val clearance = remember { MessagesClearance() }

                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    CompositionLocalProvider(LocalMessagesClearance provides clearance) {
                        Column(Modifier.fillMaxHeight().widthIn(max = PANE_READING_WIDTH)) { pane() }
                    }

                    OrbitSnackbarHost(messages, Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, -clearance.height) })
                }
            }
        }
    }
}
