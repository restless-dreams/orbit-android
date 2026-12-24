package com.hyuchia.orbit.reminders

import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.page.MapNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The idea a reminder opens its map at, found among the ideas Orbit read, as the light reading named it. */
class IdeaToShowTest {
    private val nodes = listOf(
        MapNode("trip", "Trip"),
        MapNode("flights", "Book the flights", parentId = "trip", depth = 1, index = 0, icon = "✈️", due = "2026-11-18 18:30"),
        MapNode("packing", "Packing", parentId = "trip", depth = 1, index = 1, childCount = 2),
        MapNode("bags", "Bags", parentId = "packing", depth = 2, index = 0, due = "2026-11-19"),
        MapNode("bags-2", "Bags", parentId = "packing", depth = 2, index = 1, due = "2026-11-20"),
    )

    @Test
    fun `by its date and its name, as written with its icon or marks the light reading keeps`() {
        assertEquals("flights", ideaAmong(nodes, IdeaToShow("map", "✈️ Book the flights", "2026-11-18 18:30", listOf(9)))?.id)
        assertEquals("flights", ideaAmong(nodes, IdeaToShow("map", "Book *the* flights", "2026-11-18 18:30", emptyList()))?.id)
        // Two ideas of the same name: the one with the date.
        assertEquals("bags-2", ideaAmong(nodes, IdeaToShow("map", "Bags", "2026-11-20", emptyList()))?.id)
    }

    @Test
    fun `renamed since, by its place with its date, or by its date alone`() {
        assertEquals("bags", ideaAmong(nodes, IdeaToShow("map", "Suitcases", "2026-11-19", listOf(1, 0)))?.id)
        assertEquals("bags", ideaAmong(nodes, IdeaToShow("map", "Suitcases", "2026-11-19", listOf(4)))?.id)
    }

    @Test
    fun `of several with its name and date, the one at its place, else the one as many along as the reminder's`() {
        val twice = nodes + listOf(
            MapNode("errands", "Errands", parentId = "trip", depth = 1, index = 2, childCount = 1),
            MapNode("bags-3", "Bags", parentId = "errands", depth = 2, index = 0, due = "2026-11-19"),
        )

        assertEquals("bags-3", ideaAmong(twice, IdeaToShow("map", "Bags", "2026-11-19", listOf(2, 0), occurrence = 1))?.id)
        assertEquals("bags", ideaAmong(twice, IdeaToShow("map", "Bags", "2026-11-19", listOf(1, 0), occurrence = 0))?.id)
        // Moved since: the second of them still.
        assertEquals("bags-3", ideaAmong(twice, IdeaToShow("map", "Bags", "2026-11-19", listOf(7, 7), occurrence = 1))?.id)
        assertEquals("bags", ideaAmong(twice, IdeaToShow("map", "Bags", "2026-11-19", listOf(7, 7), occurrence = 4))?.id)
    }

    @Test
    fun `of two with its name and date, the one its anchor names, and the other, wherever they're moved to`() {
        val root = MapNode("trip", "Trip")
        val blue = MapNode("blue", "Bags", parentId = "trip", depth = 1, index = 0, due = "2026-11-19", note = "The blue bag")
        // The red one was given an anchor as its date was set, another idea having its name.
        val red = MapNode("red", "Bags", parentId = "trip", depth = 1, index = 1, due = "2026-11-19", note = "The red bag", attrs = anchor("k3j2m1"))
        val blueReminder = IdeaToShow("trip", "Bags", "2026-11-19", path = listOf(0), occurrence = 0)
        val redReminder = IdeaToShow("trip", "Bags", "2026-11-19", path = listOf(1), anchor = "k3j2m1")
        assertEquals("blue", ideaAmong(listOf(root, blue, red), blueReminder)?.id)
        assertEquals("red", ideaAmong(listOf(root, blue, red), redReminder)?.id)

        // Swapped: each reminder's place is the other's now, and each still opens its own.
        val swapped = listOf(root, red.copy(index = 0), blue.copy(index = 1))

        assertEquals("blue", ideaAmong(swapped, blueReminder)?.id)
        assertEquals("red", ideaAmong(swapped, redReminder)?.id)
    }

    @Test
    fun `an idea is given an anchor as its date is set only when another idea has its name, and never one the map has`() {
        val taken = nodes + MapNode("linked", "Linked", parentId = "trip", depth = 1, index = 2, attrs = anchor("a00000"))
        assertNull(anchorForDate(taken, taken.single { it.id == "flights" }))

        val given = anchorForDate(taken, taken.single { it.id == "bags" })
        assertTrue(given.orEmpty(), MapLink.isOrbitId(given) && given != "a00000")
        // One that has an anchor keeps it.
        assertNull(anchorForDate(taken + MapNode("bags-3", "Bags", attrs = anchor("b11111")), MapNode("bags-3", "Bags", attrs = anchor("b11111"))))
    }

    private fun anchor(anchor: String) = JsonObject(mapOf(ANCHOR_KEY to JsonPrimitive(anchor)))

    @Test
    fun `none when no idea has its date anymore`() {
        assertNull(ideaAmong(nodes, IdeaToShow("map", "Book the flights", "2026-12-01", listOf(0))))
        assertNull(ideaAmong(emptyList(), IdeaToShow("map", "Book the flights", "2026-11-18 18:30", listOf(0))))
    }
}
