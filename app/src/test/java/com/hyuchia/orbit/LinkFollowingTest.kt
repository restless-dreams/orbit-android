package com.hyuchia.orbit

import androidx.navigation3.runtime.NavKey
import com.hyuchia.orbit.page.IdeaPlace
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** Following links between maps on the back stack: the map a link leads to takes the open one's place, and Back brings that one back. */
class LinkFollowingTest {
    @Test
    fun `a map a link leads to takes the open one's place, remembering it and the idea that linked`() {
        val backStack = linkFollowing(listOf(HomeKey, MapKey("welcome")), MapKey("welcome"), "trip", fragment = "x3f9k2", idea = "welcome-to-orbit")

        assertEquals(listOf(HomeKey, MapKey("trip", idea = "x3f9k2", cameFrom = listOf(CameFrom("welcome", "welcome-to-orbit")))), backStack)
    }

    @Test
    fun `Back opens the map the link was followed from, at the idea that linked`() {
        val trip = MapKey("trip", idea = "x3f9k2", cameFrom = listOf(CameFrom("welcome", "welcome-to-orbit")))

        assertEquals(listOf(HomeKey, MapKey("welcome", idea = "welcome-to-orbit", back = true)), linkReturning(listOf(HomeKey, trip), trip))
    }

    @Test
    fun `a step of the assistant's that led to another map comes back with its conversation, at the idea that was in focus`() {
        val backStack = linkFollowing(listOf(HomeKey, MapKey("welcome")), MapKey("welcome"), "trip", fragment = "flights", idea = "plans", conversation = "c1")
        val trip = backStack.last() as MapKey

        assertEquals(listOf(CameFrom("welcome", "plans", "c1")), trip.cameFrom)
        assertEquals(CameFrom("welcome", "plans", "c1"), linkReturnedTo(trip))
        assertEquals(listOf(HomeKey, MapKey("welcome", idea = "plans", back = true)), linkReturning(backStack, trip))

        // A map Back passes by, as a private one hidden while locked, isn't where it comes back.
        assertEquals(null, linkReturnedTo(trip) { it == "welcome" })
    }

    @Test
    fun `links followed one after another go back one map at a time`() {
        var backStack: List<NavKey> = listOf(HomeKey, MapKey("welcome"))
        backStack = linkFollowing(backStack, backStack.last() as MapKey, "trip", fragment = null, idea = "a")
        backStack = linkFollowing(backStack, backStack.last() as MapKey, "budget", fragment = "k2", idea = "b")

        val budget = backStack.last() as MapKey
        assertEquals(listOf(CameFrom("welcome", "a"), CameFrom("trip", "b")), budget.cameFrom)

        backStack = linkReturning(backStack, budget)
        assertEquals(MapKey("trip", idea = "b", cameFrom = listOf(CameFrom("welcome", "a")), back = true), backStack.last())

        backStack = linkReturning(backStack, backStack.last() as MapKey)
        assertEquals(listOf(HomeKey, MapKey("welcome", idea = "a", back = true)), backStack)
    }

    @Test
    fun `the way back keeps the latest maps only, however many links were followed`() {
        var backStack: List<NavKey> = listOf(HomeKey, MapKey("map-0"))

        for (step in 1..LINKS_BACK + 3) {
            backStack = linkFollowing(backStack, backStack.last() as MapKey, "map-$step", fragment = null, idea = null)
        }

        // The first three maps went: the way back starts at the fourth.
        assertEquals((3..LINKS_BACK + 2).map { CameFrom("map-$it") }, (backStack.last() as MapKey).cameFrom)
    }

    @Test
    fun `a map that isn't open anymore follows no link, and Back from a map no link led to closes it`() {
        val backStack = listOf(HomeKey, MapKey("notes"))
        assertEquals(backStack, linkFollowing(backStack, MapKey("welcome"), "trip", fragment = null, idea = null))
        assertEquals(listOf(HomeKey), linkReturning(backStack, MapKey("notes")))
    }

    @Test
    fun `the back stack becomes the one a link makes, keeping Home`() {
        val backStack = mutableListOf<NavKey>(HomeKey, MapKey("welcome"))
        backStack.becomes(linkFollowing(backStack, MapKey("welcome"), "trip", fragment = null, idea = null))
        assertEquals(listOf(HomeKey, MapKey("trip", cameFrom = listOf(CameFrom("welcome")))), backStack)
    }

    @Test
    fun `Back passes maps left out, as private maps hidden while locked`() {
        val budget = MapKey("budget", cameFrom = listOf(CameFrom("welcome", "a"), CameFrom("journal", "b")))

        assertEquals(listOf(HomeKey, MapKey("welcome", idea = "a", back = true)), linkReturning(listOf(HomeKey, budget), budget) { it == "journal" })
        assertEquals(listOf(HomeKey), linkReturning(listOf(HomeKey, budget), budget) { true })
    }

    @Test
    fun `a link to the whole map opens it at its center, and Back to an idea opens there`() {
        val trip = linkFollowing(listOf(HomeKey, MapKey("welcome")), MapKey("welcome"), "trip", fragment = null, idea = "a").last() as MapKey
        assertEquals(true, trip.opensAtCenter)

        val back = linkReturning(listOf(HomeKey, trip), trip).last() as MapKey
        assertEquals(false, back.opensAtCenter)
        assertEquals(true, back.back)
        // Opened from its card, a map is where it was left.
        assertEquals(false, MapKey("welcome").opensAtCenter)
    }

    @Test
    fun `the map a link led to, opened again as it shows, keeps its screen and drops the way back`() {
        val trip = MapKey("trip", idea = "x3f9k2", cameFrom = listOf(CameFrom("welcome", "a")))
        val opening = mapOpening(listOf(HomeKey, trip), "trip", present = false, study = false)

        assertEquals(listOf(HomeKey, MapKey("trip")), opening.backStack)
        assertEquals(trip.screen, (opening.backStack.last() as MapKey).screen)
    }

    @Test
    fun `a map's own link followed back from Linked from opens it at that idea, and Back returns to the idea that was in focus`() {
        val at = IdeaPlace(listOf(1, 0), "Flights")
        val notes = linkFollowing(listOf(HomeKey, MapKey("trip")), MapKey("trip"), "notes", fragment = null, idea = "budget", at = at).last() as MapKey

        assertEquals(MapKey("notes", cameFrom = listOf(CameFrom("trip", "budget")), at = at), notes)
        // At its idea, not at its center, though no fragment names it.
        assertEquals(false, notes.opensAtCenter)
        assertEquals(MapKey("notes"), notes.screen)
        assertEquals(MapKey("trip", idea = "budget", back = true), linkReturning(listOf(HomeKey, notes), notes).last())
    }

    @Test
    fun `Back that passes hidden maps never comes back to the map it's on, which closes instead`() {
        // Trip, then a private journal, then Trip again, with the journal hidden as it locked.
        val trip = MapKey("trip", idea = "a", cameFrom = listOf(CameFrom("trip", "i1"), CameFrom("journal", "b")))

        assertEquals(listOf(HomeKey), linkReturning(listOf(HomeKey, trip), trip) { it == "journal" })

        val further = trip.copy(cameFrom = listOf(CameFrom("welcome", "w")) + trip.cameFrom)
        assertEquals(MapKey("welcome", idea = "w", back = true), linkReturning(listOf(HomeKey, further), further) { it == "journal" }.last())
    }

    @Test
    fun `the way back is kept with the screen's state, as Android keeps the back stack`() {
        val key = MapKey("trip", idea = "x3f9k2", cameFrom = listOf(CameFrom("welcome", "welcome-to-orbit"), CameFrom("notes")), at = IdeaPlace(listOf(0), "Flights"))
        val json = Json.encodeToString(MapKey.serializer(), key)

        assertEquals(key, Json.decodeFromString(MapKey.serializer(), json))
        // A key kept by a version before links, with neither, still reads.
        assertEquals(MapKey("trip", present = true), Json.decodeFromString(MapKey.serializer(), """{"id":"trip","present":true}"""))
    }
}
