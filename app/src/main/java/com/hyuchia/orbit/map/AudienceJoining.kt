package com.hyuchia.orbit.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hyuchia.orbit.data.Uncleaned
import com.hyuchia.orbit.present.Audience
import com.hyuchia.orbit.ui.AsTheyAre

/**
 * The second screen or TV a presentation's audience watches on, as screens
 * come and go ([arrived]): a second screen at once, and a TV, which gets
 * the map's pictures as files, once the presenter has answered for those
 * that can't go clean (`asTheyAre`, the presentation's questions as its
 * screen has them now). It waits to ask until the map's files
 * have been checked ([checked]), so a TV that was there as the presentation
 * began is asked too. A question dismissed starts nothing: the TV isn't
 * watching, and the presentation stays on this screen, until the TV comes
 * again and the presenter answers. `attach` hears the screen the
 * presentation goes to, or null for none.
 */
@Stable
internal class AudienceJoining(private val asTheyAre: () -> AsTheyAre, private val attach: (Audience?) -> Unit) {
    /** The screen the audience watches on now, which the presenter's screen says: null while a TV waits for the presenter's answer. */
    var watching by mutableStateOf<Audience?>(null)
        private set

    /** The screen that last arrived: the one an answer is for, while it's still there. */
    private var joining: Audience? = null

    /** The map's files that can't go clean, once they've been checked. */
    private var uncleaned: Uncleaned? = null

    /** A screen arrived, or the one there went (null). */
    fun arrived(audience: Audience?) {
        joining = audience

        if (audience == null || !audience.carriesPictures) {
            watch(audience)
        } else {
            ask()
        }
    }

    /** The map's files that can't go clean, checked again: the first time, a TV that arrived meanwhile is asked about them. */
    fun checked(files: Uncleaned) {
        val first = uncleaned == null
        uncleaned = files

        if (first) {
            ask()
        }
    }

    /** Asks about the TV that arrived, once the map's files are known; it joins with the answer, if it's still there. */
    private fun ask() {
        val tv = joining?.takeIf { it.carriesPictures } ?: return
        val files = uncleaned ?: return

        asTheyAre().then(files.inPictures) {
            if (joining === tv) {
                watch(tv)
            }
        }
    }

    private fun watch(audience: Audience?) {
        watching = audience
        attach(audience)
    }
}
