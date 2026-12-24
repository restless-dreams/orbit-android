package com.hyuchia.orbit.map

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.data.AnchoredIdea
import com.hyuchia.orbit.data.IdeaPlace
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.LockedCover
import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.page.FoundFragment
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.ViewMode
import com.hyuchia.orbit.ui.mapLinksIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What the map's screen says of links between maps: where each goes, a
 * locked private map by its cover alone, and the maps and ideas the picker
 * offers; and the links a note holds.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en")
class MapLinkViewsTest {
    private val resources: Resources = ApplicationProvider.getApplicationContext<Context>().resources

    private val flights = LinkTarget.Found("trip", "🌮 Trip to Oaxaca", AnchoredIdea("x3f9k2", listOf(0), "Flights"), "x3f9k2")

    @Test
    fun `a link says the map it goes to and its idea`() {
        assertEquals("Goes to 🌮 Trip to Oaxaca › Flights", goesTo(flights, resources))
        assertEquals("Go to 🌮 Trip to Oaxaca › Flights", goTo(flights, resources))
        // The whole map, or an idea only the page finds (a #flights written by hand): the map's name alone.
        assertEquals("Go to 🌮 Trip to Oaxaca", goTo(LinkTarget.Found("trip", "🌮 Trip to Oaxaca"), resources))
        assertEquals("Go to 🌮 Trip to Oaxaca", goTo(LinkTarget.Found("trip", "🌮 Trip to Oaxaca", fragment = "flights"), resources))
    }

    @Test
    fun `a locked private map is only its cover, or a private map`() {
        assertEquals("Goes to 📓 Journal", goesTo(LinkTarget.Locked("journal", LockedCover("📓", "Journal")), resources))
        assertEquals("Go to 📓 Journal", goTo(LinkTarget.Locked("journal", LockedCover("📓", "Journal")), resources))
        assertEquals("Goes to a private map", goesTo(LinkTarget.Locked("journal", null), resources))
        assertEquals("Go to a private map", goTo(LinkTarget.Locked("journal", LockedCover()), resources))
    }

    @Test
    fun `a map in the trash or not on this device says so`() {
        assertEquals("Goes to 🌮 Trip to Oaxaca, in the trash", goesTo(LinkTarget.Trashed("trip", 5, "🌮 Trip to Oaxaca", null), resources))
        assertEquals("Go to 📓 Journal, in the trash", goTo(LinkTarget.Trashed("journal", 5, null, LockedCover("📓", "Journal")), resources))
        assertEquals("Goes to a private map, in the trash", goesTo(LinkTarget.Trashed("journal", 5, null, null), resources))
        assertEquals("Goes to a map that isn’t on this device", goesTo(LinkTarget.NotHere, resources))
        assertEquals("Go to a map that isn’t on this device", goTo(LinkTarget.NotALink, resources))
    }

    private fun map(id: String, title: String, modified: Long, tags: List<String> = emptyList(), text: String = "", private: Boolean = false) =
        MapSummary(id, MapOutline(title, branches = 0, ideas = 0, tags = tags), modified, MapMetadata(isPrivate = private), text, "")

    @Test
    fun `the picker lists every other map, newest first, but locked private ones`() {
        val maps = listOf(
            map("welcome", "Welcome", 1),
            map("trip", "🌮 Trip to Oaxaca", 3, tags = listOf("Travel")),
            map("journal", "Journal", 4, private = true),
            map("budget", "Budget", 2, text = "Flights\nHotels"),
        )
        val locked = setOf("journal")

        assertEquals(listOf("trip", "budget"), linkableMaps(maps, "welcome", { it.id in locked }).map { it.id })
        assertEquals(listOf("journal", "trip", "budget"), linkableMaps(maps, "welcome", { false }).map { it.id })
        // Found by their names, tags and words, whatever the accents and capitals.
        assertEquals(listOf("trip"), linkableMaps(maps, "welcome", { false }, "oaxaca").map { it.id })
        assertEquals(listOf("trip"), linkableMaps(maps, "welcome", { false }, "travel").map { it.id })
        assertEquals(listOf("budget"), linkableMaps(maps, "welcome", { false }, "hotels").map { it.id })
        assertEquals(emptyList<String>(), linkableMaps(maps, "welcome", { it.id in locked }, "journal").map { it.id })
    }

    @Test
    fun `the picker offers a map's ideas but its center, which is the whole map`() {
        val ideas = listOf(IdeaPlace("Trip", emptyList()), IdeaPlace("Flights", listOf(0)), IdeaPlace("Window seat", listOf(0, 0)), IdeaPlace("Hotels", listOf(1)))

        assertEquals(listOf("Flights", "Window seat", "Hotels"), linkableIdeas(ideas).map { it.name })
        assertEquals(listOf("Window seat"), linkableIdeas(ideas, "window").map { it.name })
    }

    @Test
    fun `a note's links to other maps are found once each, and other links aren't`() {
        val note = """
            |See [the budget](orbit:b0b0b0b0b0) and [flights](orbit:k7q2m9x4fd#x3f9k2 "Flights").
            |Also <orbit:k7q2m9x4fd>, [a site](https://example.com) and [an idea](#plans).
            |Again: [the budget](orbit:b0b0b0b0b0).
            |""".trimMargin()

        assertEquals(listOf("orbit:b0b0b0b0b0", "orbit:k7q2m9x4fd#x3f9k2", "orbit:k7q2m9x4fd"), mapLinksIn(note))
    }

    @Test
    fun `a note's link is named by its words, or its address`() {
        val note = "See [the **budget**](orbit:b0b0b0b0b0), and [](orbit:k7q2m9x4fd)."

        assertEquals("the budget", linkWords(note, "orbit:b0b0b0b0b0"))
        assertEquals("orbit:k7q2m9x4fd", linkWords(note, "orbit:k7q2m9x4fd"))
        assertEquals("orbit:n0n0n0n0n0", linkWords(null, "orbit:n0n0n0n0n0"))
    }

    @Test
    fun `Back from the idea a link landed on goes back, and flies up from anywhere else`() {
        val trip = MapState("Trip", listOf(MapNode("trip", "Trip", childCount = 1), MapNode("flights", "Flights", parentId = "trip")), path = listOf("trip", "flights"))
        val atFlights = MapUi(map = trip)

        assertEquals(false, backFliesUp(atFlights, landed = "flights"))
        assertEquals(true, backFliesUp(atFlights, landed = null))
        assertEquals(true, backFliesUp(atFlights, landed = "trip"))
        // The whole map's view goes back to focus first, wherever the link landed.
        assertEquals(true, backFliesUp(MapUi(map = trip.copy(mode = ViewMode.OVERVIEW)), landed = "flights"))
        assertEquals(false, backFliesUp(MapUi(map = trip.copy(path = listOf("trip"))), landed = "trip"))
    }

    @Test
    fun `a map a link led to lands on the idea its page found, else its center`() {
        val ui = MapUi(map = MapState("Trip", listOf(MapNode("trip", "Trip", childCount = 1), MapNode("flights", "Flights", parentId = "trip"))))

        assertNull(landing(MapUi(), "x3f9k2"))
        assertEquals("trip", landing(ui, null))
        assertEquals("trip", landing(ui, "x3f9k2"))
        assertEquals("flights", landing(ui.copy(fragment = FoundFragment("x3f9k2", "flights")), "x3f9k2"))
        assertEquals("trip", landing(ui.copy(fragment = FoundFragment("gone", null)), "gone"))
    }
}
