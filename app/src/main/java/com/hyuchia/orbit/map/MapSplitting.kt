package com.hyuchia.orbit.map

import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.WriteResult
import kotlinx.coroutines.CompletableDeferred

/** The kind of save a split's change to the map on screen is ([com.hyuchia.orbit.page.MapCommand.Split]): one step to undo. */
internal const val KIND_SPLIT = "split"

/** How long a split waits to hear its change to the map was written before it leaves both maps as they are: nothing is lost either way. */
internal const val SPLIT_WRITE_MILLISECONDS = 20_000L

/** How many of the latest splits on a screen keep what their Undo and Redo need. */
internal const val SPLITS_KEPT = 8

/**
 * An idea's branch made a map of its own on this screen ("Make it a map of
 * its own"), for its Undo and Redo: the step to undo it (its number on the
 * undo stack, which goes with it to the redo stack and back), the new map,
 * and its text as it was made, which it has to still have for Undo to send it
 * to the trash, and the idea's name. `undone` while its step is undone, and
 * `trashed` the new map in the trash then, for Redo to bring back; `newMap`
 * follows it back, under whatever id it comes back.
 */
internal class SplitRecord(val step: Long, var newMap: String, val newText: String, val idea: String) {
    var undone = false
    var trashed: TrashedMap? = null
}

/**
 * A save of the map on screen, waiting to hear how it was written: the
 * first write of a text holding it says so (`result`), as does a change from
 * elsewhere the screen catches up with before it's written, which sets it
 * aside ([lost]). A write the storage didn't take is tried again, and waited
 * for. Until the save is named ([saving]), no write holds it.
 */
internal open class WriteWait {
    val result = CompletableDeferred<WriteResult>()

    private var generation = -1
    private var number = Int.MAX_VALUE

    /** Whether the save was named: it's on its way to be written. */
    val saved: Boolean get() = generation >= 0

    /** Whether a write holding the save landed. */
    var landed = false
        private set

    /** The save is the screen's save `number` of `generation`. */
    fun saving(generation: Int, number: Int) {
        this.generation = generation
        this.number = number
    }

    /** How the write of a save (save `number` of `generation`) went: this one's, or a later one holding it, says how this one's did. */
    fun heard(generation: Int, number: Int, written: WriteResult) {
        if (generation == this.generation && number >= this.number && written != WriteResult.NotWritten && result.complete(written)) {
            landed = written == WriteResult.Written
        }
    }

    /** A change from elsewhere came first: the save, if it wasn't written yet, goes into the history instead. */
    fun lost() {
        result.complete(WriteResult.Changed)
    }
}

/**
 * A split's change to the map on screen, waiting to hear how it was written
 * ([WriteWait]), from the page's save of it on. It knows the new map
 * (`newMap`, with its text `newText`) and the idea's name, for the record
 * its save makes ([record]).
 */
internal class SplitWrite(val newMap: String, val newText: String, val idea: String) : WriteWait() {
    /** The split's record, from the moment its save came: an Undo then already finds it. */
    var record: SplitRecord? = null
}

/**
 * Why the page wouldn't work a split out, as the screen says it about idea
 * `idea`: gone meanwhile, the map's center or an idea with nothing under it
 * (which the menu never offers), or a map that can't change now.
 */
internal fun splitRefusal(refused: String?, idea: String): ShownText = when (refused) {
    "idea" -> ShownText.Resource(R.string.links_not_linked_idea_gone)
    "locked" -> ShownText.Resource(R.string.links_split_map_cant_change)
    "written" -> ShownText.Resource(R.string.links_split_written, listOf(idea))
    else -> ShownText.Resource(R.string.links_split_not_made, listOf(idea))
}

/**
 * Why a split's change to this map didn't land, as the screen says it about
 * idea `idea`, which stays here: written over a change from elsewhere, or
 * the map gone or not taking it.
 */
internal fun splitNotWritten(written: WriteResult, idea: String): ShownText = when (written) {
    WriteResult.Changed -> ShownText.Resource(R.string.links_split_changed_elsewhere, listOf(idea))
    else -> ShownText.Resource(R.string.links_split_not_saved, listOf(idea))
}

/** `why` a split didn't happen, and what came of its new map: in the trash (`trashed`), or still among the maps, as it couldn't go there. */
internal fun splitUndone(why: ShownText, trashed: Boolean): ShownText =
    ShownText.Joined(listOf(why, ShownText.Resource(if (trashed) R.string.links_split_new_map_trashed else R.string.links_split_new_map_kept)), separator = " ")
