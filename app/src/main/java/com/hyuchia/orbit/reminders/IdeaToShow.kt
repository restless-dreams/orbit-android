package com.hyuchia.orbit.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.page.MapNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonPrimitive

/**
 * An idea to show as its map opens: a reminder's, by its name, its date and
 * its place, and its anchor when it has one, else which of the map's ideas
 * with that name and date and no anchor of their own it is (`occurrence`, 0
 * for the first, in the order the map has them).
 */
data class IdeaToShow(val mapId: String, val name: String, val due: String, val path: List<Int>, val occurrence: Int = 0, val anchor: String? = null)

/** A name by its letters and figures alone, in lowercase: the light reading and Orbit may keep other marks of it. */
private fun plain(name: String): String = name.filter(Char::isLetterOrDigit).lowercase()

/** An idea's anchor, as the page has it among its attributes. */
private fun anchorOf(node: MapNode): String? = ((node.attrs?.get(ANCHOR_KEY) as? JsonPrimitive)?.takeIf { it.isString })?.content

/** The ideas among `nodes` that their anchor names: the first with each, as a reminder's anchor names one ([Reminder.anchor]). */
private fun anchored(nodes: List<MapNode>): Set<MapNode> {
    val anchors = HashSet<String>()
    return nodes.filterTo(HashSet()) { node -> anchorOf(node)?.let(anchors::add) == true }
}

/**
 * The anchor to give `node` as its date is set, when another of `nodes` has
 * its name and it has none: its reminder then opens it, and only it, however
 * the ideas move. Null when it needs none; an idea with a name of its own
 * keeps its text as it was.
 */
fun anchorForDate(nodes: List<MapNode>, node: MapNode): String? {
    if (anchorOf(node) != null) {
        return null
    }

    val name = plainName(node)

    if (nodes.none { it.id != node.id && plainName(it) == name }) {
        return null
    }

    return MapLink.newAnchor(nodes.mapNotNullTo(HashSet(), ::anchorOf))
}

/** An idea's name as a reminder reads it, its icon included, by its letters and figures alone. */
private fun plainName(node: MapNode): String = plain(listOfNotNull(node.icon, node.text).joinToString(" "))

/** The idea at `path` among `nodes`: its place among its parent's ideas at each level, from the center's. */
private fun ideaAt(nodes: List<MapNode>, path: List<Int>): MapNode? {
    var idea = nodes.firstOrNull { it.isRoot } ?: return null

    for (index in path) {
        idea = nodes.firstOrNull { it.parentId == idea.id && it.index == index } ?: return null
    }

    return idea
}

/**
 * The idea among `nodes` (the page's, as Orbit read the map, in its order)
 * that `wanted` names: the one with its date and name; of several, the one
 * with its anchor, wherever it moved; else, of those without an anchor of
 * their own, the one at its place, else the one that many along; else the
 * first with its name and date, the one at its place with its date, or the
 * only one with its date. The reminder came from a light reading of the
 * same text, which agrees with Orbit's but in rare maps; null when the idea
 * isn't there anymore.
 */
fun ideaAmong(nodes: List<MapNode>, wanted: IdeaToShow): MapNode? {
    val dated = nodes.filter { it.date?.text == wanted.due }
    val name = plain(wanted.name)
    val named = dated.filter { plainName(it) == name || plain(it.text) == name }
    val placed = ideaAt(nodes, wanted.path)?.takeIf { it.date?.text == wanted.due }
    named.singleOrNull()?.let { return it }

    if (wanted.anchor != null) {
        named.firstOrNull { anchorOf(it) == wanted.anchor }?.let { return it }
    }

    // Those with an anchor of their own have reminders of their own: the others are told apart by their place and their order.
    val anchors = anchored(nodes)
    val others = named.filter { it !in anchors }

    return placed?.takeIf { it in others }
        ?: others.getOrNull(wanted.occurrence)
        ?: named.firstOrNull()
        ?: placed
        ?: dated.singleOrNull()
}

/**
 * Keeps `idea`, a reminder's idea its map hasn't shown yet, with the screens'
 * state: Android may stop Orbit while it's away, as the phone's screen lock is
 * asked for a private map's, and brings the screens back after, their map's
 * idea with them, to show once the map is read. One the map already took
 * isn't kept.
 */
@Composable
fun KeepIdeaToShow(idea: MutableStateFlow<IdeaToShow?>) {
    rememberSaveable(
        saver = listSaver(
            // No anchor is kept as "": an anchor is never empty.
            save = { flow -> flow.value?.let { listOf(it.mapId, it.name, it.due, it.path.toIntArray(), it.occurrence, it.anchor.orEmpty()) }.orEmpty() },
            restore = { saved ->
                val path = (saved[3] as IntArray).toList()
                val anchor = (saved.getOrNull(5) as? String)?.ifEmpty { null }
                idea.compareAndSet(null, IdeaToShow(saved[0] as String, saved[1] as String, saved[2] as String, path, saved[4] as Int, anchor))
                idea
            },
        ),
    ) { idea }
}
