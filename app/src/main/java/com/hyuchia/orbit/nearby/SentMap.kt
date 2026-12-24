package com.hyuchia.orbit.nearby

import com.hyuchia.orbit.data.AsTheyAreFiles
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MediaSummary
import com.hyuchia.orbit.data.Uncleaned
import java.io.OutputStream

/**
 * The map a send takes, and what goes with it: the open map's text as its
 * screen has it, when `markdown` gives it, as every other way out of an
 * open map writes it; else, from Home, its file's.
 */
internal class SentMap(
    private val maps: MapRepository,
    val id: String,
    private val markdown: (suspend () -> String)? = null,
) {
    suspend fun uncleaned(): Uncleaned = maps.uncleaned(id, markdown?.invoke())

    suspend fun mediaSummary(leavingOut: Set<String>): MediaSummary = maps.mediaSummary(id, leavingOut, markdown?.invoke())

    suspend fun pastOlderZips(leavingOut: Set<String>): Boolean = maps.pastOlderZips(id, markdown?.invoke(), leavingOut)

    suspend fun writeZip(output: OutputStream, asTheyAre: AsTheyAreFiles, room: (Long) -> Unit = {}) = maps.writeZip(id, output, asTheyAre, markdown?.invoke(), room)
}
