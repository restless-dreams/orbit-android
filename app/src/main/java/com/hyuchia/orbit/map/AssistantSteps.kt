package com.hyuchia.orbit.map

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Pending
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepFailure
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.StepStatus
import com.hyuchia.orbit.data.IdeaDate
import com.hyuchia.orbit.ui.rememberTimeWords
import java.time.LocalDate

/** Steps whose tap opens the map they name, even when they name no idea in it. */
internal val OPENS = setOf(StepKind.ReadMap, StepKind.MadeMap, StepKind.OpenedMap, StepKind.LinkedMaps, StepKind.SplitMap)

/** The steps on maps that are the assistant's own words for a map other than the conversation's: "Read “Budget”". */
private val NAMES_THE_MAP = setOf(StepKind.ReadMap, StepKind.ListedMaps, StepKind.SearchedMaps, StepKind.MadeMap, StepKind.OpenedMap, StepKind.LinkedMaps, StepKind.SplitMap)

/**
 * What a step did, as its icon: a status set by what it is now, a check for
 * done, an empty circle for not done or to do, and the status's own for in
 * progress or blocked.
 */
internal fun stepIcon(step: Step): ImageVector = when (step.kind) {
    StepKind.MarkedIdea -> when (statusTone(step.names.getOrNull(1))) {
        StatusTone.Done -> Icons.Outlined.TaskAlt
        StatusTone.Active -> Icons.Outlined.Pending
        StatusTone.Blocked -> Icons.Outlined.Block
        StatusTone.ToDo -> Icons.Outlined.RadioButtonUnchecked
        null -> if (step.names.getOrNull(1).isNullOrBlank()) Icons.Outlined.RadioButtonUnchecked else Icons.AutoMirrored.Outlined.Label
    }
    else -> stepIcon(step.kind)
}

/** What a step of `kind` did, as its icon. */
internal fun stepIcon(kind: StepKind): ImageVector = when (kind) {
    StepKind.ReadMap -> Icons.AutoMirrored.Outlined.FormatListBulleted
    StepKind.FoundIdeas, StepKind.SearchedMaps -> Icons.Outlined.Search
    StepKind.ReadIdea -> Icons.Outlined.Visibility
    StepKind.AddedIdeas -> Icons.Outlined.AddCircleOutline
    StepKind.ChangedIdea -> Icons.Outlined.Edit
    StepKind.ChangedIcon -> Icons.Outlined.EmojiEmotions
    StepKind.MarkedIdea -> Icons.Outlined.TaskAlt
    StepKind.ChangedPriority -> Icons.Outlined.Flag
    StepKind.ChangedDate -> Icons.Outlined.Event
    StepKind.MovedIdea -> Icons.Outlined.OpenWith
    StepKind.PlacedIdea -> Icons.Outlined.SwapVert
    StepKind.ReorderedIdeas -> Icons.AutoMirrored.Outlined.Sort
    StepKind.RemovedIdea -> Icons.Outlined.Delete
    StepKind.ShowedIdea -> Icons.Outlined.CenterFocusStrong
    StepKind.ListedMaps, StepKind.OpenedMap -> Icons.Outlined.Map
    StepKind.MadeMap -> Icons.Outlined.NoteAdd
    StepKind.LinkedMaps -> Icons.Outlined.AddLink
    StepKind.SplitMap -> Icons.AutoMirrored.Outlined.CallSplit
    StepKind.SearchedWeb -> Icons.Outlined.TravelExplore
    StepKind.ReadPage -> Icons.Outlined.Language
    StepKind.ReadFile -> Icons.Outlined.Description
    StepKind.LookedAtPicture, StepKind.SetPicture -> Icons.Outlined.Image
    StepKind.AttachedFile -> Icons.Outlined.AttachFile
    StepKind.Failed -> Icons.Outlined.ErrorOutline
}

/**
 * A step's sentence, in the app's language: what it's doing while it runs
 * ("Adding ideas"), what it did once it's done ("Added 4 ideas under
 * “Flights”"), for one that didn't run, what it didn't do ("Didn't add
 * ideas"), and for one that didn't work, what it tried ("Tried to add
 * ideas"), the row saying why under it. A step on a map other than the
 * conversation's (`thisMap`) names that map, by its title from `mapTitle`.
 */
@Composable
internal fun stepSentence(step: Step, thisMap: String?, mapTitle: (String) -> String?): String {
    // The conversation's own map goes without saying.
    val other = step.mapId?.takeIf { it != thisMap }?.let(mapTitle)

    val sentence = when (step.status) {
        StepStatus.Done -> done(step, other)
        StepStatus.Running -> doing(step, other)
        StepStatus.Declined, StepStatus.Stopped -> notDone(step, other, tried = false)
        StepStatus.Failed -> notDone(step, other, tried = true)
    }

    return if (other != null && step.kind !in NAMES_THE_MAP) stringResource(R.string.assistant_step_in_map, sentence, other) else sentence
}

/** What a step is doing, or was doing when it stopped or failed; `other`, the title of the other map it's on. */
@Composable
private fun doing(step: Step, other: String?): String {
    val name = step.names.firstOrNull()?.takeIf { it.isNotBlank() }

    return when (step.kind) {
        StepKind.ReadMap -> other?.let { stringResource(R.string.assistant_doing_read_other_map, it) } ?: stringResource(R.string.assistant_doing_read_map)
        StepKind.FoundIdeas -> name?.let { stringResource(R.string.assistant_doing_find, it) } ?: stringResource(R.string.assistant_doing_find_plain)
        StepKind.ReadIdea -> stringResource(R.string.assistant_doing_read_idea)
        StepKind.AddedIdeas -> stringResource(R.string.assistant_doing_add)
        StepKind.ChangedIdea, StepKind.ChangedIcon, StepKind.MarkedIdea, StepKind.ChangedPriority, StepKind.ChangedDate -> stringResource(R.string.assistant_doing_change)
        StepKind.MovedIdea, StepKind.PlacedIdea -> stringResource(R.string.assistant_doing_move)
        StepKind.ReorderedIdeas -> stringResource(R.string.assistant_doing_reorder)
        StepKind.RemovedIdea -> stringResource(R.string.assistant_doing_remove)
        StepKind.ShowedIdea -> stringResource(R.string.assistant_doing_show)
        StepKind.ListedMaps -> stringResource(R.string.assistant_doing_list_maps)
        StepKind.SearchedMaps -> name?.let { stringResource(R.string.assistant_doing_search_maps, it) } ?: stringResource(R.string.assistant_doing_search_maps_plain)
        StepKind.MadeMap -> stringResource(R.string.assistant_doing_make_map)
        StepKind.OpenedMap -> stringResource(R.string.assistant_doing_open_map)
        StepKind.LinkedMaps -> stringResource(R.string.assistant_doing_link)
        StepKind.SplitMap -> stringResource(R.string.assistant_doing_split)
        StepKind.SearchedWeb -> name?.let { stringResource(R.string.assistant_doing_search_web, it) } ?: stringResource(R.string.assistant_doing_search_web_plain)
        StepKind.ReadPage -> stringResource(R.string.assistant_doing_read_page)
        StepKind.ReadFile -> name?.let { stringResource(R.string.assistant_doing_read_file, it) } ?: stringResource(R.string.assistant_doing_read_file_plain)
        StepKind.LookedAtPicture -> stringResource(R.string.assistant_doing_look)
        StepKind.AttachedFile -> stringResource(R.string.assistant_doing_attach)
        StepKind.SetPicture -> stringResource(R.string.assistant_doing_set_picture)
        StepKind.Failed -> name?.let { stringResource(R.string.assistant_doing_unknown_tool, it) } ?: stringResource(R.string.assistant_doing_unknown)
    }
}

/**
 * What a step didn't do, as the person said no or Stop came first ("Didn't
 * add ideas"), or, when it didn't work (`tried`), what it tried to do
 * ("Tried to add ideas"), since a change that failed partway keeps what it
 * did, and one that ran out of time may have been made; `other`, the title
 * of the other map it's on.
 */
@Composable
private fun notDone(step: Step, other: String?, tried: Boolean): String {
    val name = step.names.firstOrNull()?.takeIf { it.isNotBlank() }

    /** The words for `notDone`, or for `triedTo` when it was tried. */
    @Composable
    fun words(notDone: Int, triedTo: Int, vararg names: Any): String = stringResource(if (tried) triedTo else notDone, *names)

    return when (step.kind) {
        StepKind.ReadMap -> other?.let { words(R.string.assistant_not_done_read_other_map, R.string.assistant_tried_read_other_map, it) } ?: words(R.string.assistant_not_done_read_map, R.string.assistant_tried_read_map)
        StepKind.FoundIdeas -> name?.let { words(R.string.assistant_not_done_find, R.string.assistant_tried_find, it) } ?: words(R.string.assistant_not_done_find_plain, R.string.assistant_tried_find_plain)
        StepKind.ReadIdea -> words(R.string.assistant_not_done_read_idea, R.string.assistant_tried_read_idea)
        StepKind.AddedIdeas -> words(R.string.assistant_not_done_add, R.string.assistant_tried_add)
        StepKind.ChangedIdea, StepKind.ChangedIcon, StepKind.MarkedIdea, StepKind.ChangedPriority, StepKind.ChangedDate -> words(R.string.assistant_not_done_change, R.string.assistant_tried_change)
        StepKind.MovedIdea, StepKind.PlacedIdea -> words(R.string.assistant_not_done_move, R.string.assistant_tried_move)
        StepKind.ReorderedIdeas -> words(R.string.assistant_not_done_reorder, R.string.assistant_tried_reorder)
        StepKind.RemovedIdea -> words(R.string.assistant_not_done_remove, R.string.assistant_tried_remove)
        StepKind.ShowedIdea -> words(R.string.assistant_not_done_show, R.string.assistant_tried_show)
        StepKind.ListedMaps -> words(R.string.assistant_not_done_list_maps, R.string.assistant_tried_list_maps)
        StepKind.SearchedMaps -> name?.let { words(R.string.assistant_not_done_search_maps, R.string.assistant_tried_search_maps, it) } ?: words(R.string.assistant_not_done_search_maps_plain, R.string.assistant_tried_search_maps_plain)
        StepKind.MadeMap -> name?.let { words(R.string.assistant_not_done_make_map, R.string.assistant_tried_make_map, it) } ?: words(R.string.assistant_not_done_make_map_plain, R.string.assistant_tried_make_map_plain)
        StepKind.OpenedMap -> (name ?: other)?.let { words(R.string.assistant_not_done_open_map, R.string.assistant_tried_open_map, it) } ?: words(R.string.assistant_not_done_open_map_plain, R.string.assistant_tried_open_map_plain)
        StepKind.LinkedMaps -> words(R.string.assistant_not_done_link, R.string.assistant_tried_link)
        StepKind.SplitMap -> words(R.string.assistant_not_done_split, R.string.assistant_tried_split)
        StepKind.SearchedWeb -> name?.let { words(R.string.assistant_not_done_search_web, R.string.assistant_tried_search_web, it) } ?: words(R.string.assistant_not_done_search_web_plain, R.string.assistant_tried_search_web_plain)
        StepKind.ReadPage -> words(R.string.assistant_not_done_read_page, R.string.assistant_tried_read_page)
        StepKind.ReadFile -> name?.let { words(R.string.assistant_not_done_read_file, R.string.assistant_tried_read_file, it) } ?: words(R.string.assistant_not_done_read_file_plain, R.string.assistant_tried_read_file_plain)
        StepKind.LookedAtPicture -> words(R.string.assistant_not_done_look, R.string.assistant_tried_look)
        StepKind.AttachedFile -> words(R.string.assistant_not_done_attach, R.string.assistant_tried_attach)
        StepKind.SetPicture -> words(R.string.assistant_not_done_set_picture, R.string.assistant_tried_set_picture)
        StepKind.Failed -> name?.let { words(R.string.assistant_not_done_unknown_tool, R.string.assistant_tried_unknown_tool, it) } ?: words(R.string.assistant_not_done_unknown, R.string.assistant_tried_unknown)
    }
}

/** What a step did; `other`, the title of the other map it's on. */
@Composable
private fun done(step: Step, other: String?): String {
    val first = step.names.getOrNull(0)?.takeIf { it.isNotBlank() }
    val second = step.names.getOrNull(1)?.takeIf { it.isNotBlank() }
    val count = step.count

    return when (step.kind) {
        StepKind.ReadMap -> when {
            other != null -> stringResource(R.string.assistant_did_read_other_map, other)
            first != null -> stringResource(R.string.assistant_did_read_under, first)
            else -> stringResource(R.string.assistant_did_read_map)
        }
        StepKind.FoundIdeas -> when {
            first == null -> stringResource(R.string.assistant_did_find_plain)
            count == null -> stringResource(R.string.assistant_did_find_looked, first)
            count == 0 -> stringResource(R.string.assistant_did_find_none, first)
            else -> pluralStringResource(R.plurals.assistant_did_find, count, count, first)
        }
        StepKind.ReadIdea -> first?.let { stringResource(R.string.assistant_did_read_idea, it) } ?: stringResource(R.string.assistant_did_read_idea_plain)
        StepKind.AddedIdeas -> {
            val added = (count ?: step.nodeIds.size).coerceAtLeast(1)
            first?.let { pluralStringResource(R.plurals.assistant_did_add_under, added, added, it) } ?: pluralStringResource(R.plurals.assistant_did_add, added, added)
        }
        // A new title names the idea's old one too: "Renamed “Hotels” to “Stays”".
        StepKind.ChangedIdea -> when {
            first != null && second != null -> stringResource(R.string.assistant_did_rename, second, first)
            first != null -> stringResource(R.string.assistant_did_change, first)
            else -> stringResource(R.string.assistant_did_change_plain)
        }
        // The icon given names it ("Gave “Bus” the 🚌 icon"); one taken off leaves its place empty.
        StepKind.ChangedIcon -> when {
            first != null && second != null -> stringResource(R.string.assistant_did_give_icon, first, second)
            first != null && step.names.size > 1 -> stringResource(R.string.assistant_did_take_icon, first)
            first != null -> stringResource(R.string.assistant_did_change, first)
            else -> stringResource(R.string.assistant_did_change_icon_plain)
        }
        // A status set or taken off, said as what the idea is now: "Marked “Swim” done", "Marked “Swim” not done".
        StepKind.MarkedIdea -> first?.let { marked(it, second, step.names.getOrNull(2)) } ?: stringResource(R.string.assistant_did_change_plain)
        StepKind.ChangedPriority -> when {
            first != null && second != null -> stringResource(R.string.assistant_did_give_priority, first, second)
            first != null -> stringResource(R.string.assistant_did_take_priority, first)
            else -> stringResource(R.string.assistant_did_change_plain)
        }
        // The date as the panels write it ("Fri, Nov 20, 9:30 AM"), or as the map has it when it isn't one Orbit reads.
        StepKind.ChangedDate -> when {
            first != null && second != null -> {
                val words = rememberTimeWords()
                val date = IdeaDate.parse(second)?.let { words.ideaDate(it, LocalDate.now(words.zone)) } ?: second
                stringResource(R.string.assistant_did_set_date, first, date)
            }
            first != null -> stringResource(R.string.assistant_did_take_date, first)
            else -> stringResource(R.string.assistant_did_change_plain)
        }
        StepKind.MovedIdea -> when {
            first != null && second != null -> stringResource(R.string.assistant_did_move_under, first, second)
            first != null -> stringResource(R.string.assistant_did_move, first)
            else -> stringResource(R.string.assistant_did_move_plain)
        }
        // Moved among its siblings, its parent the same: first, or somewhere else among them.
        StepKind.PlacedIdea -> when {
            first != null && second != null && count == 0 -> stringResource(R.string.assistant_did_put_first, first, second)
            first != null && second != null -> stringResource(R.string.assistant_did_move_within, first, second)
            first != null -> stringResource(R.string.assistant_did_move, first)
            else -> stringResource(R.string.assistant_did_move_plain)
        }
        StepKind.ReorderedIdeas -> first?.let { stringResource(R.string.assistant_did_reorder, it) } ?: stringResource(R.string.assistant_did_reorder_plain)
        StepKind.RemovedIdea -> {
            val under = (count ?: 1) - 1

            when {
                first == null -> stringResource(R.string.assistant_did_remove_plain)
                under > 0 -> pluralStringResource(R.plurals.assistant_did_remove_with, under, under, first)
                else -> stringResource(R.string.assistant_did_remove, first)
            }
        }
        StepKind.ShowedIdea -> first?.let { stringResource(R.string.assistant_did_show, it) } ?: stringResource(R.string.assistant_did_show_plain)
        StepKind.ListedMaps -> stringResource(R.string.assistant_did_list_maps)
        StepKind.SearchedMaps -> first?.let { stringResource(R.string.assistant_did_search_maps, it) } ?: stringResource(R.string.assistant_did_search_maps_plain)
        StepKind.MadeMap -> (first ?: other)?.let { stringResource(R.string.assistant_did_make_map, it) } ?: stringResource(R.string.assistant_did_make_map_plain)
        StepKind.OpenedMap -> (first ?: other)?.let { stringResource(R.string.assistant_did_open_map, it) } ?: stringResource(R.string.assistant_did_open_map_plain)
        StepKind.LinkedMaps -> if (first != null && second != null) stringResource(R.string.assistant_did_link, first, second) else stringResource(R.string.assistant_did_link_plain)
        StepKind.SplitMap -> first?.let { stringResource(R.string.assistant_did_split, it) } ?: stringResource(R.string.assistant_did_split_plain)
        StepKind.SearchedWeb -> first?.let { stringResource(R.string.assistant_did_search_web, it) } ?: stringResource(R.string.assistant_did_search_web_plain)
        StepKind.ReadPage -> first?.let { stringResource(R.string.assistant_did_read_page, it) } ?: stringResource(R.string.assistant_did_read_page_plain)
        StepKind.ReadFile -> first?.let { stringResource(R.string.assistant_did_read_file, it) } ?: stringResource(R.string.assistant_did_read_file_plain)
        StepKind.LookedAtPicture -> first?.let { stringResource(R.string.assistant_did_look, it) } ?: stringResource(R.string.assistant_did_look_plain)
        // A photo the picker named by its number is "Photo", as its chip and bubble say.
        StepKind.AttachedFile -> if (first != null && second != null) stringResource(R.string.assistant_did_attach, shownFileName(first, null), second) else stringResource(R.string.assistant_did_attach_plain)
        // A picture the person added, put on an idea, names the file, then the idea: "Put “Photo” on “Picnic”".
        StepKind.SetPicture -> when {
            first != null && second != null -> stringResource(R.string.assistant_did_put_picture, shownFileName(first, null), second)
            first != null -> stringResource(R.string.assistant_did_set_picture, first)
            else -> stringResource(R.string.assistant_did_set_picture_plain)
        }
        StepKind.Failed -> first?.let { stringResource(R.string.assistant_doing_unknown_tool, it) } ?: stringResource(R.string.assistant_doing_unknown)
    }
}

/**
 * What a step that set idea `title`'s status says: what it is now, `now`,
 * by its tone ("Marked “Swim” done"), and a done idea's status changed to
 * one to do, or taken off, "not done"; one of the person's own words as it
 * is ("Gave “Swim” the status “waiting”"). `was` is the status it had.
 */
@Composable
private fun marked(title: String, now: String?, was: String?): String {
    val wasDone = statusTone(was) == StatusTone.Done

    return when (statusTone(now)) {
        StatusTone.Done -> stringResource(R.string.assistant_did_mark_done, title)
        StatusTone.Active -> stringResource(R.string.assistant_did_mark_in_progress, title)
        StatusTone.Blocked -> stringResource(R.string.assistant_did_mark_blocked, title)
        StatusTone.ToDo -> stringResource(if (wasDone) R.string.assistant_did_mark_not_done else R.string.assistant_did_mark_to_do, title)
        null -> when {
            now.isNullOrBlank() && wasDone -> stringResource(R.string.assistant_did_mark_not_done, title)
            now.isNullOrBlank() -> stringResource(R.string.assistant_did_take_status, title)
            else -> stringResource(R.string.assistant_did_give_status, title, now.trim())
        }
    }
}

/** What's said under a step that didn't work: why, when its tool knows (`failure`), in the app's words, never those the AI was told. */
@Composable
internal fun failedStepLine(failure: StepFailure?): String = stringResource(
    when (failure) {
        StepFailure.TookTooLong -> R.string.assistant_step_failed_too_long
        StepFailure.Interrupted -> R.string.assistant_step_failed_interrupted
        StepFailure.CouldNotDo -> R.string.assistant_step_failed_could_not_do
        StepFailure.MapNotHere -> R.string.assistant_step_failed_map_not_here
        StepFailure.MapUnreadable -> R.string.assistant_step_failed_map_unreadable
        StepFailure.NotAllowed -> R.string.assistant_step_failed_not_allowed
        StepFailure.MapNotChanged -> R.string.assistant_step_failed_map_not_changed
        StepFailure.MapLocked -> R.string.assistant_step_failed_map_locked
        StepFailure.NoSuchIdea -> R.string.assistant_step_failed_no_such_idea
        StepFailure.UnclearIdea -> R.string.assistant_step_failed_unclear_idea
        StepFailure.IdeaOnAnotherMap -> R.string.assistant_step_failed_idea_on_another_map
        StepFailure.LeftOut -> R.string.assistant_step_failed_left_out
        StepFailure.NotTaken -> R.string.assistant_step_failed_not_taken
        StepFailure.OutlineUnreadable -> R.string.assistant_step_failed_outline
        StepFailure.CantArrange -> R.string.assistant_step_failed_cant_arrange
        StepFailure.NotOnScreen -> R.string.assistant_step_failed_not_open
        StepFailure.AddressNotSeen -> R.string.assistant_step_failed_address_not_seen
        StepFailure.TooManyAddresses -> R.string.assistant_step_failed_too_many_addresses
        StepFailure.WebUnreachable -> R.string.assistant_step_failed_web
        StepFailure.NoSuchFile -> R.string.assistant_step_failed_no_such_file
        StepFailure.NoSuchTool -> R.string.assistant_step_failed_no_such_tool
        null -> R.string.assistant_step_failed
    },
)
