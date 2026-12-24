package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** The light reading finds a map's link id, its ideas' anchors and the links to maps they hold, where Orbit does. */
class MapTextLinksTest {
    private val words = FileWords(Locale.US)

    private fun path(element: JsonObject): List<Int> = element.getValue("path").jsonArray.map { it.jsonPrimitive.int }

    @Test
    fun `the light reading finds ids, anchors and links where Orbit's own reading does`() {
        // The same cases web/map-links.test.ts checks Orbit's reading against: what Orbit reads in each is written there.
        val cases = Json.parseToJsonElement(requireNotNull(javaClass.classLoader?.getResource("map-links.json")).readText()).jsonArray

        for (case in cases.map { it.jsonObject }) {
            val why = case.getValue("why").jsonPrimitive.content
            val outline = MapText.outline(case.getValue("text").jsonPrimitive.content, words)
            val orbitId = case.getValue("orbitId").jsonPrimitive.takeIf { it.isString }?.content
            val anchors = case.getValue("anchors").jsonArray.map { it.jsonObject }.map { it.getValue("anchor").jsonPrimitive.content to path(it) }
            val links = case.getValue("links").jsonArray.map { it.jsonObject }.map { Triple(it.getValue("url").jsonPrimitive.content, path(it), it.getValue("inNote").jsonPrimitive.boolean) }

            assertEquals(why, orbitId, outline.orbitId)
            assertEquals(why, anchors, outline.anchors.map { it.anchor to it.path })
            assertEquals(why, links, outline.links.map { Triple(it.url, it.path, it.inNote) })
        }
    }

    @Test
    fun `an anchored idea is found with its name, and every idea's place is there to pick from`() {
        val text = "# 🌮 Trip\n\n## **Flights** <!-- orbit anchor: x3f9k2 -->\n\n- Hostel #budget\n"

        assertEquals(listOf(AnchoredIdea("x3f9k2", listOf(0), "Flights")), MapText.outline(text, words).anchors)
        assertEquals(
            listOf(IdeaPlace("🌮 Trip", emptyList()), IdeaPlace("Flights", listOf(0), "x3f9k2"), IdeaPlace("Hostel", listOf(0, 0))),
            MapText.places(text),
        )
    }

    @Test
    fun `a map that names no map is read as before, without looking for links`() {
        val outline = MapText.outline("# Map\n\n## A\n\nSee [the site](https://example.com).\n", words)

        assertNull(outline.orbitId)
        assertEquals(emptyList<IdeaLink>(), outline.links)
        assertEquals(1, outline.ideas)
    }

    @Test
    fun `fences of either kind and comments over several lines hold no ideas, as for Orbit`() {
        val text = "# Map\n\n## A\n\n~~~\n## Not an idea\n- nor this\n~~~\n\n<!--\n## Hidden\n-->\n\n## B\n"

        assertEquals(2, MapText.outline(text, words).ideas)
        assertEquals(listOf("Map", "A", "B"), MapText.ideas(text).map { it.name })
    }
}
