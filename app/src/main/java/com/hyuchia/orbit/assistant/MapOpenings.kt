package com.hyuchia.orbit.assistant

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow

/** How long a map the assistant opened waits to be opened while no screen of Orbit's is there to: one older is let go. */
private const val OPENING_LASTS_MILLIS = 60_000L

/**
 * A map the assistant opens on screen ([MapOpenings]): at its idea at `path`
 * (its place among its parent's ideas at each level from the center's), with
 * `name`, which it still has to have, or else where it opens; asked from
 * `turn`, a turn on map `from` (null: Home), at `at`, in milliseconds.
 */
data class AssistantOpening(val mapId: String, val path: List<Int>? = null, val name: String? = null, val from: String? = null, val at: Long = 0, val turn: TurnKey? = null)

/**
 * The conversation that goes on on the map `opening` opens: the one whose
 * turn asked for it, while that turn still runs. Never another, as a newer
 * turn from where it was asked: a turn carried to another map already asks
 * from there, and one that ended goes on nowhere.
 */
fun AssistantState.goingOnIn(opening: AssistantOpening): String? = opening.turn?.takeIf { running[it.conversationId]?.turnId == it.turnId }?.conversationId

/**
 * Where the assistant's `open_map` and `create_map` ask the app to open a
 * map, in the person's view: the app's screen opens each as a map's card
 * does, beside the list on a tablet. One asked while no screen is there to
 * open it waits for the next a little while, then is let go, so a map never
 * opens long after it was asked for.
 */
class MapOpenings(private val clock: () -> Long = System::currentTimeMillis) {
    private val asked = Channel<AssistantOpening>(Channel.CONFLATED)

    /** The maps to open, as they're asked for: the latest only, while none is taken. */
    val openings: Flow<AssistantOpening> = asked.receiveAsFlow().filter { clock() - it.at <= OPENING_LASTS_MILLIS }

    fun open(opening: AssistantOpening) {
        asked.trySend(opening.copy(at = clock()))
    }
}
