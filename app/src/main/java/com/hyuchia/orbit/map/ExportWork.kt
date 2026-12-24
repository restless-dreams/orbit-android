package com.hyuchia.orbit.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/**
 * What the Export panel is at: one way out at a time, from making its file
 * to the person's save screen and saving it there, or to its share sheet,
 * clipboard or print dialog. While one is under way every way waits, so the
 * save screen's answer always meets the file it was opened for, and no file
 * is left in the cache that nothing will save.
 */
@Stable
internal class ExportWork(saving: Pair<Format, String>? = null) {
    /** The way at work, whose row shows it; null when none is, and any can start. */
    var working by mutableStateOf<Format?>(null)
        private set

    /**
     * A file made to save while the save screen is open, in the cache: its
     * format, and where it is. Kept as the window is made again, as it is
     * when the phone turns while the save screen is open.
     */
    var saving by mutableStateOf(saving)
        private set

    /** Starts `format`'s way out, unless another is under way: then it says false, and leaves that one be. */
    fun start(format: Format): Boolean {
        if (working != null || saving != null) {
            return false
        }

        working = format
        return true
    }

    /** `format`'s file, at `path`, waits for the save screen it opens, its way still at work. */
    fun awaitSave(format: Format, path: String) {
        saving = format to path
        working = format
    }

    /** The save screen answered: the file it was opened for, whose way stays at work while it's saved; null when no file waited. */
    fun saveAnswered(): Pair<Format, String>? {
        val waiting = saving ?: return null
        saving = null
        working = waiting.first
        return waiting
    }

    /** The way at work is done, whatever it came to. */
    fun done() {
        working = null
    }

    companion object {
        /** Keeps the file waiting for the save screen as the window is made again; what's at work is started again, if at all. */
        val Saver: Saver<ExportWork, Any> = listSaver(
            save = { work -> work.saving?.let { (format, path) -> listOf(format.name, path) }.orEmpty() },
            restore = { saved -> ExportWork(saved.takeIf { it.size == 2 }?.let { (format, path) -> Format.valueOf(format) to path }) },
        )
    }
}
