package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.TrashedMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** How long a map gone from both lists stays gone before its conversations go: a map moving to the trash leaves one list a moment before it's in the other. */
private const val SETTLED_MILLIS = 5_000L

/**
 * Keeps the assistant's conversations following the maps, until this scope
 * ends: a map made private takes the conversations that touched it off the
 * storage (`madePrivate`). As the maps are first read, the conversations kept
 * that touched a map private by then are deleted from `store`: it was made
 * private while nothing followed it, and private maps start locked. And as
 * they're first read, and whenever a map comes or goes, the conversations of
 * maps neither among them, nor in the trash, nor in their folder (`exists`),
 * and still not a moment later, go with them (`deletedForGood`): those of a
 * map deleted for good while Orbit runs, and of one it couldn't follow, as
 * the expired trash emptied as Orbit starts, or Orbit closed just after.
 */
fun CoroutineScope.followMaps(
    maps: StateFlow<List<MapSummary>?>,
    trash: StateFlow<List<TrashedMap>>,
    exists: (String) -> Boolean,
    store: ConversationStore,
    madePrivate: suspend (Set<String>) -> Unit,
    deletedForGood: suspend (Set<String>) -> Unit,

    /** Other maps kept something for, besides the conversations: New map's questions waiting to be asked. */
    keptFor: suspend () -> Set<String> = { emptySet() },
): Job = launch {
    var private: Set<String>? = null
    var known: Set<String>? = null

    /** Whether map `id` is gone: not listed, not in the trash, no folder of its own. Unknown while the maps are being read again. */
    fun gone(id: String): Boolean = maps.value?.none { it.id == id } == true && trash.value.none { it.id == id } && !exists(id)

    combine(maps.filterNotNull(), trash) { listed, trashed -> listed to trashed }.collect { (listed, trashed) ->
        val privateNow = listed.filter { it.metadata.isPrivate }.map { it.id }.toSet()
        val knownNow = listed.map { it.id }.toSet() + trashed.map { it.id }
        val before = private

        if (before == null) {
            store.touching(privateNow).forEach { (mapId, id) -> store.delete(mapId, id) }
        } else {
            (privateNow - before).takeIf { it.isNotEmpty() }?.let { madePrivate(it) }
        }

        if (knownNow != known) {
            val left = known.orEmpty() - knownNow

            launch {
                delay(SETTLED_MILLIS)
                val goneNow = (left + store.mapIds() + keptFor()).filter(::gone).toSet()

                if (goneNow.isNotEmpty()) {
                    deletedForGood(goneNow)
                }
            }
        }

        private = privateNow
        known = knownNow
    }
}
