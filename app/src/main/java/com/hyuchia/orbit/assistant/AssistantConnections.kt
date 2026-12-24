package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.data.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An Anthropic workspace's id, as its Console shows it. */
private val WORKSPACE = Regex("wrkspc_[A-Za-z0-9]{1,64}")

/** The beginnings of the makers' keys. */
private const val KEY_BEGINNINGS = "sk-|AIza|xai-|gsk_"

/** A maker's key's beginning followed by a key's characters, anywhere. */
private val KEY_PREFIX = Regex("""(?<![A-Za-z0-9])(?:$KEY_BEGINNINGS)[A-Za-z0-9_\-]{12,}""")

/** Text that starts as a maker's key does: a key being typed, from its first characters on. */
private val KEY_START = Regex("""^\s*(?:$KEY_BEGINNINGS)""")

/** A long run of a key's characters, unbroken by the `-`, `/` and `.` names have: Mistral's and Hugging Face's keys. */
private val KEY_RUN = Regex("""[A-Za-z0-9_]{24,}""")

/** A model's id as Hugging Face names one, its owner's name and its own: `xai-org/grok-2`, which starts as xAI's keys do. No maker's key has a `/`. */
private val OWNER_AND_MODEL = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,41}/[A-Za-z0-9][A-Za-z0-9._:-]{0,95}""")

/**
 * Whether what's in the workspace's field is a key, or the start of one,
 * rather than a workspace's id: refused as one ([AssistantError.LooksLikeAKey]),
 * and turned away by the field as it's typed. A workspace's id is never one.
 */
internal fun keyInWorkspace(text: CharSequence): Boolean {
    val trimmed = text.trim()
    return !WORKSPACE.matches(trimmed) && (KEY_START.containsMatchIn(trimmed) || KEY_PREFIX.containsMatchIn(trimmed) || KEY_RUN.containsMatchIn(trimmed))
}

/**
 * Whether a model's id, as typed, is a key or the start of one: a maker's
 * key's beginning, at its start or followed by a key's characters. Not long
 * runs, which a model's id may have (`Qwen3-235B-A22B-Instruct-2507` has
 * none, but a local server's file names can), nor an owner's and a model's
 * names that only start as a key does (`xai-org/grok-1`).
 */
internal fun keyInModel(text: CharSequence): Boolean {
    val trimmed = text.trim()
    val ownerAndModel = OWNER_AND_MODEL.matches(trimmed) && !KEY_RUN.containsMatchIn(trimmed)
    return KEY_START.containsMatchIn(trimmed) && !ownerAndModel || KEY_PREFIX.containsMatchIn(trimmed)
}

/**
 * Whether a connection's name, as the person gives it, is a key: a maker's
 * key's beginning, as for a model's id, or a long run of a key's characters
 * with letters and digits both, as Mistral's and Hugging Face's keys are.
 * Words, however long, with accents, spaces or emoji, are names.
 */
internal fun keyInName(text: CharSequence): Boolean = keyInModel(text) || KEY_RUN.findAll(text).any { run -> run.value.any(Char::isDigit) && run.value.any(Char::isLetter) }

/** Whether a model's id, or its name as a maker listed it, is a key: one shaped like a maker's, or `key` itself, when it's in hand. */
private fun keyInListing(text: String, key: Secret?): Boolean = keyInModel(text) || key?.heldIn(text) == true

/**
 * `models` without anything of a key, which the settings would keep and
 * back up: a model whose id is one isn't offered, and one whose name is
 * goes by its id.
 */
internal fun withoutKeys(models: List<ModelChoice>, key: Secret): List<ModelChoice> = models
    .filterNot { keyInListing(it.id, key) }
    .map { model -> if (keyInListing(model.name, key)) model.copy(name = model.id) else model }

/**
 * `connection` without what an earlier version let a key into, by its shape
 * or, with `key`, by holding it: a name that's one goes (Orbit's shows), a
 * listed model's name too, and a model's id that's one leaves it with none
 * chosen ([AssistantError.NoModel]); the same connection when there's none.
 */
internal fun withoutKeys(connection: Connection, key: Secret? = null): Connection {
    val name = connection.name.takeUnless { keyInName(it) || key?.heldIn(it) == true } ?: ""
    val model = connection.model.takeUnless { keyInListing(it, key) } ?: ""
    val listed = connection.listed?.takeUnless { keyInListing(it.id, key) || model.isEmpty() }?.let { listed -> if (keyInListing(listed.name, key)) listed.copy(name = "") else listed }
    val cleaned = connection.copy(name = name, model = model, listed = listed)
    return if (cleaned == connection) connection else cleaned
}

/**
 * `models` as "more models" lists them: `maker`'s recommended ones first, in
 * its order, then those whose maker says when each was made, newest first,
 * then the rest in the order the maker listed them.
 */
internal fun newestFirst(models: List<ModelChoice>, maker: Maker): List<ModelChoice> {
    val recommended = maker.recommended.map { it.id }

    return models.sortedWith(
        compareBy<ModelChoice> { recommended.indexOf(it.id).let { index -> if (index < 0) Int.MAX_VALUE else index } }.thenByDescending { it.created ?: Long.MIN_VALUE },
    )
}

/** The client for each API family, sharing one HTTP client. */
class MakerClients(private val http: MakerHttp = MakerHttp()) {
    private val anthropic = AnthropicClient(http)
    private val responses = ResponsesClient(http)
    private val chat = ChatCompletionsClient(http)
    private val gemini = GeminiClient(http)

    fun of(family: ApiFamily): MakerClient = when (family) {
        ApiFamily.AnthropicMessages -> anthropic
        ApiFamily.OpenAiResponses -> responses
        ApiFamily.ChatCompletions -> chat
        ApiFamily.GeminiGenerateContent -> gemini
    }

    /** Closes the makers' idle connections, which keep the last key sent in their header state, off the caller's thread ([MakerHttp.forgetConnections]). */
    fun forgetConnections(): Job = http.forgetConnections()

    /** The client for `connection`'s maker; fails with [AssistantError.NotTheApi] for a maker this version doesn't know. */
    fun of(connection: Connection): MakerClient = of(connection.maker?.family ?: throw AssistantFailure(AssistantError.NotTheApi))
}

/** The connection the assistant uses unless a conversation picks another: the default one, or else the first. */
val AppSettings.assistant: Connection?
    get() = assistantConnections.firstOrNull { it.id == defaultConnection } ?: assistantConnections.firstOrNull()

/** What the person lets the assistant do (Settings → Assistant), as a turn's tools take it. */
val AppSettings.assistantAllows: Allowances
    get() = Allowances(
        readOtherMaps = assistantReadsOtherMaps,
        changeOtherMaps = assistantReadsOtherMaps && assistantChangesOtherMaps,
        web = assistantUsesWeb,
        privateMaps = assistantPrivateMaps,
    )

/**
 * The AIs the person connected, for Settings and the assistant: the
 * connections are settings, their keys are [AssistantKeys]'. A key is
 * checked (by listing the models it can use) before it's kept, belongs to
 * the connection's address (changing it forgets the key, and the key is
 * held to it as it's sent), and comes out only for the turn that needs it
 * ([use]). One lock covers each change, the settings' and the keys' parts
 * together.
 */
class AssistantConnections(
    private val settings: SettingsRepository,
    private val keys: AssistantKeys,
    private val clients: MakerClients,
    private val localServers: Boolean = com.hyuchia.orbit.BuildConfig.DEBUG,
) : TurnMakers {
    private val changing = Mutex()

    val connections: Flow<List<Connection>> = settings.settings.map { it.assistantConnections }

    /**
     * The models `key` can use with `maker` at `baseUrl`, the maker's
     * recommended ones first, then the newest first where the maker says
     * when each was made (Anthropic's `created_at`, the `created` of OpenAI,
     * xAI and most Chat Completions servers), and the rest in the order the
     * maker lists them (Gemini's, DeepSeek's): a key's check, before it's
     * kept. `baseUrl` must be one of the maker's addresses, or an `https://`
     * one for an OpenAI-compatible server. Fails with an [AssistantFailure].
     */
    suspend fun check(maker: Maker, baseUrl: String, key: Secret, workspace: String = ""): List<ModelChoice> {
        val address = address(maker, baseUrl)
        val trial = Connection("check", maker.id, "", address, workspace = workspace(workspace))
        val models = clients.of(maker.family).models(trial, key.forAddress(address))
        return newestFirst(withoutKeys(models, key), maker)
    }

    /**
     * Keeps a new connection and its key, the key first, with what its
     * maker `listed` of the model chosen; the first connection is the
     * default. A settings write that didn't take leaves no key behind, and
     * a model, a name or a listing that is a key, or holds `key`, is refused
     * before anything is kept ([AssistantError.LooksLikeAKey]). Fails with
     * an [AssistantFailure].
     */
    suspend fun add(maker: Maker, model: String, baseUrl: String, key: Secret, name: String = "", workspace: String = "", listed: ListedModel? = null): Connection = changing.withLock {
        val connection = Connection.new(maker, model.trim(), address(maker, baseUrl), name.trim(), workspace(workspace), listed)
        refuseKeys(connection, key)
        keys.save(connection, key)

        if (!settings.update { it.copy(assistantConnections = it.assistantConnections + connection) }) {
            keys.forget(connection)
            throw AssistantFailure(AssistantError.CantKeepKey)
        }

        connection
    }

    /**
     * Changes a connection's model, name or workspace; one whose maker or
     * address changes forgets its key, which belonged to the old one, once
     * the settings keep the change. A model, a name or a listing typed that
     * is a key, or holds the connection's own, is refused
     * ([AssistantError.LooksLikeAKey]); one an earlier version kept goes
     * with the change, as [withoutKeys] takes it, and a change the settings
     * couldn't keep leaves everything as it was
     * ([AssistantError.CantSaveChange]).
     */
    suspend fun change(connection: Connection) {
        changing.withLock {
            val checked = checked(connection)
            val before = settings.settings.first().assistantConnections.firstOrNull { it.id == checked.id } ?: return
            val saved = if (checked.model != before.model || checked.name != before.name || checked.listed != before.listed) withoutKeysTyped(before, checked) else checked

            if (!settings.update { current -> current.copy(assistantConnections = current.assistantConnections.map { if (it.id == checked.id) saved else it }) }) {
                throw AssistantFailure(AssistantError.CantSaveChange)
            }

            if (before.baseUrl != checked.baseUrl || before.makerId != checked.makerId) {
                keys.forget(before)
            }
        }
    }

    /**
     * Moves `connection` to `baseUrl` and `workspace` with `key`, its key
     * there, as one change: the key is sealed for the new address first,
     * beside the old one, then the settings keep the address, and only then
     * does the new key take the old one's place. Until then the old key
     * stays as it was, held to the old address, and the new one to the new:
     * a key never goes where it wasn't checked. Fails, changing nothing,
     * with [AssistantError.CantSaveChange] when the settings couldn't keep
     * the address, and as [AssistantKeys.save]; the keys of a connection
     * whose new key couldn't take its place are both gone, its new address
     * kept ([AssistantError.KeyLostInMove]: "Add the key again").
     */
    suspend fun move(connection: Connection, baseUrl: String, workspace: String, key: Secret): Connection = changing.withLock {
        val before = settings.settings.first().assistantConnections.firstOrNull { it.id == connection.id } ?: throw AssistantFailure(AssistantError.NotConnected)
        val moved = checked(before.copy(baseUrl = baseUrl, workspace = workspace))
        keys.settle(before)

        if (moved.baseUrl == before.baseUrl && moved.workspace == before.workspace) {
            keys.save(before, key)
            return@withLock before
        }

        refuseKeys(moved, key)
        keys.stage(moved, key)
        val written = settings.update { current -> current.copy(assistantConnections = current.assistantConnections.map { if (it.id == moved.id) it.copy(baseUrl = moved.baseUrl, workspace = moved.workspace) else it }) }

        if (!written) {
            keys.discard(moved)
            throw AssistantFailure(AssistantError.CantSaveChange)
        }

        if (!keys.promote(moved, key)) {
            throw AssistantFailure(AssistantError.KeyLostInMove)
        }

        moved
    }

    /** Keeps `key` for `connection`, in place of the one it had or had lost. */
    suspend fun replaceKey(connection: Connection, key: Secret) {
        changing.withLock { keys.save(connection, key) }
    }

    /**
     * Disconnects: its key's file goes, and with the last one, the phone's
     * Keystore keys, the last decided by the files there; then the
     * connection leaves the settings. The key goes first, whatever comes
     * after: settings that couldn't be written leave the connection without
     * it ([AssistantError.CantDisconnect]), and trying again finishes.
     */
    suspend fun remove(connection: Connection) {
        changing.withLock {
            // Once more should the first deletion fail: a key file no connection names would keep its Keystore key alive.
            if (!keys.forget(connection)) {
                keys.forget(connection)
            }

            val written = settings.update { current ->
                current.copy(
                    assistantConnections = current.assistantConnections.filterNot { it.id == connection.id },
                    defaultConnection = current.defaultConnection.takeIf { it != connection.id },
                )
            }

            if (!written) {
                throw AssistantFailure(AssistantError.CantDisconnect)
            }
        }
    }

    /**
     * Takes out of the settings what an earlier version let a key into
     * ([withoutKeys]), for every connection: once as Orbit starts, written
     * only when there's something to take out. Settings that can't be
     * written now are cleaned the next time.
     */
    suspend fun scrub() {
        changing.withLock { settings.update { current -> current.copy(assistantConnections = current.assistantConnections.map { withoutKeys(it) }) } }
    }

    /**
     * Finishes for `connection` a change of address a process death cut
     * short ([AssistantKeys.settle]), before its key is shown or used: by
     * the connection as the settings keep it now, never a copy an earlier
     * read gave, whose address may have changed since.
     */
    suspend fun settle(connection: Connection) {
        changing.withLock {
            val current = settings.settings.first().assistantConnections.firstOrNull { it.id == connection.id } ?: return@withLock
            keys.settle(current)
        }
    }

    suspend fun setDefault(connection: Connection) {
        settings.update { it.copy(defaultConnection = connection.id) }
    }

    /** Whether `connection` has its key on this phone: "Add the key again" when it doesn't. */
    fun hasKey(connection: Connection): Boolean = keys.has(connection)

    /** The key as it may be shown (`sk-…a1b2`), without opening it. */
    fun shownKey(connection: Connection): String? = keys.shown(connection)

    /**
     * Runs `block` with `connection`'s key, held to its address, for a turn,
     * whose flow `block` collects: nothing keeps the key once it ends.
     * After an upgrade to Android 15, every key is first sealed again under
     * a Keystore key that opens only while the phone is unlocked. Fails as
     * [AssistantKeys.use].
     */
    suspend fun <T> use(connection: Connection, block: suspend (Secret) -> T): T = opened(connection) { key, _ -> block(key) }

    /** The connection `id` names while it's connected, or else the default one: a conversation's, for its turn. */
    override suspend fun connection(id: String?): Connection? {
        val current = settings.settings.first()
        return current.assistantConnections.firstOrNull { it.id == id } ?: current.assistant
    }

    /** As [use], for a turn: one whose model is none, or was a key and went, fails with [AssistantError.NoModel] before its key goes anywhere. */
    override suspend fun <T> withKey(connection: Connection, block: suspend (Secret) -> T): T = opened(connection) { key, cleaned ->
        if (cleaned.model.isEmpty()) {
            throw AssistantFailure(AssistantError.NoModel)
        }

        block(key)
    }

    override fun client(connection: Connection): MakerClient = clients.of(connection)

    override fun dropped() {
        clients.forgetConnections()
    }

    /**
     * Runs `block` with `connection`'s key, as [use] says, and `connection`
     * without anything of that key: what an earlier version kept of a
     * server's list may hold the key itself, and it leaves the settings
     * first ([withoutKeys]).
     */
    private suspend fun <T> opened(connection: Connection, block: suspend (Secret, Connection) -> T): T {
        settle(connection)
        keys.renewIfOutdated()

        return keys.use(connection) { key ->
            val cleaned = withoutKeys(connection, key)

            if (cleaned != connection) {
                changing.withLock { settings.update { current -> current.copy(assistantConnections = current.assistantConnections.map { if (it.id == connection.id) withoutKeys(it, key) else it }) } }
            }

            block(key, cleaned)
        }
    }

    /** `connection` as the settings keep it: its address and workspace checked, its model, name and workspace trimmed, and its listing only for its model. */
    private fun checked(connection: Connection): Connection {
        val maker = connection.maker ?: throw AssistantFailure(AssistantError.NotHttps)
        val model = connection.model.trim()

        // What its maker listed of another model says nothing of this one.
        return connection.copy(baseUrl = address(maker, connection.baseUrl), model = model, name = connection.name.trim(), workspace = workspace(connection.workspace), listed = connection.listed?.takeIf { it.id == model })
    }

    /** Refuses a connection whose model, name or listing is a key, or holds `key` ([AssistantError.LooksLikeAKey]): the settings it'd go in are backed up. */
    private fun refuseKeys(connection: Connection, key: Secret?) {
        if (withoutKeys(connection, key).let { it.name != connection.name || it.model != connection.model || it.listed != connection.listed }) {
            throw AssistantFailure(AssistantError.LooksLikeAKey)
        }
    }

    /**
     * `changed`, a change of `connection`, without anything of a key
     * ([withoutKeys]), checked against `connection`'s own key too, which
     * may have no maker's prefix to give it away: a field the change typed
     * that is a key, or holds it, refuses the change
     * ([AssistantError.LooksLikeAKey]); one it left as it was, which an
     * earlier version kept, is cleared, as [scrub] clears it, and the rest
     * saved. A key that can't be opened now is checked by its shape alone:
     * what holds it leaves the settings the next time it's opened ([opened]).
     */
    private suspend fun withoutKeysTyped(connection: Connection, changed: Connection): Connection {
        val cleaned = try {
            keys.use(connection) { key -> withoutKeys(changed, key) }
        } catch (unopened: AssistantFailure) {
            withoutKeys(changed)
        }

        // A listing goes with a model cleared: only one the change typed for the model it keeps is refused.
        val refused = changed.name != connection.name && cleaned.name != changed.name ||
            changed.model != connection.model && cleaned.model != changed.model ||
            changed.listed != connection.listed && cleaned.model == changed.model && cleaned.listed != changed.listed

        if (refused) {
            throw AssistantFailure(AssistantError.LooksLikeAKey)
        }

        return cleaned
    }

    /**
     * `baseUrl` as a connection to `maker` keeps it, or
     * [AssistantError.NotHttps]. Debug builds alone let a maker's be a fake on
     * the computer ([Addresses.fake]), so device checks see its quirks and
     * models, as Kimi's, without reaching it.
     */
    private fun address(maker: Maker, baseUrl: String): String {
        val address = Addresses.check(baseUrl, localServers)

        if (!maker.customAddress && address !in maker.baseUrls && !Addresses.fake(address, localServers)) {
            throw AssistantFailure(AssistantError.NotHttps)
        }

        return address
    }

    /**
     * A workspace id as Anthropic shows one, or empty. Its field sits by the
     * key's, where a key could land by mistake: one is refused as a key
     * ([AssistantError.LooksLikeAKey]), anything else as not a workspace.
     */
    private fun workspace(workspace: String): String {
        val trimmed = workspace.trim()

        return when {
            trimmed.isEmpty() -> ""
            WORKSPACE.matches(trimmed) -> trimmed
            keyInWorkspace(trimmed) -> throw AssistantFailure(AssistantError.LooksLikeAKey)
            else -> throw AssistantFailure(AssistantError.NotAWorkspace)
        }
    }
}
