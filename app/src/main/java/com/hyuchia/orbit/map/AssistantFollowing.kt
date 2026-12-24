package com.hyuchia.orbit.map

import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.StepStatus
import com.hyuchia.orbit.assistant.TurnStep
import com.hyuchia.orbit.data.IdeaPlace
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How long a change's ideas have to show on the map once its step says it landed, as the page tells the screen of them. */
private const val ARRIVAL_MILLIS = 2_000L

/** The steps whose change shows around the idea their ideas are under now: ideas added, an idea moved. */
private val AROUND_THEIR_IDEA = setOf(StepKind.AddedIdeas, StepKind.MovedIdea, StepKind.PlacedIdea)

/** The steps whose changes the map follows. */
private val FOLLOWED = setOf(
    StepKind.AddedIdeas,
    StepKind.ChangedIdea,
    StepKind.ChangedIcon,
    StepKind.MarkedIdea,
    StepKind.ChangedPriority,
    StepKind.ChangedDate,
    StepKind.MovedIdea,
    StepKind.PlacedIdea,
    StepKind.ReorderedIdeas,
    StepKind.RemovedIdea,
    StepKind.SetPicture,
    StepKind.AttachedFile,
)

/** The map a turn's changes are followed on: its screen's, or a test's. */
internal interface FollowedMap {
    val id: String

    /** The map as it's drawn. */
    val ui: StateFlow<MapUi>

    /** How many times the person has moved the map ([MapViewModel.moves]). */
    val moves: StateFlow<Int>

    /** Flies the map to idea `id`, as the assistant: not one of the person's moves. */
    fun fly(id: String)
}

/** `model`'s map, as the assistant follows a turn's changes on it. */
internal fun followedMap(model: MapViewModel): FollowedMap = object : FollowedMap {
    override val id: String = model.id
    override val ui: StateFlow<MapUi> = model.ui
    override val moves: StateFlow<Int> = model.moves

    override fun fly(id: String) {
        model.focus(id, point = true, byAssistant = true)
    }
}

/**
 * Follows the changes of the turn that runs on `map`, in the panel's
 * `views`, as they land: one made away from what's on screen (the idea in
 * focus, its planets and their moons) flies the map to it, as a tap on its
 * step does, so the person sees it happen. Only while they leave the map be:
 * once they move it during the turn ([MapViewModel.moves]: a touch, a key, a
 * wheel, or any flight the assistant didn't make, as TalkBack's), it stays
 * where they put it until the turn ends. It runs as long as the map's screen
 * does, with the panel open or closed.
 */
internal suspend fun followTurns(views: Flow<AssistantView>, map: FollowedMap) {
    var turn: String? = null
    var moves = 0
    val seen = mutableSetOf<String>()

    views.collect { view ->
        val running = view.running
        val now = view.conversation?.turns?.lastOrNull()?.takeIf { running != null && it.id == running.turnId }

        if (now == null) {
            turn = null
            return@collect
        }

        // What landed before this screen saw the turn, as when it was carried here from another, isn't followed.
        if (now.id != turn) {
            turn = now.id
            moves = map.moves.value
            seen.clear()
            seen += now.steps.filter { it.step.status != StepStatus.Running }.map(::key)
            return@collect
        }

        val landed = now.steps.filter { it.step.status != StepStatus.Running && key(it) !in seen }
        seen += landed.map(::key)

        if (map.moves.value != moves) {
            return@collect
        }

        // The latest of what landed at once is where the map goes.
        landed.lastOrNull { it.step.status == StepStatus.Done && it.step.followed(map.id) }?.let { follow(map, it.step, moves) }
    }
}

/** A step's own key in its turn: its call's id, else its answer's. */
private fun key(step: TurnStep): String = step.callId ?: "answer-${step.answer}-${step.step.kind}"

/** Whether the map follows this step: a change to map `mapId` that names the ideas it changed. */
private fun Step.followed(mapId: String): Boolean = kind in FOLLOWED && this.mapId == mapId && nodeIds.isNotEmpty()

/**
 * Flies the map to where `step`'s change shows ([shownAround]), unless it
 * shows already. The person may have moved the map as the change's ideas
 * came (`moves` says how often they had before): then it stays.
 */
private suspend fun follow(map: FollowedMap, step: Step, moves: Int) {
    val first = step.nodeIds.first()
    val ui = withTimeoutOrNull(ARRIVAL_MILLIS) { map.ui.first { first in it.nodes } } ?: return
    val (target, depth) = shownAround(step, ui) ?: return

    if (map.moves.value == moves && !onScreen(ui, target, depth)) {
        map.fly(target)
    }
}

/** Where a change shows on the map: the idea to fly to, and how far from it the change's ideas are (1 for its planets, 2 for their moons). */
internal data class ShownAround(val idea: String, val depth: Int)

/**
 * Where `step`'s change shows on `ui`'s map, as the map follows it and a tap
 * on its step flies there: ideas added, the idea they went under, with them
 * around it; an idea moved, the idea it's under now, among its new
 * siblings, so where it went shows; ideas put in order or removed, the idea
 * whose ideas they were; any other change, its idea. Null when the step
 * names no idea.
 */
internal fun shownAround(step: Step, ui: MapUi): ShownAround? {
    val first = step.nodeIds.firstOrNull() ?: return null

    return when (step.kind) {
        StepKind.AddedIdeas, StepKind.MovedIdea, StepKind.PlacedIdea -> ShownAround(ui.nodes[first]?.parentId ?: first, 1)
        StepKind.ReorderedIdeas, StepKind.RemovedIdea -> ShownAround(first, 1)
        else -> ShownAround(first, 2)
    }
}

/**
 * Whether idea `id` shows on `ui`'s map within `depth` of the idea in focus:
 * 0 for the idea in focus, 1 for its planets, 2 for their moons. In the
 * overview, every idea does.
 */
internal fun onScreen(ui: MapUi, id: String, depth: Int): Boolean {
    val sun = ui.sun?.id?.takeIf { ui.focused } ?: return true
    var at: String? = id

    repeat(depth + 1) {
        if (at == sun) {
            return true
        }

        at = at?.let { ui.nodes[it]?.parentId }
    }

    return false
}

/** Whether a tap on `step`, on another map than the one on screen, opens it around the idea its ideas are under now ([placeAround]). */
internal fun opensAround(step: Step): Boolean = step.kind in AROUND_THEIR_IDEA && step.status == StepStatus.Done

/**
 * Where `step`'s change shows on another map, as [shownAround] has it on the
 * map on screen, by its place and name, for the map to open at: the idea the
 * ideas it added went under, or the one an idea it moved is under now,
 * found among `ideas`, the map's text as the light reading has it, by the
 * titles the step names. Of several of that name, for an idea moved, the
 * first with an idea of the moved one's name right under it. Null for any
 * other change, or when none reads as the one the step names: the map then
 * opens at the step's own idea.
 */
internal fun placeAround(step: Step, ideas: List<IdeaPlace>): com.hyuchia.orbit.page.IdeaPlace? {
    if (!opensAround(step)) {
        return null
    }

    // Ideas added name the idea they went under; an idea moved names itself, then the one it's under now.
    val under = (if (step.kind == StepKind.AddedIdeas) step.names.firstOrNull() else step.names.getOrNull(1)) ?: return null
    val moved = step.names.firstOrNull().takeIf { step.kind != StepKind.AddedIdeas }
    val named = ideas.filter { readsAs(it.name, under) }

    val parent = moved?.let { title ->
        named.firstOrNull { parent -> ideas.any { it.path.size == parent.path.size + 1 && it.path.take(parent.path.size) == parent.path && readsAs(it.name, title) } }
    } ?: named.firstOrNull() ?: return null

    return com.hyuchia.orbit.page.IdeaPlace(parent.path, parent.name)
}

/**
 * Whether `name`, an idea's as the light reading has it (its icon in front:
 * "🎨 Make it yours"), reads as `title`, as a step names it ("Make it
 * yours"): the same, or the same after an icon, which holds no letter or
 * figure.
 */
internal fun readsAs(name: String, title: String): Boolean = name == title || name.substringAfter(' ', "") == title && name.substringBefore(' ').none { it.isLetterOrDigit() }
