package com.hyuchia.orbit.map

import com.hyuchia.orbit.assistant.ChatMessage
import com.hyuchia.orbit.assistant.Conversation
import com.hyuchia.orbit.assistant.Running
import com.hyuchia.orbit.assistant.Step
import com.hyuchia.orbit.assistant.StepKind
import com.hyuchia.orbit.assistant.StepStatus
import com.hyuchia.orbit.assistant.Turn
import com.hyuchia.orbit.assistant.TurnPlace
import com.hyuchia.orbit.assistant.TurnStep
import com.hyuchia.orbit.data.IdeaPlace
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.ViewMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A trip: its center, Plans under it, Visa under Plans, and the visa's photo under Visa. */
private val NODES = listOf(
    MapNode("trip", "Trip", childCount = 2),
    MapNode("plans", "Plans", parentId = "trip", depth = 1, index = 0, childCount = 1),
    MapNode("visa", "Visa", parentId = "plans", depth = 2, index = 0, childCount = 1),
    MapNode("photo", "Photo", parentId = "visa", depth = 3, index = 0),
    MapNode("food", "Food", parentId = "trip", depth = 1, index = 1),
)

/** A map's screen as the follower sees it: the map, focused on Food, the person's moves, and where the assistant flew it. */
private class Followed : FollowedMap {
    override val id = "trip"
    override val ui = MutableStateFlow(MapUi(map = MapState("Trip", NODES, path = listOf("trip", "food"))))
    override val moves = MutableStateFlow(0)
    val flights = mutableListOf<String>()

    override fun fly(id: String) {
        flights += id
    }
}

/**
 * What shows of a map around the idea in focus, which decides whether the
 * map follows a turn's change there, and the following itself: a change
 * away from what shows flies the map there, until the person moves it, an
 * idea moved to the idea it's under now, as a tap on its step does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantFollowingTest {
    /** The turn's steps as the panel sees them while it runs, each done. */
    private fun running(vararg steps: Step) = AssistantView(
        conversation = Conversation("c", "trip", 0, turns = listOf(Turn("t1", ChatMessage.User("Plan it"), "", TurnPlace("trip", "food", null), 0, steps = steps.mapIndexed { index, step -> TurnStep("c$index", 0, step) }))),
        running = Running("t1"),
    )

    /** An idea added under Visa, a moon of Plans, past what shows from Food. */
    private val photo = Step(StepKind.AddedIdeas, listOf("Visa"), 1, "trip", listOf("photo"))

    /** Plans given an icon: a planet of the center, past what shows from Food too. */
    private val plans = Step(StepKind.ChangedIcon, listOf("Plans", "🗺️"), mapId = "trip", nodeIds = listOf("plans"))

    private fun TestScope.following(map: Followed, views: MutableStateFlow<AssistantView>) =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { followTurns(views, map) }

    @Test
    fun `a change away from what shows flies the map there, ideas added to the idea they went under, until the person moves the map`() = runTest {
        val map = Followed()
        val views = MutableStateFlow(running())
        following(map, views)

        views.value = running(photo)
        assertEquals(listOf("visa"), map.flights)

        // The person moves the map: what lands next stays where it lands.
        map.moves.value += 1
        views.value = running(photo, plans)
        assertEquals(listOf("visa"), map.flights)
    }

    @Test
    fun `the assistant's own flights aren't the person's, so it goes on following`() = runTest {
        val map = Followed()
        val views = MutableStateFlow(running())
        following(map, views)

        views.value = running(photo)
        views.value = running(photo, plans)
        assertEquals(listOf("visa", "plans"), map.flights)
    }

    @Test
    fun `what landed before the follower saw the turn isn't followed, what lands after is`() = runTest {
        val map = Followed()
        val views = MutableStateFlow(running(photo))
        following(map, views)
        assertEquals(emptyList<String>(), map.flights)

        views.value = running(photo, plans)
        assertEquals(listOf("plans"), map.flights)
    }

    @Test
    fun `an idea moved shows among its new siblings, the map flying to the idea it's under now, not into the idea alone`() = runTest {
        val map = Followed()
        val views = MutableStateFlow(running())
        following(map, views)

        // "Put “Visa” first under “Plans”": Plans, with Visa among its ideas.
        val placed = Step(StepKind.PlacedIdea, listOf("Visa", "Plans"), 0, "trip", listOf("visa"))
        views.value = running(placed)
        assertEquals(listOf("plans"), map.flights)

        // "Moved “Photo” under “Visa”": Visa, with the photo among its ideas.
        val moved = Step(StepKind.MovedIdea, listOf("Photo", "Visa"), mapId = "trip", nodeIds = listOf("photo"))
        views.value = running(placed, moved)
        assertEquals(listOf("plans", "visa"), map.flights)
    }

    @Test
    fun `a tap on a step flies where the map follows it, around the idea ideas went under or moved to, else to the idea itself`() {
        val ui = focusedOn("trip", "food")

        assertEquals(ShownAround("visa", 1), shownAround(photo, ui))
        assertEquals(ShownAround("plans", 1), shownAround(Step(StepKind.PlacedIdea, listOf("Visa", "Plans"), 0, "trip", listOf("visa")), ui))
        assertEquals(ShownAround("plans", 1), shownAround(Step(StepKind.MovedIdea, listOf("Visa", "Plans"), mapId = "trip", nodeIds = listOf("visa")), ui))
        assertEquals(ShownAround("plans", 1), shownAround(Step(StepKind.ReorderedIdeas, listOf("Plans"), 1, "trip", listOf("plans")), ui))
        assertEquals(ShownAround("plans", 2), shownAround(plans, ui))

        // An idea no longer on the map goes by its own id; a step that names none flies nowhere.
        assertEquals(ShownAround("gone", 1), shownAround(Step(StepKind.MovedIdea, mapId = "trip", nodeIds = listOf("gone")), ui))
        assertEquals(null, shownAround(Step(StepKind.ReadMap, mapId = "trip"), ui))
    }

    @Test
    fun `a step on another map opens it around the idea its ideas went under or moved to, found by name, icons read past`() {
        // That map's light reading: its center, Plans and Food under it, Visa under Plans, and another Visa under Food.
        val ideas = listOf(
            IdeaPlace("🧳 Trip", emptyList()),
            IdeaPlace("🗺️ Plans", listOf(0)),
            IdeaPlace("Visa", listOf(0, 0)),
            IdeaPlace("Food", listOf(1)),
            IdeaPlace("Plans", listOf(1, 0)),
            IdeaPlace("Tacos", listOf(1, 0, 0)),
        )

        val placed = Step(StepKind.PlacedIdea, listOf("Visa", "Plans"), 0, "budget", listOf("visa"))
        assertEquals(com.hyuchia.orbit.page.IdeaPlace(listOf(0), "🗺️ Plans"), placeAround(placed, ideas))

        // Of two named Plans, the one with Tacos under it.
        val moved = Step(StepKind.MovedIdea, listOf("Tacos", "Plans"), mapId = "budget", nodeIds = listOf("tacos"))
        assertEquals(com.hyuchia.orbit.page.IdeaPlace(listOf(1, 0), "Plans"), placeAround(moved, ideas))

        val added = Step(StepKind.AddedIdeas, listOf("Trip"), 2, "budget", listOf("a", "b"))
        assertEquals(com.hyuchia.orbit.page.IdeaPlace(emptyList(), "🧳 Trip"), placeAround(added, ideas))

        // Not found, or any other change: the map opens at the step's own idea.
        assertEquals(null, placeAround(moved.copy(names = listOf("Tacos", "Dessert")), ideas))
        assertEquals(null, placeAround(Step(StepKind.ChangedIdea, listOf("Visa"), mapId = "budget", nodeIds = listOf("visa")), ideas))
        assertEquals(null, placeAround(placed.copy(status = StepStatus.Failed), ideas))
    }

    @Test
    fun `a name reads as a step's title past its icon, but not past a word`() {
        assertTrue(readsAs("🎨 Make it yours", "Make it yours"))
        assertTrue(readsAs("Make it yours", "Make it yours"))
        assertFalse(readsAs("Not Make it yours", "Make it yours"))
        assertFalse(readsAs("🎨 Make it yours", "Make it"))
    }

    @Test
    fun `a change that shows already, a step that isn't done, and another map's change aren't followed`() = runTest {
        val map = Followed()
        val views = MutableStateFlow(running())
        following(map, views)

        val food = Step(StepKind.ChangedIdea, listOf("Food"), mapId = "trip", nodeIds = listOf("food"))
        val unfinished = plans.copy(status = StepStatus.Running)
        val elsewhere = plans.copy(mapId = "budget")
        views.value = running(food, unfinished, elsewhere)
        assertEquals(emptyList<String>(), map.flights)
    }

    private fun focusedOn(vararg path: String, mode: String = ViewMode.FOCUS) = MapUi(map = MapState("Trip", NODES, path = path.toList(), mode = mode))

    @Test
    fun `the idea in focus shows with its planets and their moons, and nothing further`() {
        val atTheCenter = focusedOn("trip")

        assertTrue(onScreen(atTheCenter, "trip", 2))
        assertTrue(onScreen(atTheCenter, "plans", 2))
        assertTrue(onScreen(atTheCenter, "visa", 2))
        assertFalse(onScreen(atTheCenter, "photo", 2))
        // Ideas added under a moon land past what shows.
        assertFalse(onScreen(atTheCenter, "visa", 1))
    }

    @Test
    fun `a change elsewhere than the idea in focus and around it doesn't show`() {
        val onPlans = focusedOn("trip", "plans")

        assertFalse(onScreen(onPlans, "food", 2))
        assertFalse(onScreen(onPlans, "trip", 1))
        assertTrue(onScreen(onPlans, "photo", 2))
    }

    @Test
    fun `in the overview every idea shows`() {
        assertTrue(onScreen(focusedOn("trip", "plans", mode = ViewMode.OVERVIEW), "food", 0))
    }
}
