package com.hyuchia.orbit.home

import android.content.Context
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.AppContainer
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.AsTheyAreFiles
import com.hyuchia.orbit.data.FileChanged
import com.hyuchia.orbit.data.FolderNotes
import com.hyuchia.orbit.data.LockedCover
import com.hyuchia.orbit.data.MapFileTypes
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.MediaSummary
import com.hyuchia.orbit.data.SortOrder
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.Uncleaned
import com.hyuchia.orbit.data.forgetPrivateMapsLeftOutOfRestore
import com.hyuchia.orbit.map.AssistantButton
import com.hyuchia.orbit.map.AssistantStart
import com.hyuchia.orbit.map.MapKeys
import com.hyuchia.orbit.map.PanelBeside
import com.hyuchia.orbit.map.SidePanelWidth
import com.hyuchia.orbit.map.StartToAsk
import com.hyuchia.orbit.map.assistantChat
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.page.SystemWebView
import com.hyuchia.orbit.privacy.CoverDialog
import com.hyuchia.orbit.privacy.KeyboardsDontLearn
import com.hyuchia.orbit.privacy.MapMessage
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.privacy.Unlocked
import com.hyuchia.orbit.privacy.WhenPrivateMapsLock
import com.hyuchia.orbit.privacy.conceals
import com.hyuchia.orbit.privacy.coverTitle
import com.hyuchia.orbit.privacy.dismissAsPrivateMapsLock
import com.hyuchia.orbit.privacy.lockedLook
import com.hyuchia.orbit.privacy.rememberMakePrivate
import com.hyuchia.orbit.privacy.rememberUnlocking
import com.hyuchia.orbit.settings.noteEntries
import com.hyuchia.orbit.study.rememberStudyDay
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.ui.AsTheyAreChoice
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.KeyboardShortcuts
import com.hyuchia.orbit.ui.Keys
import com.hyuchia.orbit.ui.OldWebViewNotice
import com.hyuchia.orbit.ui.OrbitGlyph
import com.hyuchia.orbit.ui.OrbitSnackbarHost
import com.hyuchia.orbit.ui.Shortcut
import com.hyuchia.orbit.ui.ShortcutGroup
import com.hyuchia.orbit.ui.TagsSheet
import com.hyuchia.orbit.ui.TitleDialog
import com.hyuchia.orbit.ui.exportName
import com.hyuchia.orbit.ui.isShort
import com.hyuchia.orbit.ui.orbitViewModel
import com.hyuchia.orbit.ui.rememberAsTheyAre
import com.hyuchia.orbit.ui.shareMapExport
import com.hyuchia.orbit.ui.withdrawShortcut
import com.hyuchia.orbit.widget.canPinMapWidget
import com.hyuchia.orbit.widget.pinMapWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The widest Home's search is in the slim bar of a phone on its side. */
private val BarSearchWidth = 360.dp

/** The search's room around its words: its icon before them, and its padding after. */
private val AroundSearchWords = 72.dp

/** What the slim bar keeps beside its search: the title and the count of maps, at the start, and its two buttons and their padding. */
private val BarTitleRoom = 112.dp
private val BarButtonsRoom = 120.dp

/**
 * How wide the search is in the slim bar of a window `width` wide, beside
 * its title and buttons, at most [BarSearchWidth]: null where that would
 * leave its words, `words` wide, no room to show whole, the search then
 * above the maps, as on a phone held upright. The title grows with the font.
 */
internal fun barSearchWidth(width: Dp, fontScale: Float, words: Dp): Dp? {
    val room = width - BarButtonsRoom - BarTitleRoom * fontScale.coerceAtLeast(1f)
    return room.coerceAtMost(BarSearchWidth).takeIf { it >= words + AroundSearchWords }
}

/**
 * The window's sides Home's search keeps clear of: the system bars' and the
 * cutout's. The keyboard takes none of the sides, and its insets change with
 * each frame as it comes up, so reading them too would compose Home's whole
 * body again with each frame when its search is tapped.
 */
@Composable
internal fun homeSides(): PaddingValues = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal).asPaddingValues()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpen: (String) -> Unit,
    onPresent: (String) -> Unit,
    onStudy: (String) -> Unit,
    onNewMap: () -> Unit,
    onImporting: (String) -> Unit,
    onSettings: () -> Unit,
    onTrash: () -> Unit,
    onSend: (MapSummary) -> Unit,

    /** Opens the assistant on Home: a sheet here on a phone, a pane beside the list on a tablet. */
    onAssistant: () -> Unit = {},

    /** Opens a map the assistant names: at an idea, with a conversation going on in its panel. */
    onAssistantOpen: (mapId: String, idea: String?, at: IdeaPlace?, conversation: String?) -> Unit = { _, _, _, _ -> },

    /** Opens a map with its version history, from a turn of the assistant's. */
    onAssistantHistory: (String) -> Unit = {},

    onAssistantSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val container = context.container
    val model = orbitViewModel { HomeViewModel(it) }
    val state by model.state.collectAsStateWithLifecycle()
    val query by model.query.collectAsStateWithLifecycle()
    val settings = LocalAppSettings.current
    val folder by container.folderSync.state.collectAsStateWithLifecycle()
    // How many cards each map has due moves on with the day: at midnight, and as the phone's time zone changes.
    val today = rememberStudyDay()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    // What the assistant says, over its sheet or in its panel beside the list, where Home's own messages would be out of sight.
    val assistantMessages = remember { SnackbarHostState() }

    val hiding by rememberUpdatedState(settings.hideLockedPrivateMaps)

    /**
     * How a message about a deleted map names it, as private maps are as it shows: by its title, unless it's private and
     * they're locked, then by its cover, if it has one, or by none (a null name); with whether that names a private map,
     * so the message goes as they lock. Null while they hide it: nothing's said of it then.
     */
    fun nameOf(id: String, title: String, isPrivate: Boolean, cover: LockedCover?): Pair<String?, Boolean>? {
        val privacy = container.privateMaps.view.value
        val hidden = isPrivate && privacy.hides(id)

        if (hidden && privacy.conceals(hiding)) {
            return null
        }

        val named = when {
            !hidden -> title
            cover != null -> resources.coverTitle(cover)
            else -> null
        }

        return named to (isPrivate && !hidden)
    }

    /**
     * Says a map couldn't be deleted (`deleting`) or brought back from the trash, so it's where it was, named as
     * [offerBack] names it, for long enough to read; while a newer version keeps the maps, that's why. Named while
     * they're unlocked, the message goes as they lock, even while it waits for the one before it to go.
     */
    suspend fun sayNot(deleting: Boolean, id: String, title: String, isPrivate: Boolean, cover: LockedCover?) {
        snackbars.currentSnackbarData?.dismiss()

        if (!container.maps.writable.value) {
            snackbars.showSnackbar(MapMessage(resources.getString(R.string.data_newer_version_keeps_maps), namesPrivateMap = false, duration = SnackbarDuration.Long))
            return
        }

        val (named, namesPrivateMap) = nameOf(id, title, isPrivate, cover) ?: return

        val message = when {
            deleting && named != null -> resources.getString(R.string.home_map_not_deleted, named)
            deleting -> resources.getString(R.string.home_private_map_not_deleted)
            named != null -> resources.getString(R.string.home_map_not_restored, named)
            else -> resources.getString(R.string.home_private_map_not_restored)
        }

        suspend fun show(): SnackbarResult = snackbars.showSnackbar(MapMessage(message, namesPrivateMap, duration = SnackbarDuration.Long))

        if (namesPrivateMap) {
            container.privateMaps.lock.unlessLocked(::show)
        } else {
            show()
        }
    }

    /** Says the map couldn't go to the trash, and is still here as it was ([sayNot]); nothing when it's gone another way meanwhile. */
    suspend fun sayNotDeleted(map: MapSummary) {
        if (container.maps.exists(map.id)) {
            sayNot(deleting = true, map.id, map.title, map.metadata.isPrivate, map.metadata.cover)
        }
    }

    /** Says the map couldn't come back from the trash, and is still there as it was ([sayNot]); nothing when it's left another way meanwhile, as restored beside the list. */
    suspend fun sayNotRestored(item: TrashedMap) {
        if (container.maps.trash.value.any { it.folder == item.folder }) {
            sayNot(deleting = false, item.id, item.title, item.isPrivate, item.cover)
        }
    }

    /**
     * Offers a deleted map back with Undo, named as private maps are as the message shows, not as they were when it was
     * deleted, which takes a moment: a private one by its title only while it's unlocked, by its cover, if it has one,
     * while it's locked, and not at all while they hide (it waits in the trash). Named while they're unlocked, the
     * message goes as they lock, even while it waits for the one before it to go. Otherwise it names none of them, so it
     * stays as they lock, with its Undo, even when Home hears they locked only after it showed. Several deleted together,
     * as by one Undo of the assistant's, are offered back as one, counted ("Deleted 3 maps"), naming none, and Undo
     * brings them all back. An Undo that can't bring one back says so ([sayNotRestored]).
     */
    suspend fun offerBack(items: List<TrashedMap>) {
        // While the assistant is open over the list, as its Undo sends maps it made to the trash, they're offered back there.
        val host = if (container.homeAssistantOpen.value) assistantMessages else snackbars
        host.currentSnackbarData?.dismiss()
        val shown = items.mapNotNull { item -> nameOf(item.id, item.title, item.isPrivate, item.cover)?.let { item to it } }

        if (shown.isEmpty()) {
            return
        }

        val (named, namesPrivateMap) = shown.singleOrNull()?.second ?: (null to false)

        val message = when {
            shown.size > 1 -> resources.getQuantityString(R.plurals.home_deleted_maps, shown.size, shown.size)
            named != null -> resources.getString(R.string.home_deleted_map, named)
            else -> resources.getString(R.string.private_deleted_map)
        }

        val undo = resources.getString(R.string.common_undo)

        suspend fun show(): SnackbarResult = host.showSnackbar(MapMessage(message, namesPrivateMap, actionLabel = undo, duration = SnackbarDuration.Long))

        val result = if (namesPrivateMap) container.privateMaps.lock.unlessLocked(::show) else show()

        if (result == SnackbarResult.ActionPerformed) {
            shown.forEach { (item, _) ->
                if (!model.restore(item).await()) {
                    sayNotRestored(item)
                }
            }
        }
    }

    // A map deleted from its own screen is offered back here, once the list shows; those deleted together, as by one Undo of the
    // assistant's, together.
    LaunchedEffect(container) {
        for (item in container.deletedMaps) {
            val together = mutableListOf(item)

            while (true) {
                together += container.deletedMaps.tryReceive().getOrNull() ?: break
            }

            offerBack(together)
        }
    }

    var naming by rememberSaveable { mutableStateOf(false) }
    var makingWithAssistant by rememberSaveable { mutableStateOf(false) }
    // The maps a dialog over Home is open for, by their ids, so the dialog and what's typed in it come back when Android makes
    // Home again (it brought Orbit back after stopping it, say): as each map is then, and never for a private map while it's
    // locked (see openFor).
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var taggingId by rememberSaveable { mutableStateOf<String?>(null) }
    var managingTags by rememberSaveable { mutableStateOf(false) }
    // While Edit tags or a map's tags are open over Home, what Home says shows in them: a tag renamed in every map says there
    // which maps kept it, and a map's tags that couldn't change say why.
    val tagMessages = remember { SnackbarHostState() }
    // A map with pictures, videos or audio, and what goes with it, while its sheet asks how to share it: what goes with it is
    // found again for the map when Home is made again.
    var sharingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<SharingMap?>(null) }
    // What the person answers about a map's files that can't go clean, for one share: kept past its sheet, which closes as the share
    // starts, so a file that changes before it goes is asked about again, here, and only that one.
    var sharingChoice by remember { mutableStateOf(AsTheyAreChoice()) }
    val sharingAsTheyAre = rememberAsTheyAre(sharingChoice)
    // A private map whose cover is being chosen.
    var coveringId by rememberSaveable { mutableStateOf<String?>(null) }
    var fabOpen by rememberSaveable { mutableStateOf(false) }

    // A map that couldn't be made, renamed, tagged or duplicated says why, and a tag that stayed on maps says which.
    LaunchedEffect(model) {
        model.problems.collect { problem ->
            val host = if (managingTags || taggingId != null) tagMessages else snackbars
            host.currentSnackbarData?.dismiss()
            // Why something didn't happen takes a sentence or two: long enough to read them.
            host.showSnackbar(problem, duration = SnackbarDuration.Long)
        }
    }

    // When private maps lock, what named one here goes with them: a message that names one, and the map being renamed or tagged.
    WhenPrivateMapsLock {
        snackbars.dismissAsPrivateMapsLock()
        assistantMessages.dismissAsPrivateMapsLock()
        tagMessages.currentSnackbarData?.dismiss()
        fun public(id: String?): String? = id?.takeUnless { container.maps.summary(it)?.metadata?.isPrivate == true }

        renamingId = public(renamingId)
        taggingId = public(taggingId)
        sharingId = public(sharingId)
        sharing = sharing?.takeUnless { it.map.metadata.isPrivate }
        coveringId = null
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Imported by the app, not this screen: made again meanwhile, as Android does while the file is read, it's
            // imported all the same, and what it brought is said by the screen there is then.
            onImporting(container.intake.importFile(uri))
        }
    }

    val widgetsPinnable = remember { canPinMapWidget(context) }
    val unlocking = rememberUnlocking()

    fun say(message: String) {
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(message)
        }
    }

    val makePrivate = rememberMakePrivate(::say)

    /** Asks for the phone's screen lock: every private map opens, its card giving way to the map's own. */
    fun unlock() {
        unlocking.ask { result ->
            if (result is Unlocked.Failed && result.reason.isNotBlank()) {
                say(result.reason)
            }
        }
    }

    /**
     * Shares `map`, with its files or not, and those of them chosen to go as
     * they are (`asTheyAre`). One of those that changed since the person
     * answered about it is asked about again, once, as it is now.
     */
    suspend fun share(map: MapSummary, withFiles: Boolean, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE, again: Boolean = false) {
        try {
            shareMap(context, container, map, withFiles, asTheyAre)
        } catch (changed: FileChanged) {
            if (again) {
                snackbars.currentSnackbarData?.dismiss()
                snackbars.showSnackbar(resources.getString(R.string.home_could_not_share_map))
            } else {
                sharingAsTheyAre.askAgain(container.maps.uncleaned(map.id)) { now -> scope.launch { share(map, withFiles, now, again = true) } }
            }
        } catch (failed: IOException) {
            Logs.warn("OrbitHome", "Couldn't make a file of a map to share", failed)
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(resources.getString(R.string.home_could_not_share_map))
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    /** Home gives way to a map: the search's keyboard goes first, rather than staying up over the map's first frames. */
    fun leave(open: () -> Unit) {
        focusManager.clearFocus()
        keyboard?.hide()
        open()
    }

    /** `map` as its share sheet shows it: its files, those that go clean and those that can't; none once it's locked. */
    suspend fun sharingOf(map: MapSummary): SharingMap? {
        val media = container.maps.mediaSummary(map.id)
        val uncleaned = container.maps.uncleaned(map.id)
        val clean = container.maps.mediaSummary(map.id, leavingOut = uncleaned.names)
        // Its text alone goes as the file its text is, markdown or YAML.
        val text = container.maps.read(map.id)
        val yaml = withContext(Dispatchers.Default) { MapText.isYaml(text) }
        return SharingMap(map, media, clean, uncleaned, yaml).takeUnless { container.privateMaps.hides(map) }
    }

    fun actions(map: MapSummary) = MapCardActions(
        onOpen = { leave { onOpen(map.id) } },
        onPresent = { leave { onPresent(map.id) } },
        onStudy = { leave { onStudy(map.id) } },
        onPin = { model.setPinned(map.id, !map.metadata.pinned) },
        onRename = { renamingId = map.id },
        onTags = { taggingId = map.id },
        onDuplicate = { model.duplicate(map.id) },
        onShare = {
            scope.launch {
                // A private map that locked meanwhile isn't named, or counted, after all.
                val shared = sharingOf(map) ?: return@launch

                // Just text goes straight to the share sheet; a map with files of its own first says they go too.
                if (shared.media.isEmpty) {
                    share(map, withFiles = false)
                } else {
                    sharingChoice = AsTheyAreChoice()
                    sharing = shared
                    sharingId = map.id
                }
            }
        },
        onSend = { onSend(map) },
        onDelete = {
            scope.launch {
                val deleted = model.delete(map.id) ?: return@launch sayNotDeleted(map)
                withdrawShortcut(context, map.id)
                offerBack(listOf(deleted))
            }
        },
        onAddToHomeScreen = if (widgetsPinnable) {
            {
                scope.launch {
                    if (!pinMapWidget(context, map)) {
                        snackbars.showSnackbar(resources.getString(R.string.home_add_widget_from_list))
                    }
                }
            }
        } else {
            null
        },
        onPrivate = { private -> makePrivate(map, private) },
        onCover = { coveringId = map.id },
        onLockNow = model::lockPrivateMaps,
    )

    val privacy by container.privateMaps.view.collectAsStateWithLifecycle()
    // Every map, private ones that hide included, for the folder's cards to name them, or count them while they're locked.
    val allMaps by container.maps.maps.collectAsStateWithLifecycle()
    // While private maps hide, the folder's cards don't mention them at all.
    val concealing = privacy.conceals(settings.hideLockedPrivateMaps)
    // The tags Home offers, asked of the lock itself, as the cards are (see HomeCard): a tag only private maps have goes the
    // moment they lock, rather than once Home's state follows.
    val homeTags = remember(allMaps, privacy) { openTags(allMaps.orEmpty(), privacy) }
    val homeTag = shownTag(homeTags, state.tag)

    /**
     * The map `id` a dialog over Home is for, as it is now: none once it's gone, nor while it's private and private maps
     * are locked, as when Android brings Orbit back after stopping it, so a private map's dialog never shows locked.
     */
    fun openFor(id: String?): MapSummary? = id?.let { wanted -> allMaps?.firstOrNull { it.id == wanted } }?.takeUnless(privacy::hides)

    // A dialog for a map that's gone, or private and locked, goes for good: unlocking later doesn't bring it back.
    LaunchedEffect(allMaps, privacy) {
        if (allMaps != null) {
            renamingId = renamingId?.takeIf { openFor(it) != null }
            taggingId = taggingId?.takeIf { openFor(it) != null }
            sharingId = sharingId?.takeIf { openFor(it) != null }
            coveringId = coveringId?.takeIf { openFor(it) != null }
        }
    }

    // The share sheet Home was made again with finds again what goes with its map.
    LaunchedEffect(sharingId, allMaps != null) {
        val map = openFor(sharingId)

        if (map != null && sharing?.map?.id != map.id) {
            // A map gone meanwhile, or whose file can't be read now, has no sheet to come back to.
            sharing = try {
                sharingOf(map)?.takeUnless { it.media.isEmpty }
            } catch (unread: IOException) {
                null
            }

            sharingId = sharing?.map?.id
        }
    }

    fun quoted(title: String): String = resources.getString(R.string.settings_quoted_map_title, title)

    // A list's last entry after the others: “Trip”, “Plan” and “Notes”.
    fun listed(before: String, end: String): String = resources.getString(R.string.home_list_last, before, end)

    /**
     * How a card comes and goes in the grid. Private maps that hide while locked fade away as they lock
     * and back as they're unlocked; locked while Orbit was away, they're gone before it shows again.
     */
    @Composable
    fun LazyGridItemScope.moving(map: MapSummary): Modifier =
        Modifier.animateItem(fadeOutSpec = if (map.metadata.isPrivate && privacy.lockedAway) null else spring(stiffness = Spring.StiffnessMediumLow))

    /**
     * A map's card, or its locked card while it's private and private maps are locked. Asked of the lock
     * itself, which changes at once, rather than of Home's state, which follows a moment later: a card
     * locks the moment the maps do, and one that hides then fades away locked.
     */
    @Composable
    fun HomeCard(map: MapSummary, modifier: Modifier = Modifier) {
        val locked = privacy.hides(map)

        PrivateOrOpenCard(
            locked = locked,
            modifier = modifier,
            lockedCard = { LockedMapCard(map.metadata.pinned, onUnlock = ::unlock, open = !privacy.hides(map), cover = map.metadata.cover, look = lockedLook(map.id)) },
            card = { MapCard(map, actions(map), today) },
        )
    }

    BackHandler(enabled = fabOpen) { fabOpen = false }
    BackHandler(enabled = query.isNotEmpty() && !fabOpen) { model.search("") }

    // The assistant, once an AI is connected: its sparkle in the top bar, with a dot while a question of its waits, and a pulse while it works.
    val assistantChat = if (settings.assistantConnections.isNotEmpty()) orbitViewModel(key = "assistant-home") { assistantChat(it, mapId = null) } else null
    val assistantAsking by (assistantChat?.asking ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val assistantWorking by (assistantChat?.working ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val assistantSheet by container.homeAssistantOpen.collectAsStateWithLifecycle()

    // The last AI disconnected takes the assistant's sheet with it.
    LaunchedEffect(assistantChat == null) {
        if (assistantChat == null) {
            container.homeAssistantOpen.value = false
        }
    }

    @Composable
    fun AssistantSparkle() {
        if (assistantChat != null) {
            AssistantButton(onClick = { leave(onAssistant) }, asking = assistantAsking, working = assistantWorking)
        }
    }

    val mapCount = state.pinned.size + state.others.size

    // Asked of the lock itself, as the cards are (see HomeCard): a private map found before the maps locked is gone the
    // moment they do, rather than once Home's state follows.
    val results = state.results?.filterNot { privacy.hides(it.map) }

    // A private map's card, open, keeps Orbit's picture out of Recents: asked of the lock itself, as the cards and the maps
    // found are, so it's kept out from the moment one opens, not once Home's state follows.
    PrivateOnScreen((state.pinned + state.others).any { it.metadata.isPrivate && !privacy.hides(it) } || results.orEmpty().any { it.map.metadata.isPrivate })
    val scrim by animateFloatAsState(if (fabOpen) 1f else 0f, label = "scrim")
    val grid = rememberLazyGridState()
    // Private maps that were hidden come back where they belong, the pinned ones and the latest above the rest:
    // a list at its top stays there to show them, rather than keeping the card that was first.
    val wasHiding = remember { booleanArrayOf(false) }
    val hidingNow = state.canShowPrivate

    SideEffect {
        if (wasHiding[0] && !hidingNow && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) {
            grid.requestScrollToItem(0)
        }

        wasHiding[0] = hidingNow
    }

    val searchFocus = remember { FocusRequester() }
    // Map files and text dragged here from other apps come in as maps (see HomeDrops).
    val drops = rememberHomeDrops(onImporting)

    BoxWithConstraints(Modifier.fillMaxSize().homeDropTarget(drops)) {
    // A phone on its side: the home's title and search share one slim bar, so the maps get the room, where the
    // window is wide enough for the search beside the title; one beside another app's keeps it above the maps.
    val short = isShort(maxHeight)
    val sides = homeSides()
    val density = LocalDensity.current
    // The search's words as wide as its field shows them, in the app's language and font size.
    val searchWords = rememberTextMeasurer().measure(stringResource(R.string.common_search_your_maps), MaterialTheme.typography.bodyLarge, maxLines = 1).size.width
    val barSearch = barSearchWidth(maxWidth - sides.calculateLeftPadding(LayoutDirection.Ltr) - sides.calculateRightPadding(LayoutDirection.Ltr), density.fontScale, with(density) { searchWords.toDp() })
    val searchInBar = short && barSearch != null

    // Turned upright, a phone puts the search back above the maps: a list at its top stays there to show it, rather
    // than keeping the card that was first, with the search just above it, out of view.
    val searchWasInBar = remember { booleanArrayOf(searchInBar) }

    SideEffect {
        if (searchWasInBar[0] && !searchInBar && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) {
            grid.requestScrollToItem(0)
        }

        searchWasInBar[0] = searchInBar
    }

    KeyboardShortcuts(
        listOf(
            ShortcutGroup(
                stringResource(R.string.common_your_maps),
                listOf(
                    Shortcut(stringResource(R.string.common_new_map), listOf(Keys(KeyEvent.KEYCODE_N, ctrl = true)), anywhere = true) { naming = true },
                    Shortcut(
                        stringResource(R.string.home_shortcut_new_map_from_template),
                        listOf(Keys(KeyEvent.KEYCODE_N, ctrl = true, shift = true)),
                        anywhere = true,
                        run = onNewMap,
                    ),
                    Shortcut(stringResource(R.string.common_open_a_file), listOf(Keys(KeyEvent.KEYCODE_O, ctrl = true)), anywhere = true) { importer.launch(MapFileTypes.FILE_PICKER.toTypedArray()) },
                    Shortcut(stringResource(R.string.common_search_your_maps), listOf(Keys(KeyEvent.KEYCODE_F, ctrl = true)), anywhere = true) {
                        scope.launch {
                            // Above the maps on a tall screen: scrolled back into view first.
                            if (!searchInBar) {
                                grid.scrollToItem(0)
                                withFrameNanos {}
                            }

                            searchFocus.requestFocus()
                        }
                    },
                    Shortcut(stringResource(R.string.common_settings), listOf(SettingsKeys), anywhere = true, run = onSettings),
                ) + if (assistantChat != null) listOf(Shortcut(stringResource(R.string.assistant_title), listOf(MapKeys.Assistant), anywhere = true, run = onAssistant)) else emptyList(),
            ),
            ShortcutGroup(
                stringResource(R.string.home_shortcut_group_map_card),
                listOf(
                    Shortcut(stringResource(R.string.home_shortcut_open_it), listOf(Keys(KeyEvent.KEYCODE_ENTER))),
                    Shortcut(stringResource(R.string.home_shortcut_its_menu), listOf(Keys(KeyEvent.KEYCODE_MENU), Keys(KeyEvent.KEYCODE_F10, shift = true))),
                    Shortcut(stringResource(R.string.home_shortcut_delete_it), listOf(Keys(KeyEvent.KEYCODE_FORWARD_DEL))),
                ),
            ),
        ),
    )
    val scrollBehavior = if (short) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val count = if (state.loading) "" else pluralStringResource(R.plurals.home_map_count, mapCount, mapCount)
    // On a phone on its side, the assistant stands beside the list, under the top bar: the maps, the + and Home's messages
    // keep to the room beside it, the list's cards flowing into fewer columns.
    val besideRoom = if (short && assistantSheet && assistantChat != null) SidePanelWidth + DividerDefaults.Thickness else 0.dp

    // While the + menu is open, screen readers and the keyboard have only it, as the screen behind it dims: the bar, the
    // maps, the assistant beside them and Home's messages.
    val behindTheMenu = if (fabOpen) Modifier.clearAndSetSemantics {}.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup() else Modifier

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            BarWithNewMapMenu(
                menu = {
                    // Home's messages, under the + and what dims behind its menu, so Undo is no button while the menu is open:
                    // where the screen's own place for them is, above the +.
                    OrbitSnackbarHost(
                        snackbars,
                        Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                            .padding(bottom = 88.dp, end = besideRoom)
                            .then(behindTheMenu),
                    )

                    // While the + menu is open, the screen behind it dims, and a tap there closes it.
                    if (scrim > 0f) {
                        MenuScrim(scrim, onTap = { fabOpen = false }, Modifier.fillMaxSize())
                    }

                    NewMapMenu(
                        open = fabOpen,
                        onOpenChange = { fabOpen = it },
                        onBlank = { naming = true },
                        onTemplates = onNewMap,
                        onImport = { importer.launch(MapFileTypes.FILE_PICKER.toTypedArray()) },
                        onAssistant = if (assistantChat != null) ({ makingWithAssistant = true }) else null,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            // Beside the assistant on a phone on its side, which covers the screen's side.
                            .padding(end = besideRoom)
                            // Clear of the navigation bar, and of a cutout at that side on a phone on its side.
                            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout))
                            .padding(bottom = 8.dp),
                    )
                },
            ) {
                if (short) {
                    TopAppBar(
                        title = { Text(stringResource(R.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        subtitle = { Text(count, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        actions = {
                            if (barSearch != null) {
                                SearchField(query, model::search, searchFocus, Modifier.width(barSearch))
                            }

                            AssistantSparkle()
                            PrivateMapsButton(state.canLock, state.canShowPrivate, onLock = model::lockPrivateMaps, onShow = ::unlock)

                            Hint(stringResource(R.string.common_settings), SettingsKeys) {
                                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.common_settings)) }
                            }
                        },
                        scrollBehavior = scrollBehavior,
                        modifier = behindTheMenu,
                    )
                } else {
                    LargeFlexibleTopAppBar(
                        title = { Text(stringResource(R.string.app_name)) },
                        subtitle = { Text(count) },
                        actions = {
                            AssistantSparkle()
                            PrivateMapsButton(state.canLock, state.canShowPrivate, onLock = model::lockPrivateMaps, onShow = ::unlock)

                            Hint(stringResource(R.string.common_settings), SettingsKeys) {
                                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.common_settings)) }
                            }
                        },
                        scrollBehavior = scrollBehavior,
                        modifier = behindTheMenu,
                    )
                }
            }
        },
    ) { padding ->
        val direction = LocalLayoutDirection.current
        // Reading the phone's WebView starts it: off the main thread, the first time.
        val webView by produceState<SystemWebView?>(null) { value = withContext(Dispatchers.Default) { SystemWebView.of(context) } }
        var crash by rememberUnseenCrash()
        val release = rememberAnnouncedRelease()
        var privateLeftOut by rememberPrivateMapsLeftOutOfRestore()

        LazyVerticalGrid(
            state = grid,
            // One wide column on phones, so the maps show big; more beside each other on tablets,
            // and on a phone on its side, where they're smaller so a whole row fits on the screen.
            columns = GridCells.Adaptive(
                minSize = when {
                    // Beside the assistant, two smaller ones still fit beside each other.
                    besideRoom > 0.dp -> 200.dp
                    short -> 240.dp
                    else -> 300.dp
                },
            ),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction) + 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                // The assistant beside the list reaches the screen's side, over the bars there.
                end = (if (besideRoom > 0.dp) besideRoom else padding.calculateEndPadding(direction)) + 16.dp,
                bottom = padding.calculateBottomPadding() + 112.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .then(behindTheMenu),
        ) {
            if (!searchInBar) {
                item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                    SearchField(query, model::search, searchFocus, Modifier.fillMaxWidth())
                }
            }

            if (homeTags.isNotEmpty()) {
                item(key = "tags", span = { GridItemSpan(maxLineSpan) }) {
                    TagFilter(homeTags, homeTag, onShow = model::showTag, onEdit = { managingTags = true })
                }
            }

            webView?.takeIf { !it.drawsMaps }?.let { old ->
                item(key = "old-webview", span = { GridItemSpan(maxLineSpan) }) { OldWebViewNotice(old) }
            }

            crash?.let { report ->
                item(key = "crash", span = { GridItemSpan(maxLineSpan) }) { CrashCard(report, onDone = { crash = null }, say = ::say, Modifier.animateItem()) }
            }

            release?.let { new ->
                item(key = "update", span = { GridItemSpan(maxLineSpan) }) { UpdateCard(new, Modifier.animateItem()) }
            }

            // A problem with the folder that has lasted more than one sync: Settings says it too, but this is where it's seen.
            folder.problem?.takeIf { folder.failures >= LASTING_FOLDER_FAILURES }?.let { problem ->
                item(key = "folder-problem", span = { GridItemSpan(maxLineSpan) }) {
                    FolderProblemCard(problem, onTryAgain = container.folderSync::request, onSettings = onSettings, modifier = Modifier.animateItem())
                }
            }

            // After a restore from a backup that left private maps out: how they come back, said once.
            if (privateLeftOut > 0) {
                item(key = "private-restore", span = { GridItemSpan(maxLineSpan) }) {
                    PrivateRestoreCard(
                        privateLeftOut,
                        withFolder = settings.syncFolder != null,
                        onDismiss = {
                            privateLeftOut = 0
                            container.applicationScope.launch(Dispatchers.IO) { forgetPrivateMapsLeftOutOfRestore(context.filesDir) }
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            // Many maps whose files left the folder at once: they wait for a yes before following them into the trash. While
            // private maps hide, the card leaves them out, and they wait until they're unlocked.
            val held = allMaps.orEmpty().filter { map -> map.id in folder.held && !(privacy.hides(map) && concealing) }

            if (held.isNotEmpty()) {
                item(key = "folder-held", span = { GridItemSpan(maxLineSpan) }) {
                    val named = noteEntries(held, privacy::hides, { quoted(it.title) }, last = ::listed) { count ->
                        resources.getQuantityString(R.plurals.private_maps_in_a_note, count, count)
                    }

                    FolderRemovalsCard(
                        named,
                        held.size,
                        folder.name ?: stringResource(R.string.settings_your_folder),
                        onKeep = { container.folderSync.keepHeld(held.map { it.id }) },
                        onRemove = { container.folderSync.removeHeld(held.map { it.id }) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            // Maps the folder sent to the trash: they stay there until this is read.
            fun hiddenRemoved(title: String): Boolean = privacy.locked && title in folder.notes.private
            val removed = folder.notes.removed.filterNot { hiddenRemoved(it) && concealing }

            if (removed.isNotEmpty()) {
                item(key = "folder-removed", span = { GridItemSpan(maxLineSpan) }) {
                    val named = noteEntries(removed, ::hiddenRemoved, ::quoted, last = ::listed) { count ->
                        resources.getQuantityString(R.plurals.private_maps_in_a_note, count, count)
                    }

                    FolderRemovedCard(
                        named,
                        removed.size,
                        folder.name ?: stringResource(R.string.settings_your_folder),
                        onOpenTrash = onTrash,
                        // Only what the card said is read: while private maps hide, theirs stay, and wait in the trash.
                        onDismiss = { container.folderSync.dismissNotes(FolderNotes(removed = removed), hidden = { concealing && it.isPrivate && privacy.hides(it.id) }) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            // Another device in the folder whose version matters here, once for each new version it runs.
            folder.notices.firstOrNull { it.matters && it.key !in settings.folderNoticesDismissed }?.let { notice ->
                item(key = "folder-notice", span = { GridItemSpan(maxLineSpan) }) {
                    FolderNoticeCard(
                        notice,
                        onDismiss = {
                            // Only the devices still in the folder keep their put-away notices, so the list never grows past them.
                            val devices = folder.devices.map { it.id }

                            // Kept however soon Home goes after it.
                            container.settings.choose { current ->
                                val kept = current.folderNoticesDismissed.filter { key -> devices.any { key.contains(":$it:") } }
                                current.copy(folderNoticesDismissed = kept.toSet() + notice.key)
                            }
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            // Where the maps are, once: until a folder keeps them in step, or the person says they've read it. It
            // comes after the pinned maps, so a first Home leads with the welcome map, and the + rests clear of it.
            val storage = !settings.storageNoteDismissed && settings.syncFolder == null && !state.loading && results == null

            fun LazyGridScope.storageNote() {
                item(key = "storage", span = { GridItemSpan(maxLineSpan) }) {
                    StorageCard(
                        onDismiss = { container.settings.choose { it.copy(storageNoteDismissed = true) } },
                        onProblem = { problem ->
                            scope.launch {
                                snackbars.currentSnackbarData?.dismiss()
                                snackbars.showSnackbar(problem)
                            }
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            when {
                state.loading -> items(4, key = { "placeholder-$it" }) { MapCardPlaceholder() }
                results != null -> {
                    item(key = "search-found", span = { GridItemSpan(maxLineSpan) }) { SearchFound(results.size, state.searched) }

                    items(results, key = { it.map.id }) { hit ->
                        MapCard(hit.map, actions(hit.map), today, snippet = hit.snippet, modifier = Modifier.animateItem())
                    }
                }
                state.isEmpty -> {
                    if (storage) {
                        storageNote()
                    }

                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        EmptyHome(onBlank = { naming = true }, onTemplates = onNewMap)
                    }
                }
                else -> {
                    if (state.pinned.isNotEmpty()) {
                        header("pinned-header") {
                            // The order sorts the pinned maps too: with no others shown, it's beside them.
                            SectionHeader(stringResource(R.string.home_pinned_maps)) {
                                if (state.others.isEmpty()) {
                                    SortMenu(state.sortOrder, model::sort)
                                }
                            }
                        }

                        items(state.pinned, key = { it.id }) { map -> HomeCard(map, moving(map)) }
                    }

                    if (storage) {
                        storageNote()
                    }

                    if (state.others.isNotEmpty()) {
                        header("all-header") {
                            SectionHeader(stringResource(if (state.pinned.isEmpty()) R.string.common_your_maps else R.string.home_everything_else)) {
                                SortMenu(state.sortOrder, model::sort)
                            }
                        }

                        items(state.others, key = { it.id }) { map -> HomeCard(map, moving(map)) }
                    }
                }
            }
        }
    }

        HomeDropZone(drops, Modifier.fillMaxSize().safeDrawingPadding().then(behindTheMenu))

        // On a phone, the assistant on Home is a sheet over the list; on its side, a panel beside the list, as the map has
        // one, which rises over the top bar with the keyboard so its field stays above it.
        if (assistantSheet && assistantChat != null) {
            val assistant = @Composable { sheet: Boolean ->
                HomeAssistantScreen(
                    sheet = sheet,
                    onDismiss = { container.homeAssistantOpen.value = false },
                    onOpen = { map, idea, at, conversation -> leave { onAssistantOpen(map, idea, at, conversation) } },
                    onHistory = { map -> leave { onAssistantHistory(map) } },
                    onSettings = {
                        container.homeAssistantOpen.value = false
                        onAssistantSettings()
                    },
                    beside = !sheet,
                    messages = assistantMessages,
                )
            }

            if (short) {
                val statusBar = with(density) { WindowInsets.statusBars.union(WindowInsets.displayCutout).getTop(density).toDp() }

                Box(Modifier.fillMaxSize().padding(top = statusBar + TopAppBarDefaults.TopAppBarExpandedHeight).then(behindTheMenu)) {
                    PanelBeside(topBar = TopAppBarDefaults.TopAppBarExpandedHeight, onRise = {}, modifier = Modifier.align(Alignment.TopEnd)) {
                        Box {
                            // What it holds keeps clear of the navigation bar and a cutout at its side, as a panel beside the map does.
                            Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.End + WindowInsetsSides.Bottom))) {
                                assistant(false)
                            }

                            // Drawn over the list's dimmed screen, it dims with it while the + menu is open: a tap on it closes the menu.
                            if (scrim > 0f) {
                                MenuScrim(scrim, onTap = { fabOpen = false }, Modifier.matchParentSize())
                            }
                        }
                    }
                }
            } else {
                assistant(true)
            }
        }
    }

    if (naming) {
        TitleDialog(
            heading = stringResource(R.string.common_new_map),
            confirm = stringResource(R.string.home_create),
            initial = "",
            onConfirm = { title ->
                naming = false
                model.create(title, onOpen)
            },
            onDismiss = { naming = false },
        )
    }

    sharing?.takeIf { it.map.id == sharingId && openFor(sharingId) != null }?.let { shared ->
        ShareMapSheet(
            shared.map.title,
            shared.media,
            shared.clean,
            shared.uncleaned,
            sharingAsTheyAre,
            yaml = shared.yaml,
            onShare = { withFiles, asTheyAre ->
                sharing = null
                sharingId = null
                scope.launch { share(shared.map, withFiles, asTheyAre) }
            },
            onDismiss = {
                sharing = null
                sharingId = null
            },
        )
    }

    // Its tags as its file has them now, for the sheet to show again when a change wasn't kept.
    openFor(taggingId)?.let { map ->
        MapTagsSheet(
            map,
            known = homeTags.map { it.name },
            onChange = { tags -> model.setTags(map.id, tags) },
            onDismiss = {
                taggingId = null
                tagMessages.currentSnackbarData?.dismiss()
            },
            messages = tagMessages,
            notKept = model.tagsNotKept,
        )
    }

    // Removing the last tag leaves nothing to edit.
    LaunchedEffect(homeTags.isEmpty()) {
        if (homeTags.isEmpty() && !state.loading) {
            managingTags = false
        }
    }

    if (managingTags) {
        ManageTagsSheet(homeTags, tagMessages, onRename = model::renameTag, onRemove = model::removeTag, onDismiss = { managingTags = false })
    }

    openFor(renamingId)?.let { map ->
        RenameMapDialog(
            map,
            onRename = { title ->
                renamingId = null
                model.rename(map.id, title)
            },
            onDismiss = { renamingId = null },
        )
    }

    openFor(coveringId)?.let { map ->
        CoverDialog(map, onDismiss = { coveringId = null })
    }

    if (makingWithAssistant && assistantChat != null) {
        MakeWithAssistantSheet(
            onMake = { title, start ->
                makingWithAssistant = false

                // The map, with only its center, opens at once; its panel asks the question, and the ideas fly in. The question
                // is kept first, so Orbit stopping before it's asked doesn't lose it: the map's field offers it again.
                model.create(title) { id ->
                    val question = start(id)

                    scope.launch {
                        // The map as New map made it: while it's still so as the assistant first changes it, Undo sends it to the trash.
                        val made = try {
                            revisionOf(container.maps.read(id))
                        } catch (unreadable: IOException) {
                            null
                        }

                        val asked = AssistantStart(question.mapId, question.text, question.files, made)
                        container.keptStarts.keep(id, question.text, made)
                        container.startToAsk.value = StartToAsk(asked)
                        leave { onOpen(id) }
                    }
                }
            },
            onDismiss = { makingWithAssistant = false },
        )
    }

}

/** Renames `map` from its card: a private map's title asks keyboards not to learn from it, as what's typed into the map does. */
@Composable
internal fun RenameMapDialog(map: MapSummary, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    KeyboardsDontLearn(enabled = map.metadata.isPrivate) {
        TitleDialog(
            heading = stringResource(R.string.home_rename_map),
            confirm = stringResource(R.string.common_rename),
            initial = map.title,
            onConfirm = onRename,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Tags `map` from its card, with the tags of the maps shown (`known`): a private map's ask keyboards not to learn from
 * them. What Home says meanwhile (`messages`) shows over the sheet, and a change to this map's tags that wasn't kept
 * (its id, among the maps' in `notKept`) leaves the map's tags shown as they are.
 */
@Composable
internal fun MapTagsSheet(
    map: MapSummary,
    known: List<String>,
    onChange: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    messages: SnackbarHostState? = null,
    notKept: Flow<String> = emptyFlow(),
) {
    // Only this map's tags not kept show its tags again as they are: another map's problem meanwhile leaves them.
    var kept by remember(map.id) { mutableIntStateOf(0) }

    LaunchedEffect(map.id, notKept) {
        notKept.collect { id ->
            if (id == map.id) {
                kept += 1
            }
        }
    }

    KeyboardsDontLearn(enabled = map.metadata.isPrivate) {
        TagsSheet(title = map.title, tags = map.outline.tags, known = known, onChange = onChange, onDismiss = onDismiss, messages = messages, kept = kept)
    }
}

private fun LazyGridScope.header(key: String, content: @Composable () -> Unit) {
    // Comes and goes with the maps under it: the pinned ones' heading, as hidden private maps lock, say.
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.animateItem()) { content() } }
}

/** The +'s width and a gap: the maps scroll under the +, at the bottom right, so Home's headings stop short of it. */
private val ClearOfThePlus = 56.dp + 8.dp

/**
 * A section's title, and right after it what goes with it (how its maps are
 * sorted), rather than at the far end, where the + would cover it at times.
 * Large text puts it under the title.
 */
@Composable
private fun SectionHeader(title: String, beside: @Composable () -> Unit = {}) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 12.dp, end = ClearOfThePlus),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
        beside()
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, focusRequester: FocusRequester, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val description = stringResource(R.string.common_search_your_maps)
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        // Only while there's something to clear, so an empty search gives its words the room.
        trailingIcon = if (query.isNotEmpty()) {
            {
                val clear = stringResource(R.string.home_clear_the_search)

                Hint(clear) {
                    IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = clear) }
                }
            }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier
            .focusRequester(focusRequester)
            .semantics { contentDescription = description },
    )
}

@Composable
private fun SortMenu(current: SortOrder, onSort: (SortOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val labels = mapOf(
        SortOrder.Edited to stringResource(R.string.home_sort_last_edited),
        SortOrder.Opened to stringResource(R.string.home_sort_last_opened),
        SortOrder.Created to stringResource(R.string.home_sort_newest_first),
        SortOrder.Title to stringResource(R.string.home_sort_by_title),
    )

    // The button says it sorts as well as how: "Sort: Last edited", without the label again after it.
    val sorted = stringResource(R.string.home_sorted_by, labels.getValue(current))

    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = sorted }) {
            Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(labels.getValue(current), modifier = Modifier.clearAndSetSemantics {})
        }

        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            labels.forEach { (order, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    trailingIcon = {
                        if (order == current) {
                            Icon(Icons.Outlined.Check, contentDescription = null)
                        }
                    },
                    onClick = {
                        open = false
                        onSort(order)
                    },
                    modifier = Modifier.semantics { selected = order == current },
                )
            }
        }
    }
}

/**
 * Home's bar, with `menu`, the + and the dimming behind its menu, over the
 * whole screen under it. Tab goes in the order things are placed, so placed
 * with the bar, the + comes right after the bar's buttons and before the
 * maps, though it's drawn at the bottom. The scaffold keeps only the bar's
 * height for itself.
 */
@Composable
private fun BarWithNewMapMenu(menu: @Composable BoxScope.() -> Unit, bar: @Composable () -> Unit) {
    Layout(contents = listOf(bar, { Box(Modifier.fillMaxSize(), content = menu) })) { (bars, menus), constraints ->
        val placedBars = bars.map { it.measure(constraints) }
        val placedMenus = menus.map { it.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight)) }

        layout(constraints.maxWidth, placedBars.maxOfOrNull { it.height } ?: 0) {
            placedBars.forEach { it.place(0, 0) }
            placedMenus.forEach { it.place(0, 0) }
        }
    }
}

/**
 * What dims behind the + menu while it's open, `shown` of the way there, and takes every tap there, which closes the
 * menu (`onTap`). It's no button to screen readers or the keyboard, which close the menu with the + itself, Back or Escape.
 */
@Composable
private fun MenuScrim(shown: Float, onTap: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .graphicsLayer { alpha = shown }
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
            .pointerInput(Unit) { detectTapGestures { onTap() } },
    )
}

/** The + that opens into the ways to start a map. */
@Composable
private fun NewMapMenu(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onBlank: () -> Unit,
    onTemplates: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,

    /** Makes a map with the assistant, once an AI is connected. */
    onAssistant: (() -> Unit)? = null,
) {
    val description = stringResource(R.string.common_new_map)
    val menuState = stringResource(if (open) R.string.home_menu_open else R.string.home_menu_closed)
    val iconColor = ToggleFloatingActionButtonDefaults.iconColor()
    val iconSize = remember { ToggleFloatingActionButtonDefaults.iconSize() }

    // Opened while something behind it has the focus, as by a tap while a hardware keyboard types into Home's search or the
    // assistant's field, the focus comes into the menu, at its first item, so nothing types behind the dimmed screen; or
    // leaves it, where the keyboard can't reach the menu's items while the screen is touched. Opened with the keyboard
    // from the +, it stays on the +.
    val focusManager = LocalFocusManager.current
    val firstItem = remember { FocusRequester() }
    var plusFocused by remember { mutableStateOf(false) }

    FloatingActionButtonMenu(
        expanded = open,
        modifier = modifier,
        button = {
            ToggleFloatingActionButton(
                checked = open,
                onCheckedChange = onOpenChange,
                modifier = Modifier
                    .onFocusChanged { plusFocused = it.isFocused }
                    .semantics {
                        contentDescription = description
                        stateDescription = menuState
                    },
            ) {
                // Material's animateIcon draws the icon into a layer once, and turning the screen can empty that layer
                // without the icon drawing again, leaving the + blank. Its size and color follow the toggle here instead.
                val progress = checkedProgress
                Icon(if (progress > 0.5f) Icons.Filled.Close else Icons.Filled.Add, contentDescription = null, tint = iconColor(progress), modifier = Modifier.size(iconSize(progress)))
            }
        },
    ) {
        // Asked once the items are there, which they're only while the menu opens or is open.
        LaunchedEffect(open) {
            if (open && !plusFocused && !firstItem.requestFocus(FocusDirection.Enter)) {
                focusManager.clearFocus(force = true)
            }
        }

        onAssistant?.let { make ->
            FloatingActionButtonMenuItem(
                onClick = { onOpenChange(false); make() },
                text = { Text(stringResource(R.string.assistant_make_it_short)) },
                icon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                modifier = Modifier.focusRequester(firstItem),
            )
        }

        FloatingActionButtonMenuItem(
            onClick = { onOpenChange(false); onImport() },
            text = { Text(stringResource(R.string.common_open_a_file)) },
            icon = { Icon(Icons.Outlined.FileOpen, contentDescription = null) },
            modifier = if (onAssistant == null) Modifier.focusRequester(firstItem) else Modifier,
        )
        FloatingActionButtonMenuItem(
            onClick = { onOpenChange(false); onTemplates() },
            text = { Text(stringResource(R.string.home_from_a_template)) },
            icon = { Icon(Icons.Outlined.Dashboard, contentDescription = null) },
        )
        FloatingActionButtonMenuItem(
            onClick = { onOpenChange(false); onBlank() },
            text = { Text(stringResource(R.string.common_blank_map)) },
            icon = { Icon(Icons.AutoMirrored.Outlined.NoteAdd, contentDescription = null) },
        )
    }
}

@Composable
private fun EmptyHome(onBlank: () -> Unit, onTemplates: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
    ) {
        OrbitGlyph(branches = 5, modifier = Modifier.size(132.dp))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.home_empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))

        // A row that wraps: at large text, or in Spanish, the two don't fit side by side.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(onClick = onTemplates) { Text(stringResource(R.string.home_templates)) }
            FilledTonalButton(onClick = onBlank) { Text(stringResource(R.string.common_blank_map)) }
        }
    }
}

/**
 * What a search found, above the maps it found: how many match, as the
 * pinned maps' heading says what's under it, or that none do and where it
 * looks. Screen readers hear it as it changes, without leaving the field.
 */
@Composable
private fun SearchFound(count: Int, searched: String) {
    val none = count == 0
    val found = if (none) stringResource(R.string.home_no_maps_match, searched) else pluralStringResource(R.plurals.home_maps_match, count, count)
    val said = if (none) stringResource(R.string.home_no_maps_match_said) else found

    Column(
        horizontalAlignment = if (none) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(if (none) PaddingValues(32.dp) else PaddingValues(start = 4.dp, top = 12.dp)),
    ) {
        Text(
            found,
            style = MaterialTheme.typography.titleMedium,
            color = if (none) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
            textAlign = if (none) TextAlign.Center else TextAlign.Start,
            // Said without what was typed, which the field says itself, so a search that goes on finding nothing is heard
            // once: the words on screen change with every key, but not what screen readers hear, nor the line's size.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                heading()
                liveRegion = LiveRegionMode.Polite
                contentDescription = said
            },
        )

        if (none) {
            Text(
                stringResource(R.string.home_search_looks_in),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Ctrl+, opens the settings, as in most apps. */
private val SettingsKeys = Keys(KeyEvent.KEYCODE_COMMA, ctrl = true, character = ',')

/** A map whose sheet asks how to share it: all its own files (`media`), those that go clean, and those that can't, and whether its text is YAML. */
private class SharingMap(val map: MapSummary, val media: MediaSummary, val clean: MediaSummary, val uncleaned: Uncleaned, val yaml: Boolean)

/**
 * Shares a map as a zip with its own pictures, videos and audio (see
 * [MapRepository.writeZip]), with those that can't go clean in `asTheyAre`
 * as they are ([AsTheyAreFiles]), or as its text alone ([TextFile]):
 * [FileChanged] when one of them changed since the person answered. A
 * private map that locked while its zip was written, which takes seconds
 * with its videos, opens nothing ([shareMapExport]).
 */
suspend fun shareMap(context: Context, container: AppContainer, map: MapSummary, withFiles: Boolean, asTheyAre: AsTheyAreFiles = AsTheyAreFiles.NONE) {
    if (withFiles) {
        shareMapExport(context, map.id, exportName(context, map.title, "zip"), "application/zip", map.title) { output -> container.maps.writeZip(map.id, output, asTheyAre, room = this) }
    } else {
        val text = container.maps.read(map.id)
        val file = TextFile.of(text)
        shareMapExport(context, map.id, exportName(context, map.title, file.extension), file.type, map.title) { it.write(text.toByteArray()) }
    }
}

/** How a map's text goes as a file of its own: as markdown, or a YAML map as the YAML it is, named and typed so. */
internal enum class TextFile(val extension: String, val type: String) {
    Markdown("md", "text/markdown"),
    Yaml("yaml", "application/yaml"),
    ;

    companion object {
        fun of(text: String): TextFile = if (MapText.isYaml(text)) Yaml else Markdown
    }
}

/** Beside the list on tablets, before a map is picked. */
@Composable
fun MapPlaceholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OrbitGlyph(branches = 6, modifier = Modifier.size(160.dp))
            Text(stringResource(R.string.home_pick_a_map), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
