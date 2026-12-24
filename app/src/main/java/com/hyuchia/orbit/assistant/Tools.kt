package com.hyuchia.orbit.assistant

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A tool as the AI sees it: what Orbit's `map-tools.json` holds for each map tool, and what the app's own tools declare. */
data class ToolDefinition(
    val name: String,
    val description: String,

    /** The input, as JSON Schema: an object schema. */
    val inputSchema: JsonObject,

    val readOnly: Boolean,
    val destructive: Boolean,
)

/**
 * Where a turn happens, fixed when it starts: the map it started on, if any, the idea in focus, and the idea the
 * conversation is about. A call that names no map works on [mapId] wherever the person has gone since, never on
 * whichever map is on screen by then; on Home ([mapId] null), a call that names no map is refused, asking for one.
 */
data class TurnPlace(val mapId: String?, val focusId: String?, val subjectId: String?)

/**
 * What the person lets the assistant do (Settings → Assistant), and whether private maps are in, as the turn starts.
 * A tool that reaches a private map still checks that private maps are unlocked when it runs, and the engine stops a
 * turn that touched one as soon as they lock.
 */
data class Allowances(
    val readOtherMaps: Boolean,
    val changeOtherMaps: Boolean,
    val web: Boolean,
    val privateMaps: Boolean,
)

/** A map's text at one moment, by its hash: what Undo compares to know whether a map changed since. */
@JvmInline
value class Revision(val hash: String)

/** What a turn keeps of a map before its first change to it: the version kept in its history, if it could be, and its revision then. */
data class BeforeChange(
    val mapId: String,

    /** The history version "Before the assistant's changes", which Undo restores; null when it couldn't be kept, and then there's no Undo. */
    val version: String?,

    val revision: Revision,
)

/**
 * A map a call changed, and its revision once the change was saved: the
 * turn's Undo is offered while the map is still at its last one. `before`
 * is the revision the change was made on, when the tool knows it: a change
 * that didn't start where the turn's last one left the map means something
 * else changed it in between, and the turn's Undo would take that back too.
 * A map the call `made` has no "before": Undo sends it to the trash while
 * it's still at `after`. A change that `follows` counts only on a map the
 * turn changed or made already: what a link wrote into the map it leads to
 * (its id, an idea's anchor), which another map's Undo keeps anyway, but
 * which would leave a map of the turn's no longer as the turn left it.
 */
data class MapChange(val mapId: String, val after: Revision, val before: Revision? = null, val made: Boolean = false, val follows: Boolean = false)

/** Turn `turnId` of conversation `conversationId`: which one a call is of, as a map it opens says ([AssistantOpening.turn]). */
data class TurnKey(val conversationId: String, val turnId: String)

/**
 * The turn a call is made in, for the call to know when it stopped: the
 * engine waits for a change call under way however the turn ends, out of
 * Stop's reach, so the call's own coroutine never hears of it
 * ([ensureGoing]).
 */
class TurnGoing(val turn: Job) : AbstractCoroutineContextElement(TurnGoing) {
    companion object Key : CoroutineContext.Key<TurnGoing>
}

/**
 * Throws [kotlinx.coroutines.CancellationException] once this call's turn
 * has stopped ([TurnGoing]), or its own coroutine was cancelled: a change
 * checks it last before it's sent, so Stop keeps back every change that
 * hasn't gone yet, and none that has.
 */
suspend fun ensureGoing() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[TurnGoing]?.turn?.ensureActive()
}

/** What a tool call can use besides its input. */
interface ToolCallContext {
    val place: TurnPlace
    val allowances: Allowances

    /**
     * Keeps a version of `mapId` before the turn's first change to it ("Before the assistant's changes") and says what
     * it kept; later calls in the turn get the same answer without keeping another.
     */
    suspend fun beforeChanging(mapId: String): BeforeChange

    /**
     * Makes map `mapId` this turn's to change, as [beforeChanging] does, without keeping a version of it: for a map a
     * change writes into on its way, as a link writes the id it's linked by. Throws when another conversation's turn
     * works on that map.
     */
    fun take(mapId: String) = Unit

    /** Whether another conversation's turn works on map `mapId` now, so this turn can't change it. */
    fun taken(mapId: String): Boolean = false

    /** Records that this turn read or changed `mapId`, for the turn's Undo and for keeping private conversations out of storage. */
    fun touched(mapId: String, changed: Boolean, private: Boolean)

    /**
     * Whether `address` appeared, exactly as written, in this conversation: from the person, a map or a file it read, a
     * search's results, or a page already read. Orbit fetches nothing else the AI names (a page, or a picture, video,
     * sound or embed set on an idea), so text the AI read can't make it send a map's contents to a site of its choosing.
     */
    fun seen(address: String): Boolean

    /** The files the person added to this conversation, the latest last: what a tool can put on an idea. */
    fun files(): List<AddedFile> = emptyList()

    /** Whether the AI connected takes a file of `mediaType` in a tool's result, as a PDF goes to it (a document, or its pages' pictures), or a picture. */
    fun reads(mediaType: String): Boolean = false

    /**
     * Whether the conversation is private now: on, or having read or changed,
     * a private map, in any turn. Every map it makes is private then.
     */
    val private: Boolean get() = false

    /** Whether the person said this conversation may change map `mapId`, or the conversation made it: it isn't asked about again. */
    fun approved(mapId: String): Boolean = false

    /** The turn the call is of: a map it opens goes on in that turn's conversation, and no other's. */
    val turn: TurnKey? get() = null
}

/**
 * A file the person added to a conversation: `name`, the one Orbit gave the
 * AI, which the AI finds it by and is ever told; and `own`, the person's own
 * file, as they added it (never the AI's copy), with its own name, which
 * stays on the phone and goes with it onto an idea.
 */
class AddedFile(val name: String, val own: Attachment)

/** What kind of file Orbit can't clean, which picks the sentence saying what it may carry (an author, a place, dates…). */
enum class UncleanedKind {
    Picture,
    Video,
    Audio,
    Document,
    Other,
}

/** A question the person answers before a call runs: typed, so the panel words it in each of the app's languages. */
sealed interface Approval {
    /**
     * Changing, or removing ideas from, a map other than the turn's own: asked once per conversation for each map, by
     * its id, and never for a map this conversation made.
     */
    data class ChangeOtherMap(val mapId: String, val mapTitle: String) : Approval

    /** Sending a file Orbit can't clean to the AI: an idea's file, or one added to the conversation. */
    data class SendUncleaned(val fileName: String, val kind: UncleanedKind) : Approval

    /**
     * Going on with a turn that has taken `tokens` so far, past another
     * [TURN_TOKEN_BUDGET] of them: asked between its requests, before the
     * next one, never before a call.
     */
    data class GoOn(val tokens: Long) : Approval
}

/** Where a step is: running, done, or why it isn't. */
enum class StepStatus {
    Running,
    Done,

    /** The call couldn't be carried out: its outcome's text says why. */
    Failed,

    /** The person answered no to its question: nothing was done. */
    Declined,

    /** Stop came first: nothing was done, or what was is recorded as it landed. */
    Stopped,
}

/** What the conversation shows for a call: typed, so the panel words it in each of the app's languages. */
data class Step(
    val kind: StepKind,

    /** The names its sentence needs: an idea's or a map's title, a search's words, a file's or page's name. */
    val names: List<String> = emptyList(),

    /** How many ideas, results or pages. */
    val count: Int? = null,

    /** The map a tap opens or flies over. */
    val mapId: String? = null,

    /** The ideas the call added, changed or showed, which a tap flies to. */
    val nodeIds: List<String> = emptyList(),

    val status: StepStatus = StepStatus.Done,

    /** Why a failed step didn't work, when its tool knows: said under it in the app's words, never in those the AI was told. */
    val failure: StepFailure? = null,

    /** The ideas the call gave new ids, as a new title does, from the old to the new: the turn counts each idea once across them. */
    val renamed: Map<String, String> = emptyMap(),

    /** The ids every idea a removal took had, the ones under it included: the turn counts an idea it added, then removed, as none. Empty when a removal didn't say. */
    val removed: List<String> = emptyList(),
)

/** Why a step didn't work, as the conversation says it under the step. The AI is told more, in its own words. */
enum class StepFailure {
    /** Orbit's page didn't answer in time, or the call was given up on. */
    TookTooLong,

    /** Orbit's page stopped, closed or didn't load: another try can work. */
    Interrupted,

    /** Orbit's page ran the call and couldn't carry it out, which another try repeats, or the WebView is too old for maps. */
    CouldNotDo,

    /** No map has that id, or the map is out of the turn's reach, as a locked private map is: the same either way. */
    MapNotHere,

    /** The map's file can't be read. */
    MapUnreadable,

    /** What the person lets the assistant do doesn't take it: working on other maps, changing them, or the web. */
    NotAllowed,

    /** The change couldn't be made: a newer Orbit keeps the maps, the storage didn't take it, or the map kept changing. */
    MapNotChanged,

    /**
     * The map can't change now: it's presented, studied, sketched on, edited as text, an earlier version of it is on
     * show, Orbit can only show it, or another conversation's turn is changing it.
     */
    MapLocked,

    /** No idea of the map has the id or title the call gave, or the one it had was removed. */
    NoSuchIdea,

    /** The call named an idea more than one has the title of, or an id that named two ideas in the turn. */
    UnclearIdea,

    /** The idea the call named is on another map than the one it's for. */
    IdeaOnAnotherMap,

    /** The call left out something it needs: the map, the idea, what to change, where to move it. */
    LeftOut,

    /** The call gave something Orbit doesn't take: a field it doesn't have, a value of the wrong kind, a date that isn't one, a color that isn't one. */
    NotTaken,

    /** The ideas add_nodes was given aren't written as Orbit reads them. */
    OutlineUnreadable,

    /** The change would leave the map in a shape it can't take: the center moved or removed, an idea under itself or one of its own. */
    CantArrange,

    /** The map has to be on screen for that, and isn't. */
    NotOnScreen,

    /** A web address the call gave didn't come into the conversation from outside the AI. */
    AddressNotSeen,

    /** The turn has added or read as many web addresses as a turn may. */
    TooManyAddresses,

    /** What a web address holds couldn't be had: the site didn't answer, refused, or isn't on the public internet. */
    WebUnreachable,

    /** No file the person added to the conversation has that name. */
    NoSuchFile,

    /** Orbit has no tool by the name the AI called. */
    NoSuchTool,
}

/** What a step did, which picks its icon and sentence. */
enum class StepKind {
    ReadMap,
    FoundIdeas,
    ReadIdea,
    AddedIdeas,
    ChangedIdea,

    /** An idea given an icon, or one taken off it: its names are its title, then the icon, empty once it's gone. */
    ChangedIcon,

    /** An idea's status set or taken off, and nothing else of it changed: its names are its title, the status now and the one it had, each empty for none. */
    MarkedIdea,

    /** An idea's priority set or taken off, alone: its names are its title, the priority now and the one it had. */
    ChangedPriority,

    /** An idea's date set or taken off, alone: its names are its title, the date now (`2026-11-20`, or with a time, `2026-11-20 09:30`) and the one it had. */
    ChangedDate,

    MovedIdea,

    /** An idea moved among its siblings, under the same parent: its names are its title, then the parent's, and its count its place there (0 for first). */
    PlacedIdea,

    ReorderedIdeas,
    RemovedIdea,
    ShowedIdea,
    ListedMaps,
    SearchedMaps,
    MadeMap,
    OpenedMap,
    LinkedMaps,
    SplitMap,
    SearchedWeb,
    ReadPage,
    ReadFile,
    LookedAtPicture,
    AttachedFile,
    SetPicture,

    /** A call to a tool Orbit doesn't have, or one it couldn't make sense of. */
    Failed,
}

/**
 * A picture or document going to the AI, already cleaned and sized; or the
 * person's own file kept beside a question (`ChatMessage.User.originals`),
 * which `sentAs` pairs with its copy for the AI by the name Orbit gave that
 * copy, so no file is ever taken for another, nor named by its own name to
 * the AI, whatever went missing from either list.
 */
class Attachment(val name: String, val mediaType: String, val bytes: ByteArray, val sentAs: String? = null)

/** What a call did: for the AI, and for the conversation. */
data class ToolOutcome(
    /** False when the call couldn't be carried out: nothing changed, and [text] says why and what to send instead. */
    val ok: Boolean,

    /** What to tell the AI. */
    val text: String,

    val changed: Boolean,
    val step: Step,

    /** Pictures and documents to show the AI with the result. */
    val attachments: List<Attachment> = emptyList(),

    /** The maps the call changed, each with its revision once saved: what the turn's Undo checks. */
    val changes: List<MapChange> = emptyList(),
)

/** A tool the assistant can call: one of Orbit's map tools, or one of the app's own. */
interface AssistantTool {
    val definition: ToolDefinition

    /**
     * What the conversation shows while this call runs ("Searching the web for ‘Oaxaca’…"), before it has an outcome:
     * its kind and names, with [StepStatus.Running]. The engine shows the same step as declined or stopped when the call
     * doesn't run.
     */
    fun preview(input: JsonObject, context: ToolCallContext): Step

    /** The question to ask before this call, or null to run it straight away. */
    suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? = null

    /**
     * Carries out the call. Never throws for a call the AI got wrong: `ok = false` and the text say what to send
     * instead. Cancellation goes through, except that a change already sent to a map is waited for, so the outcome says
     * what landed.
     */
    suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome
}

/** The tools a turn offers, by where it happens and what the person allows; made for each turn, so a tool may keep what the turn has seen. */
fun interface ToolSet {
    fun tools(place: TurnPlace, allowances: Allowances): List<AssistantTool>

    /**
     * The tools as [tools] makes them, keeping what the turn has done in
     * `memory`: a turn makes its tools again when the person narrows what it
     * may do, and they go on from what the ones before them counted and saw.
     */
    fun tools(place: TurnPlace, allowances: Allowances, memory: TurnMemory): List<AssistantTool> = tools(place, allowances)
}

/**
 * What a turn's tools keep for the whole turn, made once for it: the web
 * pages it fetched and the web addresses it added to maps, which its limits
 * count, and the ideas it saw on each map, so tools made again for less
 * keep counting where the ones before them left off.
 */
class TurnMemory {
    internal val pages = TurnPages()

    internal val addresses = TurnAddresses()

    internal val seen = MapTools.SeenIds()
}
