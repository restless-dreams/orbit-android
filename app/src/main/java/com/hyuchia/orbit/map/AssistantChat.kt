package com.hyuchia.orbit.map

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyuchia.orbit.AppContainer
import com.hyuchia.orbit.assistant.Allowances
import com.hyuchia.orbit.assistant.AndroidPicturesForTheAi
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.AssistantSession
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Conversation
import com.hyuchia.orbit.assistant.ConversationSummary
import com.hyuchia.orbit.assistant.PickedModel
import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnChange
import com.hyuchia.orbit.assistant.Unsent
import com.hyuchia.orbit.assistant.Where
import com.hyuchia.orbit.assistant.assistant
import com.hyuchia.orbit.assistant.assistantAllows
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.WriteResult
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.settings.connectionNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Collections

/** The map as its screen has it now, for the assistant's Undo: its revision. */
data class AssistantMapView(val revision: Revision)

/**
 * What a turn's Undo can do now (`state`), and the map whose version
 * history has it from before the turn, when Undo isn't offered: this one,
 * when it changed it, else another it changed.
 */
data class UndoOffer(val state: TurnUndo, val history: String? = null)

/** Whether a turn's changes can be taken back now. */
enum class TurnUndo {
    /** It changed nothing. */
    None,

    /** Every map it changed is still as it left it, with no change of the person's since. */
    Offered,

    /** A map changed since, or the person changed it during the turn: the history has the map from before the turn. */
    ChangedSince,

    /** Its changes were taken back. */
    Undone,

    /** No version could be kept before its changes: only the history's own versions go back. */
    NoVersion,
}

/**
 * What a turn's Undo did: whether every map it changed went back (`all`),
 * the maps that didn't, as they changed meanwhile (`notBack`), and the maps
 * it made that stay, as they changed since (`stays`) or couldn't go to the
 * trash (`notTrashed`).
 */
data class UndoneTurn(val all: Boolean, val stays: List<String> = emptyList(), val notTrashed: List<String> = emptyList(), val notBack: List<String> = emptyList())

/** What the assistant's panel on a map shows. */
data class AssistantView(
    /** This map's conversations have been read, and the latest opened. */
    val loaded: Boolean = false,

    /**
     * A turn works on this map: runs on it, in the conversation on show, or
     * changes it from Home or another map. There's one at a time, so no two
     * turns' Undos cross: no other starts here meanwhile.
     */
    val mapWorking: Boolean = false,

    /** The conversation on show; null before one is begun. */
    val conversation: Conversation? = null,

    /** Its turn in progress. */
    val running: Running? = null,

    /** A question that wasn't sent there, and why. */
    val unsent: Unsent? = null,

    /** This map's conversations, newest first, for the menu. */
    val earlier: List<ConversationSummary> = emptyList(),

    /** The AIs connected, for the model chip. */
    val connections: List<Connection> = emptyList(),

    /** The AI the conversation goes on with (its own, or the default), with the model picked for it, if one was ([Conversation.withModel]). */
    val connection: Connection? = null,

    /** The model the chip picked for the conversation, when it's another than its connection's own. */
    val picked: String? = null,

    /** What the chip and its menu call each AI connected, by id ([connectionNames]): computed, never stored. */
    val names: Map<String, String> = emptyMap(),

    /** What the person lets the assistant do. */
    val allowances: Allowances = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = false),
) {
    /** A turn runs in the conversation on show. */
    val working: Boolean get() = running != null
}

/** The AI the model chip picked before a conversation is begun, and its model, when it's another than the connection's own. */
private data class Pending(val connectionId: String, val model: String?)

/**
 * Moves map `id` to the trash while its text is still at `revision`, as the turn that made it left it: one that changed
 * since, even as it goes, stays ([MapRepository.delete]'s `unlessChangedFrom`). Null when it stays.
 */
private suspend fun MapRepository.trashAt(id: String, revision: Revision): TrashedMap? {
    val text = try {
        read(id)
    } catch (unreadable: IOException) {
        return null
    }

    return if (revisionOf(text) == revision) delete(id, unlessChangedFrom = text) else null
}

/** The assistant on map `mapId` (on Home when null), with the app's maps, session and files; `isPrivate` says whether the map is private now. */
fun assistantChat(container: AppContainer, mapId: String?, isPrivate: () -> Boolean = { false }): AssistantChat {
    // On Home, the maps an Undo sends to the trash are offered back where the person is, together, once it's done.
    val trashed = Collections.synchronizedList(mutableListOf<TrashedMap>())

    return AssistantChat(
        mapId,
        container.assistantSession,
        container.settings.settings,
        readMap = container.maps::read,
        changeMap = { id, text, base -> container.maps.change(id, text, base) },
        readVersion = container.maps::readVersion,
        exists = { id -> container.maps.summary(id) != null },
        trash = { id, revision -> container.maps.trashAt(id, revision)?.also { if (mapId == null) trashed += it } != null },
        afterUndo = {
            val all = synchronized(trashed) { trashed.toList().also { trashed.clear() } }
            all.forEach { container.deletedMaps.trySend(it) }
        },
        locks = container.privateMaps.lock.newlyLocked,
        mapIsPrivate = isPrivate,
        files = container.appTools.files,
        shownKey = container.assistant::shownKey,
        forgetStart = { id -> container.keptStarts.forget(id) },
    )
}

/**
 * A question to ask as a map's panel opens, with its files: New map's "Make
 * it with the assistant", on map `mapId`, which it made with only its
 * center, at revision `made`.
 */
class AssistantStart(val mapId: String, val text: String, val files: List<Added>, val made: Revision? = null)

/**
 * The assistant on map `mapId`, or on Home when it's null: the conversation
 * on show (its latest, or one picked from the menu, or a new one begun at
 * the first question, or one from Home or another map that goes on here),
 * what the field holds, the files added to it, and what each turn's Undo can
 * do. It lives with the map's screen, or Home's, through the screen turning
 * and the panel closing; the conversations and their turns live in
 * [session], in the app's scope, so a turn goes on when the panel closes,
 * or the map does.
 */
class AssistantChat(
    val mapId: String?,
    private val session: AssistantSession,
    settings: Flow<AppSettings>,

    /** Map `id`'s text, as its file has it: what Undo compares on a map other than this one. */
    private val readMap: suspend (String) -> String,

    /** Writes `text` over map `id`'s text while it's still `base`, a screen showing it catching up, Undo there bringing it back. */
    private val changeMap: suspend (id: String, text: String, base: String) -> WriteResult,

    /** Map `id`'s text as it was at version `time`, if it's still kept. */
    private val readVersion: suspend (id: String, time: Long) -> String?,

    /** Whether map `id` is here, out of the trash. */
    private val exists: (String) -> Boolean = { true },

    /** Sends map `id` to the trash, as a split's Undo does, while its text is still at `revision`: false when it couldn't go, or changed. */
    private val trash: suspend (id: String, revision: Revision) -> Boolean = { _, _ -> false },

    /** Once an Undo has done what it could: what it sent to the trash is offered back, together. */
    private val afterUndo: () -> Unit = {},

    /** Each time private maps lock. */
    locks: Flow<Unit> = emptyFlow(),

    /** Whether this map is private now. */
    private val mapIsPrivate: () -> Boolean = { false },

    /** Makes the files the person adds ready for the AI: the only way one reaches it. */
    private val files: AssistantFiles = AssistantFiles(AndroidPicturesForTheAi()),

    /** A connection's key as it may be shown (`…a1b2`), read from beside its file: what tells two of the same maker apart. */
    private val shownKey: (Connection) -> String? = { null },

    /** Lets New map's question kept for map `id` go, once it's asked and kept with its conversation ([KeptStarts.forget]). */
    private val forgetStart: suspend (String) -> Unit = {},
) : ViewModel() {
    /** What the person is typing. */
    val field = TextFieldState()

    /** The files added to what's about to be asked, made ready for the AI the conversation goes on with. */
    val attachments = AssistantAttachments(viewModelScope, files) { view.value.connection }

    /** The files added to what's about to be asked. */
    val added: SnapshotStateList<Added> get() = attachments.added

    /** Files Orbit can't clean, each waiting for the person's yes before it's added, the first asked first. */
    val askFirst: SnapshotStateList<Added> get() = attachments.askFirst

    /** Files being read as they're added. */
    val adding: Int get() = attachments.adding

    /**
     * Files are still being read and made ready, or one waits for the
     * person's yes: the question waits for them, so it never goes without a
     * file the field shows coming, nor leaves one behind for the next.
     */
    val preparing: Boolean get() = attachments.adding > 0 || attachments.askFirst.isNotEmpty()

    /** The conversation on show, by id; null until one is begun. */
    private val chosen = MutableStateFlow<String?>(null)

    /** A question to ask as the panel opens, on a map just made for it ([start]). */
    val starting = MutableStateFlow<AssistantStart?>(null)

    /** The field holds New map's question, offered again ([offer]): it goes saying the map was just made for it. */
    private var offered = false

    /** The map's revision as New map made it, for the question offered again ([offer]). */
    private var offeredMade: Revision? = null

    /** The AI picked with the model chip before the conversation is begun, and its model, when it's another than the connection's own. */
    private val pending = MutableStateFlow<Pending?>(null)

    private val loaded = MutableStateFlow(false)

    /** Whether the conversation on show was private when last seen: as private maps lock, the engine drops it, and the draft about it goes too. */
    private var shownPrivate = false

    /**
     * The draft was begun beside a private conversation, which New or
     * Delete took off the screen: it's as private as that conversation
     * until it's sent or emptied, so Recents gets no picture of it, and it
     * goes as private maps lock.
     */
    private var privateDraft by mutableStateOf(false)

    /** The draft is private: beside a private conversation, or begun beside one ([privateDraft]). */
    val draftPrivate: Boolean get() = privateDraft

    /**
     * New map's question for this map is kept on the device until it's
     * asked ([KeptStarts]): it's let go once a question asked here is kept
     * with its conversation, whether the question went as the panel opened
     * or the field offered it again.
     */
    @Volatile
    private var startKept = false

    /** New map's question was asked or offered here already: it isn't offered again while this panel lives. */
    private var startHandled = false

    private val filesTakenOff = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /**
     * Each file taken off the question, by its name, as the conversation
     * went on with an AI that doesn't take it (the model chip, a conversation
     * opened from the menu): the field says so.
     */
    val takenOff: Flow<String> = filesTakenOff.asSharedFlow()

    private val draftsGone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Each time private maps lock and the draft goes with them, as it's
     * about one: the microphone stops at once, and nothing said after it
     * joins the field ([AssistantVoice.close]).
     */
    val draftGone: Flow<Unit> = draftsGone.asSharedFlow()

    /** What the chip calls each AI connected, read off the main thread, as the keys' ends are read from files. */
    private val names: Flow<Map<String, String>> = settings
        .map { it.assistantConnections }
        .distinctUntilChanged()
        .map { connections -> withContext(Dispatchers.IO) { connectionNames(connections, shownKey) } }

    val view: StateFlow<AssistantView> = combine(session.state, chosen, pending, settings, loaded) { state, id, pending, settings, loaded ->
        val conversation = id?.let { state.conversations[it] }
        val chosenAi = if (conversation != null) conversation.connectionId else pending?.connectionId
        val connections = settings.assistantConnections
        val connection = connections.firstOrNull { it.id == chosenAi } ?: settings.assistant
        // Before the conversation is begun, the model picked is the one it will begin with.
        val picked = (if (conversation != null) conversation.model else pending?.model?.let { PickedModel(pending.connectionId, it) })
            ?.takeIf { it.connectionId == connection?.id && it.model != connection.model }

        if (conversation != null || id == null) {
            shownPrivate = conversation?.private == true
        }

        AssistantView(
            loaded = loaded,
            mapWorking = state.workingOn(mapId).isNotEmpty(),
            conversation = conversation,
            running = id?.let { state.running[it] },
            unsent = id?.let { state.unsent[it] },
            earlier = state.list(mapId),
            connections = connections,
            connection = connection?.let { ai -> picked?.let { ai.copy(model = it.model) } ?: ai },
            picked = picked?.model,
            allowances = settings.assistantAllows,
        )
    }.combine(names.onStart { emit(emptyMap()) }) { view, names -> view.copy(names = names) }.stateIn(viewModelScope, SharingStarted.Eagerly, AssistantView())

    /** A question waits in a turn that works on this map (from here, Home or another map): the sparkle shows it while the panel is closed. */
    val asking: StateFlow<Boolean> = session.state
        .map { state -> state.runningOn(mapId).any { state.running[it]?.question != null } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** A turn works on this map, from here, Home or another map: runs on it, or changes it from there. */
    val working: StateFlow<Boolean> = session.state
        .map { state -> state.workingOn(mapId).isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch {
            session.load(mapId)
            val state = session.state.value
            // A turn still running here is the one to show; else the latest conversation goes on.
            val latest = state.runningOn(mapId).firstOrNull() ?: state.list(mapId).firstOrNull()?.id

            // Read whole before the panel says it's loaded, so it never shows the greeting first.
            if (latest != null && session.open(mapId, latest) != null) {
                shows(latest)
            }

            loaded.value = true
        }

        // A question sent back unsent gives its words and files back to the field, to send again once it can go.
        viewModelScope.launch {
            combine(session.state, chosen) { state, id -> id?.let { state.unsent[it] } }.distinctUntilChangedBy { it?.asked }.collect { unsent ->
                if (unsent != null && field.text.isEmpty() && added.isEmpty()) {
                    // The files first, made ready again from the person's own (a PDF they said yes to stays so): with the words back, the
                    // question is whole. Private maps locking meanwhile let it go with the draft, and none of it comes back.
                    val again = attachments.again(unsent.asked.originals) ?: return@collect

                    added += again
                    field.setTextAndPlaceCursorAtEnd(unsent.asked.text)
                }
            }
        }

        // One turn at a time on a map, so no two turns' Undos cross: while one runs here, it's the one on show.
        viewModelScope.launch {
            combine(session.state, chosen) { state, id -> state.runningOn(mapId).firstOrNull()?.takeIf { it != id } }.collect { running ->
                running?.let(::shows)
            }
        }

        // As private maps lock, a draft about one goes with its conversation: on a private map, in one that read one, or begun beside
        // one New or Delete took off the screen. Files still being made ready go too, and what's being said into the field stops
        // ([draftGone]).
        viewModelScope.launch {
            locks.collect {
                if (mapIsPrivate() || shownPrivate || privateDraft) {
                    field.clearText()
                    attachments.clear()
                    privateDraft = false
                    draftsGone.tryEmit(Unit)
                }
            }
        }

        // A draft emptied is no longer one about a private conversation: what's typed next is a draft of its own. New map's question
        // offered again and emptied from the field, the person let go of: it isn't offered again.
        viewModelScope.launch {
            snapshotFlow { hasDraft }.filter { !it }.collect {
                privateDraft = false

                val map = mapId?.takeIf { offered && startKept }
                offered = false

                if (map != null) {
                    startKept = false
                    forgetStart(map)
                }
            }
        }

        // The question goes with the files the AI it goes to takes: those it doesn't come off, saying so, whatever changed the AI.
        viewModelScope.launch {
            view.map { it.connection }.distinctUntilChanged().filterNotNull().collect { connection ->
                attachments.recheck(connection).forEach { filesTakenOff.tryEmit(it.name) }
            }
        }
    }

    override fun onCleared() {
        session.left(this)
    }

    /** The field holds something: words, files, or files on their way. */
    private val hasDraft: Boolean get() = this.field.text.isNotEmpty() || attachments.added.isNotEmpty() || preparing

    /**
     * Shows conversation `id` (none for null, as New does): a draft written
     * beside a private conversation on show stays as private as it was. The
     * session holds in memory only the conversations a screen shows, or a
     * turn runs in: it's told at once, so none is let go between.
     */
    private fun shows(id: String?) {
        val shown = chosen.value

        if (shown != id && shown != null && session.state.value.conversations[shown]?.private == true && hasDraft) {
            privateDraft = true
        }

        session.showing(this, id)
        chosen.value = id
    }

    /** What's to follow the question being kept: New map's question kept for this map lets go, once one was asked or offered here. */
    private fun onKept(): (suspend () -> Unit)? {
        val map = mapId?.takeIf { startKept } ?: return null

        return {
            startKept = false
            forgetStart(map)
        }
    }

    /**
     * Asks `suggestion`, or what the field holds, with the files added, where
     * `where` says: false when nothing could be sent, as while a turn runs
     * on this map. A suggestion leaves what's typed in the field.
     */
    fun send(where: Where, suggestion: String? = null): Boolean {
        val text = suggestion ?: field.text.toString()
        val state = session.state.value

        // A file still being made ready, or waiting for a yes, goes with the question or isn't added: the question waits for it.
        if (text.isBlank() || preparing || state.workingOn(mapId).isNotEmpty()) {
            return false
        }

        val id = chosen.value?.takeIf { it in state.conversations } ?: session.begin(mapId, pending.value?.connectionId, pending.value?.model).also(::shows)
        val files = added.toList()

        // The field and its files empty before the question goes: one given back unsent finds them so, whichever thread it comes back on.
        if (suggestion == null) {
            field.clearText()
        }

        added.clear()

        // A suggestion asked beside New map's question leaves it in the field, still kept.
        val kept = if (suggestion == null) onKept() else null

        if (!session.send(id, text, files.map { it.file }, if (offered && suggestion == null) where.copy(newMap = true, made = offeredMade) else where, kept)) {
            // Not sent at all: the question stays as it was.
            if (suggestion == null) {
                field.setTextAndPlaceCursorAtEnd(text)
            }

            added += files
            return false
        }

        offered = offered && suggestion != null

        // What was written beside a private conversation went, in the conversation it was sent in.
        if (suggestion == null) {
            privateDraft = false
        }

        return true
    }

    fun stop() {
        chosen.value?.let(session::stop)
    }

    /**
     * Where step `step`'s change shows on its own map, another than this one,
     * for a tap on it to open that map there ([placeAround]): around the idea
     * its ideas are under now. Null to open at the step's own idea, as for
     * any other change, or a map that can't be read.
     */
    suspend fun placeAround(step: Step): IdeaPlace? {
        val mapId = step.mapId?.takeIf { opensAround(step) } ?: return null

        return try {
            val text = readMap(mapId)
            withContext(Dispatchers.Default) { placeAround(step, MapText.places(text)) }
        } catch (unreadable: IOException) {
            null
        }
    }

    /** The person's answer to the question waiting. */
    fun answer(yes: Boolean) {
        chosen.value?.let { session.answer(it, yes) }
    }

    /** Goes on with the last turn where it failed. */
    fun retry() {
        chosen.value?.let(session::retry)
    }

    /**
     * The conversation goes on with `connection` and its `model` (its own
     * when null), from its next question: another model of the same AI goes
     * on with what was said, as text where its reasoning can't go to it.
     */
    fun choose(connection: Connection, model: String? = null) {
        val id = chosen.value
        val other = model?.takeIf { it != connection.model }

        if (id == null) {
            pending.value = Pending(connection.id, other)
        } else {
            viewModelScope.launch { session.choose(id, connection.id, other) }
        }
    }

    /** A new conversation, begun at its first question: the field and its files stay, as private as they were. */
    fun startOver() {
        shows(null)
    }

    /**
     * Puts New map's question for this map back in the field, when it never
     * was asked (Orbit stopped first): sent, it says the map was made for it,
     * which New map made at revision `made`: false when it wasn't put there,
     * the field holding something else, or the question offered here already.
     */
    fun offer(text: String, made: Revision? = null): Boolean {
        // Once here, as the screen turns: the person may have changed it, or asked it as the panel opened.
        if (startHandled) {
            return false
        }

        startHandled = true

        if (field.text.isNotEmpty()) {
            return false
        }

        field.setTextAndPlaceCursorAtEnd(text)
        offered = true
        offeredMade = made
        startKept = true
        return true
    }

    /**
     * Shows conversation `id`, which goes on here, once this map's own have
     * been read: one from Home or another map whose turn opened this map, or
     * one this map's own panel had.
     */
    fun show(id: String) {
        viewModelScope.launch {
            loaded.first { it }

            // One that ended where no screen showed it left memory: it's read again.
            if (session.reopen(id) != null) {
                shows(id)
            }
        }
    }

    /**
     * Asks `start`'s question with its files in a new conversation, where
     * `where` says (the map just made for it): false when it couldn't be
     * sent, as when a turn runs here already.
     */
    fun start(where: Where, start: AssistantStart): Boolean {
        val state = session.state.value
        starting.value = null
        startHandled = true
        startKept = true

        // Not asked, as while a turn runs here, it's offered in the field with its files, and stays kept until it's asked.
        if (start.text.isBlank() || state.workingOn(mapId).isNotEmpty()) {
            offerBack(start)
            return false
        }

        val id = session.begin(mapId, pending.value?.connectionId, pending.value?.model)
        shows(id)

        if (!session.send(id, start.text, start.files.map { it.file }, where.copy(made = start.made), onKept())) {
            offerBack(start)
            return false
        }

        return true
    }

    /** New map's question `start`, which couldn't be asked, in the field with its files, to send once it can go. */
    private fun offerBack(start: AssistantStart) {
        // Put in the field, it's let go once asked there; one that couldn't be stays kept, to be offered when the map opens again.
        startKept = field.text.isEmpty() && start.text.isNotBlank()

        if (startKept) {
            field.setTextAndPlaceCursorAtEnd(start.text)
            offered = true
            offeredMade = start.made
        }

        added += start.files.filter { it !in added }
    }

    /** Shows conversation `id`, read whole if it isn't yet. */
    fun open(id: String) {
        viewModelScope.launch {
            if (session.open(mapId, id) != null) {
                shows(id)
            }
        }
    }

    /** Deletes the conversation on show; the next question begins another, and the field stays, as private as it was. */
    fun deleteShown() {
        val id = chosen.value ?: return
        shows(null)
        viewModelScope.launch { session.delete(id) }
    }

    fun remove(file: Added) {
        attachments.remove(file)
    }

    /** Reads the files at `uris` and adds each as it goes to the AI; `onNotAdded` hears of each that couldn't be, and why. */
    fun add(uris: List<Uri>, resolver: ContentResolver, onNotAdded: (String, NotAdded) -> Unit) {
        attachments.add(uris, resolver, onNotAdded)
    }

    /** Adds file `name`, of `type`, as it goes to the AI ([AssistantAttachments.add]). */
    suspend fun add(name: String, type: String?, bytes: ByteArray, onNotAdded: (String, NotAdded) -> Unit) {
        attachments.add(name, type, bytes, onNotAdded)
    }

    /** The person's answer about `file`, which Orbit can't clean: it's added only on yes. */
    fun addUncleaned(file: Added, yes: Boolean) {
        attachments.addUncleaned(file, yes)
    }

    /**
     * What turn `turn`'s Undo can do now. It's offered while every map the
     * turn changed is still at its last change, and nothing else changed it
     * between the turn's changes (as the turn recorded them, so it holds
     * after the map is left, or Orbit closes): it never takes back the
     * person's own edits. A turn taken back says so. `screen` is this map as
     * its screen has it; any other is read from its file. A map the turn made
     * goes to the trash with the rest while it's as the turn left it; one
     * that changed since stays, and doesn't keep the rest from going back.
     */
    suspend fun undoOf(turn: Turn, screen: AssistantMapView?): UndoOffer {
        // A turn that only added ideas, then removed them, left nothing to take back.
        if (turn.changes.isEmpty() || turn.end == null || turn.leftNothing) {
            return UndoOffer(TurnUndo.None)
        }

        val (new, changed) = turn.changes.partition { it.made }
        // A map made for the turn, as New map makes one, has its version from before the turn too.
        val history = changed.firstOrNull { it.mapId == mapId && it.version != null }?.mapId ?: (changed + new).firstOrNull { it.version != null }?.mapId

        if (turn.takenBack) {
            return UndoOffer(TurnUndo.Undone, history)
        }

        if (changed.any { it.version == null }) {
            return UndoOffer(TurnUndo.NoVersion, history)
        }

        val now = changed.map { change -> revisionNow(change.mapId, screen) }
        val back = changed.isNotEmpty() || new.any { trashable(it, screen) }
        val offered = back && changed.all { it.unbroken == true } && changed.zip(now).all { (change, revision) -> revision == change.after }
        return UndoOffer(if (offered) TurnUndo.Offered else TurnUndo.ChangedSince, history)
    }

    /** Whether map `change.mapId`, which the turn made, goes to the trash with its Undo: here, with nothing else ever changing it after the turn did. */
    private suspend fun trashable(change: TurnChange, screen: AssistantMapView?): Boolean =
        exists(change.mapId) && change.unbroken == true && revisionNow(change.mapId, screen) == change.after

    /** Map `id`'s revision now: this map's as its screen has it, any other's as its file has it; null when it can't be read. */
    private suspend fun revisionNow(id: String, screen: AssistantMapView?): Revision? = if (id == mapId) {
        screen?.revision
    } else {
        try {
            revisionOf(readMap(id))
        } catch (unreadable: IOException) {
            null
        }
    }

    /**
     * Takes back turn `turn` of conversation `conversationId`, as one step:
     * this map's changes through its screen (`onScreen`), which keeps the map
     * as it is in its history first and offers Undo; any other map's from
     * the version kept before the turn, while its text is still the turn's;
     * and a map the turn made goes to the trash while it's as the turn left
     * it, as it is when it goes, not only as the Undo began: this map through
     * `trashHere` (its screen closes, as a map deleted on it does), after
     * every other map went back. What stayed, and why, is in what comes
     * back; only a turn taken back whole is kept so.
     */
    suspend fun undo(
        conversationId: String,
        turn: Turn,
        screen: AssistantMapView?,
        trashHere: (suspend (Revision) -> Boolean)? = null,
        onScreen: suspend (TurnChange) -> Boolean,
    ): UndoneTurn {
        if (undoOf(turn, screen).state != TurnUndo.Offered) {
            return UndoneTurn(all = false, notBack = turn.changes.map { it.mapId }.distinct())
        }

        val notBack = mutableListOf<String>()
        val stays = mutableListOf<String>()
        val notTrashed = mutableListOf<String>()
        var trashingHere: TurnChange? = null

        for (change in turn.changes) {
            if (change.made) {
                when {
                    !exists(change.mapId) -> Unit
                    // This map as its screen has it, any other as its file does.
                    !trashable(change, screen) -> stays += change.mapId
                    // The map on screen goes last, as its screen closes with it.
                    change.mapId == mapId -> trashingHere = change
                    // Changed as it went, it stays.
                    !trash(change.mapId, change.after) -> stays(change.mapId, change.after, notTrashed, stays)
                }

                continue
            }

            val version = change.version

            val undone = when {
                version == null -> false
                change.mapId == mapId -> onScreen(change)
                else -> undoElsewhere(change, version)
            }

            if (!undone) {
                notBack += change.mapId
            }
        }

        // Changed while the other maps went back, as the person typed on it, it stays.
        trashingHere?.let { here ->
            if (!(trashHere ?: { revision -> trash(here.mapId, revision) })(here.after)) {
                stays(here.mapId, here.after, notTrashed, stays)
            }
        }

        afterUndo()

        // Taken back only when every map is as it was before the turn: one that stays keeps its Undo's footer pointing to it.
        val all = notBack.isEmpty() && stays.isEmpty() && notTrashed.isEmpty()

        if (all) {
            session.tookBack(conversationId, turn.id)
        }

        return UndoneTurn(all, stays, notTrashed, notBack)
    }

    /**
     * Map `id`, which the turn made at `after`, didn't go to the trash: it
     * `stays` when its file changed since, else it's `notTrashed`, as one
     * the storage wouldn't move.
     */
    private suspend fun stays(id: String, after: Revision, notTrashed: MutableList<String>, stays: MutableList<String>) {
        val now = try {
            revisionOf(readMap(id))
        } catch (unreadable: IOException) {
            null
        }

        if (now != null && now != after) {
            stays += id
        } else {
            notTrashed += id
        }
    }

    /** Puts map `change.mapId` back as `version` had it, while its text is still the turn's last change. */
    private suspend fun undoElsewhere(change: TurnChange, version: String): Boolean {
        val time = version.removeSuffix(".md").toLongOrNull() ?: return false

        return try {
            val current = readMap(change.mapId)
            val before = readVersion(change.mapId, time)

            before != null && revisionOf(current) == change.after && changeMap(change.mapId, before, current) == WriteResult.Written
        } catch (unreadable: IOException) {
            false
        }
    }
}
