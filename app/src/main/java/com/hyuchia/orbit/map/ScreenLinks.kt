package com.hyuchia.orbit.map

import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapOrbitId
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.page.KeepLinks
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapNode

// Links between maps on the map's screen: a link to the map on screen is written through its page, and earlier text
// coming back keeps the map's link id and its ideas' anchors.

/** The most earlier texts a restore keeps anchors from while the page's answers are on their way: the latest ones. */
private const val MOST_KEPT_FROM = 8

/** A save of the page's that writes a link's id and anchor on the map ([MapCommand.Link]): not a change to undo. */
internal const val KIND_LINK = "link"

/** A save of the page's that put the map's anchors back as earlier text came back ([KeepLinks]): not a change to undo. */
internal const val KIND_KEPT = "kept"

/** Earlier text of the map as the screen draws it again, its id put back, and what its page is to keep of the map as it was. */
internal data class Restoring(val text: String, val keep: KeepLinks?) {
    /** The command that draws it, at the screen's `revision`. */
    fun command(revision: Int): MapCommand.Restore = MapCommand.Restore(text, revision = revision, keep = keep)
}

/**
 * Keeps a map's link id and its ideas' anchors as its screen brings earlier
 * text back: an undo or a redo, a version restored, a change from elsewhere
 * caught up with, the map as Edit as text left it. Links to the map and its
 * ideas then hold through an undo past their making. The id goes back into
 * the text at once, line by line (see [MapOrbitId.kept]): the one the map has
 * now, over another an earlier text has, as a map given a new id keeps it,
 * though typed text and a change from elsewhere keep their own. Anchors of
 * ideas still there go back on the page, which knows the ideas, in a save of
 * its own (kind `kept`) that isn't a change to undo, or an answer that
 * nothing needed putting back (`kept`): the page answers every restore that
 * asks.
 *
 * Every restore moves the count on, so an answer to an earlier one than the
 * last is passed by, whatever the last asked. Until an answer comes, the
 * texts the map had are kept, and the next restore keeps from them all, the
 * latest first, so quick undos lose nothing either.
 */
internal class LinkKeeping {
    /** How many restores the screen sent: the answer to one says which. */
    private var step = 0

    /** Whether the last restore asked the page to keep anchors, and isn't answered yet. */
    private var asked = false

    /** The texts the map had since the last restore the page answered, or that needed nothing kept, the latest first. */
    private val waiting = ArrayDeque<String>()

    /**
     * `version`, earlier text coming back over `now` (the map as it is),
     * with what it needs to keep: the ideas `renames` renames, by their Orbit
     * ids (an undo's or redo's, from `now`'s to `version`'s). With `own`,
     * the id `version` has stays (text typed by hand, a change from
     * elsewhere); otherwise the map's id now takes its place.
     */
    fun restoring(version: String, now: String, renames: Map<String, String> = emptyMap(), own: Boolean = false): Restoring {
        step += 1
        val text = MapOrbitId.kept(version, now, replacing = !own)
        val coming = anchorsIn(text)

        // The map as it is now joins the texts kept from only when it has anchors neither the text coming back nor they
        // have: a text without anchors adds nothing, and quick undos on a big map never send it again and again.
        if (anchorsIn(now).any { anchor -> anchor !in coming && waiting.none { anchor in anchorsIn(it) } }) {
            waiting.remove(now)
            waiting.addFirst(now)

            while (waiting.size > MOST_KEPT_FROM) {
                waiting.removeLast()
            }
        }

        if (waiting.none { MapLinks.losesAnchors(text, it) }) {
            waiting.clear()
            asked = false
            return Restoring(text, null)
        }

        asked = true
        return Restoring(text, KeepLinks(waiting.toList(), step, renames))
    }

    /** The page answered restore `kept`: whether it's the last the screen sent, which the map as it is now is. */
    fun answered(kept: Int?): Boolean {
        if (kept != step) {
            return false
        }

        waiting.clear()
        asked = false
        return true
    }

    /**
     * What a page drawn anew is to keep of the map, `text`, when the last
     * restore's answer never came (its process stopped, say): asked again,
     * as a restore of its own.
     */
    fun drawnAgain(text: String): Restoring? {
        if (!asked) {
            waiting.clear()
            return null
        }

        return restoring(text, text, own = true).takeIf { it.keep != null }
    }

    /** A change made on the map: what's kept from now on is kept from the map as it is. */
    fun changed() {
        if (!asked) {
            waiting.clear()
        }
    }

    /** The anchors `text`'s ideas have, as the light reading finds them; a text that names none is told at a glance. */
    private fun anchorsIn(text: String): Set<String> =
        if (text.contains(ANCHOR_KEY)) MapText.places(text).mapNotNullTo(HashSet()) { it.anchor } else emptySet()
}

/** Renames made one after another (`a` to `b`, then `b` to `c`), as where each idea's first id ends up (`a` to `c`). */
internal fun composed(renames: List<Pair<String, String>>): Map<String, String> {
    val ends = LinkedHashMap<String, String>()

    for ((from, to) in renames) {
        val renamedAgain = ends.filterValues { it == from }.keys

        if (renamedAgain.isEmpty()) {
            ends[from] = to
        } else {
            renamedAgain.forEach { ends[it] = to }
        }
    }

    return ends
}

/** Where `node` is among `nodes` (the page's, as Orbit read the map): its place among its parent's ideas at each level, from the center's. */
internal fun pathOf(nodes: List<MapNode>, node: MapNode): List<Int> {
    val byId = nodes.associateBy { it.id }
    val path = ArrayDeque<Int>()
    var idea: MapNode? = node

    while (idea != null && idea.parentId != null) {
        path.addFirst(idea.index)
        idea = byId[idea.parentId]
    }

    return path.toList()
}
