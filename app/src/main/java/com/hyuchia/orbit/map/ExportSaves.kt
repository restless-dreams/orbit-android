package com.hyuchia.orbit.map

import androidx.annotation.StringRes
import com.hyuchia.orbit.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Exports being saved into the documents people chose, run in the app's
 * scope: closing Export or the map, or private maps locking, doesn't stop
 * one, which would put back what the document held and leave nothing
 * saved. One at a time. How each ended is said where it can be heard: by
 * Export, open on its map, which says only what went wrong in its row; else
 * over its map; else in a short message of its own (`say`), as the map is
 * gone. What's said never names a map.
 */
internal class ExportSaves(
    private val scope: CoroutineScope,
    private val say: (Int) -> Unit,

    /** Where the ending is said: the main thread, or a test's own. */
    private val main: CoroutineDispatcher = Dispatchers.Main,
) {
    /** A save under way: of the map `map`, in `format`. */
    data class Saving(val map: String, val format: Format)

    /** How a save in `format` ended: `problem` says why it isn't there, and is null once it is. */
    data class Ended(val format: Format, @StringRes val problem: Int?)

    private val running = MutableStateFlow<Saving?>(null)

    // Who hears how a save of each map ended, the latest first: touched on the main thread only.
    private val listeners = mutableListOf<Pair<String, (Ended) -> Unit>>()

    /** The save under way, if any. */
    val saving: StateFlow<Saving?> = running.asStateFlow()

    /**
     * Starts `save`, which gives why it couldn't save, or null once it's
     * there, unless another save is under way: then it says false, and
     * leaves that one be.
     */
    fun start(saving: Saving, save: suspend () -> Int?): Boolean {
        if (!running.compareAndSet(null, saving)) {
            return false
        }

        scope.launch {
            val problem = try {
                save()
            } catch (stopped: Throwable) {
                running.value = null
                throw stopped
            }

            withContext(main + NonCancellable) {
                running.value = null
                tell(saving.map, Ended(saving.format, problem))
            }
        }

        return true
    }

    /** Hears how each save of `map` ends, until what it gives is called; on the main thread. */
    fun listen(map: String, hear: (Ended) -> Unit): () -> Unit {
        val listener = map to hear
        listeners += listener
        return { listeners -= listener }
    }

    private fun tell(map: String, ended: Ended) {
        val listener = listeners.lastOrNull { it.first == map }?.second

        if (listener != null) {
            listener(ended)
        } else {
            say(ended.problem ?: R.string.export_saved)
        }
    }
}
