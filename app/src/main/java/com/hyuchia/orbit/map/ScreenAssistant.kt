package com.hyuchia.orbit.map

import com.hyuchia.orbit.assistant.ideaKey
import com.hyuchia.orbit.page.MapNode

// What the assistant's own tools hear from a map's screen, in words for the AI: Orbit's tools describe themselves in
// English, and the AI answers in the person's language.

internal const val LINK_UNCHANGEABLE = "The map can't be changed right now (it's presented, studied, read-only or shows an earlier version). Nothing changed."

internal const val LINK_NO_IDEA = "That idea isn't on the map now. Read the map again for its ids. Nothing changed."

internal const val LINK_NOT_MADE = "The map's page didn't take the link, so it may not have been made. Read the idea before trying again."

internal const val ATTACH_NOT_MADE = "The map's page didn't take the file, so it may not be on the idea. Read the idea before trying again."

internal const val ATTACH_NOT_SAVED = "The map changed elsewhere as the file was added, so it went into the map's history, not onto the map. Read the map again before trying again."

internal const val LINK_NOT_SAVED = "The map changed elsewhere as the link was made, so it went into the map's history, not onto the map. Read the map again before trying again."

internal const val SPLIT_NO_IDEA = "That idea isn't on the map now. Read the map again for its ids. Nothing changed."

internal const val SPLIT_CENTER = "The map's center can't be made a map of its own: pick an idea under it. Nothing changed."

internal const val SPLIT_LEAF = "That idea has no ideas under it, so there's nothing to make a map of. Nothing changed."

internal const val SPLIT_BUSY = "Another branch of this map is being made a map of its own: wait for it, then try again. Nothing changed."

internal const val SPLIT_UNCHANGEABLE = "The map can't be changed right now (it's presented, studied, read-only or shows an earlier version). Nothing changed."

internal const val SPLIT_PAGE_FAILED = "Orbit couldn't work the split out on the map's page. Nothing changed: try again."

internal const val SPLIT_NO_ROOM = "The phone hasn't room for copies of the branch's pictures and files. Nothing changed."

internal const val SPLIT_NOT_WRITTEN = "The new map couldn't be saved, so nothing changed: the phone's storage may be full."

internal const val SPLIT_CHANGED = "The map changed while the branch was being moved, so it stayed where it was, and the new map went to the trash. Read the map again before trying again."

internal const val SPLIT_UNDONE = "The person undid it as it was being made: the branch is where it was."

/** Why the page wouldn't plan a split, for the AI ([com.hyuchia.orbit.page.PlannedSplit.refused]). */
internal fun splitRefusedForAssistant(refused: String?): String = when (refused) {
    "idea" -> SPLIT_NO_IDEA
    "center" -> SPLIT_CENTER
    "leaf" -> SPLIT_LEAF
    "locked" -> SPLIT_UNCHANGEABLE
    "written" -> "The branch's lines can't be carried to a new map as they're written without losing some of what they hold. Nothing changed."
    else -> "Orbit couldn't make that branch a map of its own. Nothing changed."
}

/**
 * The idea among `nodes` that `given` names, as Orbit's map tools find one:
 * by its id (with or without its `#`), else by its title, with or without
 * its icon, in any case and with or without accents, when only one idea has
 * it. Null when none does, or several.
 */
internal fun ideaNamed(nodes: List<MapNode>, given: String): MapNode? {
    val id = given.trim().removePrefix("#")
    nodes.firstOrNull { it.id == id }?.let { return it }
    val wanted = ideaKey(given)

    if (wanted.isEmpty()) {
        return null
    }

    return nodes.filter { node -> ideaKey(node.text) == wanted || ideaKey(listOfNotNull(node.icon, node.text).joinToString(" ")) == wanted }.singleOrNull()
}
