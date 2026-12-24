package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.time.ZonedDateTime
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** The most times a turn goes on after Claude paused a long search of its own. */
private const val MAX_PAUSES = 5

private const val TAG = "Assistant"

/** OpenRouter's Auto Router, which picks a model for each request. */
private const val OPENROUTER_AUTO = "openrouter/auto"

/** How often the panel is shown more of an answer as it streams: what came meanwhile is shown at once. */
internal const val SHOWN_EVERY_MILLIS = 50L

/** How long the loop waits for a change call's outcome, past the tool's own timeout, before saying it may not have been made. */
private const val CHANGE_WAIT_MILLIS = 120_000L

/**
 * The tokens a turn takes, in and out, before it asks whether to go on
 * ([Approval.GoOn]), and again each time it takes as many more: a soft
 * budget, since each request sends the whole conversation again, and a turn
 * of many calls can take far more than its answer suggests.
 */
const val TURN_TOKEN_BUDGET = 250_000L

/** What a turn needs of the connections: which one answers, its key for the turn alone, and its maker's client. */
interface TurnMakers {
    /** The connection `id` names while it's connected, or else the default one; null when none is. */
    suspend fun connection(id: String?): Connection?

    /** Runs `block` with `connection`'s key, which nothing keeps once it ends; fails with an [AssistantFailure]. */
    suspend fun <T> withKey(connection: Connection, block: suspend (Secret) -> T): T

    fun client(connection: Connection): MakerClient

    /**
     * The turn holds no key now: it ended, was stopped, or waits for the
     * person. The makers' connections, which keep the last key sent in their
     * HTTP/2 header state, close.
     */
    fun dropped()
}

/** How to use a turn's tools, for the system prompt: what [ToolSet] doesn't carry (the map tools' `MapTools.instructions`). */
fun interface ToolInstructions {
    fun instructions(place: TurnPlace, allowances: Allowances): String
}

/** What the assistant knows of private maps. */
interface PrivateMapsSeen {
    /** Whether map `mapId` is private, or isn't known: a conversation on one is kept only in memory. */
    fun isPrivate(mapId: String): Boolean

    /** Whether map `mapId` is private and locked now. */
    fun hidden(mapId: String): Boolean

    /** Whether map `mapId` is known to be private: one a step or a question names, which a tool found among the maps. */
    fun knownPrivate(mapId: String): Boolean = isPrivate(mapId)

    /** Each time private maps lock. */
    val newlyLocked: Flow<Unit>
}

/** PDFs as pictures of their first pages, for an AI that sees pictures but doesn't read PDFs; none when it can't. */
fun interface PdfPages {
    suspend fun pictures(pdf: Attachment): List<Attachment>
}

/** A question waiting for the person's answer before call `callId` runs, or, with none (empty), before the turn's next request. */
data class Question(val callId: String, val approval: Approval)

/** A question that wasn't sent, kept beside its conversation, never in it: why, and what was asked, for the field to take back. */
data class Unsent(val asked: ChatMessage.User, val error: AssistantError)

/** A turn in progress, beside what's already in its conversation. */
data class Running(
    val turnId: String,

    /**
     * The AI the turn goes to, with its model, as the turn began with it:
     * what its questions name, as the chip may pick another for the
     * conversation's next turn meanwhile, or the AI be disconnected. Null
     * until the turn has found it.
     */
    val connection: Connection? = null,

    /** The answer's words so far, as they stream, shown a few times a second, with the key masked. */
    val answer: String = "",

    /** The summary of its thinking so far, where the maker gives one: never the raw reasoning others send ([TurnEvent.Thinking.summary]). */
    val thinking: String = "",

    /** When the answer streaming began to think, in milliseconds since 1970: with no summary to show, the panel says for how long. */
    val thinkingSince: Long? = null,

    /**
     * How many characters the answer streaming has sent so far, its reasoning
     * and calls included: a request stopped before its maker said what it
     * used is estimated from them ([estimatedUsage]).
     */
    val received: Long = 0,

    /**
     * When the request under way went, in milliseconds since 1970, while
     * nothing at all has come back on it: null once anything has (words,
     * reasoning, a call, a search), and between requests. Long enough, the
     * panel says Orbit is waiting for the AI; a stream that stalls after it
     * began keeps showing what it showed.
     */
    val waitingSince: Long? = null,

    val question: Question? = null,

    /** Stop came, and a change call under way is finishing: "Stopping…". */
    val stopping: Boolean = false,

    /**
     * The map the turn went on to work on, once it opened or made one there
     * and its conversation went with it ([AssistantSession.carry]); null
     * while it works where it was asked.
     */
    val carriedTo: String? = null,

    /**
     * The maps the turn changed or made, or is about to change, wherever it
     * runs: one turn at a time changes a map, so no other conversation's
     * changes it until this one ends ([AssistantState.workingOn]), even once
     * its own conversation is deleted ([AssistantState.landing]).
     */
    val changing: Set<String> = emptySet(),
)

/** What the panel draws: the conversations read or begun while Orbit runs, the turns running, and the lists of each map's conversations kept. */
data class AssistantState(
    /** By id: those opened, begun, or kept only in memory. */
    val conversations: Map<String, Conversation> = emptyMap(),

    /** By conversation id. */
    val running: Map<String, Running> = emptyMap(),

    /** Each map's conversations kept (Home's under null), once [AssistantSession.load] read them. */
    val kept: Map<String?, List<ConversationSummary>> = emptyMap(),

    /** By conversation id: a question that wasn't sent, and why, shown until something else is asked there. */
    val unsent: Map<String, Unsent> = emptyMap(),

    /**
     * By conversation id, for one deleted or dropped while its turn ran: the
     * maps that turn was changing ([Running.changing]), held until it ends,
     * as a change it had sent goes on landing ([AssistantSession.forget]).
     */
    val landing: Map<String, Set<String>> = emptyMap(),
) {
    /** `mapId`'s conversations (Home's for null) begun or kept, newest first; those not begun aren't listed. */
    fun list(mapId: String?): List<ConversationSummary> {
        val here = conversations.values.filter { it.mapId == mapId && it.turns.isNotEmpty() }.map { it.summary }
        return (here + kept[mapId].orEmpty().filter { summary -> here.none { it.id == summary.id } }).sortedByDescending { it.changed }
    }

    /** A question waiting anywhere: the panel's sparkle shows it while the panel is closed. */
    val asking: Boolean get() = running.values.any { it.question != null }

    /**
     * The map conversation `id`'s turn works on while it runs (null: Home),
     * or null when it doesn't run: the map it was carried to, else the one it
     * was asked on. A conversation stays listed where it began ([list]).
     */
    fun runsOn(id: String): String? = running[id]?.let { it.carriedTo ?: conversations[id]?.turns?.lastOrNull()?.place?.mapId }

    /** The conversations whose turn runs on map `mapId` (Home's for null), as [runsOn] says. */
    fun runningOn(mapId: String?): List<String> = running.keys.filter { id -> runsOn(id) == mapId }

    /**
     * The conversations whose turn works on map `mapId` (Home for null):
     * runs there ([runningOn]), or changes it from Home or another map
     * ([Running.changing]), or was changing it as the conversation was
     * deleted, a change it had sent still landing ([landing]). While one
     * does, no other turn starts there, nor changes it.
     */
    fun workingOn(mapId: String?): List<String> =
        running.keys.filter { id -> runsOn(id) == mapId || mapId != null && mapId in running[id]?.changing.orEmpty() } + landing.keys.filter { id -> mapId != null && mapId in landing.getValue(id) }
}

/**
 * The assistant's conversations and the loop that runs their turns, in the
 * app's scope, so leaving the panel or the map doesn't stop a turn.
 *
 * A turn sends the conversation to the AI, streams its answer, runs the
 * tools it calls in order (a call that needs the person's yes waits for
 * [answer]), sends their results back and goes on until it answers without
 * tools. After [MAX_TOOL_CALLS] calls the last results go back with tools
 * off, so the turn ends with an answer. Every call gets a result, so a
 * conversation always goes to any maker as it takes it: a declined call says
 * so, and [stop] doesn't start the calls still to come, cancels a reading one,
 * and waits for a change already under way, recording it as it landed.
 *
 * A conversation is kept on the phone ([ConversationStore]) unless it's on,
 * read or changed a private map: then it's only in memory, gets no web
 * tools, and is dropped when private maps lock. A map made private takes
 * the conversations that touched it off the storage ([madePrivate]); one
 * deleted for good takes its own with it ([deletedForGood]).
 *
 * A key comes out for the turn alone ([TurnMakers.withKey]), and nothing
 * here keeps it.
 */
class AssistantSession(
    private val scope: CoroutineScope,
    private val makers: TurnMakers,
    private val tools: ToolSet,
    private val instructions: ToolInstructions,

    /** Keeps a map's version before a turn's first change to it: the map tools' `MapTools.keepVersion`. */
    private val keepVersion: suspend (String) -> BeforeChange,

    /** What the person lets the assistant do, as each turn starts. */
    private val allowances: suspend () -> Allowances,

    private val store: ConversationStore,
    private val privateMaps: PrivateMapsSeen,
    private val pdfPages: PdfPages = PdfPages { emptyList() },
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    private val language: () -> Locale = { Locale.getDefault() },

    /** The app's words, for the names Orbit gives the files people add ("Photo 1.jpg"): in English without them, as in tests. */
    private val words: Words? = null,
) {
    private val current = MutableStateFlow(AssistantState())

    val state: StateFlow<AssistantState> = current.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val questions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /**
     * The turns asked on a map made for them, by id, with the map's revision
     * as New map's "Make it with the assistant" made it, with only its
     * center: while the map is still at it as the turn first changes it, what
     * the turn adds is the making of it.
     */
    private val madeFor = ConcurrentHashMap<String, Revision>()

    private val writing = Mutex()

    /**
     * The PDFs' pages as pictures, by the PDF in the conversation (the same
     * file, not one with the same bytes): each is drawn once, for the first
     * request that sends it to an AI that sees pictures but doesn't read
     * PDFs, and goes with its PDF once that's let go.
     */
    private val pages = Collections.synchronizedMap(WeakHashMap<Attachment, List<Attachment>>())

    /** By turn id: what's to run once the turn is kept ([send]'s `onKept`), with its conversation's id. */
    private val toKeep = ConcurrentHashMap<String, Pair<String, suspend () -> Unit>>()

    /** By conversation id: what shows it now, each a panel's chat ([showing]); one shown by none, and idle, leaves memory. */
    private val shownBy = HashMap<String, MutableSet<Any>>()

    /** The conversations whose last write failed, as with a full storage: kept in memory until one works. */
    private val unwritten = ConcurrentHashMap.newKeySet<String>()

    /** The conversations no panel shows any more that couldn't leave memory yet, as a turn ran in them: they leave once it ends. */
    private val leaving = ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch { privateMaps.newlyLocked.collect { dropPrivate() } }
    }

    /** Reads `mapId`'s kept conversations (Home's for null) into [AssistantState.kept]. */
    suspend fun load(mapId: String?) {
        val kept = store.summaries(mapId)
        current.update { it.copy(kept = it.kept + (mapId to kept)) }
    }

    /**
     * Opens conversation `id` of `mapId`, reading it if it isn't in memory: a
     * turn that was running as Orbit closed is closed, each of its calls
     * without a result given one, so it goes to the AI again as it takes it.
     */
    suspend fun open(mapId: String?, id: String): Conversation? {
        current.value.conversations[id]?.let { return it }
        val read = store.read(mapId, id) ?: return null
        val closed = read.copy(turns = read.turns.map { turn -> if (turn.end == null) turn.closed().copy(end = TurnEnd.Stopped) else turn.closed() })
        current.update { state -> if (id in state.conversations) state else state.copy(conversations = state.conversations + (id to closed)) }
        return current.value.conversations[id]
    }

    /**
     * Opens conversation `id` wherever it was kept, reading it if it isn't
     * in memory, as one that left memory once no panel showed it: null
     * when it's kept nowhere the lists know.
     */
    suspend fun reopen(id: String): Conversation? {
        current.value.conversations[id]?.let { return it }
        val kept = current.value.kept.entries.firstOrNull { (_, list) -> list.any { it.id == id } } ?: return null
        return open(kept.key, id)
    }

    /**
     * `viewer`, a panel's chat, shows conversation `id` now (none for null),
     * and no other: one no panel shows any more leaves memory once no turn
     * runs in it ([leaveIfIdle]), so the files people added to it are held
     * only while a screen has it.
     */
    fun showing(viewer: Any, id: String?) {
        val left = synchronized(shownBy) {
            val before = shownBy.filterValues { viewer in it }.keys.filter { it != id }

            before.forEach { other ->
                shownBy[other]?.let { viewers ->
                    viewers -= viewer

                    if (viewers.isEmpty()) {
                        shownBy -= other
                    }
                }
            }

            if (id != null) {
                shownBy.getOrPut(id) { mutableSetOf() } += viewer
                leaving -= id
            }

            before
        }

        left.forEach { other ->
            leaving += other
            leaveIfIdle(other)
        }
    }

    /** `viewer` shows no conversation any more: its screen went. */
    fun left(viewer: Any) {
        showing(viewer, null)
    }

    /**
     * Lets conversation `id` go from memory, its files with it, when no
     * panel shows it and nothing of it lives only there: no turn runs in it,
     * no question waits beside it unsent, it's kept on the phone as it is
     * (a private one is kept only in memory, so it stays until private maps
     * lock), and its lists name it, so it's read again when it's opened.
     * Only one a panel showed goes ([leaving]): one begun without a screen
     * stays as it always did.
     */
    private fun leaveIfIdle(id: String) {
        if (id !in leaving) {
            return
        }

        var left = false

        current.update { state ->
            // The update may run again on contention: what counts is its last run.
            left = false
            val conversation = state.conversations[id]
            val shown = synchronized(shownBy) { id in shownBy }
            val idle = conversation != null && !shown && id !in state.running && id !in state.unsent && !conversation.private && id !in unwritten

            if (!idle) {
                state
            } else {
                left = true
                val kept = if (conversation.turns.isEmpty()) state.kept else state.kept + (conversation.mapId to (state.kept[conversation.mapId].orEmpty().filter { it.id != id } + conversation.summary))
                state.copy(conversations = state.conversations - id, kept = kept)
            }
        }

        if (left) {
            leaving -= id
        }
    }

    /**
     * Begins a conversation on `mapId` (Home for null), with `connectionId`
     * or the default, and `model` of that connection's when it's another
     * than its own; it's kept once something is asked in it.
     */
    fun begin(mapId: String?, connectionId: String? = null, model: String? = null): String {
        val id = UUID.randomUUID().toString()
        val picked = connectionId?.let { connection -> model?.let { PickedModel(connection, it) } }
        val conversation = Conversation(id, mapId, clock().toInstant().toEpochMilli(), connectionId, private = mapId != null && privateMaps.isPrivate(mapId), model = picked)
        current.update { it.copy(conversations = it.conversations + (id to conversation)) }
        return id
    }

    /**
     * Asks `text` (with `attachments`) in conversation `id`, where `where`
     * says: the turn runs until it's answered, stopped or failed. False when
     * the conversation isn't open, a turn is already running in it, or
     * another conversation's turn works on the map it's asked on.
     * `onKept` runs once the question is kept with its conversation: on the
     * phone, or, for a private one, which only memory holds, in it; never
     * for one given back unsent.
     */
    fun send(id: String, text: String, files: List<PreparedFile> = emptyList(), where: Where, onKept: (suspend () -> Unit)? = null): Boolean {
        val asked = conversation(id)?.turns.orEmpty().map { turn -> turn.asked }

        // Each file goes to the AI by a name Orbit gives it in the conversation: never its own, which can say where and when. The names
        // the person's own files paired with count as taken too, as a version before this one could leave a PDF's under its pages.
        val named = namedByOrbit(
            files,
            asked.flatMap { it.attachments },
            taken = asked.flatMap { question -> question.originals.mapNotNull { it.sentAs } },
            photo = { number -> words?.string(R.string.assistant_photo_numbered, number) ?: "Photo $number" },
            document = { number -> words?.string(R.string.assistant_document_numbered, number) ?: "Document $number" },
        )

        val turn = Turn(
            id = UUID.randomUUID().toString(),
            // Only files made ready for the AI go: a picture drawn again, a text cut to what it takes, a PDF the person said yes to.
            asked = ChatMessage.User(text.trim(), named.map { it.forTheAi }, named.map { it.original }),
            context = SystemPrompt.context(where, clock(), language(), named.map { it.forTheAi }),
            place = where.place,
            started = clock().toInstant().toEpochMilli(),
        )

        // Marked before it starts, so its first change to the map is already the making of it.
        if (where.newMap && where.place.mapId != null && where.made != null) {
            madeFor[turn.id] = where.made
        }

        if (onKept != null) {
            toKeep[turn.id] = id to onKept
        }

        return start(id) { conversation -> conversation.copy(turns = conversation.turns + turn) }.also { started ->
            if (!started) {
                madeFor -= turn.id
                toKeep -= turn.id
            }
        }
    }

    /**
     * Goes on with conversation `id`'s last turn where it failed ("Try
     * again"): false unless it failed. The words its last answer had said as
     * the connection dropped are asked for again, in their place.
     */
    fun retry(id: String): Boolean {
        if (current.value.conversations[id]?.turns?.lastOrNull()?.end != TurnEnd.Failed) {
            return false
        }

        return start(id) { conversation -> conversation.copy(turns = conversation.turns.dropLast(1) + conversation.turns.last().withoutCutAnswer().copy(end = null, error = null)) }
    }

    /** The person's answer to the question waiting in conversation `id`. */
    fun answer(id: String, yes: Boolean) {
        questions[id]?.complete(yes)
    }

    /**
     * Stops conversation `id`'s turn: the calls still to come aren't started,
     * and a reading call is cancelled at once; a change call under way is
     * waited for, and recorded as it landed (the panel shows "Stopping…").
     */
    fun stop(id: String) {
        val job = jobs[id] ?: return
        current.update { state -> state.running[id]?.let { state.copy(running = state.running + (id to it.copy(stopping = true))) } ?: state }
        job.cancel()
        makers.dropped()
    }

    /**
     * Conversation `id`'s running turn goes on on map `mapId`, which it
     * opened or made, its conversation going with it ([Running.carriedTo]):
     * that map's panel shows it, and its sparkle its questions, until the
     * turn ends. Nothing when it doesn't run.
     */
    fun carry(id: String, mapId: String) {
        changeRunning(id) { it.copy(carriedTo = mapId) }
    }

    /** Turn `turnId` of conversation `id` was taken back with its Undo: it's kept so, and offers it no more. */
    suspend fun tookBack(id: String, turnId: String) {
        change(id) { conversation -> conversation.copy(turns = conversation.turns.map { if (it.id == turnId) it.copy(takenBack = true) else it }) }
        write(id)
    }

    /**
     * Conversation `id` goes on with `connectionId` (null for the default),
     * and with `model` of its, when it's another than the connection's own,
     * from its next turn: the reasoning kept goes back only to the model it
     * came from, and the rest as text ([Kept.isFor]).
     */
    suspend fun choose(id: String, connectionId: String?, model: String? = null) {
        change(id) { it.copy(connectionId = connectionId, model = model?.takeIf { connectionId != null }?.let { picked -> PickedModel(connectionId!!, picked) }) }
        write(id)
    }

    /** Deletes conversation `id`, stopping its turn. */
    suspend fun delete(id: String) {
        val conversation = current.value.conversations[id]
        val mapId = conversation?.mapId ?: current.value.kept.entries.firstOrNull { (_, list) -> list.any { it.id == id } }?.key
        forget(setOf(id))
        store.delete(mapId, id)
    }

    /** Deletes every conversation of `mapId` (Home's for null). */
    suspend fun deleteAll(mapId: String?) {
        forget(current.value.conversations.values.filter { it.mapId == mapId }.map { it.id }.toSet())
        current.update { it.copy(kept = it.kept - mapId) }
        store.deleteAll(mapId)
    }

    /** Deletes every conversation, in memory and kept (Settings → Assistant). */
    suspend fun deleteAll() {
        forget(current.value.conversations.keys.toSet())
        current.update { it.copy(kept = emptyMap()) }
        store.deleteAll()
    }

    /**
     * Maps `mapIds` were made private: every conversation on, or that read
     * or changed, one of them is kept only in memory from now on, and what
     * was kept of it is deleted.
     */
    suspend fun madePrivate(mapIds: Set<String>) {
        if (mapIds.isEmpty()) {
            return
        }

        fun touches(conversation: Conversation) =
            conversation.mapId in mapIds || conversation.touched.any { it in mapIds } || conversation.turns.any { it.place.mapId in mapIds }

        current.value.conversations.values.filter(::touches).forEach { conversation ->
            change(conversation.id) { it.copy(private = true) }
            write(conversation.id)
        }

        for ((mapId, id) in store.touching(mapIds)) {
            if (id !in current.value.conversations) {
                open(mapId, id)?.let { change(id) { conversation -> conversation.copy(private = true) } }
            }

            store.delete(mapId, id)
        }

        current.update { state -> state.copy(kept = state.kept.mapValues { (_, list) -> list.filter { it.id !in state.conversations || !state.conversations.getValue(it.id).private } }) }
    }

    /** Maps `mapIds` were deleted for good: their conversations go with them. */
    suspend fun deletedForGood(mapIds: Set<String>) {
        mapIds.forEach { deleteAll(it) }
    }

    /** Private maps locked: each conversation kept only in memory is dropped, its turn stopped first, and anything kept of it from before deleted. */
    private suspend fun dropPrivate() {
        val dropped = current.value.conversations.values.filter { it.private }
        forget(dropped.map { it.id }.toSet())
        dropped.forEach { store.delete(it.mapId, it.id) }
    }

    /**
     * Drops conversations `ids` from memory and from the lists, stopping their
     * turns. A change call a turn had under way goes on landing
     * (`NonCancellable`, for [CHANGE_WAIT_MILLIS] at most), so the maps the
     * turn was changing stay taken until it ends ([AssistantState.landing],
     * let go in [runTurn]'s `finally`): no other turn changes one before that
     * change has landed. Nothing of a conversation dropped is kept again as it
     * lands, as each write reads it from [AssistantState.conversations].
     */
    private fun forget(ids: Set<String>) {
        current.update { state ->
            // Out of the turns running and held for the change still landing in one change: no question asked meanwhile finds
            // the maps free.
            val landing = ids.mapNotNull { id -> state.running[id]?.changing?.takeIf { it.isNotEmpty() }?.let { id to it } }

            state.copy(
                conversations = state.conversations - ids,
                running = state.running - ids,
                kept = state.kept.mapValues { (_, list) -> list.filter { it.id !in ids } },
                unsent = state.unsent - ids,
                landing = state.landing + landing,
            )
        }

        ids.forEach { id ->
            questions.remove(id)?.cancel()
            jobs.remove(id)?.cancel()
            unwritten -= id
            leaving -= id
        }

        toKeep.entries.removeIf { (_, keep) -> keep.first in ids }
    }

    /**
     * Starts a turn in conversation `id`, once `begin` has put it in: false
     * when it's not open, a turn already runs there, or another
     * conversation's turn works on the map it's asked on.
     */
    private fun start(id: String, begin: (Conversation) -> Conversation): Boolean {
        var started = false

        current.update { state ->
            // The update may run again on contention: what counts is its last run.
            started = false
            val conversation = state.conversations[id]

            val begun = conversation?.takeIf { id !in state.running }?.let(begin)
            // One turn at a time works on a map: none starts there while another conversation's changes it from elsewhere.
            val taken = begun?.turns?.lastOrNull()?.place?.mapId?.let { mapId -> state.workingOn(mapId).any { it != id } } == true

            if (begun == null || taken) {
                state
            } else {
                started = true
                state.copy(conversations = state.conversations + (id to begun), running = state.running + (id to Running(begun.turns.last().id)), unsent = state.unsent - id)
            }
        }

        if (!started) {
            return false
        }

        val job = scope.launch(start = CoroutineStart.LAZY) { runTurn(id) }
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id, job) }
        job.start()
        return true
    }

    private suspend fun runTurn(id: String) {
        try {
            val allowed = allowances()
            val turn = lastTurn(id) ?: return
            val place = turn.place

            // A conversation that read a private map holds what it read: with private maps off now, nothing more of it is sent.
            if (conversation(id)?.private == true && !allowed.privateMaps) {
                unsent(id, turn, AssistantError.PrivateMapsOff)
                return
            }

            place.mapId?.let { mapId ->
                if (privateMaps.isPrivate(mapId)) {
                    // Refused before anything is sent: the question waits beside the conversation, never in it, so nothing of the private map is kept.
                    if (!allowed.privateMaps || privateMaps.hidden(mapId)) {
                        unsent(id, turn, AssistantError.PrivateMapsOff)
                        return
                    }

                    change(id) { it.copy(private = true) }
                }

                change(id) { it.copy(touched = it.touched + mapId) }
            }

            val connection = conversation(id)?.let { conversation -> makers.connection(conversation.connectionId)?.let(conversation::withModel) } ?: throw AssistantFailure(AssistantError.NotConnected)
            changeRunning(id) { it.copy(connection = connection) }
            changeTurn(id) { it.copy(connectionId = connection.id) }
            write(id)
            loop(id, connection, allowed)
        } catch (failure: AssistantFailure) {
            // Too long for the model now: sent again, it would only fail again, so the turn ends as a full conversation does.
            if (failure.error == AssistantError.ContextFull) {
                end(id, TurnEnd.ContextFull)
            } else {
                end(id, TurnEnd.Failed, failure.error)
            }
        } catch (cancelled: CancellationException) {
            // Cancelled from within (a time limit of something's own), the turn failed; from without, it was stopped.
            if (currentCoroutineContext().isActive) {
                Logs.warn(TAG, "A turn was cancelled from within")
                end(id, TurnEnd.Failed, AssistantError.Unexpected)
                return
            }

            withContext(NonCancellable) { end(id, TurnEnd.Stopped) }
            throw cancelled
        } catch (failed: Exception) {
            // Whatever went wrong, the turn ends answerable, every call it made with a result, and the next question goes.
            Logs.warn(TAG, "A turn failed: ${failed.javaClass.simpleName}")
            end(id, TurnEnd.Failed, AssistantError.Unexpected)
        } finally {
            // However it ended (its end has said so already, but for a turn gone before it began), nothing of its key stays in the makers' connections.
            makers.dropped()

            // Its conversation dropped as it ran, the maps it was changing are free only now, any change it had sent landed.
            current.update { state -> if (id in state.landing) state.copy(landing = state.landing - id) else state }
        }
    }

    /** Takes conversation `id`'s turn out of it, unsent, its question waiting beside it with why ([AssistantState.unsent]). */
    private suspend fun unsent(id: String, turn: Turn, why: AssistantError) {
        toKeep -= turn.id
        makers.dropped()

        // Out of the conversation, no longer running and waiting beside it in one change, as a turn ends ([end]).
        current.update { state ->
            state.withConversation(id) { conversation -> conversation.copy(turns = conversation.turns.filterNot { it.id == turn.id }) }.copy(
                running = state.running - id,
                unsent = state.unsent + (id to Unsent(turn.asked, why)),
            )
        }

        write(id)
    }

    /** The turn's requests, each answer's calls carried out, until it's answered. */
    private suspend fun loop(id: String, connection: Connection, allowed: Allowances) {
        val client = makers.client(connection)
        val place = lastTurn(id)?.place ?: return
        val reach = Reach(id, place, allowed)
        offer(id, reach.offered)
        val context = Calls(id, place, reach, connection)
        var pauses = 0
        var model = connection.model
        var budget = TURN_TOKEN_BUDGET
        var thinkingDropped = false

        while (true) {
            // What the person turned off in Settings meanwhile is off before the next request: its tools and its search go, and
            // with private maps off, a request that would carry what was read of one isn't made.
            reach.refresh()

            // Past its soft budget, the turn asks before its next request, and again each time it takes as many more.
            val used = lastTurn(id)?.usage?.total ?: return

            if (used >= budget) {
                if (!ask(id, "", Approval.GoOn(used))) {
                    end(id, TurnEnd.Stopped)
                    return
                }

                budget = used + TURN_TOKEN_BUDGET
            }

            // One that read a private map in this turn goes on without the web from now on.
            if (conversation(id)?.private == true && conversation(id)?.offer == reach.offered && reach.offline != reach.offered) {
                offer(id, reach.offline)
            }

            val offer = conversation(id)?.offer ?: return
            val last = (lastTurn(id)?.calls ?: return) >= MAX_TOOL_CALLS
            val request = TurnRequest(model, offer.system, forThe(connection, conversation(id)?.forTheAi().orEmpty()), offer.tools, offer.webSearch, cacheKey = id)

            val sent = if (last) toolCallsOff(request) else request

            // The key comes out for each request alone: never while a call runs, or a question waits for the person.
            val finished = try {
                makers.withKey(connection) { key -> streamed(id, sent, key, client.turn(connection, key, sent)) }
            } catch (failure: AssistantFailure) {
                val stripped = conversation(id)?.withoutThinking()

                // Claude refused a thinking block's signature, as it would every time: sent once more without the conversation's
                // thinking, kept so from now on. Without any to leave out, the same request would only fail again.
                val recovers = !thinkingDropped && connection.maker?.family == ApiFamily.AnthropicMessages && refusedThinking(failure.error) && stripped != conversation(id)

                if (!recovers) {
                    throw failure
                }

                Logs.warn(TAG, "Claude refused a thinking block's signature: the conversation goes on without its thinking")
                thinkingDropped = true
                change(id) { it.withoutThinking() }

                // Words that came before the refusal go too, so the request doesn't end with an answer of its own.
                changeTurn(id) { it.withoutCutAnswer() }
                write(id)
                continue
            }

            changeTurn(id) { it.copy(usage = it.usage + finished.usage) }
            model = pinned(connection, model, finished.message)

            if (finished.stop == StopReason.Refused) {
                end(id, TurnEnd.Refused)
                return
            }

            val answer = finished.message
            val index = lastTurn(id)?.messages?.size ?: return

            if (answer.text.isNotBlank() || answer.toolCalls.isNotEmpty() || answer.kept != null) {
                changeTurn(id) { it.copy(messages = it.messages + answer) }
            }

            changeRunning(id) { it.copy(answer = "", thinking = "", thinkingSince = null, received = 0, waitingSince = null) }
            write(id)

            if (answer.toolCalls.isEmpty()) {
                when {
                    finished.stop == StopReason.Paused && pauses++ < MAX_PAUSES -> continue
                    finished.stop == StopReason.MaxTokens -> end(id, TurnEnd.OutOfRoom)
                    finished.stop == StopReason.ContextFull -> end(id, TurnEnd.ContextFull)
                    else -> end(id, TurnEnd.Answered)
                }

                return
            }

            if (last) {
                // Asked to answer, it called tools again: they aren't made, and the turn ends with each of them answered.
                results(id, answer.toolCalls.map { ToolResult(it.id, it.name, CALL_OVER_THE_LIMIT, isError = true) })
                end(id, TurnEnd.Limit)
                return
            }

            carryOut(id, index, answer.toolCalls, reach, connection, context)
        }
    }

    /**
     * What a running turn may reach: what it started with, narrowed as the
     * person turns things off in Settings, and read again before each
     * request and each call ([refresh]). Something turned on waits for the
     * next turn, so a turn's offer only ever narrows. Its tools are made
     * again for what's left, so each checks what it may do now, and the
     * next request offers only those.
     */
    private inner class Reach(private val id: String, private val place: TurnPlace, started: Allowances) {
        /** What the turn may do now, before a private conversation's rule takes the web away ([Calls.allowances]). */
        @Volatile
        var allowances: Allowances = started
            private set

        /** What its tools have counted and seen, kept as they're made again. */
        private val memory = TurnMemory()

        /** The tools the turn started with: one of them off now was turned off in Settings, or by a private map. */
        val first: List<AssistantTool>

        /** The tools made for what it may do now. */
        lateinit var made: List<AssistantTool>
            private set

        /** What it offers now. */
        lateinit var offered: Offer
            private set

        /** What it offers once it reads a private map: what its next turn will offer, its system prompt too, so its offer changes once. */
        lateinit var offline: Offer
            private set

        init {
            make(started)
            first = made
        }

        /** The tool named `name`, made for what the turn may do now, while the conversation's offer has it. */
        fun available(name: String): AssistantTool? {
            val offer = conversation(id)?.offer ?: return null
            return made.firstOrNull { tool -> tool.definition.name == name && offer.tools.any { it.name == name } }
        }

        /**
         * Reads what the person lets the assistant do now, and narrows the
         * turn to it: true when something went. Private maps turned off
         * while the conversation holds what it read of one end the turn
         * here ([AssistantError.PrivateMapsOff]): nothing more of it goes.
         */
        suspend fun refresh(): Boolean {
            val now = allowances.within(allowances())

            if (!now.privateMaps && conversation(id)?.private == true) {
                throw AssistantFailure(AssistantError.PrivateMapsOff)
            }

            if (now == allowances) {
                return false
            }

            make(now)
            offer(id, if (conversation(id)?.private == true) offline else offered)
            return true
        }

        private fun make(allowed: Allowances) {
            allowances = allowed
            // A conversation that read a private map gets no web: its words could go out with a search, or in a page's address.
            val reachable = if (conversation(id)?.private == true) allowed.copy(web = false) else allowed
            made = tools.tools(place, reachable, memory)
            offered = offerOf(place, reachable, made)
            offline = if (reachable.web) offerOf(place, reachable.copy(web = false)) else offered
        }
    }

    /**
     * `request` with tool calls off, its tools still declared (taking them
     * away would break Claude's signed thinking), for a turn's last answer
     * once it has made [MAX_TOOL_CALLS] calls; a call it makes anyway isn't
     * made.
     */
    private fun toolCallsOff(request: TurnRequest): TurnRequest = request.copy(toolChoice = ToolChoice.None)

    /**
     * The model the turn's next request asks for: OpenRouter's Auto Router
     * picks one for each request, and another model would refuse the
     * reasoning this answer carries (OpenRouter warns of a 400), so the rest
     * of the turn goes to the one that answered. The next turn asks the
     * Auto Router again, and what came before goes to it as text.
     */
    private fun pinned(connection: Connection, model: String, answer: ChatMessage.Assistant): String {
        val served = answer.kept?.model?.takeIf { it.isNotBlank() } ?: return model
        return if (connection.makerId == Makers.openRouter.id && connection.model == OPENROUTER_AUTO) served else model
    }

    /** What a turn at `place` offers with `allowances`: its system prompt, its tools, and whether its maker may search the web. */
    private fun offerOf(place: TurnPlace, allowances: Allowances, made: List<AssistantTool> = tools.tools(place, allowances)): Offer =
        Offer(SystemPrompt.of(instructions.instructions(place, allowances), home = place.mapId == null), made.map { it.definition }, allowances.web)

    /** Conversation `id` offers `offer` from now on: when it's another than it had, the kept reasoning goes with the old one. */
    private fun offer(id: String, offer: Offer) {
        change(id) { conversation ->
            when (conversation.offer) {
                offer -> conversation
                null -> conversation.copy(offer = offer)
                else -> conversation.withoutKept().copy(offer = offer)
            }
        }
    }

    /**
     * The answer to `request` as it streams, into [Running]: its end, or an
     * [AssistantFailure]. Stopped, or cut short as the connection dropped,
     * what it had said stays, its reasoning and half-made calls don't; and
     * stopped before its maker said what it used (Kimi says so only at the
     * stream's end), the turn's tokens count an estimate of it, which the
     * panel shows marked as one: with the input its maker counted as it
     * began, where it did (Claude's), else Orbit's own count of it.
     * Stopping ends the turn, so its soft budget ([TURN_TOKEN_BUDGET])
     * never meets the estimate. What it says is gathered as it comes, with
     * `key` masked ([Heard]), and shown at most every [SHOWN_EVERY_MILLIS],
     * all that came meanwhile at once, so a long answer that comes a
     * character at a time isn't copied whole for each.
     */
    private suspend fun streamed(id: String, request: TurnRequest, key: Secret, events: Flow<TurnEvent>): TurnEvent.Finished {
        val index = lastTurn(id)?.messages?.size ?: 0
        var finished: TurnEvent.Finished? = null
        var failed: AssistantError? = null
        var counted: Usage? = null
        val heard = Heard(key)
        changeRunning(id) { it.copy(received = 0, waitingSince = now()) }

        try {
            coroutineScope {
                val changed = Channel<Unit>(Channel.CONFLATED)

                val showing = launch {
                    for (change in changed) {
                        show(id, heard)
                        delay(SHOWN_EVERY_MILLIS)
                    }
                }

                // Nothing thrown from in here: the clients' flows end with Failed rather than throw, and so does this.
                events.collect { event ->
                    // Anything at all from the maker but its count and its end: Orbit no longer waits for its first word.
                    when (event) {
                        is TurnEvent.Text -> heard.said(event.text)
                        is TurnEvent.Thinking -> heard.thought(event, now())
                        is TurnEvent.SearchedWeb -> {
                            changeTurn(id) { it.copy(steps = it.steps + TurnStep(null, index, Step(StepKind.SearchedWeb, listOfNotNull(event.query)))) }
                            heard.came(0)
                        }
                        is TurnEvent.Counted -> counted = event.usage
                        is TurnEvent.Finished -> finished = event
                        is TurnEvent.Failed -> failed = event.error
                        is TurnEvent.ToolCallReady -> heard.came(event.call.name.length + event.call.arguments.length)
                        is TurnEvent.ToolCallStarted -> heard.came(0)
                    }

                    if (heard.anything) {
                        changed.trySend(Unit)
                    }
                }

                showing.cancel()
            }
        } catch (stopped: CancellationException) {
            val reported = finished?.usage
            changeTurn(id) { it.copy(usage = it.usage + (reported ?: estimatedUsage(request, heard.count, counted))) }

            keepSaid(id, heard)
            throw stopped
        }

        finished?.takeIf { failed == null }?.let { return it }
        keepSaid(id, heard)
        throw AssistantFailure(failed ?: AssistantError.ConnectionLost)
    }

    /** Shows what the answer streaming in conversation `id` has said and thought so far ([Running]). */
    private fun show(id: String, heard: Heard) {
        val now = heard.now()

        changeRunning(id) {
            it.copy(
                answer = now.answer,
                thinking = now.thinking,
                thinkingSince = it.thinkingSince ?: now.thinkingSince,
                received = now.received,
                waitingSince = null,
            )
        }
    }

    /**
     * Keeps what the answer streaming in conversation `id` had said as it
     * stopped short, as an answer of its own: its words alone, without its
     * reasoning or half-made calls, nor any of the key it ended in the
     * middle of ([SaidSoFar.kept]). Try again asks for it again in its
     * place ([Turn.withoutCutAnswer]).
     */
    private fun keepSaid(id: String, heard: Heard) {
        val said = heard.kept()

        if (said.isNotBlank()) {
            changeTurn(id) { it.copy(messages = it.messages + ChatMessage.Assistant(said)) }
        }

        changeRunning(id) { it.copy(answer = "") }
    }

    /**
     * Carries out answer `index`'s calls in order, each result into the
     * conversation as it comes, so a turn Android stops midway keeps what
     * landed. Calls past [MAX_TOOL_CALLS] aren't made. When Stop comes, the
     * calls not started aren't, each recorded as stopped with a result that
     * says so.
     */
    private suspend fun carryOut(id: String, index: Int, calls: List<ToolCall>, reach: Reach, connection: Connection, context: Calls) {
        val madeBefore = (lastTurn(id)?.calls ?: 0) - calls.size
        results(id, emptyList())

        try {
            calls.forEachIndexed { number, call ->
                currentCoroutineContext().ensureActive()

                val result = if (madeBefore + number >= MAX_TOOL_CALLS) {
                    ToolResult(call.id, call.name, CALL_OVER_THE_LIMIT, isError = true)
                } else {
                    // What was turned off since the last call is off for this one.
                    reach.refresh()
                    carryOut(id, index, call, reach, connection, context)
                }

                results(id, listOf(result))
                write(id)
            }

            // The turn's last call: its result says so, as the AI is asked to answer next.
            if (madeBefore + calls.size >= MAX_TOOL_CALLS) {
                changeTurn(id) { turn ->
                    val results = turn.messages.lastOrNull() as? ChatMessage.ToolResults ?: return@changeTurn turn
                    val lastOne = results.results.lastOrNull()?.takeIf { it.text != CALL_OVER_THE_LIMIT } ?: return@changeTurn turn
                    turn.copy(messages = turn.messages.dropLast(1) + ChatMessage.ToolResults(results.results.dropLast(1) + lastOne.copy(text = lastOne.text + "\n\n" + LAST_CALL)))
                }
            }
        } catch (stopped: CancellationException) {
            val answered = (lastTurn(id)?.messages?.lastOrNull() as? ChatMessage.ToolResults)?.results.orEmpty().map { it.callId }.toSet()
            val byName = reach.made.associateBy { it.definition.name }

            calls.filter { it.id !in answered }.forEach { call ->
                val shown = byName[call.name]?.let { tool -> call.input?.let { previewOf(tool, it, context, call) } } ?: Step(StepKind.Failed, listOf(call.name))
                putStep(id, TurnStep(call.id, index, shown.copy(status = StepStatus.Stopped)))
                results(id, listOf(ToolResult(call.id, call.name, CALL_NOT_MADE, isError = true)))
            }

            throw stopped
        }
    }

    /**
     * Carries out one call: asked first when it needs the person's yes, then
     * run. A reading call is cancelled by Stop at once, and recorded as
     * stopped; a change call isn't: it's waited for, under the tool's own
     * timeout, and its outcome recorded as it landed.
     */
    private suspend fun carryOut(id: String, index: Int, call: ToolCall, reach: Reach, connection: Connection, context: Calls): ToolResult {
        val tool = reach.available(call.name) ?: return off(id, index, call, reach)

        val input = call.input

        if (input == null) {
            putStep(id, TurnStep(call.id, index, Step(StepKind.Failed, listOf(call.name), status = StepStatus.Failed, failure = StepFailure.NotTaken)))
            logFailed(call, tool, StepFailure.NotTaken)
            return ToolResult(call.id, call.name, "Its arguments weren't a JSON object: call it again with them as one.", isError = true)
        }

        val preview = previewOf(tool, input, context, call)
        putStep(id, TurnStep(call.id, index, preview))
        var reading = false

        try {
            val approval = tool.approval(input, context)

            // Another conversation's turn works on the map: the person isn't asked about a change that can't be made.
            (approval as? Approval.ChangeOtherMap)?.let { asked ->
                if (context.taken(asked.mapId)) {
                    throw MapTaken(asked.mapId)
                }
            }

            if (approval != null && asks(id, approval)) {
                // A private map named in the question (its id, from its title) never reaches a kept conversation.
                (approval as? Approval.ChangeOtherMap)?.let { asked -> privateIfNamed(id, asked.mapId) }

                if (!ask(id, call.id, approval)) {
                    putStep(id, TurnStep(call.id, index, preview.copy(status = StepStatus.Declined)))
                    return ToolResult(call.id, call.name, CALL_DECLINED, isError = true)
                }

                (approval as? Approval.ChangeOtherMap)?.let { asked -> change(id) { it.copy(approved = it.approved + asked.mapId) } }
            }

            // Stop before a call starts: it isn't started.
            currentCoroutineContext().ensureActive()

            // Turned off in Settings while the person was asked: it isn't made.
            if (approval != null && reach.refresh() && reach.available(call.name) == null) {
                return off(id, index, call, reach)
            }

            val outcome = if (tool.definition.readOnly) {
                reading = true
                tool.run(input, context)
            } else {
                // A change under way is waited for, and recorded as it landed, even after Stop: what landed is the map's. One not sent
                // yet hears of Stop through the turn's job, and isn't sent ([ensureGoing]).
                val turn = TurnGoing(currentCoroutineContext().job)
                withContext(NonCancellable + turn) { withTimeoutOrNull(CHANGE_WAIT_MILLIS) { tool.run(input, context) } } ?: unanswered(preview)
            }

            if (!outcome.ok) {
                logFailed(call, tool, outcome.step.failure)
            }

            return recorded(id, index, call, outcome, connection, context)
        } catch (stopped: CancellationException) {
            // The tool's own time limit, not Stop: the call failed, and the turn goes on.
            if (currentCoroutineContext().isActive) {
                putStep(id, TurnStep(call.id, index, preview.copy(status = StepStatus.Failed, failure = StepFailure.TookTooLong)))
                logFailed(call, tool, StepFailure.TookTooLong)
                return ToolResult(call.id, call.name, CALL_TIMED_OUT, isError = true)
            }

            putStep(id, TurnStep(call.id, index, preview.copy(status = StepStatus.Stopped)))
            results(id, listOf(ToolResult(call.id, call.name, if (reading) CALL_STOPPED else CALL_NOT_MADE, isError = true)))
            throw stopped
        } catch (taken: MapTaken) {
            putStep(id, TurnStep(call.id, index, preview.copy(status = StepStatus.Failed, failure = StepFailure.MapLocked)))
            logFailed(call, tool, StepFailure.MapLocked)
            return ToolResult(call.id, call.name, MAP_TAKEN, isError = true)
        } catch (failed: Exception) {
            putStep(id, TurnStep(call.id, index, preview.copy(status = StepStatus.Failed)))
            logFailed(call, tool, null, failed)
            return ToolResult(call.id, call.name, "The call failed in Orbit, and nothing more is known of it. Read before changing anything again.", isError = true)
        }
    }

    /**
     * The result of a call whose tool is off now: one of the turn's own,
     * turned off in Settings since it began or by a private map it read, or
     * one Orbit doesn't have. It isn't made.
     */
    private fun off(id: String, index: Int, call: ToolCall, reach: Reach): ToolResult {
        val offered = reach.first.firstOrNull { it.definition.name == call.name }
        val offNow = reach.made.none { it.definition.name == call.name }

        val why = when {
            offered == null -> "Orbit has no tool named ${call.name}."
            offNow -> "${call.name} is off now: the person turned it off in Settings during this turn, so it wasn't made. Go on without it."
            else -> "${call.name} is off in this conversation: it read a private map, so nothing of it goes to the web."
        }

        val failure = if (offered != null) StepFailure.NotAllowed else StepFailure.NoSuchTool
        putStep(id, TurnStep(call.id, index, Step(StepKind.Failed, listOf(call.name), status = StepStatus.Failed, failure = failure)))

        // A tool offered and off now is one of Orbit's own, and is named.
        logFailed(call, offered, failure)
        return ToolResult(call.id, call.name, why, isError = true)
    }

    /**
     * Logs that `call` of `tool` didn't work, and why, in Orbit's own words
     * alone ([failedCall]): release builds log it too, as an error, for a
     * step that says only "Something went wrong" has its cause somewhere.
     */
    private fun logFailed(call: ToolCall, tool: AssistantTool?, failure: StepFailure?, thrown: Throwable? = null) {
        val known = failedCall(call, tool?.definition, failure, thrown)
        Logs.error(TAG, "A call didn't work: ${known}")
    }

    /** What the conversation shows while `call` runs: the tool's own preview, running. */
    private fun previewOf(tool: AssistantTool, input: JsonObject, context: Calls, call: ToolCall): Step =
        runCatching { tool.preview(input, context) }.getOrNull()?.copy(status = StepStatus.Running) ?: Step(StepKind.Failed, listOf(call.name), status = StepStatus.Running)

    /** What the AI is told of a change whose outcome never came. */
    private fun unanswered(preview: Step) = ToolOutcome(
        ok = false,
        text = "The change didn't answer in time, so it may or may not have been made. Read the map before changing it again.",
        changed = false,
        step = preview.copy(status = StepStatus.Failed, failure = StepFailure.TookTooLong),
    )

    /** Puts `outcome` in the turn: its step, the maps it changed and made, and its result for the AI. */
    private suspend fun recorded(id: String, index: Int, call: ToolCall, outcome: ToolOutcome, connection: Connection, context: Calls): ToolResult {
        val status = when (outcome.step.status) {
            StepStatus.Running -> if (outcome.ok) StepStatus.Done else StepStatus.Failed
            else -> outcome.step.status
        }

        val step = outcome.step.copy(status = status)
        putStep(id, TurnStep(call.id, index, step))

        if (outcome.changes.isNotEmpty()) {
            changeTurn(id) { turn ->
                outcome.changes.fold(turn) { changed, mapChange ->
                    val earlier = changed.changes.firstOrNull { it.mapId == mapChange.mapId }

                    // What a link wrote into a map the turn hasn't changed or made is no change of the turn's.
                    if (mapChange.follows && earlier == null) {
                        return@fold changed
                    }

                    val before = context.before(mapChange.mapId)
                    // The map made for this question, still as New map made it before the turn's first change to it (a version kept of
                    // anything else, the person's own edits): Undo sends it to the trash, as one the turn made, while it's as the turn left it.
                    val madeForIt = mapChange.mapId == turn.place.mapId && before != null && madeFor[turn.id] == before.revision

                    // Each change must start where the last left the map, the first where the version kept had it.
                    val change = when {
                        earlier != null -> earlier.copy(after = mapChange.after, unbroken = earlier.unbroken?.let { unbroken -> mapChange.before?.let { unbroken && it == earlier.after } })
                        // Made in this turn: no "before", and Undo sends it to the trash while it's unchanged.
                        mapChange.made -> TurnChange(mapChange.mapId, version = null, before = null, after = mapChange.after, unbroken = true, made = true)
                        else -> {
                            // A map with nothing kept before starts its chain at this change.
                            val unbroken = if (before == null) true else mapChange.before?.let { it == before.revision }
                            TurnChange(mapChange.mapId, before?.version, before?.revision, mapChange.after, unbroken, made = madeForIt)
                        }
                    }

                    changed.copy(changes = changed.changes.filterNot { it.mapId == mapChange.mapId } + change)
                }
            }
        }

        // A map this conversation made it changes without asking.
        if (outcome.ok && step.kind in MAKES && step.mapId != null) {
            change(id) { it.copy(made = it.made + step.mapId, touched = it.touched + step.mapId) }
        }

        return ToolResult(call.id, call.name, outcome.text, outcome.attachments, isError = !outcome.ok)
    }

    /** Whether `approval` needs asking: never for a map this conversation made, nor again for one the person let it change. */
    private fun asks(id: String, approval: Approval): Boolean = when (approval) {
        is Approval.ChangeOtherMap -> conversation(id)?.let { approval.mapId !in it.made && approval.mapId !in it.approved } ?: true
        is Approval.SendUncleaned, is Approval.GoOn -> true
    }

    /** Asks the person `approval`, and waits for their answer. */
    private suspend fun ask(id: String, callId: String, approval: Approval): Boolean {
        // A question may wait a day: nothing of the key waits with it.
        makers.dropped()
        val answer = CompletableDeferred<Boolean>()
        questions[id] = answer
        changeRunning(id) { it.copy(question = Question(callId, approval)) }

        try {
            return answer.await()
        } finally {
            questions.remove(id, answer)
            changeRunning(id) { it.copy(question = null) }
        }
    }

    /**
     * `messages` as `connection`'s AI takes them, for this request alone:
     * the conversation keeps every file as the person added it, so it keeps
     * its name, its pair and its place whichever model it goes on with. A
     * file the model takes goes; a PDF goes as its first pages' pictures to
     * one that sees pictures but doesn't read PDFs, saying so; any other file
     * stays behind, its words saying it wasn't sent, as a picture does to a
     * model that doesn't see pictures, after the model was switched.
     */
    private suspend fun forThe(connection: Connection, messages: List<ChatMessage>): List<ChatMessage> {
        connection.maker ?: return messages

        return messages.map { message ->
            when (message) {
                is ChatMessage.User -> sent(connection, message.attachments, inToolResult = false).let { (files, notes) -> message.copy(text = withNotes(message.text, notes), attachments = files) }

                is ChatMessage.ToolResults -> message.copy(
                    results = message.results.map { result -> sent(connection, result.attachments, inToolResult = true).let { (files, notes) -> result.copy(text = withNotes(result.text, notes), attachments = files) } },
                )

                is ChatMessage.Assistant -> message
            }
        }
    }

    /**
     * What of `attachments` goes to `connection`'s AI, in what the person
     * asks or, `inToolResult`, in a tool's result, and what's said in place
     * of what doesn't, or of a PDF that goes as its pages.
     */
    private suspend fun sent(connection: Connection, attachments: List<Attachment>, inToolResult: Boolean): Pair<List<Attachment>, List<String>> {
        if (attachments.isEmpty()) {
            return attachments to emptyList()
        }

        val files = mutableListOf<Attachment>()
        val notes = mutableListOf<String>()

        for (attachment in attachments) {
            when {
                !connection.reads(attachment.mediaType, inToolResult) -> notes += notSent(attachment)
                attachment.isPdf && !connection.readsPdfs -> pagesOf(attachment).let { pictures ->
                    if (pictures.isEmpty()) {
                        notes += notSent(attachment)
                    } else {
                        files += pictures
                        notes += "[“${attachment.name}” goes as pictures of its first ${pictures.size} pages, as this AI doesn't read PDFs.]"
                    }
                }

                else -> files += attachment
            }
        }

        return files to notes
    }

    /** `text`, with `notes` after it. */
    private fun withNotes(text: String, notes: List<String>): String = (listOf(text) + notes).filter { it.isNotBlank() }.joinToString("\n\n")

    /** `pdf`'s first pages as pictures, drawn the first time they're asked for; none when it can't be drawn. */
    private suspend fun pagesOf(pdf: Attachment): List<Attachment> {
        pages[pdf]?.let { return it }

        val drawn = try {
            pdfPages.pictures(pdf)
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (unrendered: Exception) {
            emptyList()
        }

        pages[pdf] = drawn
        return drawn
    }

    /** Ends conversation `id`'s turn as `end`, every call it made answered, and keeps it (unless it was dropped meanwhile). */
    private suspend fun end(id: String, end: TurnEnd, error: AssistantError? = null) {
        // Try again goes on with a failed turn, still on the map made for it.
        if (end != TurnEnd.Failed) {
            lastTurn(id)?.let { madeFor -= it.id }
        }

        makers.dropped()

        // Ended and no longer running in one change: no panel, and no question asked right then, sees the turn ended
        // while it still holds the maps it changed, or its Stop.
        current.update { state ->
            state.withLastTurn(id) { turn -> turn.closed(CALL_NOT_MADE).copy(end = turn.end ?: end, error = error) }.copy(running = state.running - id)
        }

        write(id)

        // Ended where no panel shows it, as after its map was left: it goes from memory, its files with it, and is read again when it's opened.
        leaveIfIdle(id)
    }

    /** Keeps conversation `id` as it is now, or deletes what was kept of it once it's private; never one not begun. */
    private suspend fun write(id: String) = withContext(NonCancellable) {
        val kept = writing.withLock {
            val conversation = current.value.conversations[id]?.takeIf { it.turns.isNotEmpty() } ?: return@withLock null

            val written = try {
                store.write(conversation)
                true
            } catch (failed: Exception) {
                // A full storage doesn't stop the turn: the conversation is kept at its next change.
                false
            }

            if (written) {
                unwritten -= id
            } else {
                unwritten += id
            }

            if (conversation.private) {
                current.update { state -> state.copy(kept = state.kept.mapValues { (_, list) -> list.filter { it.id != id } }) }
            }

            // A private conversation is never on the phone: memory, which holds it, is as far as it's kept.
            conversation.takeIf { written || it.private }
        }

        kept?.turns?.forEach { turn ->
            try {
                toKeep.remove(turn.id)?.second?.invoke()
            } catch (failed: Exception) {
                Logs.warn(TAG, "What was to follow a question being kept failed: ${failed.javaClass.simpleName}")
            }
        }
    }

    /** Conversation `id` named map `mapId`: a private map's id says its title, so the conversation is private from now on, and what was kept of it goes. */
    private fun privateIfNamed(id: String, mapId: String) {
        if (!privateMaps.knownPrivate(mapId) || conversation(id)?.private != false) {
            return
        }

        change(id) { it.copy(private = true) }
        scope.launch { write(id) }
    }

    private fun conversation(id: String): Conversation? = current.value.conversations[id]

    /** The time now, in milliseconds since 1970, by the session's clock. */
    private fun now(): Long = clock().toInstant().toEpochMilli()

    private fun lastTurn(id: String): Turn? = conversation(id)?.turns?.lastOrNull()

    private fun change(id: String, change: (Conversation) -> Conversation) {
        current.update { state -> state.withConversation(id, change) }
    }

    private fun changeTurn(id: String, change: (Turn) -> Turn) {
        current.update { state -> state.withLastTurn(id, change) }
    }

    private fun changeRunning(id: String, change: (Running) -> Running) {
        current.update { state -> state.running[id]?.let { state.copy(running = state.running + (id to change(it))) } ?: state }
    }

    /**
     * Makes map `mapId` one conversation `id`'s turn changes, unless another
     * conversation's turn works on it ([AssistantState.workingOn]): whether
     * it's this turn's now. Both are checked and kept at once, so two turns
     * never both take one map.
     */
    private fun claim(id: String, mapId: String): Boolean {
        var claimed = false

        current.update { state ->
            // The update may run again on contention: what counts is its last run.
            claimed = false
            val running = state.running[id] ?: return@update state

            if (state.workingOn(mapId).any { it != id }) {
                state
            } else {
                claimed = true
                state.copy(running = state.running + (id to running.copy(changing = running.changing + mapId)))
            }
        }

        return claimed
    }

    /** Puts `step` in the turn, in place of the one its call had: a step that names a private map makes the conversation private first. */
    private fun putStep(id: String, step: TurnStep) {
        step.step.mapId?.let { privateIfNamed(id, it) }

        changeTurn(id) { turn ->
            val at = turn.steps.indexOfFirst { step.callId != null && it.callId == step.callId }
            turn.copy(steps = if (at < 0) turn.steps + step else turn.steps.toMutableList().also { it[at] = step })
        }
    }

    /** Adds `results` to the answer's results, starting them when there are none yet. */
    private fun results(id: String, results: List<ToolResult>) {
        changeTurn(id) { turn ->
            when (val last = turn.messages.lastOrNull()) {
                is ChatMessage.ToolResults -> turn.copy(messages = turn.messages.dropLast(1) + ChatMessage.ToolResults(last.results + results.filter { result -> last.results.none { it.callId == result.callId } }))
                else -> turn.copy(messages = turn.messages + ChatMessage.ToolResults(results))
            }
        }
    }

    /** What a turn's calls use besides their input: the turn's place and allowances, its versions before changes, and the conversation. */
    private inner class Calls(private val id: String, override val place: TurnPlace, private val reach: Reach, private val connection: Connection) : ToolCallContext {
        // What the turn may do now, as the person last let it ([Reach]). A conversation that has read a private map has no web from then on,
        // in this turn too: no page, no search, and no new web address on a map.
        override val allowances: Allowances get() = reach.allowances.let { allowed -> if (conversation(id)?.private == true) allowed.copy(web = false) else allowed }

        override fun reads(mediaType: String): Boolean = connection.reads(mediaType, inToolResult = true)

        private val befores = ConcurrentHashMap<String, BeforeChange>()
        private val keeping = Mutex()

        override val turn: TurnKey? get() = current.value.running[id]?.let { TurnKey(id, it.turnId) }

        // Once per map per turn: later calls get the version the first one kept. A map another conversation's turn works on
        // isn't changed ([MapTaken]); one that isn't is this turn's until it ends.
        override suspend fun beforeChanging(mapId: String): BeforeChange {
            take(mapId)

            return keeping.withLock {
                befores[mapId] ?: keepVersion(mapId).also { befores[mapId] = it }
            }
        }

        override fun take(mapId: String) {
            if (!claim(id, mapId)) {
                throw MapTaken(mapId)
            }
        }

        override fun taken(mapId: String): Boolean = current.value.workingOn(mapId).any { it != id }

        fun before(mapId: String): BeforeChange? = befores[mapId]

        override fun touched(mapId: String, changed: Boolean, private: Boolean) {
            val before = conversation(id)?.private

            // Changed or made, as a new map is, which no other turn has: the turn's until it ends.
            if (changed) {
                changeRunning(id) { it.copy(changing = it.changing + mapId) }
            }

            change(id) { it.copy(touched = it.touched + mapId, private = it.private || private) }

            // Turned private: what was kept of it from before goes now, not at its next change.
            if (private && before == false) {
                scope.launch { write(id) }
            }
        }

        override fun seen(address: String): Boolean = conversation(id)?.brought(address) == true

        // The person's own files, each by the name the AI knows it by, paired by that name.
        override fun files(): List<AddedFile> = conversation(id)?.turns.orEmpty().flatMap { it.asked.added }

        override val private: Boolean get() = conversation(id)?.private == true

        override fun approved(mapId: String): Boolean = conversation(id)?.let { mapId in it.approved || mapId in it.made } == true
    }

    /** What both allow: what a turn may still do once the person changed what they let it. */
    private fun Allowances.within(other: Allowances): Allowances = Allowances(
        readOtherMaps = readOtherMaps && other.readOtherMaps,
        changeOtherMaps = changeOtherMaps && other.changeOtherMaps,
        web = web && other.web,
        privateMaps = privateMaps && other.privateMaps,
    )

    private companion object {
        /** The steps of calls that made a map, which names it. */
        val MAKES = setOf(StepKind.MadeMap, StepKind.SplitMap)
    }
}

/**
 * What a request's answer has sent so far, as it streams: its words and
 * the summary of its thinking, each with the key masked ([SaidSoFar]), and
 * how much came. The stream adds to it as each piece comes, and the panel is shown
 * it now and then ([now]), from another thread, maybe.
 */
private class Heard(key: Secret) {
    /** What the panel shows of it. */
    class Now(val answer: String, val thinking: String, val thinkingSince: Long?, val received: Long)

    private val words = SaidSoFar(key)
    private val thinking = SaidSoFar(key)
    private var thinkingSince: Long? = null

    /** How many characters came, its reasoning and calls included ([Running.received]). */
    @Volatile
    var count = 0L
        private set

    /** Whether anything at all came that the panel shows: words, reasoning, a call or a search. */
    @Volatile
    var anything = false
        private set

    @Synchronized
    fun said(text: String) {
        words.append(text)
        came(text.length)
    }

    /** Raw reasoning counts, and goes back to the maker with the answer, as its client keeps it, but it's never shown. */
    @Synchronized
    fun thought(event: TurnEvent.Thinking, now: Long) {
        if (event.summary) {
            thinking.append(event.text)
        }

        thinkingSince = thinkingSince ?: now
        came(event.text.length)
    }

    @Synchronized
    fun came(characters: Int) {
        count += characters
        anything = true
    }

    @Synchronized
    fun now(): Now = Now(words.toString(), thinking.toString(), thinkingSince, count)

    @Synchronized
    fun kept(): String = words.kept()
}

/** A change of map `mapId` the turn can't make: another conversation's turn works on that map ([AssistantState.workingOn]). */
internal class MapTaken(val mapId: String) : Exception()

/** This state with conversation `id` changed by `change`; as it is when there's no such conversation, as after it was dropped. */
private fun AssistantState.withConversation(id: String, change: (Conversation) -> Conversation): AssistantState =
    conversations[id]?.let { copy(conversations = conversations + (id to change(it))) } ?: this

/** This state with conversation `id`'s last turn changed by `change`; as it is when it has none. */
private fun AssistantState.withLastTurn(id: String, change: (Turn) -> Turn): AssistantState =
    withConversation(id) { conversation -> conversation.turns.lastOrNull()?.let { conversation.copy(turns = conversation.turns.dropLast(1) + change(it)) } ?: conversation }
