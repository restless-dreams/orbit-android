package com.hyuchia.orbit.map

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.PendingShares
import com.hyuchia.orbit.R
import com.hyuchia.orbit.SharedFiles
import com.hyuchia.orbit.assistant.Revision
import com.hyuchia.orbit.assistant.ScreenIdea
import com.hyuchia.orbit.assistant.ScreenMapTools
import com.hyuchia.orbit.assistant.ScreenSplit
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.AsTheyAreFiles
import com.hyuchia.orbit.data.Backlink
import com.hyuchia.orbit.data.Checkpoint
import com.hyuchia.orbit.data.CopiedMedia
import com.hyuchia.orbit.data.FileChanged
import com.hyuchia.orbit.data.IdeaDate
import com.hyuchia.orbit.data.LinkResult
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.MAP_LINK_SCHEME
import com.hyuchia.orbit.data.MEDIA_DIRECTORY
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.MediaRefusedException
import com.hyuchia.orbit.data.MediaSummary
import com.hyuchia.orbit.data.ScreenLinking
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.data.Uncleaned
import com.hyuchia.orbit.data.VersionReason
import com.hyuchia.orbit.data.WriteResult
import com.hyuchia.orbit.data.requireRoom
import com.hyuchia.orbit.media.GalleryItem
import com.hyuchia.orbit.media.MediaKind
import com.hyuchia.orbit.media.SoundState
import com.hyuchia.orbit.media.galleryOf
import com.hyuchia.orbit.media.indexOf
import com.hyuchia.orbit.media.soundOf
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.AudienceCommand
import com.hyuchia.orbit.page.CheckedMap
import com.hyuchia.orbit.page.CopiedIdea
import com.hyuchia.orbit.page.FoundIdea
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.page.ImportedFile
import com.hyuchia.orbit.page.KeptText
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.LinkedIdea
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.MapInsets
import com.hyuchia.orbit.page.MapMessage
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapPage
import com.hyuchia.orbit.page.MapPrinter
import com.hyuchia.orbit.page.MapSettings
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PageSizes
import com.hyuchia.orbit.page.PastedIdeas
import com.hyuchia.orbit.page.PictureRequest
import com.hyuchia.orbit.page.PlannedSplit
import com.hyuchia.orbit.page.PrintRequest
import com.hyuchia.orbit.page.SplitMade
import com.hyuchia.orbit.page.ViewMode
import com.hyuchia.orbit.page.WebPage
import com.hyuchia.orbit.page.mapBaseUrl
import com.hyuchia.orbit.present.Audience
import com.hyuchia.orbit.present.BrowserRoom
import com.hyuchia.orbit.privacy.PrivateView
import com.hyuchia.orbit.privacy.conceals
import com.hyuchia.orbit.reminders.anchorForDate
import com.hyuchia.orbit.reminders.ideaAmong
import com.hyuchia.orbit.sketch.SketchSession
import com.hyuchia.orbit.study.NEW_CARDS_A_DAY
import com.hyuchia.orbit.study.StudyControl
import com.hyuchia.orbit.study.noteCards
import com.hyuchia.orbit.ui.AsTheyAreChoice
import com.hyuchia.orbit.ui.NoteCheck
import com.hyuchia.orbit.ui.fileName
import com.hyuchia.orbit.ui.isWebPicture
import com.hyuchia.orbit.ui.noteBoxOn
import com.hyuchia.orbit.ui.pictureAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether a save the page made at `revision` (null from a page before
 * revisions) was made on text older than the screen's `generation`.
 */
internal fun isStale(revision: Int?, generation: Int): Boolean = revision != null && revision != generation

/** How far back undo goes. */
private const val HISTORY = 100

/**
 * How much text undo keeps, all its versions together: about 8 MB in
 * memory. A big map goes back fewer steps, but always one.
 */
private const val HISTORY_CHARACTERS = 4_000_000

/** Lets the oldest of undo's `versions` go while there are more than `limit`, or more text than `characters` in more than one. */
internal fun trimUndo(versions: ArrayDeque<String>, limit: Int = HISTORY, characters: Int = HISTORY_CHARACTERS) {
    var total = versions.sumOf { it.length }

    while (versions.size > limit || versions.size > 1 && total > characters) {
        total -= versions.removeFirst().length
    }
}

/** Why a page failed a job that it never had, or can't do any more as it stopped: what was copied for a paste goes again. */
private val NEVER_PASTED = setOf(PageException.Kind.TooOld, PageException.Kind.DidNotLoad, PageException.Kind.Stopped)

/** How long a map waits to hear what the screen covers before drawing anyway. */
private const val INSETS_WAIT_MILLISECONDS = 1_000L

/** How long after a save the storage couldn't take the map's changes are tried again, while they're still unsaved. */
private const val SAVE_RETRY_MILLISECONDS = 15_000L

/** How many times changes the storage couldn't take are tried again once their map has closed: ten minutes' worth, while Orbit runs. */
private const val CLOSED_SAVE_TRIES = 40

/** How long leaving a map waits for the page to keep what was being typed. */
private const val FINISH_EDITING_MILLISECONDS = 1_000L

/** The kind of the page's save of a call of the assistant's map tools. */
private const val KIND_ASSISTANT = "assistant"

/** How many times a share whose page stopped as it was added is tried: one that stops the next page too may be what stops it. */
private const val MAP_SHARE_TRIES = 2

/** What the AI is told of a change whose save crossed another change to the map: it's in the map's history, not on the map. */
private const val SAVE_SET_ASIDE = "The map changed meanwhile (the person undid something, or a change came from elsewhere), so this change went into the map's history instead of onto the map. Read the map again before you change it."

/** What the AI is told of a change the screen didn't save, as the map can only be looked at by then: it's nowhere. */
private const val SAVE_NOT_TAKEN = "The map can't be changed right now, so this change wasn't saved. Read the map again before you change it."

/** What became of the page's save of a call of the assistant's: the map's text now, set aside into the map's history, or dropped. */
private enum class SaveFate { Taken, SetAside, Dropped }

/**
 * What became of a share the map took: added, for a save to hold; refused,
 * or nothing to add, which was said and lasts; to be taken again, as the
 * map can't take it now; or lost with its page, which stopped or didn't
 * answer before it said, taken again once ([MAP_SHARE_TRIES]).
 */
private enum class ShareTaken { Added, Refused, Again, Lost }

/**
 * Whether a save written with `result` is held, and so what it added: in the
 * map's file, its history, or the one it took to the trash. Not one the
 * storage didn't take, nor one refused, as text that would empty the map.
 */
private fun holdsSave(result: WriteResult): Boolean = result == WriteResult.Written || result == WriteResult.Changed || result == WriteResult.Missing

/**
 * How long a closing map waits for its page to answer, everything it said
 * before with it, before the page goes back; and as long again for it to
 * convert YAML typed in the source editor.
 */
private const val LAST_WORD_MILLISECONDS = 2_000L

/** A rehearsal shorter than this was stopped at once, and keeps nothing. */
private const val REHEARSAL_MINIMUM_MILLISECONDS = 3_000L

/** How long what links to a map is worked out after nothing shows it any more: a menu opened again soon has it at once. */
private const val BACKLINKS_KEPT_MILLISECONDS = 5_000L

/**
 * Map `id` on its screen: the page drawing it, what's said and done on it,
 * and its saving. It works with the maps, the app's settings and the rest of
 * the app it needs ([MapApp]), so a test can make one with its own.
 */
class MapViewModel(
    val id: String,
    private val maps: MapRepository,
    private val appSettings: SettingsRepository,
    private val app: MapApp,

    /**
     * A link's fragment the map opens at, followed from another map: the idea
     * with that anchor, else that Orbit id, else its center; [MapUi.fragment]
     * says which the page found.
     */
    fragment: String? = null,

    /** Opens at its center, in focus, rather than where it was left: a link to the whole map led here. */
    opensAtCenter: Boolean = false,

    /**
     * Without a fragment, the idea it opens at by its place and name: a link
     * from it to the map it was opened from, followed back from there ("Linked
     * from"); [MapUi.placed] says which the page found.
     */
    place: IdeaPlace? = null,
) : ViewModel() {
    private val state = MutableStateFlow(MapUi())
    private val events = Channel<MapEvent>(Channel.BUFFERED)

    val ui: StateFlow<MapUi> = state.asStateFlow()
    val effects: Flow<MapEvent> = events.receiveAsFlow()

    /** The page drawing the map, a WebView in the app; it stays with the map while the screen comes and goes. */
    var page: MapPage = app.takePage()
        private set

    /** Bumped when the page is replaced, so the screen shows the new one. */
    val pageGeneration = MutableStateFlow(0)

    private val moving = MutableStateFlow(0)

    /** Where the assistant last flew the map, following a turn, until the page says it's there: that flight isn't the person's. */
    private var assistantFlight: String? = null

    /** The assistant's map tools running on the page now: whatever the map does meanwhile (show_node's flight, an idea in focus renamed) is theirs. */
    private val assistantCalls = AtomicInteger(0)

    /**
     * How many times the person has moved the map or touched it: a tap, a
     * drag or a pinch on it, a key pressed on it, or a way to an idea from
     * the screen (the outline, search, a breadcrumb, a link, a step of the
     * assistant's). The assistant follows a turn's changes only while this
     * stays as it was when the turn began ([followTurns]).
     */
    val moves: StateFlow<Int> = moving.asStateFlow()

    /** The map as it is now. */
    private var markdown = ""

    /** The map's file as this screen last wrote or read it: a save is only written while the file is still that. */
    @Volatile
    private var written = ""

    /** The text a write is putting in the map's file, while it does: the file may be it already, before [written] is. */
    private var writing: String? = null

    private var deleted = false

    /**
     * Why the map as it is now can't be changed, as the page last said while
     * it drew it (see [ReadOnly]); null when it can. While an earlier version
     * is on show, the screen's `readOnly` is that version's, which a newer
     * Orbit may have made, and says nothing of the map as it is now: only a
     * lock the app put on the page (the map deleted, or kept by a newer
     * Orbit) is the map's then too. Closing goes by this one.
     */
    private var readOnlyNow: ReadOnly? = null
        set(value) {
            field = value
            // Under the storage's lock, the map's own reason is hidden, and nothing restored could be written there anyway.
            state.update { it.copy(restoresVersions = value != ReadOnly.Newer && value != ReadOnly.Storage) }
        }

    /** Whether the screen is going: what it writes from then on is its last. */
    @Volatile
    private var closing = false

    /** Whether one of the screen's last writes, as it went, found the map changed meanwhile and went into its history. */
    @Volatile
    private var keptAsideClosing = false

    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()

    /** Each step's number, beside it on the undo stack and the redo stack: it goes with its step from one to the other. */
    private val undoSteps = ArrayDeque<Long>()

    private val redoSteps = ArrayDeque<Long>()

    /** The number the last step to undo was given. */
    private var lastStep = 0L

    /** The ideas each step of undo renamed, which undo takes back and redo makes again. */
    private val undoRenames = UndoRenames()

    /** The saves being written one after another, until the screen goes: its newest text, and texts set aside, none of them lost. */
    private val saves = SaveQueue(viewModelScope, write = ::write, keepAside = ::keepAside)

    /**
     * Texts set aside that the map's history couldn't take, as its storage
     * was full, the oldest first: this screen holds their only copy, and
     * keeps them with its next try at saving (see [MapUi.unsaved]).
     */
    private val asidesNotKept = ArrayDeque<String>()

    /**
     * What the screen says once a text set aside is in the history, for the
     * texts that don't say the map changed elsewhere ([MapEvent.KeptInHistory]):
     * nothing for the text on screen as a version replaced it, which the
     * restore's own message covers, or that YAML Orbit couldn't make a map of.
     */
    private val asideWords = HashMap<String, MapEvent?>()

    /** Goes up whenever the screen catches up with a change made elsewhere: saves made before it aren't written. */
    private var generation = 0

    /** The trash as the screen opened the map: only a map deleted under its id since, not one there already, is this one, to keep a save in. */
    private val opened = maps.trashMark(id)

    /**
     * Why the next save keeps the map as it was in its history first, when
     * it does: the first one of a visit, the first after a change made
     * elsewhere, and the ones before big changes (an idea removed with the
     * ones under it, the text edited by hand). Null: one is kept every so
     * often while editing.
     */
    private var nextReason: VersionReason? = VersionReason.Opened

    private var theme: AppTheme? = null
    private var settings: MapSettings? = null
    private var insets = MapInsets()

    /** Done once the screen has said what it covers, so the map's first view fits around it from the start. */
    private val insetsKnown = CompletableDeferred<Unit>()

    private var loadedOnce = false

    /** The map before the source editor opened, to undo it in one step. */
    private var sourceStart: String? = null

    /** The fragment of the link the map opens at, until the page has drawn the map at it. */
    private var openingAt: String? = fragment

    /** Whether the map opens at its center, until the page has drawn it there: drawn again later, it opens where it was left. */
    private var openingAtCenter = opensAtCenter

    /** The idea the map opens at by its place, until the page has drawn the map at it. */
    private var openingPlace: IdeaPlace? = place

    /** How many saves the screen has made, to tell a split's from the ones before it ([SplitWrite]). */
    private var saveCount = 0

    /** The newest save in the map's file, or in its history: the shares added before it are held there. */
    private var settledSave = 0

    /** Where this screen takes shares from ([takeShares]). */
    private var sharesFrom: PendingShares? = null

    /** The shares this screen took, by id, each with the number of the save that holds it once it's added (null until then). */
    private val sharesTaken = mutableMapOf<String, Int?>()

    /** How many times a page said it's ready: a share whose page stopped as it was added is taken again by the next. */
    private val pagesReady = MutableStateFlow(0)

    /** A branch being made a map of its own: one at a time. */
    private var splitting = false

    /** The split's change to this map, while it waits to hear how its write went. */
    private var splitWrite: SplitWrite? = null

    /** The latest branches made maps of their own here, for their Undo and Redo, the latest last. */
    private val splits = ArrayDeque<SplitRecord>()

    /** Undo and Redo of splits, one after the other. */
    private val splitWork = Mutex()

    /** The writes of texts an Undo of a split brought back, waited for before the split's map goes to the trash. */
    private val restoreWaits = ArrayList<WriteWait>()

    /** The writes of a talk's changes, waited for before their ideas count as joined (see [SpokenIdeas]). */
    private val talkWrites = ArrayList<WriteWait>()

    /** The map's link id and anchors, kept as earlier text comes back (see [LinkKeeping]). */
    private val linkKeeping = LinkKeeping()

    /** Links made to this map while it shows here are written through its page, on the map as the screen has it (see [ScreenLinking]). */
    private val screenLinking = object : ScreenLinking {
        override suspend fun text(): String = withContext(Dispatchers.Main) { markdown }

        override suspend fun link(edit: LinkEdit): LinkedIdea = withContext(Dispatchers.Main) { linkThroughPage(edit) }
    }

    /** The assistant's map tools run on this map through its page while it shows here, each change saved as any edit (see [ScreenMapTools]). */
    private val screenTools = object : ScreenMapTools {
        override suspend fun text(): String? = withContext(Dispatchers.Main) { markdown.takeIf { state.value.ready } }

        override suspend fun takesChanges(): Boolean = withContext(Dispatchers.Main) { state.value.let { it.ready && it.takesEdits && it.keptFromChanges == null } }

        override suspend fun saveTyping(): Boolean = withContext(Dispatchers.Main) { typingSaved() }

        override suspend fun trial(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer = withContext(Dispatchers.Main) { runMapTool(name, input, allowed, trial = true) }

        override suspend fun run(name: String, input: JsonObject, allowed: List<String>): MapToolAnswer = withContext(Dispatchers.Main) { runMapTool(name, input, allowed, trial = false) }

        override suspend fun idea(given: String): ScreenIdea? = withContext(Dispatchers.Main) {
            val nodes = state.value.map?.nodes?.takeIf { state.value.ready } ?: return@withContext null
            val node = ideaNamed(nodes, given) ?: return@withContext null
            ScreenIdea(node.id, pathOf(nodes, node), listOfNotNull(node.icon, node.text).joinToString(" "), node.childCount)
        }

        override suspend fun link(id: String, url: String): MapToolAnswer = withContext(Dispatchers.Main) { linkForAssistant(id, url) }

        override suspend fun split(id: String, private: Boolean): ScreenSplit = withContext(Dispatchers.Main) { splitForAssistant(id, private) }

        override suspend fun attach(id: String, file: MapFile): MapToolAnswer = withContext(Dispatchers.Main) { attachForAssistant(id, file) }

        override suspend fun busy(): Boolean = withContext(Dispatchers.Main) { state.value.presentation != null || state.value.study != null }
    }

    /** What became of the page's last save of a call of the assistant's; null while none came since the call was sent. */
    private var assistantSave: SaveFate? = null

    /**
     * The map's text the page's last change of the assistant's was made on,
     * as this screen had it as that change's save came: what the turn's Undo
     * checks nothing else changed the map between the assistant's changes.
     */
    private var assistantBase: String? = null

    /** How many of the page's saves this screen has taken onto its map: what tells a change's own save from others that came meanwhile ([baseSince]). */
    private var savesTaken = 0

    /**
     * Boxes of notes' checklists checked or unchecked here, by idea and line,
     * until the page's map shows them so: the details show them at once (see
     * [MapUi.noteChecks]), and the save that shows one offers it back.
     */
    private val checking = LinkedHashMap<Pair<String, Int>, NoteCheck>()

    /** Why the next save would have kept a version before the source editor opened: its reason again if nothing is typed there. */
    private var reasonBeforeSource: VersionReason? = null

    /** How many times the idea editor has opened on an idea (see [Panel.Editor]). */
    private var editorOpenings = 0

    /** The map edited as text, while the source editor is open. */
    private val sourceEditing = SourceEditing(
        scope = viewModelScope,
        ui = state,
        draw = { text ->
            // Typed text is the map as it is now: a version on show goes first, as it does before any change.
            versionHistory.showNow()
            page.send(MapCommand.Source(text))
        },
        convert = ::convert,
        keep = { text ->
            markdown = text
            save(text)
        },
        keepAside = { text -> saves.setAside(text) },
        keepUnread = { text ->
            asideWords[text] = MapEvent.Snackbar(
                ShownText.Resource(R.string.map_source_kept_in_history),
                other = ShownText.Resource(R.string.common_version_history),
                onOther = ::openHistory,
            )
            saves.setAside(text)
        },
    )

    /** The version history, while it's open. */
    private val versionHistory = HistoryControl(
        scope = viewModelScope,
        ui = state,
        listVersions = { maps.versions(id) },
        readVersion = { time -> maps.readVersion(id, time) },
        markdown = { markdown },
        draw = { text, editable -> page.send(MapCommand.Preview(text, editable = editable)) },
        fromOtherApp = { file ->
            try {
                page.request(ImportedFile.serializer()) { job -> MapCommand.ImportFile(job, Base64.getEncoder().encodeToString(file.toByteArray()), null) }.maps.firstOrNull()?.markdown
            } catch (failed: PageException) {
                null
            }
        },
    )

    /** The presentation as it goes: its steps, its timer, what the audience sees over the map, and the audiences. */
    private val control = PresentationControl(
        scope = viewModelScope,
        ui = state,
        clock = app::elapsedRealtime,
        focus = { idea -> page.send(MapCommand.Focus(idea)) },
        map = { presentation -> theme?.let { AudienceCommand.Show(markdown, it, mapBaseUrl(id), presentation.current, presentation.captions) } },
        length = ::videoLength,
    )

    /** How many new cards a day the learner chose: as Settings has it, or as just chosen while studying, before Settings does. */
    private val newCards = MutableStateFlow(NEW_CARDS_A_DAY)

    val newCardsADay: StateFlow<Int> = newCards.asStateFlow()

    /**
     * Study mode as it goes: the page hides each card's ideas until they're
     * revealed, and the answers are kept in the map's details, beside the
     * other devices' that the folder the maps are kept in brings. They're
     * written by the app's [MapApp.studyWrites], one card's change at a time,
     * so an answer given as the map closes is still kept ([onCleared]), and
     * one the storage couldn't take is tried again, as the map says.
     */
    private val studying = StudyControl(
        scope = viewModelScope,
        ui = state,
        send = { command -> page.send(command) },
        progress = { maps.summary(id)?.metadata?.study.orEmpty() },
        answers = app.studyWrites.of(id),
        today = { LocalDate.now().toEpochDay() },
        elsewhere = { maps.summary(id)?.metadata?.studyElsewhere.orEmpty() },
        newADay = { newCards.value },
        saved = { events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.study_answers_saved))) },
    )

    /** The presentation's path, as it's being made or since it was saved. */
    private val presentationPath = PathMaking(
        ui = state,
        send = { command -> page.send(command) },
        keep = { path -> viewModelScope.launch { remembering { maps.savePath(id, path) } } },
        say = { event -> events.trySend(event) },
    )

    /** Where an idea being dragged came from: under which idea, to tell it moved somewhere else. */
    private var dragFrom: String? = null

    /** The ideas said in a talk, as the map takes them in: one change for each pause, one Undo for the talk. */
    private val spokenIdeas = SpokenIdeas(
        scope = viewModelScope,
        join = ::addSaid,
        lastChange = { undoStack.lastOrNull() },
        undo = ::undo,
        say = { event -> events.trySend(event) },
        locked = { lockedNow() },
    )

    /**
     * Whether this map is private while private maps are locked. Behind its
     * lock, its page is out of sight and out of reach: of screen readers,
     * of the keyboard, and of anything else that reads the screen. It takes
     * part in no drag either: nothing from other apps lands in it, and none
     * of its ideas leaves it.
     */
    val locked: StateFlow<Boolean> = combine(app.privateLock.view, maps.maps) { view, summaries -> lockedNow(view, summaries) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, lockedNow(app.privateLock.view.value, maps.maps.value))

    /** What presenting does as this map locks and unlocks, when it's private (see [PresentationLocking]). */
    private val presentationLocking = PresentationLocking()

    /** Whether this map is private and locked, given private maps' `view` and the maps' `summaries`: until they're read, it counts as locked. */
    private fun lockedNow(view: PrivateView, summaries: List<MapSummary>?): Boolean = summaries?.firstOrNull { it.id == id }?.let(view::hides) ?: (summaries == null)

    /** Whether this map is private and locked this very moment, as [locked] says right after. */
    fun lockedNow(): Boolean = lockedNow(app.privateLock.view.value, maps.maps.value)

    /**
     * Whether ideas can be talked onto the map now: not behind its lock, nor
     * while the recorder has the microphone, nor while a presentation or a
     * study session has the map. A talk going on ends as soon as it can't,
     * and nothing said after that joins the map.
     */
    val talkable: StateFlow<Boolean> = combine(locked, state) { locked, ui -> talkable(locked, ui) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, talkable(locked.value, state.value))

    private fun talkable(locked: Boolean, ui: MapUi): Boolean = !locked && ui.recording == null && ui.presentation == null && ui.study == null

    /** Whether ideas can be talked onto the map this very moment, as [talkable] says right after. */
    private fun talkableNow(): Boolean = talkable(lockedNow(), state.value)

    /** What other apps drag onto the map, and ideas dragged out and back (see `MapDrops`). */
    /** Pictures, live photos' movies, videos, sounds and voice memos from the phone, joining the map's ideas. */
    /** Big videos coming in, from the editor or a drop: offered smaller one offer at a time, for the screen to ask. */
    val smallerOffers = SmallerOffers()

    private val bigVideos = BigVideos({ app.videoMaker }, smallerOffers)

    /** Which copy is each idea's latest picture, from the phone or a drop: any picture set on an idea ends the turns of those under way. */
    private val pictureTurns = PictureTurns()

    /** The ideas work under way is for (a copy coming in, a drop), each followed as new text gives it a new id. */
    private val followedIdeas = FollowedIdeas()

    private val mediaAdding = MediaAdding(
        scope = viewModelScope,
        ui = state,
        maps = maps,
        id = id,
        bigVideos = bigVideos,
        maker = { app.videoMaker },
        words = app.words,
        change = { nodeId, key, value -> change(nodeId, mapOf(key to value)) },
        giveMotion = { nodeId, picture, motion -> change(nodeId, mapOf("image" to motion), onto = mapOf("image" to picture)) },
        pictures = pictureTurns,
        changePicture = { nodeId, picture, image -> change(nodeId, mapOf("image" to image), onto = mapOf("image" to picture)) },
        addFiles = { nodeId, files -> addFilesToIdea(nodeId, files) },
        say = { event -> events.trySend(event) },
        untitled = ::untitled,
        ideas = followedIdeas,
        stillTakes = ::copyLands,
    )

    /** Sketching on ideas' planets (sketch/): the canvas over a planet, and the drawing kept as its picture. */
    private val sketching = Sketching(
        scope = viewModelScope,
        ui = state,
        maps = maps,
        id = id,
        page = { page },
        change = { nodeId, key, value -> change(nodeId, mapOf(key to value)) },
        say = { event -> events.trySend(event) },
        file = { src -> mediaModel(src) as? File },
        pictures = pictureTurns,
    )

    val drops = MapDrops(
        scope = viewModelScope,
        mapId = id,
        maps = maps,
        importer = { app.importer },
        bigVideos = bigVideos,
        maker = { app.videoMaker },
        words = app.words,
        ui = ui,
        locked = locked,
        page = { page },
        change = { nodeId, key, value -> change(nodeId, mapOf(key to value)) },
        changePicture = { nodeId, picture, image -> change(nodeId, mapOf("image" to image), onto = mapOf("image" to picture)) },
        tell = { events.trySend(it) },
        pictures = pictureTurns,
        ideas = followedIdeas,
        locksNow = ::locks,
        lockedSince = ::lockedSince,
    )

    /**
     * Whether Settings hides private maps while they're locked, as it says now:
     * links then find them as maps that aren't here. Hiding until it's read.
     */
    private val hidingPrivateMaps = MutableStateFlow(true).also { hiding ->
        viewModelScope.launch { appSettings.settings.map { it.hideLockedPrivateMaps }.distinctUntilChanged().collect { hiding.value = it } }
    }

    /** Links between maps on this map: following one, linking an idea to another map, copying a link to an idea. */
    internal val linking = MapLinking(
        mapId = id,
        links = app.links,
        ui = ui,
        scope = viewModelScope,
        say = { event -> events.trySend(event) },
        untitled = ::untitled,
        change = { nodeId, changes -> change(nodeId, changes) },
        focus = { nodeId -> focus(nodeId, point = true) },
        findFragment = ::findFragment,
        linkHere = ::linkHere,
        copy = { label, text -> app.clipboard.copy(label, text, text, id, sensitive = isPrivate()) },
        lockedSince = ::lockedSince,
        locks = ::locks,
        restore = maps::restore,
        trash = { maps.trash.value },
        summary = maps::summary,
        hiding = { app.privateLock.view.value.conceals(hidingPrivateMaps.value) },
    )

    /**
     * Where links between maps lead from this map now, as following them finds
     * them: found again as maps change, go to the trash, lock and unlock, and
     * as Settings hides private maps or shows them. The screen says by it where
     * each goes, in presentations and study sessions too, which are drawn with
     * this map alone.
     */
    internal val linkTargets: StateFlow<(String) -> LinkTarget> =
        combine(maps.maps, maps.trash, app.privateLock.view, hidingPrivateMaps) { _, _, view, hiding -> linkTargets(view.conceals(hiding)) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, linkTargets(app.privateLock.view.value.conceals(hidingPrivateMaps.value)))

    /** Where a link leads, with private maps hidden or not (`hidingPrivate`): see [linkTargets]. */
    private fun linkTargets(hidingPrivate: Boolean): (String) -> LinkTarget = { url -> linking.target(url, hidingPrivate) }

    /**
     * The other maps' ideas that link to this map, or to its ideas ("Linked
     * from"), as maps change, go to the trash, lock and unlock: a locked private
     * map once, as its cover, and none of them while Settings hides private
     * maps as they're locked. Null until someone looks: worked out only while
     * the screen shows them.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val backlinks: StateFlow<List<Backlink>?> =
        (
            app.links?.let { links ->
                combine(app.privateLock.view, hidingPrivateMaps) { view, hiding -> view.conceals(hiding) }
                    .distinctUntilChanged()
                    .flatMapLatest { hiding -> links.backlinks(id, hidingPrivate = hiding) }
            } ?: flowOf(emptyList())
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(BACKLINKS_KEPT_MILLISECONDS), null)

    /** Opens "Linked from", the ideas on other maps that link here, in place of a panel; or closes it. Not under the map's lock. */
    internal fun showLinkedFrom(open: Boolean) {
        if (open && locked.value) {
            return
        }

        state.update { it.copy(linkedFrom = open, panel = if (open) null else it.panel) }
    }

    /**
     * Opens the map `backlink` is in, in this one's place, at its idea that
     * holds the link (by its place and name; a locked private map at its
     * center, through its lock), as following a link does: Back comes here,
     * to the idea in focus. While this map is busy with something a new map
     * would end, it stays, and says why.
     */
    internal fun openBacklink(backlink: Backlink) {
        stayingBecause(state.value)?.let { why ->
            events.trySend(MapEvent.Snackbar(ShownText.Resource(why)))
            return
        }

        val at = backlink.path?.let { path -> backlink.ideaName?.let { IdeaPlace(path, it) } }
        events.trySend(MapEvent.Follow(backlink.mapId, fragment = null, idea = state.value.sun?.id, at = at))
    }

    /** The map's sounds, one at a time: they go on as panels and the viewer come and go, and stop with the map. */
    val sounds = app.soundPlayback(viewModelScope, ::mediaModel)

    /** The sound playing or paused, for the small player over the map, the details, the editor and the viewer. */
    val sound: StateFlow<SoundState?> = sounds.sound

    /** How long each of the map's sound files is, once read, by address. */
    private val soundLengths = HashMap<String, Long?>()

    init {
        // A private map presented as private maps lock: its audience stops seeing it, in browsers, on a TV or a second
        // screen, as the phone shows the lock. Unlocked, presenting it again is offered, rather than resumed unasked.
        viewModelScope.launch {
            locked.collect { now ->
                val presentation = state.value.presentation

                when (presentationLocking.changed(now, presenting = presentation != null, rehearsing = presentation?.rehearsing == true)) {
                    LockingStep.Stop -> stopPresentation()
                    LockingStep.OfferAgain -> events.trySend(MapEvent.PresentAgain)
                    LockingStep.Nothing -> Unit
                }
            }
        }

        page.listener = ::receive

        // What's typed into a private map stays out of keyboards' learning, from the map's page as from its fields.
        viewModelScope.launch {
            maps.maps.map { summaries -> summaries?.firstOrNull { it.id == id }?.metadata?.isPrivate == true }.distinctUntilChanged().collect { private ->
                page.incognito = private
            }
        }

        // A private map that locks has its sound stop: nothing of it plays, or shows, outside the lock.
        viewModelScope.launch {
            locked.collect { hidden ->
                if (hidden) {
                    sounds.stop()
                }
            }
        }

        // A talk is over as the map locks, or as the recorder, a presentation or a study session starts: nothing said
        // after that joins the map, what was said before still does, and the screen ends the talk (see Talk.endWhenNot).
        viewModelScope.launch {
            talkable.collect { can ->
                if (!can) {
                    spokenIdeas.over()
                }
            }
        }

        // An idea a reminder opened the map at: shown, pointed at, once the map is read, as a search result is. A locked
        // private map comes here once it's unlocked, as its view model is made only then.
        viewModelScope.launch {
            app.ideaToShow.filterNotNull().filter { it.mapId == id }.collect { wanted ->
                val nodes = state.map { it.map?.nodes }.filterNotNull().first()
                app.ideaToShow.compareAndSet(wanted, null)
                ideaAmong(nodes, wanted)?.let { focus(it.id, point = true) }
            }
        }

        maps.showing(id, true)
        app.links?.showing(id, screenLinking)
        app.mapTools?.showing(id, screenTools)
        viewModelScope.launch { remembering { maps.markOpened(id) } }

        // A newer version from elsewhere (another device, the folder, ideas caught on the go, a screen that closed on
        // the map) replaced this map: it shows at once, and undo brings this one back, with what was just typed as text.
        // A file as this screen last wrote or read it came from nowhere else, and a save on its way stays good.
        viewModelScope.launch {
            maps.replaced.filter { it == id }.collect {
                readSettled({ runCatching { maps.read(id) }.getOrNull() }, { written })?.takeIf { it != written && it != writing }?.let { text ->
                    sourceEditing.afterTyping { catchUp(text) }
                }
            }
        }

        // A screen that closed on the map as this one showed it couldn't write its last edit over this one's: it's in
        // the history, as one of this screen's own would be, and the screen says so.
        viewModelScope.launch {
            maps.keptAside.filter { it == id }.collect { events.trySend(MapEvent.KeptInHistory) }
        }

        // Renamed from Home, the map's center has a new id: the path and a panel on it follow it, as they do a rename on the map.
        viewModelScope.launch {
            maps.ideasRenamed.filter { it.map == id }.collect { renamed ->
                renamed.renames.forEach { (from, to) -> follow(from, to) }
            }
        }

        // Deleted while it's open (from the list beside it, or by the folder): nothing more is changed, until it's restored.
        viewModelScope.launch {
            maps.maps.filterNotNull().map { list -> list.any { it.id == id } }.distinctUntilChanged().collect { here ->
                if (!here && !deleted) {
                    page.send(MapCommand.Lock(LOCK_DELETED))
                } else if (here && state.value.readOnly == ReadOnly.Deleted) {
                    page.send(MapCommand.Lock(null))
                    load()
                }
            }
        }

        // A newer Orbit keeps the app's files: maps are only shown. Orbit's own again, the lock goes, the map's own reasons
        // to be only shown staying with the page, and what waited for the storage is saved at once.
        viewModelScope.launch {
            maps.writable.collect { writable ->
                if (!writable) {
                    page.send(MapCommand.Lock(LOCK_STORAGE))
                } else if (state.value.readOnly == ReadOnly.Storage) {
                    page.send(MapCommand.Lock(if (maps.exists(id)) null else LOCK_DELETED))

                    if (state.value.unsaved) {
                        saveAgain()
                    }
                }
            }
        }

        viewModelScope.launch {
            appSettings.settings.map { it.newCardsADay }.distinctUntilChanged().collect { newCards.value = it }
        }

        // Home counts only the cards the map has, as its page reads it whole, among the cards due.
        noteCards(
            scope = viewModelScope,
            ideas = state.map { ui -> ui.map?.nodes?.takeIf { ui.readOnly == null } },
            details = maps.maps.map { summaries -> summaries?.firstOrNull { it.id == id }?.metadata },
            note = { cards -> remembering { maps.setStudyCards(id, cards) } },
        )
    }

    /**
     * Writes a save, unless the map changed elsewhere since it was made: its
     * text then goes into the history, and the screen shows the map as it is.
     */
    private suspend fun write(save: Save) {
        if (save.generation != generation) {
            splitWrite?.heard(save.generation, save.number, WriteResult.Changed)
            restoreWaits.forEach { it.heard(save.generation, save.number, WriteResult.Changed) }
            heardByTalk(save, WriteResult.Changed)

            // The shares it holds are in the history once it's kept there: one it can't take yet, as it's full, holds none.
            if (keepAside(save.text)) {
                saveSettled(save.number)
            }

            return
        }

        val reason = nextReason
        nextReason = null
        val checkpoint = if (reason != null) Checkpoint.Always else Checkpoint.Interval
        writing = save.text

        val result = try {
            maps.write(id, save.text, base = written, checkpoint = checkpoint, reason = reason ?: VersionReason.Editing)
        } finally {
            writing = null
        }

        // A split waiting to hear its change here was written, and an Undo's restore, hear how the write went; over a change from
        // elsewhere, only once the map is read as it is now, so they hear it in the same step as the screen catches up: a split over
        // before then would leave its stub, whose new map goes to the trash, for the catch-up to keep for Undo. Storage only a newer
        // Orbit can change now is tried again, as a full one is: that's not written yet.
        val now = if (result == WriteResult.Changed) runCatching { maps.read(id) }.getOrNull() else null
        val heard = if (result == WriteResult.Refused && !maps.writable.value) WriteResult.NotWritten else result
        splitWrite?.heard(save.generation, save.number, heard)
        restoreWaits.forEach { it.heard(save.generation, save.number, heard) }
        heardByTalk(save, heard)

        // What it holds is in the map's file, or its history, or the one it took to the trash; not when the storage didn't
        // take it, which tries again, nor when the text was refused, as one that would empty the map: nothing was written.
        if (holdsSave(result)) {
            saveSettled(save.number)
        }

        when (result) {
            WriteResult.Written -> {
                written = save.text

                // Saved after all once texts set aside are in the history too; until then, it's only those that wait.
                if (state.value.unsaved && asidesNotKept.isEmpty()) {
                    savingAgain?.cancel()
                    state.update { it.copy(unsaved = false, unsavedAsides = false) }
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_saved_after_all)))
                } else if (state.value.unsaved) {
                    state.update { it.copy(unsavedAsides = true) }
                }
            }
            WriteResult.NotWritten -> notWritten(reason, latest = true)
            WriteResult.Changed -> {
                // Gone already, the screen can't say so: the one showing the map again does (see onCleared).
                if (closing) {
                    keptAsideClosing = true
                }

                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_changed_elsewhere)))

                // The screen caught up with the map as it is now already, as it heard of the change: what was done here since stays.
                now?.takeIf { it != written }?.let(::catchUp)
            }
            WriteResult.Refused -> if (!maps.writable.value) {
                // Storage only a newer Orbit can change now took nothing, as an idea typed as it locked: like a full
                // storage, the text stays here, and is tried again, rather than taken for one that would empty the map.
                notWritten(reason, latest = true)
            } else {
                // The version the write would have kept first is kept by the next one, as the map's still as it was.
                nextReason = nextReason ?: reason

                // Text that would have emptied the map: the map stays as it was, and so does the screen, with no step to undo
                // for that text, which would only be refused again. Typing that came after it on the screen holds all it
                // did, and its own save follows: nothing goes back, nor is that typing set aside.
                if (save.text == markdown) {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_change_not_saved)))
                    runCatching { maps.read(id) }.getOrNull()?.let { text -> catchUp(text, refused = true) }
                }
            }
            WriteResult.Missing -> {
                // Gone to the trash as it was made (by the folder, or from the list beside it), as an idea typed as it
                // went: the text goes into the history the map took there, which restoring it brings back, and the
                // screen says so. A map this screen deleted itself says nothing more.
                if (maps.keepAsideInTrash(id, save.text, since = opened) && !deleted) {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_change_kept_in_trash)))
                }

                if (!deleted) {
                    page.send(MapCommand.Lock(LOCK_DELETED))
                }
            }
        }

        // The history, while it's open, has the version the write kept, and the map as it is now.
        versionHistory.refresh()
    }

    /** A talk's changes waiting for their writes hear how `save` was written: one written, or kept from the map, is done with. */
    private fun heardByTalk(save: Save, written: WriteResult) {
        talkWrites.forEach { it.heard(save.generation, save.number, written) }
        talkWrites.removeAll { it.result.isCompleted }
    }

    /**
     * The storage didn't take a save: its text stays here, the file as it
     * was, and the whole text is tried again a while later (see
     * [MapUi.unsaved]), with `reason` for the version kept before it:
     * `latest` when it's the screen's newest text, not only one set aside.
     */
    private fun notWritten(reason: VersionReason?, latest: Boolean) {
        nextReason = nextReason ?: reason
        // The screen's newest text not written, or only a text set aside, as long as the newest one is.
        state.update { it.copy(unsaved = true, unsavedAsides = !latest && (!it.unsaved || it.unsavedAsides)) }
        savingAgain?.cancel()

        savingAgain = viewModelScope.launch {
            delay(SAVE_RETRY_MILLISECONDS)
            saveWhatWaits()
        }
    }

    /** Saves the map's text again, after the texts set aside that the history couldn't take. */
    private fun saveWhatWaits() {
        while (asidesNotKept.isNotEmpty()) {
            saves.setAside(asidesNotKept.removeFirst())
        }

        save(markdown)
    }

    /**
     * Keeps a text made on the map as it was before a change from elsewhere
     * in its history, and says so: it never goes over the map as it is. A
     * text the map is now holds nothing more, and isn't kept again. Gone to
     * the trash meanwhile, the map keeps it in the history it took there,
     * which restoring it brings back. One the history can't take, as its
     * storage is full, stays here, unsaved, and is tried again: nothing says
     * it's in the history until it is. True once the map, its history, or
     * the one it took to the trash holds it.
     */
    private suspend fun keepAside(text: String): Boolean {
        if (text == markdown) {
            return true
        }

        return keepAsideNow(text)
    }

    /** Keeps `text` set aside, as [keepAside] does, even when it's the text on screen. */
    private suspend fun keepAsideNow(text: String): Boolean {
        if (maps.keepAside(id, text)) {
            (if (text in asideWords) asideWords.remove(text) else MapEvent.KeptInHistory)?.let(events::trySend)
            versionHistory.refresh()
            return true
        }

        if (!maps.exists(id)) {
            // A map this screen deleted itself says nothing more; one gone for good takes nothing.
            val kept = maps.keepAsideInTrash(id, text, since = opened)

            if (kept && !deleted) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_change_kept_in_trash)))
            }

            return kept
        }

        asidesNotKept.addLast(text)
        notWritten(null, latest = false)
        return false
    }

    /** Keeps `text` set aside in the map's history, or in the one it took to the trash: false when neither took it. */
    private suspend fun keptAside(text: String): Boolean =
        maps.keepAside(id, text) || (!maps.exists(id) && maps.keepAsideInTrash(id, text, since = opened))

    /**
     * The idea removed with ideas under it, going from `before` to `after`:
     * the removed idea whose parent is still there, and how many went with
     * it. Null when one idea alone went: no version is kept for that.
     */
    private fun removedBranch(before: List<MapNode>, after: List<MapNode>): VersionReason.Removing? {
        val left = after.mapTo(HashSet()) { it.id }
        val gone = before.filter { it.id !in left }

        if (gone.size < 2) {
            return null
        }

        val top = gone.firstOrNull { it.parentId == null || it.parentId in left } ?: gone.first()
        return VersionReason.Removing(top.label(app.words.string(R.string.common_untitled)), gone.size - 1)
    }

    /** The idea whose branch went to a map of its own, going from `before` to `after`, and how many ideas went with it. */
    private fun splitBranch(before: List<MapNode>, after: List<MapNode>): VersionReason.Split? {
        val left = after.mapTo(HashSet()) { it.id }
        val gone = before.filter { it.id !in left }
        val stub = gone.firstOrNull()?.parentId?.let { parent -> before.firstOrNull { it.id == parent } } ?: return null
        return VersionReason.Split(stub.label(app.words.string(R.string.common_untitled)), gone.size)
    }

    /**
     * Shows the map's file as it is now, after a change made elsewhere: what
     * was on screen goes on the undo stack. Or, `refused`, after the text on
     * screen wasn't written, as it would have emptied the map: it's no step
     * to undo, and undo goes on from the map as it is.
     */
    private fun catchUp(text: String, refused: Boolean = false) {
        // Text the screen has already: saves made on it stay good, and the page's revision with them.
        if (text == markdown) {
            written = text
            return
        }

        generation += 1
        // A save still waiting was made on the map before the change: it goes into the history, not over the change.
        saves.caughtUp()
        // A split whose change here wasn't written yet goes with it, and its new map to the trash: Undo doesn't bring back a
        // stub of it, rather the map as it was before the split, as the step before it.
        val splitLost = splitWrite?.let { it.saved && !it.landed } == true
        splitWrite?.lost()
        restoreWaits.forEach(WriteWait::lost)
        talkWrites.forEach(WriteWait::lost)
        talkWrites.clear()

        if (splitLost) {
            splitWrite?.record?.let(splits::remove)
        } else if (refused) {
            forgetStepTo(text)
        } else {
            remember(markdown)
        }

        // The change keeps the map's anchors and, when it has none, its link id, as a change made here would.
        val restoring = linkKeeping.restoring(text, markdown, own = true)
        markdown = restoring.text
        written = text

        if (!refused) {
            nextReason = VersionReason.Elsewhere
        }

        // Boxes checked on the map as it was go into its history with the saves made on it: the notes show as they are now.
        checking.clear()
        // The page draws the map as it is now, over a version on show.
        versionHistory.stopShowing()
        state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty(), history = it.history?.copy(showing = null), noteChecks = emptyMap()) }
        page.send(restoring.command(generation))

        // A map Orbit can only show is never written from here.
        if (markdown != text && state.value.readOnly == null) {
            save(markdown)
        }

        sourceEditing.follow(markdown)
        // The history, while it's open, has the versions the change kept, and says what the map is now.
        versionHistory.refresh()
    }

    /** Saves text the map has now: written soon, once the saves before it are. */
    private fun save(text: String) {
        saves.save(Save(text, generation, ++saveCount))
    }

    /** The next try at saving changes the storage couldn't take (see [MapUi.unsaved]). */
    private var savingAgain: Job? = null

    /**
     * Keeps what's being typed on the map, and waits for the page to say it
     * did (a second at most): what's done before leaving the map, so the last
     * idea or word typed is the map's.
     */
    suspend fun finishEditing() {
        if (!state.value.editing) {
            return
        }

        page.send(MapCommand.StopEditing(true))
        withTimeoutOrNull(FINISH_EDITING_MILLISECONDS) { state.first { !it.editing } }
    }

    /**
     * Writes a link's id and anchor on this map through its page, as a link
     * to it is made while it's open ([ScreenLinking]): one save that isn't a
     * change to undo, which comes before the page's answer. The map as it is
     * now comes back first, over an earlier version on show. A map that can
     * only be looked at refuses, saying why as its page says it; and a change
     * that crossed a change from elsewhere, whose save went into the history
     * rather than onto the map, is `changed`: the link isn't made.
     */
    private suspend fun linkThroughPage(edit: LinkEdit): LinkedIdea {
        withTimeoutOrNull(FINISH_EDITING_MILLISECONDS) { state.first { it.ready } }
        state.value.readOnly?.let { readOnly -> return LinkedIdea(refused = readOnly.name.lowercase()) }
        versionHistory.showNow()
        val answer = page.request(LinkedIdea.serializer()) { job -> MapCommand.Link(job, edit.orbitId, edit.replacing, edit.path, edit.id, edit.name, edit.anchor) }

        // The page's save came before its answer: the map has the id and the anchor now, unless that save was set aside.
        if (answer.refused == null && !hasLink(markdown, answer)) {
            return LinkedIdea(refused = "changed")
        }

        return answer
    }

    /**
     * Carries out one of the assistant's map tools on this map through its
     * page ([MapCommand.Tool]), once the map's drawn: each change animates,
     * and the page saves it as any edit, before it answers, so the answer
     * carries the map's text as this screen saves it then. While the map
     * can't take edits here, the page answers reads and refuses changes,
     * saying why: its own reasons, and this screen's ([MapUi.keptFromChanges]).
     */
    private suspend fun runMapTool(name: String, input: JsonObject, allowed: List<String>, trial: Boolean): MapToolAnswer {
        withTimeoutOrNull(FINISH_EDITING_MILLISECONDS) { state.first { it.ready } }

        // Not drawn yet, or the page gone: nothing reaches the map here, and the call runs on its text.
        if (!state.value.ready || state.value.pageProblem != null) {
            return MapToolAnswer(ok = false, text = "", refused = "map")
        }

        assistantSave = null
        assistantBase = null
        assistantCalls.incrementAndGet()

        val answer = try {
            page.request(MapToolAnswer.serializer()) { job -> MapCommand.Tool(job, id, name, input, state.value.keptFromChanges, allowed, trial) }
        } finally {
            assistantCalls.decrementAndGet()
        }

        // The save came before the answer. Set aside, as it crossed a change from elsewhere or an undo, it's in the history,
        // not on the map; dropped, as the map can only be looked at now, or never sent, it's nowhere.
        return when {
            trial || !answer.changed -> answer
            assistantSave == SaveFate.Taken -> answer.copy(markdown = markdown, base = assistantBase)
            assistantSave == SaveFate.SetAside -> answer.copy(ok = false, changed = false, nodes = emptyList(), text = SAVE_SET_ASIDE)
            else -> answer.copy(ok = false, changed = false, nodes = emptyList(), text = SAVE_NOT_TAKEN)
        }
    }

    /** Whether `text` has the id and anchor the page says a link's target has now. */
    private fun hasLink(text: String, answer: LinkedIdea): Boolean =
        answer.orbitId != null && MapOrbitId.read(text) == answer.orbitId && (answer.anchor == null || MapText.places(text).any { it.anchor == answer.anchor })

    /**
     * A link to this map, or to its idea `ideaId`, as "Copy link to this
     * idea" and a split make one: the map and the idea get the id and anchor
     * it names first, through this map's page. An idea gone meanwhile is
     * [LinkResult.IdeaChanged].
     */
    suspend fun linkHere(ideaId: String? = null): LinkResult {
        val links = app.links ?: return LinkResult.NotLinked(MapEditResult.Refused)

        if (ideaId == null) {
            return links.linkTo(id)
        }

        val nodes = state.value.map?.nodes ?: return LinkResult.IdeaChanged
        val node = nodes.firstOrNull { it.id == ideaId } ?: return LinkResult.IdeaChanged
        return links.linkTo(id, pathOf(nodes, node), listOfNotNull(node.icon, node.text).joinToString(" "), ideaId = ideaId)
    }

    /**
     * The Orbit id of the idea a link's fragment names on this map (its
     * anchor, else its Orbit id), as a link to this same map flies there;
     * null when none does, or the page didn't answer.
     */
    suspend fun findFragment(fragment: String): String? = try {
        page.request(FoundIdea.serializer()) { job -> MapCommand.Find(job, fragment) }.id
    } catch (failed: PageException) {
        null
    }

    /** Tries again now to save changes the storage couldn't take. */
    fun saveAgain() {
        savingAgain?.cancel()
        saveWhatWaits()
    }

    /**
     * Writes what the map's screen remembers about the map, besides its text:
     * where the reader was, its path, its rehearsal, its cards. Storage that's
     * full or gone leaves it unwritten, which the log says, rather than
     * stopping Orbit.
     */
    private suspend fun remembering(write: suspend () -> Unit) {
        try {
            write()
        } catch (failed: IOException) {
            Logs.warn("OrbitMap", "Couldn't keep the map's details", failed)
        }
    }

    /**
     * The parts of the map the screen covers with its toolbar, sheets or captions: Orbit fits views around them.
     * With `glide`, the change is made once (the talk's panel coming or going): a fitted map glides to its new place.
     */
    fun setInsets(insets: MapInsets, glide: Boolean = false) {
        val changed = insets != this.insets
        this.insets = insets
        insetsKnown.complete(Unit)

        if (changed) {
            page.send(MapCommand.Insets(insets, glide))
        }
    }

    /** The app's colors and settings; the first call draws the map. */
    fun configure(theme: AppTheme, settings: MapSettings) {
        val themeChanged = theme != this.theme
        val settingsChanged = settings != this.settings
        this.theme = theme
        this.settings = settings

        if (!loadedOnce) {
            loadedOnce = true
            viewModelScope.launch { load() }
            return
        }

        if (themeChanged) {
            page.send(MapCommand.Theme(theme))
        }

        if (settingsChanged) {
            page.send(MapCommand.Settings(settings))
        }
    }

    /**
     * Draws the map from its file. A change made elsewhere that the screen
     * catches up with meanwhile, as the file is read or as the screen waits
     * to say what it covers, is newer than what was read: the map is drawn
     * as that change left it, at the revision the screen is on then. Drawn
     * `again` on a new page, the map is the screen's own text, its newest
     * edits included, while the file is what the screen wrote or is writing:
     * a write that hadn't landed as the file was read doesn't take the
     * screen back to the text before it.
     */
    private suspend fun load(again: Boolean = false) {
        val caughtUp = generation

        val text = try {
            readSettled({ maps.read(id) }, { written }) ?: return
        } catch (missing: FileNotFoundException) {
            state.update { it.copy(error = ShownText.Resource(R.string.map_missing)) }
            return
        } catch (unreadable: IOException) {
            state.update { it.copy(error = ShownText.Resource(R.string.map_unreadable_file)) }
            return
        }

        // The file as the screen last wrote it, or as a write is leaving it: no change from elsewhere.
        val ours = text == written || text == writing
        val metadata = maps.summary(id)?.metadata
        val pathMaking = state.value.pathMaking

        // A presentation keeps to its path as it followed the map, an idea renamed elsewhere included, which the map's
        // details know nothing of: the page drawn again goes on along it.
        if (!pathMaking && state.value.presentation == null) {
            presentationPath.set(metadata?.path.orEmpty())
        }

        // Drawn before the screen says what it covers, the map would glide out from under the toolbar once it did.
        withTimeoutOrNull(INSETS_WAIT_MILLISECONDS) { insetsKnown.await() }

        val own = again && ours

        if (generation == caughtUp && !own) {
            markdown = text
            written = text
        }

        generation += 1

        if (own) {
            // The screen's text goes on: what it hasn't written yet, or a write landing now may leave behind, is saved on
            // the new page's revision.
            if (markdown != written || writing != null) {
                save(markdown)
            }
        } else {
            // A save still waiting was made on the map as the page drew it before: it goes into the history, as the map's drawn anew.
            saves.caughtUp()
        }

        nextReason = VersionReason.Opened
        // The map drawn anew is the map as it is now, over a version that was on show.
        versionHistory.stopShowing()
        state.update { it.copy(history = it.history?.copy(showing = null)) }
        page.send(
            MapCommand.Load(
                markdown = markdown,
                theme = theme ?: return,
                settings = settings ?: return,
                insets = insets,
                baseUrl = mapBaseUrl(id),
                focus = metadata?.focus.takeUnless { openingAtCenter },
                view = if (openingAtCenter) ViewMode.FOCUS else metadata?.view,
                mapId = id,
                revision = generation,
                fragment = openingAt,
                place = openingPlace.takeIf { openingAt == null },
            ),
        )

        if (!maps.writable.value) {
            page.send(MapCommand.Lock(LOCK_STORAGE))
        }

        // Anchors a restore asked the page before to put back, which it never answered as its process stopped, are asked again.
        linkKeeping.drawnAgain(markdown)?.let { page.send(it.command(generation)) }

        // A page drawn again while the path is made stays still to edits, like the one before it.
        if (pathMaking) {
            page.send(MapCommand.Present(true))
        }

        // A page loaded again during a presentation, after its process stopped, goes on presenting at the idea on screen.
        state.value.presentation?.let { presentation ->
            page.send(MapCommand.Present(true))
            page.send(MapCommand.View(ViewMode.FOCUS))
            page.send(MapCommand.Focus(presentation.current))
        }
    }

    /**
     * After the page's process stopped, or the page didn't load: a new page,
     * and the map drawn again. A second screen whose page stopped with it, as
     * pages share their process, loads the presentation again too.
     */
    fun reload() {
        // The planet sketched on went with the page: the drawing waits for the new one to draw the map, and goes back on it.
        sketching.pageStopped()
        app.givePage(page)
        page = app.takePage()
        page.incognito = maps.summary(id)?.metadata?.isPrivate == true
        page.listener = ::receive
        pageGeneration.value += 1
        versionHistory.stopShowing()
        versionHistory.closeSummaries()
        state.update { it.copy(pageProblem = null, ready = false, drawn = false, editing = false, panel = null, history = null) }
        viewModelScope.launch { load(again = true) }
        control.loadScreenAgain()
    }

    private fun receive(message: MapMessage) {
        // A page that stopped or was given up on says nothing more to the screen until Load it again brings a new one:
        // a map it said was ready after all would show, and take edits, on a page that no longer takes the screen's commands.
        if (state.value.pageProblem != null) {
            return
        }

        when (message) {
            MapMessage.Hello -> Unit
            is MapMessage.Ready -> {
                // A page that loads the map again has none of the boxes on their way to the one before it.
                checking.clear()

                // Loaded anew, after Load again say, the map may have lost ideas meanwhile, or have other pictures on them.
                if (!state.value.showingVersion) {
                    ideasLeft(message.state)
                    picturesReplaced(message.state)
                }

                // Opened at a link's idea: the page says which it found, once; drawn again later, the map opens where it was left.
                message.fragment?.let { openingAt = null }
                message.place?.let { openingPlace = null }
                openingAtCenter = false

                state.update {
                    it.copy(ready = true, map = message.state, error = null, noteChecks = emptyMap(), fragment = message.fragment ?: it.fragment, placed = message.place ?: it.placed)
                        .reading(message.state)
                }

                readOnlyNow = state.value.readOnly
                pagesReady.update { it + 1 }
                studying.pageLoaded()
                presentationFollowsMap()

                if (!state.value.drawn) {
                    val drawing = page

                    viewModelScope.launch {
                        drawing.drawn()

                        // A page made again meanwhile says when it's drawn itself.
                        if (drawing === page) {
                            state.update { it.copy(drawn = true) }
                            // A sketch that waited for a new page, after Load again, goes back on its planet once the map
                            // shows, laid out in the screen: before, the page has no planet to bring up close.
                            sketching.pageReady()
                        }
                    }
                }
            }
            is MapMessage.Saved -> saved(message)
            // While an earlier version is on show, only whether the map can be changed is the map's: the rest is the version's.
            is MapMessage.State -> {
                // The map drawn anew (undo, redo, a version brought back, a change from elsewhere) may leave ideas out, or give
                // them other pictures.
                if (!state.value.showingVersion) {
                    ideasLeft(message.state)
                    picturesReplaced(message.state)
                }

                state.update { ui ->
                    if (ui.showingVersion) ui.reading(message.state) else ui.copy(map = message.state).reading(message.state).withoutPanelOnGoneIdea()
                }

                val readOnly = state.value.readOnly

                // A version on show may be from a newer Orbit: only the app's own lock on the page is the map's as it is now.
                if (!state.value.showingVersion || readOnly == ReadOnly.Deleted || readOnly == ReadOnly.Storage) {
                    readOnlyNow = readOnly
                }

                settleChecks(message.state)

                if (!state.value.showingVersion) {
                    presentationFollowsMap()
                }
            }
            is MapMessage.Focus -> {
                val before = state.value.map

                if (before != null && byPerson(before, message)) {
                    moved()
                }

                state.update { ui -> ui.copy(map = ui.map?.copy(path = message.path, mode = message.mode)) }

                // Where the reader is on an earlier version on show isn't where the map as it is reopens.
                if (!state.value.showingVersion) {
                    rememberPlace(message.path.lastOrNull(), message.mode)
                }

                // Making a path, each new idea flown to joins it; flying back to one on it already, to go on from there, doesn't.
                val reached = message.path.lastOrNull()

                if (state.value.pathMaking && message.mode == ViewMode.FOCUS && reached != null && reached !in presentationPath.path) {
                    presentationPath.set(presentationPath.path + reached)
                }
            }
            // Making a path, on a map that can't be changed, or on an earlier version, the map stays still to edits, and has no menu of them.
            MapMessage.Held -> if (takesEdits()) {
                events.trySend(MapEvent.LongPress)
            }
            is MapMessage.Context -> if (takesEdits()) {
                versionHistory.close()
                state.update { it.copy(panel = Panel.Menu(message.id, message.x, message.y)) }
            }
            is MapMessage.Drag -> dragged(message)
            // An earlier version's ideas are only looked at: their details, here, would be the map's as it is now.
            is MapMessage.Details -> if (!state.value.showingVersion) {
                versionHistory.close()
                state.update { it.copy(panel = Panel.Details(message.id)) }
            }
            is MapMessage.Clipboard -> when (message.action) {
                "copy" -> copy(message.id)
                "cut" -> copy(message.id, cut = true)
                "paste" -> paste(message.id)
            }
            is MapMessage.EditorOpen -> {
                versionHistory.close()
                state.update { it.copy(editing = true, panel = null) }
            }
            MapMessage.EditorClose -> state.update { it.copy(editing = false) }
            is MapMessage.Source -> state.update { ui -> ui.copy(source = ui.source?.copy(diagnostics = message.diagnostics)) }
            is MapMessage.Open -> events.trySend(MapEvent.Open(message.url))
            MapMessage.Haptic -> events.trySend(MapEvent.Tick)
            is MapMessage.Error -> {
                Logs.warn("OrbitMap", "The page had a problem: ${message.message}")
                state.update { it.copy(error = ShownText.Plain(message.message)) }
            }
            is MapMessage.Declined -> {
                // A value the app sent that Orbit can't read: what's wrong is for the log, and the person hears it didn't happen.
                Logs.warn("OrbitMap", "Orbit didn't make the ${message.change}: ${message.message}")

                // A box that wasn't on its line any more: the details show the notes as the page has them.
                if (message.change == "checkNote") {
                    checking.clear()
                }

                state.update { it.copy(error = ShownText.Resource(R.string.map_change_declined), noteChecks = noteChecks()) }
            }
            // A sketch under way waits, whole, for Load again to draw the map anew.
            MapMessage.Stopped -> {
                state.update { it.copy(ready = false, drawn = false, editing = false, panel = null, pageProblem = PageProblem.Stopped) }
                sketching.pageStopped()
            }
            MapMessage.DidNotLoad -> {
                state.update { it.copy(ready = false, drawn = false, editing = false, panel = null, pageProblem = PageProblem.DidNotLoad) }
                sketching.pageStopped()
            }
            is MapMessage.DropTarget -> drops.targeted(message.id)
            is MapMessage.DragOut -> drops.draggedOut(message.id)
            is MapMessage.Spotlight -> sketching.spotlight(message)
            // Only an audience's screen says how its video goes.
            // A restore that asked to keep anchors needed nothing put back.
            is MapMessage.Kept -> linkKeeping.answered(message.step)
            is MapMessage.Result, is MapMessage.MediaState -> Unit
        }
    }

    /** Whether a press on the map can lead to an edit now (see [MapUi.takesEdits]). */
    private fun takesEdits(): Boolean = state.value.takesEdits

    private fun saved(message: MapMessage.Saved) {
        // The step to undo this save makes, if it makes one: a split's record names it.
        val stepBefore = lastStep

        // A call of the assistant's hears what became of its save: dropped, unless it gets past what follows.
        if (message.kind == KIND_ASSISTANT) {
            assistantSave = SaveFate.Dropped
        }

        // The page never saves a map that can't be changed; this screen doesn't either.
        if (message.state.readOnly != null || state.value.readOnly != null) {
            return
        }

        // Anchors put back for a restore before the last, or before a change from elsewhere: the map as it is now is another.
        if (message.kind == KIND_KEPT && (isStale(message.revision, generation) || !linkKeeping.answered(message.kept))) {
            return
        }

        // Made on the map as it was before a change from elsewhere reached the page: it goes into the history
        // (see write), and the screen stays on the map as it is now, which the page is drawing.
        if (isStale(message.revision, generation)) {
            saves.setAside(message.markdown)

            if (message.kind == KIND_ASSISTANT) {
                assistantSave = SaveFate.SetAside
            }

            if (message.kind == KIND_SPLIT) {
                splitWrite?.lost()
            }

            return
        }

        if (message.kind == KIND_ASSISTANT) {
            assistantSave = SaveFate.Taken
            assistantBase = assistantBase ?: markdown
        }

        // A link's id and anchor written on the map, and anchors put back as earlier text came back, aren't changes of the
        // map's to undo: undo keeps them anyway. A save that kept anchors for an earlier restore than the last is passed by.
        val linking = message.kind == KIND_LINK || message.kind == KIND_KEPT

        if (!linking) {
            linkKeeping.changed()
        }

        if (message.kind == KIND_LINK) {
            nextReason = nextReason ?: VersionReason.Linked
        }

        // A talk's ideas go back with one undo: only its first save keeps the map as it was before them.
        val talkWrite = if (linking) null else spokenIdeas.taken(message.kind) { remember(markdown) }

        // An idea removed with ideas under it: the map as it was goes into the history first, saying which.
        if (message.kind == "remove") {
            removedBranch(state.value.map?.nodes.orEmpty(), message.state.nodes)?.let { nextReason = it }
        }

        // A branch made a map of its own: the map as it was goes into the history first, saying which.
        if (message.kind == KIND_SPLIT) {
            splitBranch(state.value.map?.nodes.orEmpty(), message.state.nodes)?.let { nextReason = it }
        }

        ideasLeft(message.state, renamedFrom = message.renamed?.from)

        message.renamed?.let { (from, to) ->
            undoRenames.renamed(undoStack.lastOrNull(), from, to)
            follow(from, to)
        }

        val reached = message.kind == "update" && reachedGoal(state.value.nodes, message.state.nodes)
        // What undo brings back now: the map before this change, while it's still the last change.
        val before = undoStack.lastOrNull()
        markdown = message.markdown
        savesTaken += 1
        save(message.markdown)

        // A talk's change counts once this save, or a later one holding it, is written: not when the file changed meanwhile.
        talkWrite?.let { writing ->
            writing.saving(generation, saveCount)
            talkWrites += writing
        }

        // The split waiting for its save hears which it is, and its step to undo has its record at once.
        if (message.kind == KIND_SPLIT) {
            splitWrite?.let { writing ->
                writing.saving(generation, saveCount)
                writing.record = lastStep.takeIf { it != stepBefore }?.let { step -> SplitRecord(step, writing.newMap, writing.newText, writing.idea).also(::keepSplit) }
            }
        }

        if (message.kind == "add") {
            events.trySend(MapEvent.Added)
        }

        if (reached) {
            events.trySend(MapEvent.GoalReached)
        }

        // Deleted from the keyboard: the same Undo as the menu's Delete.
        message.removed?.let { text -> events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_deleted_idea, listOf(text)), undo = true)) }

        state.update { ui ->
            ui.copy(
                map = message.state,
                revision = ui.revision + 1,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            ).withoutPanelOnGoneIdea()
        }

        // A save that crossed the presentation's start, typed as it began: its audiences get the map as it is now.
        presentationFollowsMap()

        // The source editor follows edits made on the map.
        sourceEditing.follow(message.markdown)

        // A box checked here, now saved: said, with Undo, which takes it back while nothing has changed since.
        settleChecks(message.state)?.let { check ->
            val label = check.label.ifBlank { untitled() }
            val said = if (check.checked) R.string.map_checked_item else R.string.map_unchecked_item

            events.trySend(
                MapEvent.Snackbar(
                    ShownText.Resource(said, listOf(label)),
                    undo = true,
                    onUndo = {
                        if (before != null && undoStack.lastOrNull() === before) {
                            undo()
                        }
                    },
                ),
            )
        }
    }

    /**
     * Lets go of the boxes checked here that `map` shows as they were
     * checked, or no longer has, and shows the rest as they are on their way.
     * Returns the last of those that `map` shows as they were checked.
     */
    private fun settleChecks(map: MapState): NoteCheck? {
        if (checking.isEmpty()) {
            return null
        }

        val notes = map.nodes.associate { it.id to it.note }
        var shown: NoteCheck? = null
        val boxes = checking.entries.iterator()

        while (boxes.hasNext()) {
            val (box, check) = boxes.next()
            val now = notes[box.first]?.let { noteBoxOn(it, box.second) }

            if (now == check.checked) {
                shown = check
                boxes.remove()
            } else if (now == null) {
                boxes.remove()
            }
        }

        state.update { it.copy(noteChecks = noteChecks()) }
        return shown
    }

    /** The boxes on their way to the page, by idea, then by line. */
    private fun noteChecks(): Map<String, Map<Int, Boolean>> =
        checking.entries.groupBy({ it.key.first }, { it.key.second to it.value.checked }).mapValues { (_, boxes) -> boxes.toMap() }

    /**
     * An idea dragged somewhere else on the map: it ticks over each place it
     * could land, and lands with a tap; moved under another idea, where it
     * may no longer show, it says so, with Undo. (The long press's menu
     * never opened: it waits for the finger to lift without moving.)
     */
    private fun dragged(message: MapMessage.Drag) {
        when (message.phase) {
            "start" -> dragFrom = message.parentId
            "over" -> if (message.parentId != null) {
                events.trySend(MapEvent.Tick)
            }
            "end" -> {
                val from = dragFrom
                dragFrom = null
                val into = message.parentId ?: return
                events.trySend(MapEvent.Moved)

                if (into != from) {
                    val nodes = state.value.nodes
                    val idea = nodes[message.id]?.label(untitled())
                    val parent = nodes[into]?.label(untitled())

                    val moved = when {
                        idea != null && parent != null -> ShownText.Resource(R.string.map_moved_idea_into_idea, listOf(idea, parent))
                        parent != null -> ShownText.Resource(R.string.map_moved_the_idea_into_idea, listOf(parent))
                        idea != null -> ShownText.Resource(R.string.map_moved_idea_into_another_idea, listOf(idea))
                        else -> ShownText.Resource(R.string.map_moved_the_idea_into_another_idea)
                    }

                    events.trySend(MapEvent.Snackbar(moved, undo = true))
                }
            }
        }
    }

    /** What an idea without text is called, in the app's language, for messages and the viewer. */
    private fun untitled(): String = app.words.string(R.string.common_untitled)

    /**
     * Ideas the map the screen has that `next` leaves out, but the one a save
     * renamed (`renamedFrom`), were removed: what was on its way to them (a
     * copy, a drop, a paste) is for no idea any more, not even one renamed to
     * an id of theirs after. Run wherever the map is replaced: by a save, and
     * by the map drawn anew (undo, redo, a version brought back, a change from
     * elsewhere), whose renames the screen has followed by then.
     */
    private fun ideasLeft(next: MapState, renamedFrom: String? = null) {
        val kept = next.nodes.mapTo(HashSet()) { it.id }
        val removed = state.value.map?.nodes.orEmpty().map { it.id }.filter { it !in kept && it != renamedFrom }

        if (removed.isNotEmpty()) {
            followedIdeas.removed(removed)
            pictureTurns.removed(removed)
        }
    }

    /**
     * Ideas the map drawn anew (`next`) gives another picture, or none, as an
     * undo or a change from elsewhere does: a picture still copying in for
     * them is older than that one, and stays out ([PictureTurns]). The
     * screen's own changes end those turns as they're made ([change]).
     */
    private fun picturesReplaced(next: MapState) {
        val before = state.value.map?.nodes ?: return
        val pictures = next.nodes.associate { it.id to it.image?.src }
        val replaced = before.filter { it.id in pictures && pictures[it.id] != it.image?.src }.map { it.id }

        if (replaced.isNotEmpty()) {
            pictureTurns.replaced(replaced)
        }
    }

    /**
     * An open panel, the path, the presentation, the rehearsal, the study and a sketch keep their idea when new text gives
     * the idea a new id, and so do pictures, videos, sounds and files still on their way to it.
     */
    private fun follow(from: String, to: String) {
        followedIdeas.renamed(from, to)
        pictureTurns.renamed(from, to)
        sketching.renamed(from, to)

        if (from in presentationPath.path) {
            presentationPath.set(presentationPath.path.map { if (it == from) to else it })
        }

        control.renamed(from, to)

        if (maps.summary(id)?.metadata?.remembers(from) == true) {
            viewModelScope.launch { remembering { maps.renameIdea(id, from, to) } }
        }

        state.update { ui ->
            val panel = when (val current = ui.panel) {
                is Panel.Editor -> if (current.id == from) current.copy(id = to) else current
                is Panel.Details -> if (current.id == from) Panel.Details(to) else current
                is Panel.Menu -> if (current.id == from) current.copy(id = to) else current
                is Panel.Assistant -> if (current.subject == from) current.copy(subject = to) else current
                else -> current
            }

            ui.copy(panel = panel)
        }
    }

    /** Keeps a version to come back to with undo. */
    private fun remember(version: String) {
        if (version.isEmpty() || undoStack.lastOrNull() == version) {
            return
        }

        undoStack.addLast(version)
        undoSteps.addLast(++lastStep)
        trimUndo(undoStack)

        while (undoSteps.size > undoStack.size) {
            undoSteps.removeFirst()
        }

        redoStack.clear()
        redoSteps.clear()
        undoRenames.changed(undoStack)
    }

    /** Takes the last step to undo off its stack when it's `version`, the map as it is again: undoing to it would change nothing. */
    private fun forgetStepTo(version: String) {
        if (undoStack.lastOrNull() != version) {
            return
        }

        undoStack.removeLast()
        undoSteps.removeLastOrNull()
    }

    /** Where the reader is, the idea in focus and the view, as the page said it last. */
    private class ReaderPlace(val focus: String?, val view: String)

    private var placeJob: Job? = null

    /** Where the reader is, waiting for its pause to be written ([rememberPlace]): null once it's on its way. */
    private var placeWaiting: ReaderPlace? = null

    /** The last place [keepPlace] wrote, or is writing: the next waits for it, so the newest place is written last. */
    private var placeKept: Job? = null

    /** Whether the map's screen is in front ([inFront]). */
    private var screenInFront = true

    /**
     * Writes where the reader is, for the map to reopen there, once they've
     * stayed a moment: flying on through the map writes only where it stops.
     * Out of the front, or as the map closes, it's written at once
     * ([keepPlace]).
     */
    private fun rememberPlace(focus: String?, view: String) {
        placeJob?.cancel()
        val place = ReaderPlace(focus, view)
        placeWaiting = place

        if (!screenInFront) {
            keepPlace()
            return
        }

        placeJob = viewModelScope.launch {
            delay(600)
            remembering { maps.savePlace(id, place.focus, place.view) }

            if (placeWaiting === place) {
                placeWaiting = null
            }
        }
    }

    /**
     * Whether the map's screen is in front, `front`, as Orbit comes back to
     * it or starts to leave it. Out of it, where the reader is is written at
     * once, the place waiting for its pause as Orbit leaves and any the page
     * says after: from then on Android may stop Orbit at any moment. Left to
     * the pause, a reader who answered a card in study mode, saw the next one
     * and left at once would find the map back on the card before it.
     */
    fun inFront(front: Boolean) {
        screenInFront = front

        if (!front) {
            keepPlace()
        }
    }

    /** Writes where the reader is now, without waiting for its pause, on the app's scope, which the map closing doesn't stop. */
    private fun keepPlace() {
        val place = placeWaiting ?: return
        placeWaiting = null
        placeJob?.cancel()
        val before = placeKept

        placeKept = app.applicationScope.launch {
            before?.join()
            remembering { maps.savePlace(id, place.focus, place.view) }
        }
    }

    // What the screen asks for

    fun send(command: MapCommand) = page.send(command)

    /** Flies the map to idea `nodeId`, pointing it out with `point`: the person's doing, unless it's the assistant's (`byAssistant`), following a turn's changes. */
    fun focus(nodeId: String, point: Boolean = false, byAssistant: Boolean = false) {
        if (byAssistant) {
            assistantFlight = nodeId
        } else {
            moved()
        }

        page.send(MapCommand.Focus(nodeId))

        if (point) {
            state.update { it.copy(found = nodeId) }

            viewModelScope.launch {
                delay(1_600)
                state.update { ui -> if (ui.found == nodeId) ui.copy(found = null) else ui }
            }
        }
    }

    /** The person moved the map, or touched it ([moves]). */
    fun moved() {
        moving.update { it + 1 }
    }

    /**
     * Whether the page's new focus, from `before`, is the person's doing: any
     * other idea in focus or view, unless the assistant made it, flying the
     * map after a change, or with one of its map tools running on the page.
     * TalkBack's double tap and a mouse wheel reach the map only this way.
     */
    private fun byPerson(before: MapState, focus: MapMessage.Focus): Boolean {
        val reached = focus.path.lastOrNull()

        if (reached == before.path.lastOrNull() && focus.mode == before.mode) {
            return false
        }

        if (reached != null && reached == assistantFlight && focus.mode == ViewMode.FOCUS) {
            assistantFlight = null
            return false
        }

        return assistantCalls.get() == 0
    }

    fun goUp() {
        moved()
        val ui = state.value

        if (!ui.focused) {
            page.send(MapCommand.View(ViewMode.FOCUS))
        } else {
            ui.path.getOrNull(ui.path.size - 2)?.let { page.send(MapCommand.Focus(it.id)) }
        }
    }

    fun toggleView() {
        moved()
        page.send(MapCommand.View(if (state.value.focused) ViewMode.OVERVIEW else ViewMode.FOCUS))
    }

    /** Opens the field for a new idea in the orbit of `parentId` (default: the node in focus). */
    fun addIdea(parentId: String? = null, index: Int? = null) {
        val parent = parentId ?: state.value.sun?.id ?: state.value.map?.root?.id ?: return
        versionHistory.close()
        state.update { it.copy(panel = null) }
        page.send(MapCommand.EditNew(parent, index))
    }

    fun rename(nodeId: String) {
        versionHistory.close()
        state.update { it.copy(panel = null) }
        page.send(MapCommand.Edit(nodeId))
    }

    /**
     * Sets attributes; `null` removes one. With `onto`, only while the idea's
     * picture, video, sound or page is still the file it gives (see
     * [MapCommand.Update]). A picture set or taken off is the idea's latest:
     * copies of pictures still under way for it stay out ([PictureTurns]).
     */
    fun update(nodeId: String, changes: Map<String, JsonElement?>, onto: Map<String, String?>? = null) {
        versionHistory.showNow()

        if ("image" in changes) {
            pictureTurns.changed(nodeId, changes["image"])
        }

        page.send(MapCommand.Update(nodeId, JsonObject(changes.mapValues { it.value ?: JsonNull }), onto))
    }

    fun update(nodeId: String, key: String, value: JsonElement?) = update(nodeId, mapOf(key to value))

    /**
     * Gives the idea `date`, its reminder's moment. An idea with another's
     * name gets an anchor with it, if it has none, so its reminder opens it,
     * and only it, wherever either moves ([anchorForDate]).
     */
    fun setDate(nodeId: String, date: IdeaDate) {
        val nodes = state.value.map?.nodes.orEmpty()
        val anchor = nodes.firstOrNull { it.id == nodeId }?.let { anchorForDate(nodes, it) }
        val changes = mapOf("due" to JsonPrimitive(date.text)) + anchor?.let { mapOf("attrs" to JsonObject(mapOf(ANCHOR_KEY to JsonPrimitive(it)))) }.orEmpty()
        update(nodeId, changes)
    }

    /**
     * Sets attributes as [update] does, and waits for the page to say what
     * came of it, so what's said after is so: true once the idea has them,
     * and the map's save with them is on its way (the page posts it first);
     * false when the map has no idea `nodeId` now (removed, or renamed,
     * meanwhile), `onto` no longer holds, or the map can't be changed now.
     * Throws [PageException] when Orbit declined the change
     * ([PageException.Kind.Refused]), or the page didn't say, as one that
     * stopped, or answers too late, when it may yet make it.
     */
    suspend fun change(nodeId: String, changes: Map<String, JsonElement?>, onto: Map<String, String?>? = null): Boolean {
        versionHistory.showNow()

        if ("image" in changes) {
            pictureTurns.changed(nodeId, changes["image"])
        }

        val made = JsonObject(changes.mapValues { it.value ?: JsonNull })
        return page.request(Boolean.serializer()) { job -> MapCommand.Update(nodeId, made, onto, job) }
    }

    /** Sets a goal's numbers or unit, keeping the idea's other attributes; `JsonNull` removes one. */
    fun setGoal(nodeId: String, changes: Map<String, JsonElement>) {
        if (changes.isNotEmpty()) {
            update(nodeId, "attrs", JsonObject(changes))
        }
    }

    /**
     * Checks or unchecks a box of a checklist in idea `nodeId`'s note, by its
     * line: the page changes that box in the note it has, so the map's file
     * changes on that line alone. The details show it at once; once it's
     * saved, a message says so, with Undo.
     */
    fun checkNote(nodeId: String, check: NoteCheck) {
        if (!takesEdits() || locked.value) {
            return
        }

        versionHistory.showNow()
        checking.remove(nodeId to check.line)
        checking[nodeId to check.line] = check
        state.update { it.copy(noteChecks = noteChecks()) }
        page.send(MapCommand.CheckNote(nodeId, check.line, check.checked))
        events.trySend(MapEvent.Tick)
    }

    /** Adds to a goal's number, or takes off below 0: an edit like any other, saved and undone the same way. */
    fun addToGoal(nodeId: String, amount: BigDecimal) {
        versionHistory.showNow()
        page.send(MapCommand.AddToGoal(nodeId, number(amount)))
    }

    /** Deletes an idea, with Undo; `cut` says it was copied first. */
    fun remove(nodeId: String, cut: Boolean = false) {
        val node = state.value.nodes[nodeId] ?: return
        versionHistory.close()
        state.update { it.copy(panel = null) }
        page.send(MapCommand.Remove(nodeId))
        val message = if (cut) R.string.map_cut_idea else R.string.map_deleted_idea
        events.trySend(MapEvent.Snackbar(ShownText.Resource(message, listOf(node.label(untitled()))), undo = true))
    }

    /** Whether this map is private: what's copied from it is marked sensitive. */
    fun isPrivate(): Boolean = maps.summary(id)?.metadata?.isPrivate == true

    /** How many times private maps have locked: what something that takes a while began with, for [lockedSince]. */
    fun locks(): Int = app.privateLock.view.value.locks

    /** Whether this map is private and locked now, or locked since private maps had locked `locks` times, unlocked again or not. */
    fun lockedSince(locks: Int): Boolean = isPrivate() && (lockedNow() || locks() != locks)

    /** Whether map `mapId` is private and locked now. */
    private fun hiddenPrivate(mapId: String): Boolean = maps.summary(mapId)?.let { app.privateLock.view.value.hides(it) } == true

    /** Whether map `mapId` is private and locked now, or locked since private maps had locked `locks` times, unlocked again or not. */
    private fun hiddenSince(mapId: String, locks: Int): Boolean = maps.summary(mapId)?.metadata?.isPrivate == true && (hiddenPrivate(mapId) || locks() != locks)

    /**
     * Whether what's pasted now may still land once it's copied in, asked
     * right before it does: the map takes it as it takes a drop
     * ([takesDrops]), and, private, hasn't locked meanwhile, however quickly
     * it was unlocked again.
     */
    private fun pasteLands(): () -> Boolean {
        val locks = locks()
        return { takesDrops(state.value, lockedNow()) && !lockedSince(locks) }
    }

    /**
     * Whether what's copied in from the phone now, chosen in the editor or
     * shared to Orbit, may still land once it's in, asked right before it
     * does: not on a private map that locked meanwhile, however quickly it
     * was unlocked again.
     */
    private fun copyLands(): () -> Boolean {
        val locks = locks()
        return { !lockedSince(locks) }
    }

    /**
     * Copies an idea and everything under it, to paste here, in another map
     * or in another app; with `cut`, the idea goes too, with Undo. The root
     * stays: cutting it copies it.
     */
    fun copy(nodeId: String, cut: Boolean = false) {
        val node = state.value.nodes[nodeId] ?: return
        // A private map that locks as the page writes the idea out puts nothing on the clipboard, however quickly it's unlocked again.
        val locks = locks()

        viewModelScope.launch {
            val copied = try {
                page.request(CopiedIdea.serializer()) { job -> MapCommand.Copy(job, nodeId) }
            } catch (failed: PageException) {
                events.trySend(MapEvent.Snackbar(ShownText.Plain(failed.message.orEmpty())))
                return@launch
            }

            if (lockedSince(locks)) {
                return@launch
            }

            if (!app.clipboard.copy(node.text, copied.text, copied.markdown, id, sensitive = isPrivate())) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_too_much_to_copy)))
                return@launch
            }

            // Cutting where the map takes nothing pasted (presented, made into a path, read-only…) only copies, as the root does.
            if (cut && !node.isRoot && takesDrops(state.value, locked.value)) {
                remove(nodeId, cut = true)
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                // From Android 13 on, Android shows what was copied itself.
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_copied_idea, listOf(node.label(untitled())))))
            }
        }
    }

    /** What pasting would add to an idea now, if anything; this doesn't read what was copied. */
    fun pasteable(): Pasteable? = app.clipboard.pasteable()

    /**
     * Pastes what was copied into an idea: text becomes ideas under it (see
     * web/paste.ts), with one Undo, and a picture becomes its picture. An idea
     * copied from another map brings the pictures and videos it points to.
     * A map takes a paste where it takes a drop ([takesDrops]): not while
     * it's presented, made into a path or studied, nor when it can't change.
     */
    fun paste(parentId: String) {
        if (!canPasteInto(parentId)) {
            return
        }

        when (val clip = app.clipboard.read()) {
            null -> events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_nothing_to_paste)))
            is Clip.Picture -> mediaAdding.addPicture(parentId, clip.uri, app.clipboard.resolver, pasted = true, takes = pasteLands())
            is Clip.Ideas -> pasteIdeas(parentId, clip)
        }
    }

    /**
     * Pastes ideas copied in Orbit, or text, under `parentId`, with one Undo
     * (see [paste]). Ideas copied from another map bring the pictures,
     * videos and sounds they point to: when those can't come, past the
     * map's room or not copied, as on a full disk, nothing is pasted, and
     * the message says so. The ideas go under `parentId` as it is once
     * they're copied: renamed meanwhile, under its new id; removed, nowhere,
     * which is said. Both maps' locks are asked again then, right before the
     * paste lands: a private map that locked meanwhile, unlocked again since
     * or not, takes nothing, and one they came from gives none of them.
     */
    fun pasteIdeas(parentId: String, clip: Clip.Ideas) {
        if (!canPasteInto(parentId)) {
            return
        }

        val parent = followedIdeas.follow(parentId)
        val lands = pasteLands()
        val locks = locks()

        viewModelScope.launch {
            // The files copied in for the pasted text: taken back unless the page is asked to paste them, and let go of as
            // coming in should the page fail.
            var copied: CopiedMedia? = null
            var asked = false

            try {
                // A locked private map's pictures, videos and sounds stay in it: what was copied from it pastes as text. Those that
                // come may come under names of their own, which the pasted text points at. Once copied, they're the paste's to
                // take back, the screen going meanwhile or not.
                copied = clip.sourceMap?.takeUnless { source -> hiddenPrivate(source) }?.let { source -> withContext(NonCancellable) { maps.copyMedia(source, id, clip.text) } }
                currentCoroutineContext().ensureActive()

                // The map they came from, locked meanwhile, unlocked again since or not, gives them as text, as it would have locked
                // to begin with: its files go before that text lands, which may point at them by the same names.
                copied?.takeIf { clip.sourceMap?.let { source -> hiddenSince(source, locks) } == true }?.let { media ->
                    copied = null
                    withContext(NonCancellable) { takeBack(media) }
                    currentCoroutineContext().ensureActive()
                }

                // From here until the page has it, nothing waits: no lock can come between asking and pasting. This map, locked
                // meanwhile, takes nothing.
                if (!lands()) {
                    return@launch
                }

                // Removed while its pictures were copied in: nothing goes anywhere, which is said, and its copies go again.
                if (parent.gone) {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_paste_idea_gone)))
                    return@launch
                }

                val text = copied?.text ?: clip.text
                asked = copied != null
                val pasted = page.request(PastedIdeas.serializer()) { job -> MapCommand.Paste(job, parent.id, text) }

                if (pasted.count == 0) {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_nothing_to_paste)))
                } else {
                    events.trySend(MapEvent.Snackbar(ShownText.Plural(R.plurals.map_pasted_ideas, pasted.count), undo = true))
                }
            } catch (refused: MediaRefusedException) {
                events.trySend(MapEvent.Snackbar(ShownText.Plain(refused.message.orEmpty())))
            } catch (failed: PageException) {
                // A page that never had them, or stopped, never pastes them: they go again. One that may yet paste them, late,
                // leaves their copies, which take none of the map's room as coming in.
                copied?.takeIf { asked }?.let { media ->
                    if (failed.kind in NEVER_PASTED) {
                        asked = false
                    } else {
                        maps.letGo(id, media.copied)
                    }
                }

                events.trySend(MapEvent.Snackbar(ShownText.Plain(failed.message.orEmpty())))
            } catch (failed: IOException) {
                Logs.warn("OrbitMap", "Couldn't copy the pasted ideas' pictures, videos and sounds", failed)
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_paste_media_failed)))
            } finally {
                // Copied for a paste the page was never asked for: they go again, each new to the map, and take none of its room.
                copied?.takeUnless { asked }?.let { media -> withContext(NonCancellable) { takeBack(media) } }
            }
        }
    }

    /**
     * Files copied into the map for a paste that never reached its page go
     * again, but one its text came to point at meanwhile, and none of them
     * takes the map's room as coming in any more.
     */
    private suspend fun takeBack(media: CopiedMedia) {
        maps.letGo(id, media.copied)
        maps.takeBack(id, media.copied)
    }

    /**
     * Whether something can be pasted into idea `parentId` now: the map takes
     * it as it takes a drop ([takesDrops]: changeable, at its latest version,
     * and not presented, studied or made into a path, nor behind its lock this
     * very moment), and has the idea.
     */
    private fun canPasteInto(parentId: String): Boolean = takesDrops(state.value, lockedNow()) && state.value.nodes[parentId] != null

    /**
     * Makes idea `nodeId`'s branch a map of its own: the idea, with everything
     * under it, moves into a new map, and stays here as a stub that links to
     * it, its text, icon, color and anchor kept. The new map is written first,
     * from the branch's lines as the map has them, with copies of the
     * pictures, videos, sounds and files it points at, private as this map is;
     * then this map's change, one step to undo. When that change can't be
     * made, or isn't written, the new map goes to the trash, and the branch
     * stays here as it was; leaving the map before the change is asked for
     * does the same. The screen says how it went, with Open and Undo. Not for
     * the center, an idea with nothing under it, or while the map takes no
     * edits; one split at a time.
     */
    fun makeMapOfItsOwn(nodeId: String) {
        val node = state.value.nodes[nodeId] ?: return

        if (splitting || node.isRoot || node.childCount == 0 || !takesDrops(state.value, lockedNow())) {
            return
        }

        splitting = true

        viewModelScope.launch {
            try {
                split(node)
            } finally {
                splitting = false
                splitWrite = null
            }
        }
    }

    /**
     * Makes idea `nodeId`'s branch a map of its own for the assistant, as
     * [makeMapOfItsOwn] does, the screen saying so with Open and Undo; the
     * assistant hears what came of it, in words for the AI.
     */
    private suspend fun splitForAssistant(nodeId: String, private: Boolean): ScreenSplit {
        val node = state.value.nodes[nodeId] ?: return ScreenSplit.NotMade(SPLIT_NO_IDEA)

        when {
            node.isRoot -> return ScreenSplit.NotMade(SPLIT_CENTER)
            node.childCount == 0 -> return ScreenSplit.NotMade(SPLIT_LEAF)
            splitting -> return ScreenSplit.NotMade(SPLIT_BUSY)
            !takesDrops(state.value, lockedNow()) -> return ScreenSplit.NotMade(SPLIT_UNCHANGEABLE)
        }

        splitting = true

        return try {
            split(node, private = private, assistant = true)
        } finally {
            splitting = false
            splitWrite = null
        }
    }

    /**
     * The map's text a change of the assistant's that Orbit's map tools
     * don't make (a link, a file) was made on, for the turn's Undo
     * ([MapToolAnswer.base]): `before`, the text as the change was sent,
     * while its own save is the only one this screen took since, `taken`
     * saves in; null once another came too, so the turn's Undo is never
     * offered over what that one brought.
     */
    private fun baseSince(before: String, taken: Int): String? = before.takeIf { savesTaken - taken <= 1 }

    /**
     * Gives idea `nodeId` the link `url` for the assistant (to another map,
     * or an idea in it), as the editor's Link section does: what's being
     * typed on the map saved first, then the change, saved and undone as
     * any. Answered with the map's text once it has it, and the text it was
     * made on, so the turn's Undo takes it back with the rest.
     */
    private suspend fun linkForAssistant(nodeId: String, url: String): MapToolAnswer {
        val ui = state.value

        if (!ui.ready || ui.pageProblem != null) {
            return MapToolAnswer(ok = false, text = "", refused = "map")
        }

        if (!ui.takesEdits || ui.keptFromChanges != null || lockedNow()) {
            return MapToolAnswer(ok = false, text = LINK_UNCHANGEABLE)
        }

        val node = ui.nodes[nodeId] ?: return MapToolAnswer(ok = false, text = LINK_NO_IDEA)
        val path = ui.map?.nodes?.let { pathOf(it, node) }
        typingSaved()
        val before = markdown
        val taken = savesTaken

        val linked = try {
            change(node.id, mapOf("link" to JsonPrimitive(url)))
        } catch (failed: PageException) {
            false
        }

        return when {
            !linked -> MapToolAnswer(ok = false, text = LINK_NOT_MADE)
            // Its save set aside, as one that crossed a change from elsewhere is, the link is in the history, not on the map.
            // Only that idea's own link counts: another idea may link to the same place already.
            MapText.outline(markdown, app.words).links.none { !it.inNote && it.url == url && it.path == path } -> MapToolAnswer(ok = false, text = LINK_NOT_SAVED)
            else -> MapToolAnswer(ok = true, text = "", changed = true, nodes = listOf(node.id), markdown = markdown, base = baseSince(before, taken))
        }
    }

    /**
     * Adds `file`, in the map's folder already, to idea `nodeId`'s files for
     * the assistant, as adding one by hand does: what's being typed on the
     * map saved first. It's a change of the turn's, which the turn's Undo
     * takes back with the rest, so no message of its own offers Undo.
     * Answered with the map's text once it has it, and the text it was made
     * on.
     */
    private suspend fun attachForAssistant(nodeId: String, file: MapFile): MapToolAnswer {
        val ui = state.value

        if (!ui.ready || ui.pageProblem != null) {
            return MapToolAnswer(ok = false, text = "", refused = "map")
        }

        // Refused before the page has it, the file is said to be no part of the map (`refused`), and goes from its folder.
        if (!ui.takesEdits || ui.keptFromChanges != null || lockedNow()) {
            return MapToolAnswer(ok = false, text = LINK_UNCHANGEABLE, refused = "map")
        }

        val node = ui.nodes[nodeId] ?: return MapToolAnswer(ok = false, text = LINK_NO_IDEA, refused = "map")
        typingSaved()
        val before = markdown
        val taken = savesTaken

        // A page that didn't answer may have added it yet.
        val added = try {
            filesOnIdea(node.id, listOf(file))
        } catch (failed: PageException) {
            null
        }

        return when {
            added == null -> MapToolAnswer(ok = false, text = ATTACH_NOT_MADE)
            !added -> MapToolAnswer(ok = false, text = ATTACH_NOT_MADE, refused = "map")
            // Its save set aside, as one that crossed a change from elsewhere is, the file is in the history, not on the map.
            file.src !in markdown -> MapToolAnswer(ok = false, text = ATTACH_NOT_SAVED)
            else -> MapToolAnswer(ok = true, text = "", changed = true, nodes = listOf(node.id), markdown = markdown, base = baseSince(before, taken))
        }
    }

    /**
     * Makes `node`'s branch a map of its own, private when this map is or
     * when `private` says so; for the assistant (`assistant`), its id with a
     * random ending, so it says nothing of other maps' titles.
     */
    private suspend fun split(node: MapNode, private: Boolean = false, assistant: Boolean = false): ScreenSplit {
        finishEditing()
        val label = node.label(untitled())
        val private = isPrivate() || private

        // Made private meanwhile, this map makes the new one private too: as it's made, and after, before anything says its name.
        fun privateNow(): Boolean = private || isPrivate()

        val locks = locks()
        // The new map's id, and the one links from it back into this map name this one by.
        val (sourceId, replacing) = app.links?.ownId(id, markdown) ?: MapOrbitId.read(markdown).let { (it ?: MapLink.newOrbitId()) to it }
        val orbitId = app.links?.newId() ?: MapLink.newOrbitId()

        val planned = try {
            page.request(PlannedSplit.serializer()) { job -> MapCommand.PlanSplit(job, node.id, orbitId, sourceId, replacing) }
        } catch (failed: PageException) {
            events.trySend(MapEvent.Snackbar(ShownText.Plain(failed.message.orEmpty())))
            return ScreenSplit.NotMade(SPLIT_PAGE_FAILED)
        }

        val branch = planned.markdown

        if (branch == null) {
            events.trySend(MapEvent.Snackbar(splitRefusal(planned.refused, label), private = privateNow()))
            return ScreenSplit.NotMade(splitRefusedForAssistant(planned.refused))
        }

        // The new map first, whole, even as the screen goes meanwhile: nothing here changes until it's there.
        val made = try {
            withContext(NonCancellable) { maps.addBranch(id, branch, private, randomId = assistant) }
        } catch (refused: MediaRefusedException) {
            events.trySend(MapEvent.Snackbar(ShownText.Plain(refused.message.orEmpty())))
            return ScreenSplit.NotMade(SPLIT_NO_ROOM)
        } catch (failed: IOException) {
            Logs.warn("OrbitMap", "Couldn't make a branch a map of its own", failed)
            events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.links_split_not_made, listOf(label)), private = privateNow()))
            return ScreenSplit.NotMade(SPLIT_NOT_WRITTEN)
        }

        // Until the split is over, this map made private makes the new one private with it, at once (MapRepository.setPrivate);
        // keepPrivate makes sure of it after, for one that came back under another id.
        try {
            // This map made private once the new one was there: so is the new one, before it's in the trash or said to be made.
            suspend fun keepPrivate(map: String) {
                if (privateNow()) {
                    makePrivate(map)
                }
            }

            // Left meanwhile, locked, or now presented, studied or read-only, the map takes no change: the branch stays here, and
            // the new map goes to the trash, quietly under a lock or with the screen gone.
            val gone = !currentCoroutineContext().isActive

            if (gone || lockedSince(locks) || !takesDrops(state.value, lockedNow())) {
                keepPrivate(made)
                val trashed = trash(made)

                if (!gone && !lockedSince(locks)) {
                    events.trySend(MapEvent.Snackbar(splitUndone(ShownText.Resource(R.string.links_split_changed, listOf(label)), trashed), private = privateNow()))
                }

                return ScreenSplit.NotMade(SPLIT_CHANGED)
            }

            // Then this map's change, made only on the map as the page worked the split out, and heard whatever happens meanwhile.
            val writing = SplitWrite(made, branch, label).also { splitWrite = it }
            // The text it's made on, for the assistant's turn to take it back with the rest.
            val before = markdown
            val taken = savesTaken
            val changed = withContext(NonCancellable) { askToSplit(writing) }

            if (changed.refused != null) {
                keepPrivate(made)
                val trashed = trash(made)
                events.trySend(MapEvent.Snackbar(splitUndone(ShownText.Resource(R.string.links_split_changed, listOf(label)), trashed), private = privateNow()))
                return ScreenSplit.NotMade(SPLIT_CHANGED)
            }

            // A change the storage keeps not taking is waited for a while, then left as it is: both maps hold the branch then.
            // The screen going meanwhile writes the change as it closes.
            val written = withTimeoutOrNull(SPLIT_WRITE_MILLISECONDS) { writing.result.await() }
            val record = writing.record

            if (written != null && written != WriteResult.Written) {
                record?.let(splits::remove)

                // Undone meanwhile, the new map went to the trash with the Undo; brought back by a Redo, under the id it came back with.
                if (record?.undone != true) {
                    val newMap = record?.newMap ?: made
                    keepPrivate(newMap)
                    val trashed = trash(newMap)
                    events.trySend(MapEvent.Snackbar(splitUndone(splitNotWritten(written, label), trashed), private = privateNow()))
                }

                return ScreenSplit.NotMade(if (written == WriteResult.Changed) SPLIT_CHANGED else SPLIT_NOT_WRITTEN)
            }

            // Undone before its change was written: the Undo said what it did, and its map goes to the trash as private as
            // this one is now, for Redo to bring back so.
            if (record?.undone == true) {
                keepPrivate(record.newMap)
                return ScreenSplit.NotMade(SPLIT_UNDONE)
            }

            keepPrivate(record?.newMap ?: made)

            events.trySend(
                MapEvent.Snackbar(
                    ShownText.Plural(R.plurals.links_split_made, planned.count, listOf(planned.count, label)),
                    undo = record != null,
                    onUndo = record?.let { { undoSplit(it) } },
                    private = privateNow(),
                    other = ShownText.Resource(R.string.common_open),
                    onOther = { linking.follow("${MAP_LINK_SCHEME}$orbitId", node.id, label) },
                ),
            )

            return ScreenSplit.Made(made, planned.count, markdown, base = baseSince(before, taken))
        } finally {
            maps.branchMade(made)
        }
    }

    /**
     * Asks the page to make the split it worked out. A page that doesn't
     * answer in time is asked to forget it, and says whether it made it after
     * all; one that can't answer that either never made it, unless its save of
     * it came.
     */
    private suspend fun askToSplit(writing: SplitWrite): SplitMade {
        val asked = try {
            page.request(SplitMade.serializer()) { job -> MapCommand.Split(job) }
        } catch (failed: PageException) {
            try {
                page.request(SplitMade.serializer()) { job -> MapCommand.Split(job, forget = true) }
            } catch (again: PageException) {
                SplitMade(refused = "page")
            }
        }

        return if (asked.refused != null && writing.saved) SplitMade() else asked
    }

    /** Makes map `map` private if it isn't, whatever happens meanwhile; storage that won't take it leaves it as it is. */
    private suspend fun makePrivate(map: String) {
        if (maps.summary(map)?.metadata?.isPrivate != false) {
            return
        }

        try {
            withContext(NonCancellable) { maps.setPrivate(map, true) }
        } catch (failed: IOException) {
            Logs.warn("OrbitMap", "Couldn't make a new map private as its map became", failed)
        }
    }

    /** Sends the map a split made to the trash, whatever happens meanwhile: whether it went there. */
    private suspend fun trash(map: String): Boolean = withContext(NonCancellable) { maps.delete(map) != null }

    /** Keeps the record of a split, for its Undo and Redo: the latest few. */
    private fun keepSplit(record: SplitRecord) {
        splits.addLast(record)

        while (splits.size > SPLITS_KEPT) {
            splits.removeFirst()
        }
    }

    /**
     * The split's own Undo: the branch back here, and the new map to the
     * trash, as long as neither changed since; otherwise it says why, and
     * leaves both as they are.
     */
    private fun undoSplit(split: SplitRecord) {
        // Undone already, from the top bar: there's nothing more to do.
        if (split.undone) {
            return
        }

        viewModelScope.launch {
            if (undoSteps.lastOrNull() != split.step) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.links_split_undo_changed_here, listOf(split.idea)), private = isPrivate()))
                return@launch
            }

            if (!unchanged(split)) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.links_split_undo_changed_there, listOf(split.idea)), private = isPrivate()))
                return@launch
            }

            // Changed while the new map was read: that's no longer the step to undo.
            if (split.undone || undoSteps.lastOrNull() != split.step) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.links_split_undo_changed_here, listOf(split.idea)), private = isPrivate()))
                return@launch
            }

            undo()
        }
    }

    /** Whether the map a split made still has the text it was made with. */
    private suspend fun unchanged(split: SplitRecord): Boolean =
        maps.summary(split.newMap) != null && runCatching { maps.read(split.newMap) }.getOrNull() == split.newText

    /**
     * A split undone, its branch coming back here: once the text with the
     * branch is written here (`restored`), the map the split made goes to the
     * trash, for Redo to bring back, as the split wrote that map before this
     * one. Unless it changed since, can't go there, or the text here wasn't
     * written: then it stays, and the screen says so. Undo and Redo of splits
     * run one after the other, to the end, even as the screen goes.
     */
    private fun unsplit(split: SplitRecord, restored: WriteWait) {
        split.undone = true
        restoreWaits += restored

        app.applicationScope.launch(Dispatchers.Main) {
            splitWork.withLock {
                val written = withTimeoutOrNull(SPLIT_WRITE_MILLISECONDS) { restored.result.await() }
                restoreWaits.remove(restored)

                val why = when {
                    written != WriteResult.Written -> R.string.links_split_map_kept_unsaved
                    !unchanged(split) -> R.string.links_split_map_stays
                    else -> {
                        // As private as this map is now, so a Redo brings it back so.
                        if (isPrivate()) {
                            makePrivate(split.newMap)
                        }

                        // Only as it was made: an edit there since it was read keeps it, under the same lock as the edit's write.
                        split.trashed = maps.delete(split.newMap, unlessChangedFrom = split.newText)

                        when {
                            split.trashed != null -> null
                            !unchanged(split) -> R.string.links_split_map_stays
                            else -> R.string.links_split_map_not_trashed
                        }
                    }
                }

                why?.let { events.trySend(MapEvent.Snackbar(ShownText.Resource(it, listOf(split.idea)), private = isPrivate())) }
            }
        }
    }

    /**
     * A split redone: the map it made comes back from the trash, where its
     * Undo sent it, and only then does the branch leave this map again, if
     * that's still the step to redo. A map that can't come back keeps the
     * branch here, and the screen says so.
     */
    private fun resplit(split: SplitRecord) {
        app.applicationScope.launch(Dispatchers.Main) {
            splitWork.withLock {
                val trashed = split.trashed

                if (trashed != null) {
                    val back = maps.restore(trashed)

                    if (back == null) {
                        events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.links_split_not_back, listOf(split.idea)), private = isPrivate()))
                        return@withLock
                    }

                    split.newMap = back
                    split.trashed = null

                    // This map made private since the Undo: so is the map back from the trash.
                    if (isPrivate()) {
                        makePrivate(back)
                    }
                }

                if (!closing && split.undone && redoSteps.lastOrNull() == split.step) {
                    split.undone = false
                    redoNow()
                } else if (trashed != null) {
                    // Nothing to redo any more: the branch stays here, and its map goes back to the trash, unless it changed since.
                    split.trashed = maps.delete(split.newMap, unlessChangedFrom = split.newText)
                }
            }
        }
    }

    fun duplicate(nodeId: String) {
        versionHistory.close()
        state.update { it.copy(panel = null) }
        page.send(MapCommand.Duplicate(nodeId))
    }

    fun move(nodeId: String, parentId: String, index: Int?) {
        versionHistory.showNow()
        page.send(MapCommand.Move(nodeId, parentId, index))
    }

    fun setOptions(changes: Map<String, JsonElement?>) {
        versionHistory.showNow()
        page.send(MapCommand.Options(JsonObject(changes.mapValues { it.value ?: JsonNull })))
    }

    fun undo() {
        // Under its lock, a private map takes no change, from a key or anywhere else.
        if (state.value.readOnly != null || locked.value) {
            return
        }

        // Text being typed on the map, or just typed in the source editor, is saved first: undone, redo brings it back.
        afterTypingOnTheMap {
            sourceEditing.afterTyping {
                val version = undoStack.removeLastOrNull() ?: return@afterTyping
                val step = undoSteps.removeLastOrNull()
                redoStack.addLast(markdown)
                step?.let(redoSteps::addLast)
                val split = splits.lastOrNull { it.step == step && !it.undone }
                val renames = undoRenames.undo(version, markdown)
                restore(version, renames)

                // Undoing a branch made a map of its own sends that map to the trash once the branch is written back here,
                // unless it changed since.
                split?.let { unsplit(it, WriteWait().apply { saving(generation, saveCount) }) }
                // An idea renamed since has its old text, and so its old id, again: what follows it goes back with it.
                renames.forEach { (from, to) -> follow(from, to) }
            }
        }
    }

    fun redo() {
        if (state.value.readOnly != null || locked.value) {
            return
        }

        // Text being typed on the map is saved first, a change of its own, after which there's nothing to redo.
        afterTypingOnTheMap {
            sourceEditing.afterTyping {
                // Redoing a branch made a map of its own brings that map back from the trash first.
                val split = splits.lastOrNull { it.step == redoSteps.lastOrNull() && it.undone }

                if (split != null) {
                    resplit(split)
                } else {
                    redoNow()
                }
            }
        }
    }

    /** Redoes the last step undone, now. */
    private fun redoNow() {
        val version = redoStack.removeLastOrNull() ?: return
        val step = redoSteps.removeLastOrNull()
        undoStack.addLast(markdown)
        step?.let(undoSteps::addLast)
        val renames = undoRenames.redo(version, markdown)
        restore(version, renames)
        renames.forEach { (from, to) -> follow(from, to) }
    }

    /**
     * Runs `change` once what's being typed on the map, if a field is open
     * there, is the map's: the field closes, and its save has come by the
     * time `change` runs, as the page answers a check only after everything
     * it said before it. So an undo, a redo or the map drawn from Edit as
     * text comes after the typing, and can take it back, rather than closing
     * the field over it, which keeps nothing of it where the idea typed into
     * isn't there any more, or the text can't be changed. With no field open,
     * `change` runs at once; with a page that doesn't answer in time, never.
     */
    private fun afterTypingOnTheMap(change: () -> Unit) {
        if (!state.value.editing) {
            change()
            return
        }

        viewModelScope.launch {
            // A page too busy to answer in time may still save the typing later, at the revision the change would keep,
            // so over it: the change isn't made, and the typing stays the map's. Pressed again, it comes after it.
            if (typingSaved()) {
                change()
            }
        }
    }

    /**
     * Closes the field for typing on the map, if one is open, and waits for
     * what was typed to be saved, as the page answers a check only after
     * everything it said before it: true once it's the map's, and at once with
     * no field open; false when the page didn't answer in time.
     */
    private suspend fun typingSaved(): Boolean {
        if (!state.value.editing) {
            return true
        }

        val typing = page
        typing.send(MapCommand.StopEditing(true))

        val heard = withTimeoutOrNull(FINISH_EDITING_MILLISECONDS) {
            try {
                typing.request(CheckedMap.serializer()) { job -> MapCommand.Check(job, "") }
            } catch (stopped: PageException) {
                // A page that stopped has nothing more to say.
            }

            true
        }

        return heard == true
    }

    /**
     * Makes `version` the map again: drawn, saved exactly as it is, and in the
     * source editor if it's open. `renames`, the ideas going back to `version`
     * renames, in order, by their Orbit ids, carry their anchors with them.
     */
    private fun restore(version: String, renames: List<Pair<String, String>> = emptyList()) {
        // The page draws it over a version on show: the history, if it's open, is on the map as it is now again.
        versionHistory.stopShowing()
        state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty(), history = it.history?.copy(showing = null)) }
        // Undone past a link's making, the map keeps its link id and the anchors of ideas still there.
        val restoring = linkKeeping.restoring(version, markdown, composed(renames))
        markdown = restoring.text
        page.send(restoring.command(generation))
        save(restoring.text)
        sourceEditing.follow(restoring.text)
    }

    fun show(panel: Panel?) {
        // Under its lock, nothing of a private map opens; what's open may still close.
        if (panel != null && locked.value) {
            return
        }

        // A map that can only be looked at offers nothing that would change it: the page keeps none of it.
        if (panel?.changesTheMap == true && state.value.readOnly != null) {
            return
        }

        // The editor opening on an idea starts its fields over; asked for the idea it's on, it stays as it is.
        val shown = when {
            panel !is Panel.Editor -> panel
            (state.value.panel as? Panel.Editor)?.id == panel.id -> state.value.panel
            else -> {
                editorOpenings += 1
                panel.copy(opened = editorOpenings)
            }
        }

        if (shown != state.value.panel) {
            state.update { it.copy(mediaProblem = null, videoNote = null) }
        }

        // Leaving the version history: the map as it is now comes back.
        if (shown !is Panel.History) {
            versionHistory.close()
        }

        state.update { it.copy(panel = shown) }
    }

    // Version history

    /**
     * Opens the version history: the versions kept, newest first, with the
     * map as it is now showing. What each one changed is worked out as its
     * row asks ([summarizeVersion]), one at a time, off the main thread.
     */
    fun openHistory() {
        // Opened again, the history starts over from the map as it is now.
        versionHistory.close()
        stopEditing(save = true)
        versionHistory.open()
    }

    /** A row of the history asks what its version holds or changed: worked out in turn, once. */
    fun summarizeVersion(time: Long) = versionHistory.summarize(time)

    /**
     * Shows a version on the map, to look at; null shows the map as it is
     * now. The last one chosen is the one shown, however long each takes to
     * read, and none is once the history has closed.
     */
    fun showVersion(time: Long?) = versionHistory.show(time)

    /**
     * Makes a version the map again: the map as it is now goes into the
     * history first, and Undo brings it back. Text typed in the source
     * editor a moment ago is the map's first, and the editor then shows the
     * version, so what's typed next is typed on it. So is what's typed on
     * the map, its field closed first, as for an undo: its save, however late
     * the page sends it, comes before the restore, never over it. A map a
     * newer Orbit made is never replaced by one (see [MapUi.restoresVersions]).
     */
    fun restoreVersion(time: Long) {
        if (!state.value.restoresVersions) {
            return
        }

        viewModelScope.launch {
            val text = versionHistory.read(time) ?: return@launch

            afterTypingOnTheMap {
                sourceEditing.afterTyping {
                    viewModelScope.launch {
                        // Found to be a newer Orbit's meanwhile, as its typing's save came, it stays as it is.
                        if (state.value.restoresVersions) {
                            restoreVersionText(time, text)
                        }
                    }
                }
            }
        }
    }

    /** The map as this screen has it now, its last edits included: what the assistant's Undo goes by. Null while the map isn't drawn. */
    suspend fun assistantView(): AssistantMapView? = withContext(Dispatchers.Main) {
        markdown.takeIf { state.value.ready }?.let { AssistantMapView(revisionOf(it)) }
    }

    /**
     * Takes back a turn of the assistant's on this map: `version`, the map
     * before the turn's first change to it, becomes the map again, as one
     * change of its own that Undo takes back in turn, the map as it is now
     * kept in its history first. Only while the map is still at `after`, the
     * turn's last change, and takes changes: false otherwise. What's being
     * typed on the map is the map's first, so it counts as a change since.
     */
    suspend fun undoAssistant(version: String, after: Revision): Boolean {
        val time = version.removeSuffix(".md").toLongOrNull() ?: return false
        val text = maps.readVersion(id, time) ?: return false
        withContext(Dispatchers.Main) { finishEditing() }

        return withContext(Dispatchers.Main) {
            val ui = state.value

            if (!ui.ready || !ui.takesEdits || ui.editing || ui.source != null || locked.value || revisionOf(markdown) != after) {
                return@withContext false
            }

            restoreVersionText(time, text, ShownText.Resource(R.string.assistant_took_back_its_changes))
            true
        }
    }

    /** Makes `text`, version `time` as it was read, the map again (see [restoreVersion]), saying so, or `said`. */
    private suspend fun restoreVersionText(time: Long, text: String, said: ShownText? = null) {
        if (text != markdown) {
            // What's on screen and not written yet goes into the history too, so nothing is lost on the way: one the
            // history can't take now waits on the screen, unsaved, and is tried again, said to be in it only once it is.
            if (written != markdown) {
                asideWords[markdown] = null
                keepAsideNow(markdown)
            }

            maps.keepCurrentVersion(id, restoring = time)
        }

        // The map is that version already, as when Restore is tapped again, before or after the first is kept: nothing
        // changes, and there's no step to undo, nor a message to take the place of the first's, with its Undo. The
        // history closes, with the map as it is now on the page.
        if (text == markdown) {
            versionHistory.close()
            state.update { if (it.panel is Panel.History) it.copy(panel = null) else it }
            return
        }

        remember(markdown)
        versionHistory.closeSummaries()
        // The history closes; the assistant's panel, which asked, stays.
        state.update { it.copy(panel = it.panel.takeIf { said != null }, history = null, canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        // A version from before a link was made keeps the map's link id and the anchors of ideas still there.
        val restoring = linkKeeping.restoring(text, markdown)
        markdown = restoring.text
        page.send(restoring.command(generation))
        save(restoring.text)
        sourceEditing.follow(restoring.text)
        events.trySend(MapEvent.Snackbar(said ?: restoredMessage(time, app.timeWords()), undo = true))
    }

    fun stopEditing(save: Boolean = true) = page.send(MapCommand.StopEditing(save))

    /**
     * Locks every private map now, as Orbit being away for their delay would:
     * from this one's menu, its lock button or its shortcut. What's being
     * typed on the map is saved first; a field in a panel saves itself as the
     * lock closes it.
     */
    fun lockPrivateMapsNow() {
        stopEditing(save = true)
        app.privateLock.lock()
    }

    /** Gives an idea a picture from the phone; `pasted` says so once it's there, with Undo. */
    fun addPicture(nodeId: String, uri: Uri, resolver: ContentResolver, pasted: Boolean = false) = mediaAdding.addPicture(nodeId, uri, resolver, pasted)

    /**
     * Makes an idea's picture a live photo with the movie an iPhone took with
     * it: the movie is kept beside the picture as its motion, the picture's
     * own fields as they were.
     */
    fun addMotion(nodeId: String, movie: Uri, resolver: ContentResolver) = mediaAdding.addMotion(nodeId, movie, resolver)

    /**
     * Copies a video from the phone into the map's folder, with a frame from
     * it as its poster, and puts it on the node, keeping the caption a video
     * there had. The editor shows how far along the copy is.
     */
    fun addVideo(nodeId: String, uri: Uri, resolver: ContentResolver) = mediaAdding.addVideo(nodeId, uri, resolver)

    /** Stops the video being copied in: nothing of it stays. */
    fun cancelVideo() = mediaAdding.cancelVideo()

    // Sounds

    /** `nodeId`'s sound, as the players show it, while it has one. */
    fun soundItem(nodeId: String): GalleryItem? = state.value.nodes[nodeId]?.let { soundOf(it, untitled()) }

    /** Plays `nodeId`'s sound, or pauses it when it's playing. */
    fun toggleSound(nodeId: String) {
        soundItem(nodeId)?.let(sounds::toggle)
    }

    fun pauseSound() = sounds.pause()

    /** Stops the sound and closes the small player. */
    fun stopSound() = sounds.stop()

    /** The sound playing shows full screen, among the map's pictures, videos and sounds, where it goes on. */
    fun viewSound(nodeId: String) = view(nodeId, MediaKind.Sound)

    /**
     * Copies a sound from the phone into the map's folder and puts it on the
     * idea, its caption from the file's name when the idea's sound had none.
     * The editor shows how far along the copy is.
     */
    fun addSound(nodeId: String, uri: Uri, resolver: ContentResolver) = mediaAdding.addSound(nodeId, uri, resolver)

    /** Stops the sound being copied in: nothing of it stays. */
    fun cancelSound() = mediaAdding.cancelSound()

    // Files

    /**
     * Copies files from the phone into the map's folder and adds them to
     * idea `nodeId`'s, with one Undo. The editor shows how far along each
     * copy is.
     */
    fun addFiles(nodeId: String, uris: List<Uri>, resolver: ContentResolver): Job? = mediaAdding.addFiles(nodeId, uris, resolver)

    /** Stops the files being copied in: those copied so far join their idea. */
    fun cancelFiles() = mediaAdding.cancelFiles()

    /**
     * Takes what's shared to Orbit for this map ([PendingShares]) once the
     * map is ready, unlocked and taking changes, however soon it came, each
     * share once, for as long as this runs: files join its idea in focus,
     * text becomes ideas under it, files read with `resolver`'s. A share is
     * settled once the map's file holds it, or it was refused, which is said,
     * as by a map Orbit can't fully read; one the map can't take now, as
     * it's presented, or whose page stopped as it was added, waits for the
     * map to take changes again, and one this screen goes before then waits
     * for the next ([onCleared]). Its screen runs it.
     */
    suspend fun takeShares(shares: PendingShares, resolver: () -> ContentResolver) {
        sharesFrom = shares
        val takes = combine(state, locked) { ui, locked -> takesShares(ui, locked) }.distinctUntilChanged()

        // Each offer while the map takes shares, each time it comes to take them again, and each page that's ready:
        // taking what waits is once only (PendingShares.take), and a share offered right as another was taken is never
        // missed, as equal lists or skipped ones would make it. One that came while the map is locked, or presented,
        // waits for it.
        combine(takes, shares.offers, pagesReady) { takes, _, _ -> takes }
            .filter { it }
            .collect {
                for (shared in shares.take(id)) {
                    takeShare(shared, resolver)
                }
            }
    }

    /**
     * Whether a map shown as `ui` takes what's shared to it now: one that
     * takes changes, or one that never will, as Orbit can't fully read it,
     * which says so.
     */
    private fun takesShares(ui: MapUi, locked: Boolean): Boolean =
        ui.ready && !locked && (ui.readOnly != null || (takesDrops(ui, locked) && ui.takesEdits && ui.keptFromChanges == null))

    /** Adds `shared` to the map, in this screen's scope, and settles it once a save that holds it is written. */
    private fun takeShare(shared: SharedFiles, resolver: () -> ContentResolver) {
        sharesTaken[shared.id] = null

        viewModelScope.launch {
            val taken = when {
                state.value.readOnly != null -> {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.drop_not_added_now)))
                    ShareTaken.Refused
                }
                shared.text != null -> pasteShared(shared.text)
                else -> addShared(shared.uris, resolver)
            }

            when (taken) {
                // The page's save of what it added came before its answer: that save, or one after it, holds the share.
                ShareTaken.Added -> {
                    sharesTaken[shared.id] = saveCount
                    settleShares()
                }
                ShareTaken.Refused -> {
                    sharesTaken.remove(shared.id)
                    sharesFrom?.settled(shared.id)
                }
                ShareTaken.Again -> {
                    sharesTaken.remove(shared.id)
                    sharesFrom?.release(listOf(shared.id), offer = false)
                }
                // Lost with the page again, it may be what stopped it, as a text too big for it: it goes, saying so.
                ShareTaken.Lost -> if (shared.tries + 1 >= MAP_SHARE_TRIES) {
                    events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.drop_nothing_to_add)))
                    sharesTaken.remove(shared.id)
                    sharesFrom?.settled(shared.id)
                } else {
                    sharesTaken.remove(shared.id)
                    sharesFrom?.release(listOf(shared.id), offer = false, lost = true)
                }
            }
        }
    }

    /** Settles the shares added here that a save written since holds ([settledSave]). */
    private fun settleShares() {
        val shares = sharesFrom ?: return
        val held = sharesTaken.filterValues { it != null && it <= settledSave }.keys

        for (share in held) {
            sharesTaken.remove(share)
            shares.settled(share)
        }
    }

    /** Save `number`, and those before it, are in the map's file or its history now. */
    private fun saveSettled(number: Int) {
        settledSave = maxOf(settledSave, number)
        settleShares()
    }

    /** Files shared to Orbit while this map is open: they join its idea in focus, or its root, once they're copied in. */
    private suspend fun addShared(uris: List<Uri>, resolver: () -> ContentResolver): ShareTaken {
        val target = state.value.sun?.id ?: state.value.map?.root?.id

        if (target == null || !takesEdits() || locked.value) {
            return ShareTaken.Again
        }

        var pageLost = false
        var notTaken = false
        val copying = mediaAdding.addFiles(target, uris, resolver(), shared = true, notTaken = { notTaken = true }, pageLost = { pageLost = true }) ?: return ShareTaken.Refused
        copying.join()

        return when {
            notTaken -> ShareTaken.Refused
            pageLost -> ShareTaken.Lost
            else -> ShareTaken.Added
        }
    }

    /**
     * Text shared to Orbit while this map is open, to join an idea: ideas
     * under its idea in focus, or its root, as pasting it there makes them,
     * with one Undo, which a message offers; unless the map takes no paste
     * now, which is said.
     */
    fun addSharedText(text: String) {
        viewModelScope.launch {
            if (pasteShared(text) in setOf(ShareTaken.Again, ShareTaken.Lost)) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.drop_not_added_now)))
            }
        }
    }

    /**
     * Pastes `text` shared to Orbit as [addSharedText] does, returning once
     * the page has said how it went, its save first: [ShareTaken.Again] when
     * the map takes no paste now, [ShareTaken.Lost] when the page stopped
     * before it said.
     */
    private suspend fun pasteShared(text: String): ShareTaken {
        val target = state.value.sun?.id ?: state.value.map?.root?.id

        if (target == null || !canPasteInto(target)) {
            return ShareTaken.Again
        }

        return try {
            val pasted = page.request(PastedIdeas.serializer()) { job -> MapCommand.Paste(job, target, text) }
            val label = state.value.nodes[target]?.label(untitled()) ?: untitled()

            if (pasted.count == 0) {
                events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.drop_nothing_to_add)))
                ShareTaken.Refused
            } else {
                events.trySend(MapEvent.Snackbar(ShownText.Plural(R.plurals.drop_added_ideas, pasted.count, listOf(pasted.count, label)), undo = true))
                ShareTaken.Added
            }
        } catch (failed: PageException) {
            // Only the page's own no is said, and lasts: a page that stopped, or didn't answer, may not have pasted it.
            if (failed.kind == PageException.Kind.Refused) {
                events.trySend(MapEvent.Snackbar(ShownText.Plain(failed.message.orEmpty())))
                ShareTaken.Refused
            } else {
                Logs.warn("OrbitMap", "The page didn't say whether it pasted what was shared", failed)
                ShareTaken.Lost
            }
        }
    }

    /**
     * Adds files copied into the map to idea `nodeId`'s ([filesOnIdea]), and
     * once they're there, a message says so, offering Undo. False when the
     * map has no idea `nodeId` now; it throws [PageException] as [change]
     * does.
     */
    private suspend fun addFilesToIdea(nodeId: String, files: List<MapFile>): Boolean {
        if (!filesOnIdea(nodeId, files)) {
            return false
        }

        val label = state.value.nodes[nodeId]?.label(untitled()) ?: untitled()
        events.trySend(MapEvent.Snackbar(ShownText.Plural(R.plurals.files_added, files.size, listOf(label, files.size)), undo = true))
        return true
    }

    /**
     * Adds files copied into the map to idea `nodeId`'s: the page adds them
     * to the ones it has now, so none is lost, and says once they're there,
     * its save posted first. False when the map has no idea `nodeId` now; it
     * throws [PageException] as [change] does.
     */
    private suspend fun filesOnIdea(nodeId: String, files: List<MapFile>): Boolean {
        versionHistory.showNow()
        return page.request(Boolean.serializer()) { job -> MapCommand.AddFiles(nodeId, files, job) }
    }

    /** Takes `file` off idea `nodeId`, with Undo. Its copy stays in the map's folder while an earlier version points at it. */
    fun removeFile(nodeId: String, file: MapFile) {
        if (!takesEdits() || locked.value) {
            return
        }

        versionHistory.showNow()
        page.send(MapCommand.RemoveFile(nodeId, file.src))
        events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.files_removed, listOf(fileName(file))), undo = true))
    }

    /**
     * Opens the recorder for a voice memo on `nodeId`. A talk going on ends
     * as it opens, before anything is recorded: the microphone is the
     * recorder's (see [talkable]).
     */
    fun recordMemo(nodeId: String) {
        versionHistory.close()
        stopEditing()
        sounds.pause()
        state.update { it.copy(recording = nodeId, panel = it.panel.takeIf { panel -> panel is Panel.Editor }) }
    }

    fun closeRecorder() {
        state.update { it.copy(recording = null) }
    }

    /**
     * Keeps a voice memo, `recording`, on `nodeId`, keeping the caption its
     * sound had, with Undo. Returns why it couldn't, or null once it's on.
     */
    suspend fun saveRecording(nodeId: String, recording: File): ShownText? = mediaAdding.saveRecording(nodeId, recording)

    // Sketching on a planet

    /** The drawing while an idea's planet is sketched on. */
    val sketchSession: StateFlow<SketchSession?> get() = sketching.session

    /**
     * Sketches on idea `nodeId`'s planet, from its menu or its editor: a new
     * sketch, or the one it has to draw on further; a picture of another kind
     * is asked about first. The field being typed in keeps what was typed,
     * and a version on show goes, as for any change.
     */
    fun sketch(nodeId: String) {
        versionHistory.close()
        stopEditing()
        sounds.pause()
        sketching.sketch(nodeId)
    }

    /** The person said the sketch may take the place of the picture that landed on its idea while they drew. */
    fun replaceLandedPicture() = sketching.replaceLanded()

    /** The person said the sketch may take the place of the idea's picture. */
    fun replaceAndSketch() = sketching.replaceAndSketch()

    /** The room the screen's sketch toolbar takes around the planet, in dp. */
    fun sketchRoom(insets: MapInsets) = sketching.room(insets)

    /** Done drawing: the description comes up. */
    fun finishSketch() = sketching.done()

    /** Keeps the sketch as the idea's picture, described so. */
    fun saveSketch(description: String) = sketching.save(description)

    /** Back to drawing, from the description or the question whether to let strokes go. */
    fun keepSketching() = sketching.keepDrawing()

    /** Stops sketching, asking first when strokes were drawn, unless `letGo` says to let them go. */
    fun cancelSketch(letGo: Boolean = false) = sketching.cancel(letGo)

    /** What the map's pictures, videos and sounds come to, in bytes: a new voice memo may take what's left of a map's room. */
    suspend fun mediaSize(): Long = withContext(Dispatchers.IO) { maps.mediaSize(id) }

    /** How long a sound in the map's folder is (ms), or null when it can't be read; read once. */
    suspend fun soundLength(src: String): Long? {
        if (soundLengths.containsKey(src)) {
            return soundLengths[src]
        }

        val file = mediaModel(src) as? File ?: return null

        val length = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()

            try {
                retriever.setDataSource(file.path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
            } catch (unreadable: RuntimeException) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }

        soundLengths[src] = length
        return length
    }

    // Pictures and videos, full screen

    /**
     * Shows the map's pictures and videos full screen, from `nodeId`'s
     * picture, or its video; while presenting, only that idea's.
     */
    fun view(nodeId: String, kind: MediaKind = MediaKind.Picture) {
        val nodes = state.value.map?.nodes.orEmpty()
        val items = galleryOf(if (state.value.presentation != null) nodes.filter { it.id == nodeId } else nodes, untitled())

        if (items.isNotEmpty()) {
            onThisPhone { it.copy(viewing = Viewing(items, items.indexOf(nodeId, kind))) }
        }
    }

    fun closeViewer() {
        onThisPhone { it.copy(viewing = null) }
    }

    /** Plays `nodeId`'s video full screen. */
    fun play(nodeId: String) {
        val node = state.value.nodes[nodeId] ?: return
        val video = node.video ?: return
        play(GalleryItem(node.id, MediaKind.Video, video, node.label(untitled())))
    }

    fun play(item: GalleryItem) {
        onThisPhone { it.copy(playing = item) }
    }

    fun stopPlaying() {
        onThisPhone { it.copy(playing = null) }
    }

    /** Opens or closes a picture or video full screen: a presentation that plays waits while one shows, and starts the idea's time over after. */
    private fun onThisPhone(change: (MapUi) -> MapUi) {
        val before = state.value.fullScreen
        state.update(change)

        if (state.value.presentation != null && state.value.fullScreen != before) {
            control.retime()
        }
    }

    // Talking ideas onto the map

    /**
     * A talk begins: what's said joins the orbit in focus, and one undo takes
     * it all back. A sound playing stops: the phone listens. False, and
     * nothing begins, where the map can't be talked onto now ([talkable]).
     */
    fun startTalking(): Boolean {
        if (!talkableNow()) {
            return false
        }

        versionHistory.close()
        stopEditing()
        sounds.stop()
        spokenIdeas.start()
        state.update { it.copy(panel = null) }
        return true
    }

    /**
     * Ideas just said, into the orbit of the idea in focus, or of `into`
     * while the map still has it: false when the map didn't take them.
     * Behind its lock, or with the recorder open, it takes nothing said,
     * however late a speech service says it, and nothing after the talk is
     * over. `joined` hears how many joined the map, once their change is made.
     */
    fun addSpoken(ideas: List<String>, into: String? = null, joined: (Int) -> Unit = {}): Boolean {
        if (!talkableNow()) {
            return false
        }

        val parent = into?.takeIf { it in state.value.nodes } ?: talkingInto() ?: return false
        return spokenIdeas.add(parent, ideas, joined)
    }

    /** The idea whose orbit what's said joins now: the one in focus, or else the map's center. */
    fun talkingInto(): String? = state.value.sun?.id ?: state.value.map?.root?.id

    /**
     * What another app's listening screen heard, `ideas` (none when it was
     * cancelled), for the orbit of `into`, the idea in focus as it opened:
     * the talk that opened it takes them, unless it's over, and ends. When
     * Android made Orbit again while the screen was up, this view model is a
     * new one, with no talk: one begins once the map is read and drawn, for
     * those ideas alone, where the map can be talked onto then, as it can't
     * behind its lock.
     */
    fun heardOnScreen(ideas: List<String>, into: String?) {
        if (spokenIdeas.begun) {
            if (ideas.isNotEmpty()) {
                addSpoken(ideas, into)
            }

            stopTalking()
            return
        }

        if (ideas.isEmpty()) {
            return
        }

        viewModelScope.launch {
            maps.maps.filterNotNull().first()
            state.first { it.ready && it.map != null }

            if (!spokenIdeas.begun && startTalking()) {
                addSpoken(ideas, into)
                stopTalking()
            }
        }
    }

    /** Adds what was said in a pause under `parent`, as one change: how many ideas the page added, once their save is posted; null when it couldn't. */
    private suspend fun addSaid(parent: String, ideas: List<String>): Int? = try {
        page.request(PastedIdeas.serializer()) { job -> MapCommand.AddNodes(job, parent, ideas.map { idea -> buildJsonObject { put("text", JsonPrimitive(idea)) } }) }.count
    } catch (failed: PageException) {
        Logs.warn("OrbitMap", "The page couldn't add what was said")
        null
    }

    /** The talk is over: once its ideas are saved, a message says how many it brought, with a way to take them all back. */
    fun stopTalking() {
        spokenIdeas.over()
    }

    // The source editor

    fun openSource() {
        versionHistory.close()
        stopEditing()

        // Closed a moment ago, the editor may still be saving its last typing: it opens again on the map as that leaves it.
        sourceEditing.afterTyping {
            sourceStart = markdown
            // Text edited by hand can change anything: the map as it was goes into the history first.
            reasonBeforeSource = nextReason
            nextReason = VersionReason.Text
            state.update { it.copy(panel = null) }
            sourceEditing.open(markdown)
            page.send(MapCommand.Source(markdown))
        }
    }

    /** Draws the text as it's typed, a moment after the typing stops, and saves it when Orbit reads it. */
    fun editSource(text: String) = sourceEditing.edit(text)

    fun setSourceYaml(yaml: Boolean) = sourceEditing.setYaml(yaml)

    fun closeSource() {
        val start = sourceStart
        sourceStart = null

        // Text typed a moment before is saved first, here and on the map, so closing never loses it.
        sourceEditing.close {
            afterTypingOnTheMap { drawFromSource(start) }
        }
    }

    /** Draws the map as Edit as text left it, once it's closed, with one step to undo it all, from `start`. */
    private fun drawFromSource(start: String?) {
        // The map as the last text says, drawn; that text was saved as it was typed. The link id and anchors the map had
        // before the editor opened stay, on ideas still there, however the text was typed.
        val typed = markdown
        val restoring = if (start != null) linkKeeping.restoring(typed, start, own = true) else Restoring(typed, null)
        markdown = restoring.text
        page.send(restoring.command(generation))

        if (markdown != typed) {
            save(markdown)
            sourceEditing.follow(markdown)
        }

        if (start != null && start != typed) {
            remember(start)
            state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
        } else if (nextReason == VersionReason.Text) {
            // Nothing was typed: the next change isn't one made by hand.
            nextReason = reasonBeforeSource
        }
    }

    private suspend fun convert(text: String, to: String): String? = try {
        page.request(String.serializer()) { job -> MapCommand.Convert(job, text, to) }
    } catch (failed: PageException) {
        null
    }

    // Presenting

    /**
     * Presents the map along its path, or every idea in reading order without
     * one: from the idea in focus, or `fromStart`, from the top. A rehearsal
     * keeps each idea's time, for the pace of the next presentation.
     */
    fun startPresentation(seconds: Int, fromStart: Boolean = false, rehearse: Boolean = false) {
        // Under its lock, a private map isn't presented: its audience would see it.
        if (locked.value) {
            return
        }

        val map = state.value.map ?: return
        versionHistory.close()
        stopEditing()
        // A sound playing over the map stops: in a presentation, each idea's plays from its own button.
        sounds.stop()
        val order = presentationOrder(presentationPath.path, map.nodes.map { it.id })
        val start = if (fromStart || rehearse) 0 else order.indexOf(state.value.sun?.id).coerceAtLeast(0)
        val planned = if (rehearse) null else maps.summary(id)?.metadata?.rehearsal

        // Each presentation asks afresh what goes as it is.
        presentingAsTheyAre = AsTheyAreChoice()

        state.update {
            it.copy(
                panel = null,
                pathMaking = false,
                presentation = Presentation(order, start, playing = seconds > 0, startedAt = app.elapsedRealtime(), rehearsing = rehearse, planned = planned),
            )
        }

        page.send(MapCommand.Present(true))
        page.send(MapCommand.View(ViewMode.FOCUS))
        page.send(MapCommand.Focus(order[start]))
        control.begin(seconds)
    }

    /**
     * The screen an audience watches while this map is presented, a second
     * screen or a TV, or null for this one. It gets the map, then each step,
     * and pictures and videos go to it rather than full screen here.
     */
    fun setAudience(audience: Audience?) {
        leaveFullScreen(audience)
        control.setScreen(audience)
    }

    /** Browsers on the local network following the presentation, or null; they get the map, then each step. */
    fun setBrowserAudience(audience: Audience?) {
        leaveFullScreen(audience)
        control.setBrowsers(audience)
    }

    /**
     * The presentation in browsers on the local network, while it's shown
     * there: kept here rather than on the presentation's screen, so a screen
     * made again keeps the room, its code and who's in it. It stops with the
     * presentation, and with the map.
     */
    val browserRoom = BrowserRoom(::setBrowserAudience)

    /**
     * Which of the map's files that can't go clean the presenter chose to show
     * as they are, to a TV or browsers: a choice that holds while the
     * presentation lasts, through a screen made again too. Only the answers:
     * a question still open goes with the screen that asked it.
     */
    var presentingAsTheyAre = AsTheyAreChoice()
        private set

    /** A picture or video full screen here closes as an audience arrives elsewhere: the presenter shows it to them instead. */
    private fun leaveFullScreen(audience: Audience?) {
        if (audience != null && state.value.presentation != null && state.value.fullScreen) {
            onThisPhone { it.copy(viewing = null, playing = null) }
        }
    }

    /**
     * Keeps the rehearsal's times for the pace of the next presentation, over
     * the last ones for the ideas it came to, so a part can be rehearsed on
     * its own, and sums it up. A rehearsal stopped at once keeps nothing.
     */
    private fun finishRehearsal(presentation: Presentation) {
        val rehearsed = control.rehearsed(app.elapsedRealtime())

        if (rehearsed.values.sum() < REHEARSAL_MINIMUM_MILLISECONDS) {
            return
        }

        val rehearsal = Rehearsal.of(presentation.order, rehearsed)
        val earlier = maps.summary(id)?.metadata?.rehearsal.orEmpty()
        val kept = rehearsal.keptOver(earlier, state.value.nodes.keys, readWhole = state.value.readOnly == null)
        viewModelScope.launch { remembering { maps.saveRehearsal(id, kept) } }
        state.update { it.copy(rehearsal = rehearsal) }
    }

    fun closeRehearsal() {
        state.update { it.copy(rehearsal = null) }
    }

    // The presentation's path

    /** Starts choosing the presentation's path: a new one at the top of the map, one being changed where it ends. */
    fun startPath() {
        versionHistory.close()
        stopEditing()
        presentationPath.start()
    }

    /**
     * Keeps the path, and flies back to where it starts, ready to present; one
     * with fewer than two ideas is none, and the map presents in reading order.
     */
    fun finishPath() = presentationPath.finish()

    /** Adds the idea in focus to the path again, to come back to it there. */
    fun addToPath() = presentationPath.add()

    fun removePathStep(index: Int) = presentationPath.removeStep(index)

    /** Moves the step at `index` earlier (-1) or later (1) in the path. */
    fun movePathStep(index: Int, by: Int) = presentationPath.moveStep(index, by)

    /** Starts the path over from the top of the map, with a way back. */
    fun clearPath() = presentationPath.clear()

    /** Shows or hides the captions, for the map alone. */
    fun setCaptions(on: Boolean) = control.setCaptions(on)

    /** The map's ideas as its page last said them, for where an idea whose id went was (see [presentationFollowsMap]). */
    private var ideasBefore: List<MapNode> = emptyList()

    /**
     * The map's page said what the map is now, while it may be presented: the
     * presentation goes on along its path on the map as it is, and every
     * audience gets the map as the page has it (see [PresentationControl.mapChanged]).
     *
     * An idea of the path, or the one on screen, whose id went with no rename
     * said, as one renamed on another device whose change arrives through the
     * folder, is followed to the new idea at its place ([renamedInPlace]): the
     * presentation keeps to it rather than skip it. The path follows it only
     * here, for this presentation; the map's own details come with the change.
     */
    private fun presentationFollowsMap() {
        val nodes = state.value.map?.nodes ?: return
        val before = ideasBefore
        ideasBefore = nodes
        val presentation = state.value.presentation

        if (presentation != null) {
            val here = nodes.mapTo(HashSet()) { it.id }
            val gone = (presentationPath.path + presentation.current).distinct().filter { it !in here }

            for (from in gone) {
                val to = renamedInPlace(from, before, nodes) ?: continue
                presentationPath.set(presentationPath.path.map { if (it == from) to else it })
                control.renamed(from, to)
            }
        }

        control.mapChanged(presentationOrder(presentationPath.path, nodes.map { it.id }))
    }

    /** Loads the presentation again on the second screen or TV after something went wrong there ([Audience.trouble]), at the idea on screen. */
    fun loadScreenAgain() = control.loadScreenAgain()

    /** Steps back or on through the presentation, closing a picture or video the audience sees or this phone shows, and stopping a sound. */
    fun step(by: Int, seconds: Int = 0) {
        if (state.value.fullScreen) {
            onThisPhone { it.copy(viewing = null, playing = null) }
        }

        sounds.stop()

        control.step(by, seconds)
    }

    fun setPlaying(playing: Boolean, seconds: Int) = control.setPlaying(playing, seconds)

    /** Shows the audience the picture of the idea on screen, or plays its video, big over the map. */
    fun showMedia(kind: MediaKind) = control.showMedia(kind)

    /** Plays the video the audience sees, or pauses it. */
    fun playMedia(playing: Boolean) = control.playMedia(playing)

    /** Plays the video the audience sees from its start. */
    fun startMediaOver() = control.startMediaOver()

    /** Plays the live photo the audience sees through once more, on every screen. */
    fun replayMotion() = control.replayMotion()

    /** Takes the audience back to the map from a picture or video. */
    fun closeMedia() = control.closeMedia()

    /** How long a video in the map's folder is, in seconds, or null when it can't be read: the phone's own reckoning stops at its end. */
    private suspend fun videoLength(video: Media): Double? {
        val file = mediaModel(video.src) as? File ?: return null

        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()

            try {
                retriever.setDataSource(file.path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.let { it / 1_000.0 }
            } catch (unreadable: RuntimeException) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    fun stopPresentation() {
        state.value.presentation?.takeIf { it.rehearsing }?.let(::finishRehearsal)
        control.stop()
        browserRoom.stop()
        sounds.stop()
        state.update { it.copy(presentation = null) }
        page.send(MapCommand.Present(false))
    }

    /**
     * Presents the map from its start, or with `study`, studies it from the
     * top, whatever it was doing: what a map's card on Home asks of the map
     * open beside it. A presentation or session going ends first, and a
     * panel beside the map closes, the version history with it.
     */
    fun startFromCard(study: Boolean, seconds: Int) {
        if (state.value.presentation != null) {
            stopPresentation()
        }

        if (state.value.study != null) {
            stopStudy()
        }

        show(null)

        if (study) {
            startStudy(fromTop = true)
        } else {
            startPresentation(seconds, fromStart = true)
        }
    }

    // Studying

    /** Studies the cards under the idea in focus, or `fromTop`, under the top of the map. A sound playing stops: the session has the screen to itself. */
    fun startStudy(fromTop: Boolean = false) {
        if (locked.value) {
            return
        }

        // A map in the trash isn't studied, as nothing changes it there: a key that asks says so, with the way back.
        if (state.value.readOnly == ReadOnly.Deleted) {
            events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.study_map_in_trash), other = ShownText.Resource(R.string.common_restore), onOther = ::restoreFromTrash))
            return
        }

        val map = state.value.map ?: return
        versionHistory.close()
        stopEditing()
        sounds.stop()
        val start = if (fromTop || !state.value.focused) map.root?.id else state.value.sun?.id
        studying.start(start ?: return)
    }

    /** Shows what's under the card on screen. */
    fun revealCard() = studying.reveal()

    /** Answers the card on screen: known, or Again. Its sound stops as the next card comes. */
    fun answerCard(knew: Boolean) {
        sounds.stop()
        studying.answer(knew)
    }

    fun undoAnswer() {
        sounds.stop()
        studying.undo()
    }

    /** Studies every card of the session's branch, due or not. */
    fun studyAnyway() = studying.studyAnyway()

    /** Studies the new cards left for another day now. */
    fun keepStudying() = studying.keepGoing()

    /** Tries the answers the storage couldn't take again now. */
    fun tryAnswersAgain() = studying.tryAgain()

    /** How many new cards a map brings each day, chosen where a session runs out of them: it's Settings' choice too. */
    fun chooseNewCardsADay(count: Int) {
        newCards.value = count
        viewModelScope.launch { appSettings.update { it.copy(newCardsADay = count) } }
    }

    fun stopStudy() {
        sounds.stop()
        studying.stop()
        // The session's answers go to the folder the maps are kept in soon, for the other devices there: once they're
        // written, the last one too.
        val folder = app.folderSync

        app.applicationScope.launch {
            studying.written()
            folder.request()
        }
    }

    // The map as a whole

    fun summary(): MapSummary? = maps.summary(id)

    suspend fun currentMarkdown(): String = markdown.ifEmpty { maps.read(id) }

    /** A picture of the map: as on screen, or of its text in another view. */
    suspend fun picture(request: PictureRequest): ByteArray? = try {
        if (request.markdown == null) {
            app.pictures.draw(page, request)
        } else {
            app.pictures.draw(request.copy(baseUrl = request.baseUrl ?: mapBaseUrl(id), theme = request.theme ?: theme))
        }
    } catch (failed: PageException) {
        events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.map_picture_not_drawn)))
        null
    }

    /** Whether the map's text is YAML, as Orbit tells it from markdown: its own text is its YAML then, and its markdown is Orbit's. */
    suspend fun isYaml(): Boolean = withContext(Dispatchers.Default) { MapText.isYaml(currentMarkdown()) }

    /** The map as orbit-md: its own text, or a YAML map's as Orbit writes it in markdown; null when it can't be written so. */
    suspend fun markdownText(): String? {
        val text = currentMarkdown()
        return if (withContext(Dispatchers.Default) { MapText.isYaml(text) }) convert(text, "markdown") else text
    }

    /** The map as YAML: a YAML map's own text, or any other as Orbit writes it in YAML; null when it can't be written so. */
    suspend fun yaml(): String? {
        val text = currentMarkdown()
        return if (withContext(Dispatchers.Default) { MapText.isYaml(text) }) text else convert(text, "yaml")
    }

    /** The map as OPML, for outliners and other mind map apps. */
    suspend fun opml(): String? = convert(currentMarkdown(), "opml")

    /** What goes with the map, as it is now, when it's shared: its own pictures, videos and audio, but those `leavingOut`. */
    suspend fun mediaSummary(leavingOut: Set<String> = emptySet()): MediaSummary = maps.mediaSummary(id, leavingOut, currentMarkdown())

    /** Whether the map's zip, as it is now, but those `leavingOut`, is past what older versions of Orbit open (see [MapRepository.pastOlderZips]). */
    suspend fun pastOlderZips(leavingOut: Set<String> = emptySet()): Boolean = maps.pastOlderZips(id, currentMarkdown(), leavingOut)

    /** The map's own files, as it is now, that can't go clean: see `MapRepository.uncleaned`. */
    suspend fun uncleaned(): Uncleaned = maps.uncleaned(id, currentMarkdown())

    /** What the map's pictures came to in its page, for Export's next plan of it to measure again only one that changed ([PageSizes]). */
    private val pageSizes = PageSizes()

    /**
     * What a web page of the map, as it is now, carries inside it, with the
     * files of `asTheyAre` as they are, planned as the page is written
     * ([WebPage.plan]): its pictures, sounds and live photos' motions; and
     * what of the rest that goes, but those `leavingOut`, stays out of it
     * ([MapRepository.outOfPage]). Export says from this what goes.
     */
    suspend fun pageInside(context: Context, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE, leavingOut: Set<String> = emptySet()): PageInside {
        val markdown = currentMarkdown()
        val plan = WebPage.plan(context, markdown, maps.folder(id), asTheyAre.lasting(), pageSizes)
        val out = maps.outOfPage(id, plan, leavingOut, markdown)
        return PageInside(pictures = plan.pictures.keys, sounds = plan.sounds.mapTo(LinkedHashSet()) { it.file.name }, motions = plan.motions.mapTo(LinkedHashSet()) { it.name }, out = out)
    }

    /**
     * What Coil loads for a picture or thumbnail: a web address (an http one
     * over https, see [pictureAddress]), a picture inside the map's text, or
     * a file in the map's folder. An address of any other kind, as a file: or
     * content: one, or a path that leads out of the folder, loads nothing, as
     * on the map's page.
     */
    fun mediaModel(src: String): Any? {
        if (src.contains("://") || src.startsWith("data:")) {
            return pictureAddress(src).takeIf { isWebPicture(src) }
        }

        val folder = maps.folder(id).canonicalFile
        val file = File(folder, src.removePrefix("./")).canonicalFile
        return file.takeIf { it.path.startsWith(folder.path + File.separator) }
    }

    /**
     * What the map's text points at that isn't in its folder, as the maps'
     * list has it ([com.hyuchia.orbit.data.MapSummary.missingMedia]): it
     * changes as each one comes, from the folder maps are kept in or a zip,
     * so an idea's file that said it wasn't on this device looks again.
     */
    val missingMedia: StateFlow<Set<String>> = maps.maps
        .map { summaries -> summaries?.firstOrNull { it.id == id }?.missingMedia.orEmpty() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptySet())

    /**
     * The file an idea's `files` entry points at (`media/file-…`), when it's
     * in the map's media folder here: only there, wherever its address
     * leads, so no entry can hand another app the map's text or details.
     */
    fun ideaFile(src: String): File? {
        if (src.contains("://") || src.startsWith("data:")) {
            return null
        }

        val media = File(maps.folder(id), MEDIA_DIRECTORY).canonicalFile
        val file = File(maps.folder(id), src.removePrefix("./")).canonicalFile
        return file.takeIf { it.parentFile == media }
    }

    /** Says something over the map. */
    fun say(text: ShownText) {
        events.trySend(MapEvent.Snackbar(text))
    }

    /**
     * The map's zip, of the map as it is now, as every other way out writes
     * it, its save still on its way or not ([currentMarkdown]), with those of
     * its files that can't go clean that are in `asTheyAre` going as they
     * are; `room` hears the most it may come to first.
     */
    suspend fun writeZip(output: OutputStream, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE, room: (Long) -> Unit = {}) = maps.writeZip(id, output, asTheyAre, currentMarkdown(), room)

    /** The map's folder, where its pictures are. */
    fun folder(): File = maps.folder(id)

    /**
     * Writes the map as one web page that flies in any browser, offline (see
     * [WebPage]), to `output`, a piece at a time, with the files of
     * `asTheyAre` as they are; false, writing nothing, before the map's page
     * has given its colors. `room` hears the most it may come to first.
     */
    suspend fun writeWebPage(context: Context, output: OutputStream, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE, room: (Long) -> Unit = {}): Boolean {
        val theme = theme ?: return false
        val ideas = state.value.nodes.keys
        val presentPath = presentationPath.path.filter { it in ideas }.takeIf { it.size > 1 }.orEmpty()
        WebPage.write(context, output, pageTitle(context), currentMarkdown(), theme, maps.folder(id), path = presentPath, asTheyAre = asTheyAre, room = room)
        return true
    }

    /**
     * The map's web page laid out for paper only, for printing, in a file of
     * its own in the cache ([MapPrinter.pageFile]), with the pictures of
     * `asTheyAre` as they are: `theme` is the app's colors in light. Null when
     * it couldn't be made; [FileChanged] when one of the map's files changed
     * since the person was asked about it, to be asked again.
     */
    suspend fun printPage(context: Context, theme: AppTheme, request: PrintRequest, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE): File? = withContext(Dispatchers.IO) {
        var page: File? = null
        var made = false

        try {
            page = MapPrinter.pageFile(context)
            val folder = page.parentFile ?: context.cacheDir

            page.outputStream().use { output ->
                WebPage.write(context, output, pageTitle(context), currentMarkdown(), theme, maps.folder(id), print = request, asTheyAre = asTheyAre, room = { requireRoom(folder, it) })
            }

            made = true
        } catch (failed: IOException) {
            if (failed is FileChanged) {
                throw failed
            }

            Logs.warn("OrbitMap", "Couldn't lay the map out for paper", failed)
        } finally {
            if (!made) {
                page?.delete()
            }
        }

        page.takeIf { made }
    }

    /** Says the map couldn't be laid out for printing. */
    fun printFailed() {
        events.trySend(MapEvent.Snackbar(ShownText.Resource(R.string.export_print_failed)))
    }

    /** Says the print went without `pictures` pictures that couldn't be loaded, as ones from the web the phone couldn't reach. */
    fun printedWithout(pictures: Int) {
        events.trySend(MapEvent.Snackbar(ShownText.Plural(R.plurals.export_print_without_pictures, pictures)))
    }

    /** The title a page of the map has, and a print job. */
    fun pageTitle(context: Context): String = state.value.map?.title ?: summary()?.title ?: context.getString(R.string.map_web_page_title)

    /**
     * Moves the map to the trash; the home screen offers it back with Undo.
     * One that couldn't go stays open, as it was, and says so.
     */
    fun deleteMap() {
        deleted = true

        viewModelScope.launch {
            app.forgetPictures(id)
            val item = maps.delete(id)

            if (item == null && maps.exists(id)) {
                deleted = false
                val title = summary()?.title ?: state.value.map?.title ?: id
                val why = if (maps.writable.value) ShownText.Resource(R.string.home_map_not_deleted, listOf(title)) else ShownText.Resource(R.string.data_newer_version_keeps_maps)
                events.send(MapEvent.Snackbar(why))
                return@launch
            }

            item?.let { app.deletedMaps.trySend(it) }
            events.send(MapEvent.Deleted)
        }
    }

    /**
     * Moves the map to the trash for the assistant's Undo of the turn that
     * made it, as [deleteMap] does, while it's still at `revision`, as the
     * turn left it, on screen and in its file: the screen closes, and Home
     * offers it back. False when it couldn't go, or changed since, the map
     * staying open as it was.
     */
    suspend fun trashForAssistant(revision: Revision): Boolean {
        // Changed on screen since, as while another map was put back: it stays.
        if (!state.value.ready || revisionOf(markdown) != revision) {
            return false
        }

        deleted = true
        app.forgetPictures(id)
        // Its file as its screen has it, as the turn left it: one that changed since stays.
        val item = maps.delete(id, unlessChangedFrom = markdown)

        if (item == null && maps.exists(id)) {
            deleted = false
            return false
        }

        item?.let { app.deletedMaps.trySend(it) }
        events.send(MapEvent.Deleted)
        return true
    }

    /**
     * Brings the map back from the trash, after it was deleted while open.
     * One that couldn't come back stays in the trash, and says so.
     */
    fun restoreFromTrash() {
        viewModelScope.launch {
            val item = maps.trash.value.firstOrNull { it.id == id } ?: return@launch

            if (maps.restore(item) == null && !maps.exists(id)) {
                val why = if (maps.writable.value) ShownText.Resource(R.string.settings_could_not_restore, listOf(item.title)) else ShownText.Resource(R.string.data_newer_version_keeps_maps)
                events.send(MapEvent.Snackbar(why))
            }
        }
    }

    override fun onCleared() {
        closing = true
        maps.showing(id, false)
        app.links?.notShowing(id, screenLinking)
        app.mapTools?.notShowing(id, screenTools)
        // Where the reader was is written, as the answers still to be written are, on the app's scope: the map reopens
        // there, though it closed before the place's pause was over.
        keepPlace()
        // The answers still to be written are, on the app's scope: the last one given is kept as the map closes.
        studying.close()
        sounds.release()
        // A presentation is over once its map goes: a TV or browsers still watching go back to waiting.
        control.stop()
        browserRoom.stop()
        // The map as it is now, whatever version is on show: its last edit is written even as a newer Orbit's version shows.
        val readOnly = readOnlyNow
        val unchangeable = readOnly != null
        // A map Orbit couldn't read all of is changed only by hand, in its text: what was typed there is kept too.
        val typable = canEditText(readOnly)
        // Under the storage's lock, the app's and not the map's, an edit the storage didn't take yet is the map's last one
        // all the same: it's tried again, as with a full storage, until the storage is Orbit's again.
        val lastEdit = typable || (readOnly == ReadOnly.Storage && markdown != written)
        val closing = page

        app.applicationScope.launch(Dispatchers.Main) {
            if (!deleted && !unchangeable) {
                // What's still being typed on the page is kept, and so is what a field of the screen had left to send.
                // The page answers a check only after everything it said before it: then its last save has come.
                closing.send(MapCommand.StopEditing(true))

                withTimeoutOrNull(LAST_WORD_MILLISECONDS) {
                    try {
                        closing.request(CheckedMap.serializer()) { job -> MapCommand.Check(job, "") }
                    } catch (stopped: PageException) {
                        // A page that stopped has nothing more to say.
                    }
                }
            }

            // Text typed in the source editor a moment ago, its pause not over or its YAML still converting, is
            // saved now, while the page is still there to convert it; typed as the map went to the trash, it goes into
            // the history the map took there.
            if (!deleted && (typable || readOnly == ReadOnly.Deleted)) {
                withTimeoutOrNull(LAST_WORD_MILLISECONDS) { sourceEditing.flush(last = true) }
            }

            // Closed with Edit as text open, the map keeps the anchors it had as the editor opened, on ideas still there.
            val start = sourceStart

            if (!deleted && !unchangeable && start != null && MapLinks.losesAnchors(markdown, start)) {
                withTimeoutOrNull(LAST_WORD_MILLISECONDS) {
                    try {
                        closing.request(KeptText.serializer()) { job -> MapCommand.KeepLinksOf(job, markdown, listOf(start)) }.markdown?.let { markdown = it }
                    } catch (stopped: PageException) {
                        // A page that stopped keeps nothing: the text stays as it was typed.
                    }
                }
            }

            app.givePage(closing)
            // A save being written lands first: the last edit is written over it, from what it left.
            saves.job.join()

            // Texts set aside and not kept yet go into the map's history, as they would have with the screen there, or
            // the one it took to the trash, deleted from here too, silently. Ones the history can't take now are tried
            // again after the last edit. One that's the text the map closes with is written with it, unless it's gone.
            val writes = !deleted && lastEdit && markdown.isNotEmpty()
            var asides = (asidesNotKept + saves.takeAsides()).filter { !writes || it != markdown }.filterNot { keptAside(it) }

            val unsaved = markdown
            val base = written
            // Kept first as a save would have kept it: the map as it was opened, before a big change, or before the text was edited by hand.
            val reason = nextReason
            val checkpoint = if (reason != null) Checkpoint.Always else Checkpoint.Interval

            // Whether the last text was written as the screen closes, and held: the shares added here are in it then. Not
            // written now, only those a save written before holds are, as a text rolled back to the file's after a refused
            // save holds none of what it refused.
            var lastHeld = false

            // The last edit is saved even as the screen goes, and pictures taken off the map go with it.
            if (!deleted && lastEdit && unsaved.isNotEmpty()) {
                try {
                    var result: WriteResult = WriteResult.Written
                    var tries = 0

                    // Storage that's full is tried again a while, as long as Orbit runs, for room to free up.
                    while (unsaved != base && tries <= CLOSED_SAVE_TRIES) {
                        result = maps.write(id, unsaved, base = base, checkpoint = checkpoint, reason = reason ?: VersionReason.Editing)

                        // Storage only a newer Orbit can change now took nothing, as with the screen there: tried again, as a
                        // full one is, rather than taken for text that would empty the map.
                        if (result == WriteResult.Refused && !maps.writable.value) {
                            result = WriteResult.NotWritten
                        }

                        if (result != WriteResult.NotWritten) {
                            break
                        }

                        tries += 1
                        delay(SAVE_RETRY_MILLISECONDS)
                    }

                    lastHeld = unsaved != base && holdsSave(result)

                    // Pictures only an edit the storage never took points at stay where they are: nothing of it goes while it isn't written.
                    if (result != WriteResult.NotWritten) {
                        maps.removeUnusedPictures(id)
                    }

                    // Changed meanwhile, as by a screen that opened it again and saved first: the edit is in its history.
                    if (result == WriteResult.Changed) {
                        keptAsideClosing = true
                    }

                    // Gone to the trash as it closed, before the page said so: the edit goes into the history it took there.
                    if (result == WriteResult.Missing) {
                        maps.keepAsideInTrash(id, unsaved, since = opened)
                    }
                } catch (failed: IOException) {
                    // Storage that's full or gone: the edit can't be kept, and the screen that would say so is gone.
                    Logs.warn("OrbitMap", "Couldn't save the last edit as the map closed", failed)
                    lastHeld = false
                }
            }

            // Shares added here are settled once the last text holds them; any other waits for the map's next screen: one
            // still being added as the screen went, or whose text the storage didn't take.
            sharesFrom?.let { shares ->
                val held = sharesTaken.filterValues { it != null && (lastHeld || it <= settledSave) }.keys
                held.forEach(shares::settled)
                shares.release(sharesTaken.keys - held)
                sharesTaken.clear()
            }

            // Opened again meanwhile, the map may have been read before these writes landed: its screen catches up with them,
            // and says when the last edit went into the history instead. It needn't wait for the texts tried again below.
            if (!deleted) {
                maps.lastWritten(id, keptAside = keptAsideClosing)
            }

            // Texts set aside that the history couldn't take are tried again a while, as the last edit is.
            var tries = 0

            while (asides.isNotEmpty() && tries < CLOSED_SAVE_TRIES) {
                tries += 1
                delay(SAVE_RETRY_MILLISECONDS)
                val waiting = asides.size
                asides = asides.filterNot { keptAside(it) }

                // A screen showing the map again says the ones kept now are in its history.
                if (asides.size < waiting && !deleted) {
                    maps.lastWritten(id, keptAside = true)
                }

                // Gone, the map took them to the trash on this last try, or has no history left to keep them in.
                if (!maps.exists(id)) {
                    break
                }
            }
        }
    }
}

/** The page's word for a map deleted while it's open. */
private const val LOCK_DELETED = "deleted"

/** The page's word for maps a newer Orbit keeps. */
private const val LOCK_STORAGE = "storage"

/**
 * The map's file, read with `read`, as it is once the screen's own saves
 * that landed meanwhile are in it: a read begun before one of them landed
 * may give the text before it, which the screen would take for a change
 * from elsewhere. `written` is the file as the screen last wrote or read
 * it; while it moves on during a read, the file is read again. Null when it
 * can't be read.
 */
internal suspend fun readSettled(read: suspend () -> String?, written: () -> String): String? {
    while (true) {
        val before = written()
        val text = read() ?: return null

        if (written() == before) {
            return text
        }
    }
}

/**
 * The screen's state with what the page says about whether the map can be changed. A reason the screen doesn't
 * know means the page and the app disagree (ProtocolTest holds them to one): the map stays locked, as one a newer
 * Orbit made is, rather than the screen offering changes the page won't take.
 */
internal fun MapUi.reading(page: MapState): MapUi {
    val readOnly = when (page.readOnly) {
        null -> null
        "unreadable" -> ReadOnly.Unreadable
        "newer" -> ReadOnly.Newer
        LOCK_DELETED -> ReadOnly.Deleted
        LOCK_STORAGE -> ReadOnly.Storage
        else -> ReadOnly.Newer
    }

    return copy(readOnly = readOnly, readProblem = page.problem, panel = if (readOnly != null && panel?.changesTheMap == true) null else panel)
}

/**
 * The screen's state without a panel on an idea the map no longer has, which
 * would show nothing: an undo took back the text that gave the idea its id,
 * say, or the idea was deleted.
 */
internal fun MapUi.withoutPanelOnGoneIdea(): MapUi {
    val idea = when (val shown = panel) {
        is Panel.Editor -> shown.id
        is Panel.Details -> shown.id
        is Panel.Menu -> shown.id
        // The assistant stays open, without its subject.
        is Panel.Assistant -> return if (shown.subject == null || map?.nodes?.any { it.id == shown.subject } == true) this else copy(panel = shown.copy(subject = null))
        else -> return this
    }

    return if (map?.nodes?.any { it.id == idea } == true) this else copy(panel = null)
}

/** Whether an edit took a goal to its target: one that wasn't reached before it is now. */
internal fun reachedGoal(before: Map<String, MapNode>, after: List<MapNode>): Boolean = after.any { node ->
    Goal.of(node)?.reached == true && before[node.id]?.let { Goal.of(it) }?.reached == false
}

/** Seconds as a clock reads them: 0:42, 12:05, 1:02:03. */
fun clock(seconds: Int): String {
    val hours = seconds / 3_600
    val minutes = seconds / 60 % 60
    val rest = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, rest) else "%d:%02d".format(minutes, rest)
}
