package com.hyuchia.orbit.settings

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyuchia.orbit.assistant.Addresses
import com.hyuchia.orbit.assistant.AssistantConnections
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.AssistantFailure
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.Maker
import com.hyuchia.orbit.assistant.ModelChoice
import com.hyuchia.orbit.assistant.Secret
import com.hyuchia.orbit.assistant.assistant
import com.hyuchia.orbit.assistant.keyInModel
import com.hyuchia.orbit.assistant.keyInName
import com.hyuchia.orbit.assistant.modelName
import com.hyuchia.orbit.assistant.refreshedListing
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What an OpenAI-compatible server connected without a key is sent: it
 * takes none, and ignores the header, but every connection has a key.
 */
internal const val NO_KEY = "no-key"

/** How many characters arriving in the key's field at once count as a paste, from Paste or the keyboard's clipboard. */
private const val PASTED = 8

/** The clipboard, for the key field's Paste, and for clearing a key off it once it's checked. */
internal interface KeyClipboard {
    /** What the clipboard holds as text, or null. */
    fun text(): String?

    /** Clears the clipboard if it still holds `key`, as it was pasted or with spaces around it; whether it did. */
    fun clearIfHolds(key: Secret): Boolean
}

/** Android's clipboard. Keyboards keep clipboard histories of their own, which no app can reach. */
internal class AndroidKeyClipboard(private val context: Context) : KeyClipboard {
    private val manager: ClipboardManager? get() = context.getSystemService(ClipboardManager::class.java)

    override fun text(): String? = manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

    override fun clearIfHolds(key: Secret): Boolean {
        if (text()?.let(Secret::of) != key) {
            return false
        }

        manager?.clearPrimaryClip()
        return true
    }
}

/** The assistant's conversations, as Settings deletes them all. */
internal interface AssistantConversations {
    /** Whether any conversation is kept on this phone. */
    suspend fun any(): Boolean

    suspend fun deleteAll()
}

/** An AI connected, as Settings → Assistant lists it: its key only as it may be shown (`sk-…a1b2`), never the key. */
internal data class ConnectedAi(val connection: Connection, val hasKey: Boolean, val shownKey: String?, val isDefault: Boolean)

/** What Settings → Assistant says once something is done, in a snackbar. */
internal sealed interface AssistantSaid {
    data class Connected(val name: String) : AssistantSaid

    data class Disconnected(val name: String) : AssistantSaid

    data object ConversationsDeleted : AssistantSaid
}

/**
 * What's typed to connect an AI, or to give a connection its key again: the
 * key, and for some makers where they answer and the workspace. The key's
 * field is a plain [TextFieldState], never saved state: rotating the phone
 * keeps it, as this model does, but leaving the screen or Android closing
 * Orbit loses a half-typed key, and that's fine. Nothing here says the key
 * when printed.
 */
internal class KeyEntry(val maker: Maker, address: String = "", workspace: String = "") {
    val key = TextFieldState()

    /** An OpenAI-compatible server's address, as typed. */
    val typedAddress = TextFieldState(if (maker.customAddress) address else "")

    /**
     * Where a maker with several addresses answers (a region's), the usual
     * one unless the connection has another; in a debug build, the fake on
     * the computer a connection's device checks talk to stays its own
     * ([Addresses.fake]), so its key is never checked with the maker itself.
     */
    var region by mutableStateOf(maker.baseUrls.firstOrNull { it == address } ?: address.takeIf { Addresses.fake(it) } ?: maker.baseUrls.firstOrNull())

    /** An Anthropic workspace's id, for a key that spans several. */
    val workspace = TextFieldState(workspace)

    /** Whether the workspace's field shows: once asked for, or when the connection has one. */
    var workspaceShown by mutableStateOf(workspace.isNotEmpty())

    /** A key landed in the workspace's field, and was cleared from it. */
    var workspaceHadAKey by mutableStateOf(false)

    /** The key came from the clipboard: once it's checked, the clipboard is cleared if it still holds it. */
    var pasted by mutableStateOf(false)

    var checking by mutableStateOf(false)

    /** Why the key's check failed. */
    var problem by mutableStateOf<AssistantError?>(null)

    /** What's in the key's field can't be a key: spaces or line breaks inside, say. */
    var malformed by mutableStateOf(false)

    /** The address to check and keep: the region's, or the typed one, `https://` when no scheme was typed. */
    val address: String
        get() {
            if (!maker.customAddress) {
                return region.orEmpty()
            }

            val typed = typedAddress.text.toString().trim()
            return if (typed.isEmpty() || "://" in typed) typed else "https://$typed"
        }

    /** Whether the check can start: a key, or an address for a server that may take none. */
    val ready: Boolean
        get() = if (maker.customAddress) typedAddress.text.isNotBlank() else key.text.isNotBlank()

    /** Empties the key's field and its undo history, which holds what was typed. */
    @OptIn(ExperimentalFoundationApi::class)
    fun forget() {
        key.clearText()
        key.undoState.clearHistory()
    }

    /** Empties the workspace's field and its undo history, for a key that landed there. */
    @OptIn(ExperimentalFoundationApi::class)
    fun forgetWorkspace() {
        workspace.clearText()
        workspace.undoState.clearHistory()
        workspaceHadAKey = true
    }

    override fun toString(): String = "KeyEntry(${maker.id})"
}

/**
 * The models a key can use, after its check, with the one chosen; none
 * listed when the server lists none, and one is typed. `keyWorks` when the
 * server answered with its list: an empty one too, which proves the key as
 * well, and leaves the model to be typed.
 */
internal data class ModelOffer(val models: List<ModelChoice>, val chosen: String?, val listed: Boolean, val clipboardCleared: Boolean, val keyWorks: Boolean = listed)

/** Connecting an AI, in the connect sheet: a maker, then its key, then a model. */
internal class ConnectFlow {
    /** The key being typed; none while a maker is picked. */
    var entry by mutableStateOf<KeyEntry?>(null)

    /** The models offered, once the key's check went well. */
    var offer by mutableStateOf<ModelOffer?>(null)

    /** A model's id, typed when the server lists none. */
    val typedModel = TextFieldState()

    /** A key landed in the model's field, and was cleared from it. */
    var modelHadAKey by mutableStateOf(false)

    var connecting by mutableStateOf(false)

    var problem by mutableStateOf<AssistantError?>(null)
}

/** The steps of a connection's sheet. */
internal enum class ConnectionStep { Main, Model, Rename, Key }

/** A connection's sheet: its model, its name, its key, or disconnecting it. */
internal class ConnectionFlow(val id: String) {
    var step by mutableStateOf(ConnectionStep.Main)

    /** The models its key can use, once read. */
    var models by mutableStateOf<List<ModelChoice>?>(null)

    var modelsLoading by mutableStateOf(false)

    var modelsProblem by mutableStateOf<AssistantError?>(null)

    /** Its name, as typed. */
    val name = TextFieldState()

    /** Its model's id, typed for a server that lists no models. */
    val typedModel = TextFieldState()

    /** A key landed in the model's field, and was cleared from it. */
    var modelHadAKey by mutableStateOf(false)

    /** A key landed in the name's field, and was cleared from it: Save keeps nothing until it's typed in again. */
    var nameHadAKey by mutableStateOf(false)

    /** Its key, as typed to replace it or add it again. */
    var entry by mutableStateOf<KeyEntry?>(null)

    /** Why a change didn't take. */
    var problem by mutableStateOf<AssistantError?>(null)

    /** Its key is being added, for a connection this device had no key for, rather than replaced. */
    var adding by mutableStateOf(false)

    /** Its key was replaced, or added: whether the clipboard was cleared too. */
    var replaced by mutableStateOf<Boolean?>(null)

    /** Asking whether to disconnect it. */
    var disconnecting by mutableStateOf(false)
}

/**
 * Settings → Assistant: the AIs connected, connecting another, a
 * connection's model, name and key, what the assistant may do, and its
 * conversations. A key lives only in the key's field while it's typed, and
 * then only as long as its check or its saving takes: never in saved state,
 * nor in anything this model shows once it's kept ([ConnectedAi] has only
 * its shown form). After a pasted key is checked, the clipboard is cleared
 * if it still holds it.
 */
internal class AssistantModel(
    private val connections: AssistantConnections,
    private val settings: SettingsRepository,
    private val conversations: AssistantConversations,
    private val clipboard: KeyClipboard,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    /** The settings as they are now: the four switches of what it may do. */
    var current by mutableStateOf(AppSettings())
        private set

    var connected by mutableStateOf<List<ConnectedAi>>(emptyList())
        private set

    /** Whether the connections were read once, so the screen doesn't flash empty. */
    var loaded by mutableStateOf(false)
        private set

    var hasConversations by mutableStateOf(false)
        private set

    /** The connect sheet, while it's open. */
    var connect by mutableStateOf<ConnectFlow?>(null)
        private set

    /** A connection's sheet, while it's open. */
    var opened by mutableStateOf<ConnectionFlow?>(null)
        private set

    private val saying = Channel<AssistantSaid>(Channel.BUFFERED)

    val said: Flow<AssistantSaid> = saying.receiveAsFlow()

    /** Ticks when a key is kept or replaced: the connections' settings don't change, but what they show does. */
    private val keysChanged = MutableStateFlow(0)

    /** The check or change under way, which closing its sheet stops. */
    private var job: Job? = null

    init {
        viewModelScope.launch {
            combine(settings.settings, keysChanged) { read, _ -> read }.collect { read ->
                val default = read.assistant?.id
                current = read

                connected = withContext(io) {
                    read.assistantConnections.map { connection ->
                        // A change of address a process death cut short finishes first, so the key shown is the one there is.
                        connections.settle(connection)
                        val hasKey = connections.hasKey(connection)
                        ConnectedAi(connection, hasKey, if (hasKey) connections.shownKey(connection) else null, connection.id == default)
                    }
                }

                loaded = true
            }
        }

        viewModelScope.launch { hasConversations = withContext(io) { conversations.any() } }
    }

    fun startConnecting() {
        connect = ConnectFlow()
    }

    fun pick(maker: Maker) {
        connect?.entry = KeyEntry(maker)
    }

    /** From the key back to the makers: what was typed goes. */
    fun backToMakers() {
        val flow = connect ?: return
        stop()
        flow.entry?.forget()
        flow.entry = null
        flow.offer = null
    }

    /** From the models back to the key, as it was typed. */
    fun backToKey() {
        val flow = connect ?: return
        stop()
        flow.offer = null
        flow.problem = null
    }

    fun dismissConnecting() {
        stop()
        connect?.entry?.forget()
        connect = null
    }

    /** Puts the clipboard's text in the key's field, without the spaces around it. */
    fun paste(entry: KeyEntry) {
        val text = clipboard.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        entry.key.setTextAndPlaceCursorAtEnd(text)
        entry.pasted = true
    }

    /** `changed` characters went into the key's field at once: many is a paste, over what was there or not. */
    fun typed(entry: KeyEntry, changed: Int) {
        entry.malformed = false
        entry.problem = null

        if (changed >= PASTED) {
            entry.pasted = true
        }
    }

    /** Checks the key typed by listing the models it can use: the models then, or what went wrong. */
    fun check() {
        val flow = connect ?: return
        val entry = flow.entry ?: return

        if (entry.checking || !entry.ready) {
            return
        }

        val key = keyOf(entry) ?: return
        entry.checking = true
        entry.problem = null

        job = viewModelScope.launch {
            try {
                val models = connections.check(entry.maker, entry.address, key, entry.workspace.text.toString())
                // A list with nothing in it, or nothing that can be kept: the key works, and the model is typed.
                flow.offer = offerOf(entry, models, listed = models.isNotEmpty(), cleared = clearClipboard(entry, key), keyWorks = true)
            } catch (failure: AssistantFailure) {
                if (failure.error == AssistantError.NoModelList) {
                    flow.offer = offerOf(entry, emptyList(), listed = false, cleared = clearClipboard(entry, key))
                } else {
                    failed(entry, failure.error)
                }
            } finally {
                entry.checking = false
                connections.dropped()
            }
        }
    }

    fun choose(model: String) {
        val flow = connect ?: return
        flow.offer = flow.offer?.copy(chosen = model)
    }

    /** Keeps the connection, with the model chosen or typed, and its key. */
    fun connect() {
        val flow = connect ?: return
        val entry = flow.entry ?: return
        val offer = flow.offer ?: return
        val model = (if (offer.listed) offer.chosen else flow.typedModel.text.toString()).orEmpty().trim()

        if (model.isEmpty() || flow.connecting) {
            return
        }

        // A key in the model's field never becomes a model's id, kept in the settings and shown whole.
        if (!offer.listed && keyInModel(model)) {
            forget(flow.typedModel)
            flow.modelHadAKey = true
            return
        }

        val key = keyOf(entry) ?: return
        flow.connecting = true
        flow.problem = null

        job = viewModelScope.launch {
            val connecting = coroutineContext.job

            try {
                // Keeping it, once begun, runs to its end: cancelled half-way, its key would stay sealed with no
                // connection naming it. Cancel, Back or a swipe meanwhile disconnects it again, which forgets the key.
                withContext(NonCancellable) {
                    val listed = offer.models.firstOrNull { it.id == model }?.takeIf { offer.listed }?.listed()
                    val connection = connections.add(entry.maker, model, entry.address, key, workspace = entry.workspace.text.toString(), listed = listed)

                    if (connecting.isCancelled) {
                        connections.remove(connection)
                        return@withContext
                    }

                    entry.forget()
                    connect = null
                    keysChanged.update { it + 1 }
                    saying.send(AssistantSaid.Connected(connectionName(connection)))
                }
            } catch (failure: AssistantFailure) {
                flow.problem = failure.error
            } finally {
                flow.connecting = false
            }
        }
    }

    fun open(connection: Connection) {
        stop()
        opened = ConnectionFlow(connection.id)
    }

    fun closeConnection() {
        stop()
        opened?.entry?.forget()
        opened = null
    }

    /** Back to the connection's sheet's first step, from choosing a model, renaming or a key. */
    fun backToConnection() {
        val flow = opened ?: return
        stop()
        flow.entry?.forget()
        flow.entry = null
        flow.problem = null
        flow.step = ConnectionStep.Main
    }

    /** The models its key can use: the maker's own straight away, then the ones its key lists. */
    fun showModels() {
        val flow = opened ?: return
        val connection = connectionOf(flow) ?: return
        val maker = connection.maker ?: return
        flow.step = ConnectionStep.Model

        if (flow.models != null || flow.modelsLoading) {
            return
        }

        if (!connections.hasKey(connection)) {
            flow.modelsProblem = AssistantError.KeyMissing
            return
        }

        flow.modelsLoading = true
        flow.modelsProblem = null

        job = viewModelScope.launch {
            try {
                val models = connections.use(connection) { key -> connections.check(maker, connection.baseUrl, key, connection.workspace) }

                // A list with nothing in it: its model is typed, as for a server that lists none.
                if (models.isEmpty()) {
                    flow.typedModel.setTextAndPlaceCursorAtEnd(connection.model)
                }

                flow.models = models
            } catch (failure: AssistantFailure) {
                flow.modelsProblem = failure.error

                // A server that lists none: its model is typed, starting from the one it has.
                if (failure.error == AssistantError.NoModelList) {
                    flow.typedModel.setTextAndPlaceCursorAtEnd(connection.model)
                }
            } finally {
                flow.modelsLoading = false
                connections.dropped()
            }
        }
    }

    /**
     * Changes its model, keeping what its maker listed of it, its name and
     * what it reads among them, when its key's list had it. The same model
     * again takes what the list says now, so an entry an earlier version kept
     * learns what the model reads, keeping what a newer version added there;
     * without a list, it keeps what the connection had of it.
     */
    fun chooseModel(model: String) {
        chooseModel(model, hadAKey = null)
    }

    private fun chooseModel(model: String, hadAKey: (() -> Unit)?) {
        val listed = opened?.models?.firstOrNull { it.id == model }?.listed()
        change(hadAKey) { connection -> connection.copy(model = model, listed = refreshedListing(connection.listed?.takeIf { it.id == model }, listed)) }
    }

    /** Keeps the model typed, for a server that lists none; never a key typed there, nor the connection's own key. */
    fun chooseTypedModel() {
        val flow = opened ?: return
        val typed = flow.typedModel.text.toString().trim()

        val hadAKey = {
            forget(flow.typedModel)
            flow.modelHadAKey = true
        }

        when {
            typed.isEmpty() -> Unit
            keyInModel(typed) -> hadAKey()
            else -> chooseModel(typed, hadAKey)
        }
    }

    fun makeDefault() {
        val connection = opened?.let(::connectionOf) ?: return
        changeSettings { it.copy(defaultConnection = connection.id) }
    }

    fun startRenaming() {
        val flow = opened ?: return
        val connection = connectionOf(flow) ?: return
        flow.name.setTextAndPlaceCursorAtEnd(connection.name)
        flow.nameHadAKey = false
        flow.step = ConnectionStep.Rename
    }

    /** Keeps the name typed; an empty one goes back to the model's. Never a key pasted there, which the settings, backed up, would keep. */
    fun rename() {
        val flow = opened ?: return
        val typed = flow.name.text.toString().trim()

        val hadAKey = {
            forget(flow.name)
            flow.nameHadAKey = true
        }

        when {
            flow.nameHadAKey -> Unit
            keyInName(typed) -> hadAKey()
            else -> change(hadAKey) { it.copy(name = typed) }
        }
    }

    /** Asks for its key again: to replace it, or for a connection without one on this phone. */
    fun startReplacingKey() {
        val flow = opened ?: return
        val connection = connectionOf(flow) ?: return
        val maker = connection.maker ?: return
        flow.entry = KeyEntry(maker, connection.baseUrl, connection.workspace)
        flow.adding = !connections.hasKey(connection)
        flow.replaced = null
        flow.step = ConnectionStep.Key
    }

    /**
     * Checks the key typed, then keeps it in place of the connection's. A
     * new address, or a new workspace, changes with it ([AssistantConnections.move]):
     * a key belongs to its address, so the old one stays until the new
     * address is kept, and then goes.
     */
    fun replaceKey() {
        val flow = opened ?: return
        val entry = flow.entry ?: return
        val connection = connectionOf(flow) ?: return

        if (entry.checking || !entry.ready) {
            return
        }

        val key = keyOf(entry) ?: return
        entry.checking = true
        entry.problem = null

        job = viewModelScope.launch {
            try {
                val workspace = entry.workspace.text.toString().trim()

                try {
                    connections.check(entry.maker, entry.address, key, workspace)
                } catch (failure: AssistantFailure) {
                    if (failure.error != AssistantError.NoModelList) {
                        throw failure
                    }
                } finally {
                    connections.dropped()
                }

                // Checked, it's kept whatever happens to the sheet meanwhile: the connection and its key change together, the key held
                // to the address it was checked at, and a change the settings couldn't keep changes nothing.
                withContext(NonCancellable) {
                    connections.move(connection, entry.address, workspace, key)
                    val cleared = clearClipboard(entry, key)
                    entry.forget()
                    flow.entry = null
                    flow.models = null
                    flow.replaced = cleared
                    flow.step = ConnectionStep.Main
                    keysChanged.update { it + 1 }
                }
            } catch (failure: AssistantFailure) {
                failed(entry, failure.error)
            } finally {
                entry.checking = false
            }
        }
    }

    fun askToDisconnect(asking: Boolean) {
        opened?.disconnecting = asking
    }

    /**
     * Disconnects it: its key is deleted from this phone, then the
     * connection goes. Once begun it runs to its end, whatever happens to
     * the sheet; settings that couldn't be written leave the sheet open,
     * saying so, for Disconnect to finish it.
     */
    fun disconnect() {
        val flow = opened ?: return
        val connection = connectionOf(flow) ?: return
        flow.disconnecting = false
        flow.problem = null

        viewModelScope.launch {
            val removed = withContext(NonCancellable) {
                try {
                    connections.remove(connection)
                    true
                } catch (failure: AssistantFailure) {
                    flow.problem = failure.error
                    keysChanged.update { it + 1 }
                    false
                }
            }

            if (removed) {
                closeConnection()
                saying.send(AssistantSaid.Disconnected(connectionName(connection)))
            }
        }
    }

    fun allowReadingOtherMaps(on: Boolean) = changeSettings { it.copy(assistantReadsOtherMaps = on) }

    fun allowChangingOtherMaps(on: Boolean) = changeSettings { it.copy(assistantChangesOtherMaps = on) }

    fun allowTheWeb(on: Boolean) = changeSettings { it.copy(assistantUsesWeb = on) }

    fun allowPrivateMaps(on: Boolean) = changeSettings { it.copy(assistantPrivateMaps = on) }

    fun deleteConversations() {
        viewModelScope.launch {
            conversations.deleteAll()
            hasConversations = false
            saying.send(AssistantSaid.ConversationsDeleted)
        }
    }

    override fun onCleared() {
        connect?.entry?.forget()
        opened?.entry?.forget()
    }

    /** Kept however soon Settings → Assistant closes after it. */
    private fun changeSettings(change: (AppSettings) -> AppSettings) {
        settings.choose(change = change)
    }

    /** Changes the open connection as the settings have it now, then goes back to its sheet's first step; what went wrong stays there. */
    /** Keeps `update` of the open connection; what was typed and refused as its key goes from its field, by `hadAKey`, when one is given. */
    private fun change(hadAKey: (() -> Unit)? = null, update: (Connection) -> Connection) {
        val flow = opened ?: return

        viewModelScope.launch {
            // Kept whatever happens to the sheet meanwhile, as a move and a disconnect are: a name saved, then Back at once, stays.
            withContext(NonCancellable) {
                val connection = settings.settings.first().assistantConnections.firstOrNull { it.id == flow.id } ?: return@withContext

                try {
                    connections.change(update(connection))
                    flow.problem = null
                    flow.step = ConnectionStep.Main
                } catch (failure: AssistantFailure) {
                    if (failure.error == AssistantError.LooksLikeAKey && hadAKey != null) {
                        hadAKey()
                    } else {
                        flow.problem = failure.error
                    }
                }
            }
        }
    }

    private fun connectionOf(flow: ConnectionFlow): Connection? = current.assistantConnections.firstOrNull { it.id == flow.id }

    /** The key typed as a [Secret]; none typed for an OpenAI-compatible server is [NO_KEY], and what can't be a key, nothing. */
    private fun keyOf(entry: KeyEntry): Secret? {
        val typed = entry.key.text.toString()

        if (typed.isBlank() && entry.maker.customAddress) {
            return Secret.of(NO_KEY)
        }

        return Secret.of(typed).also { entry.malformed = it == null }
    }

    /** The clipboard cleared, should it still hold the key pasted. */
    private fun clearClipboard(entry: KeyEntry, key: Secret): Boolean = entry.pasted && clipboard.clearIfHolds(key)

    private fun failed(entry: KeyEntry, error: AssistantError) {
        entry.problem = error

        // The engine took what's in the workspace's field for a key: it doesn't stay there.
        if (error == AssistantError.LooksLikeAKey) {
            entry.forgetWorkspace()
        }

        if (error is AssistantError.WorkspaceNeeded || error == AssistantError.NotAWorkspace || error == AssistantError.LooksLikeAKey) {
            entry.workspaceShown = true
        }
    }

    /** The models, with the maker's recommended one chosen when the key can use it, else the first. */
    private fun offerOf(entry: KeyEntry, models: List<ModelChoice>, listed: Boolean, cleared: Boolean, keyWorks: Boolean = listed): ModelOffer {
        val recommended = entry.maker.recommended.firstOrNull { model -> models.any { it.id == model.id } }?.id
        return ModelOffer(models, recommended ?: models.firstOrNull()?.id, listed, cleared, keyWorks)
    }

    private fun stop() {
        job?.cancel()
        job = null
    }
}

/** Empties a field a key landed in, and its undo history, which holds what was typed. */
@OptIn(ExperimentalFoundationApi::class)
internal fun forget(field: TextFieldState) {
    field.clearText()
    field.undoState.clearHistory()
}

/**
 * What a connection is called: the name the person gave it, else its
 * maker's product ("Kimi"), whatever model it's on now (the chip switches
 * them), else, for a server of the person's own, its model's. Computed,
 * never written: the settings keep the name as it was given, empty or not.
 */
internal fun connectionName(connection: Connection): String = connection.name.ifBlank { namedByOrbit(connection) }

/** What Orbit calls a connection the person didn't name: its maker's product, or a server of their own by its model. */
internal fun namedByOrbit(connection: Connection): String = connection.maker?.takeUnless { it.customAddress }?.product ?: connection.modelName()

/**
 * What the assistant's chip and its menu call each of `connections`, by
 * id: [connectionName], and, for two or more Orbit named after the same
 * maker, each key's end as Settings shows it (`shownKey`, "Kimi · …a1b2").
 */
internal fun connectionNames(connections: List<Connection>, shownKey: (Connection) -> String?): Map<String, String> {
    val alike = connections.filter { it.name.isBlank() }.groupBy { namedByOrbit(it) }.filterValues { it.size > 1 }.values.flatten().map { it.id }.toSet()

    return connections.associate { connection ->
        val name = connectionName(connection)
        connection.id to (shownKey(connection)?.takeIf { connection.id in alike }?.let { key -> "$name · $key" } ?: name)
    }
}
