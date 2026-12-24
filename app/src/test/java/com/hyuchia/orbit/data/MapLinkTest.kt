package com.hyuchia.orbit.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Links to maps: reading and making their addresses, and a map's link id in its text. */
class MapLinkTest {
    @Test
    fun `a link to a map is read with its idea, and anything else isn't one`() {
        assertEquals(MapLink("k7q2m9x4fd"), MapLink.parse("orbit:k7q2m9x4fd"))
        assertEquals(MapLink("k7q2m9x4fd", "x3f9k2"), MapLink.parse("orbit:k7q2m9x4fd#x3f9k2"))
        assertEquals(MapLink("k7q2m9x4fd", "día-de-muertos"), MapLink.parse("orbit:k7q2m9x4fd#d%C3%ADa-de-muertos"))
        // A plus is a plus, not a space, and a malformed escape is read as written.
        assertEquals(MapLink("k7q2m9x4fd", "c++"), MapLink.parse("orbit:k7q2m9x4fd#c++"))
        assertEquals(MapLink("k7q2m9x4fd", "100%"), MapLink.parse("orbit:k7q2m9x4fd#100%"))
        assertEquals(MapLink("k7q2m9x4fd"), MapLink.parse("orbit:k7q2m9x4fd#"))
        assertEquals("orbit:k7q2m9x4fd#x3f9k2", MapLink("k7q2m9x4fd", "x3f9k2").url)
        assertNull(MapLink.parse("https://example.com"))
        assertNull(MapLink.parse("orbit:"))
        assertNull(MapLink.parse("orbit:two words"))
        assertNull(MapLink.parse("orbit:0123456789"))
        // Written as Orbit never writes it, a link is no link a map counts among its own, nor one that's followed.
        assertNull(MapLink.parse("ORBIT:k7q2m9x4fd"))
        assertNull(MapLink.parse(null))
    }

    @Test
    fun `any orbit address is a link to a map, so none goes to other apps`() {
        assertTrue(MapLink.isMapLink("orbit:k7q2m9x4fd"))
        assertTrue(MapLink.isMapLink("ORBIT:anything at all"))
        assertTrue(MapLink.isMapLink(" orbit:x"))
        assertFalse(MapLink.isMapLink("https://orbit.example"))
        assertFalse(MapLink.isMapLink("#flights"))
        assertFalse(MapLink.isMapLink(null))
    }

    @Test
    fun `ids and anchors are random, start with a letter, and YAML reads them as text`() {
        val random = Random(7)
        val ids = List(2_000) { MapLink.newOrbitId(random) }

        assertTrue(ids.all { Regex("[a-z][a-z0-9]{9}").matches(it) && MapLink.isOrbitId(it) })
        assertEquals(ids.size, ids.toSet().size)

        val taken = setOf("a00000")
        val anchors = List(2_000) { MapLink.newAnchor(taken, random) }
        assertTrue(anchors.all { Regex("[a-z][a-z0-9]{5}").matches(it) && it !in taken })
        assertNotEquals(MapLink.newOrbitId(), MapLink.newOrbitId())
    }

    @Test
    fun `an id as written is one only when Orbit reads it as text`() {
        assertEquals("k7q2m9x4fd", MapLink.readId("k7q2m9x4fd"))
        assertEquals("0123456789", MapLink.readId("\"0123456789\""))
        assertEquals("0123456789", MapLink.readId("'0123456789'"))
        assertNull(MapLink.readId("0123456789"))
        assertNull(MapLink.readId("1e12345678"))
        assertNull(MapLink.readId("-12"))
        assertNull(MapLink.readId("true"))
        assertNull(MapLink.readId("null"))
        assertNull(MapLink.readId("two words"))
        assertNull(MapLink.readId("x".repeat(65)))
        assertEquals("x".repeat(64), MapLink.readId("x".repeat(64)))
    }

    @Test
    fun `a link copied from an idea escapes what would end its text`() {
        assertEquals("""[Flights \[cheap\] a\\b](orbit:k7q2m9x4fd#x3f9k2)""", MapLink.markdown("Flights  [cheap]\na\\b", MapLink("k7q2m9x4fd", "x3f9k2")))
    }

    @Test
    fun `a map's id is written on a line of its own, in its frontmatter or among a YAML map's keys`() {
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Map\n", MapOrbitId.write("# Map\n", "k7q2m9x4fd"))
        assertEquals("---\ntitle: Map\norbitId: k7q2m9x4fd\n---\n# Map\n", MapOrbitId.write("---\ntitle: Map\n---\n# Map\n", "k7q2m9x4fd"))
        assertEquals("---\norbitId: b000000000\n---\n", MapOrbitId.write("---\norbitId: a000000000 # mine\n---\n", "b000000000"))
        assertEquals("orbitId: k7q2m9x4fd\ntitle: Map\nnodes:\n  - text: Map\n", MapOrbitId.write("title: Map\nnodes:\n  - text: Map\n", "k7q2m9x4fd"))
        assertEquals("k7q2m9x4fd", MapOrbitId.read("title: Map\norbitId: k7q2m9x4fd # it's\nnodes:\n  - text: Map\n"))
        // In a markdown map's body, the same words are only text.
        assertNull(MapOrbitId.read("# Map\n\norbitId: k7q2m9x4fd\n"))
    }

    @Test
    fun `the frontmatter is found where Orbit finds it, and the text keeps its line endings and byte order mark`() {
        // A blank line first: Orbit still reads the frontmatter, so the id goes into it, never a second one above.
        assertEquals("\n---\ntags: [a]\norbitId: k7q2m9x4fd\n---\n\n# Trip\n", MapOrbitId.write("\n---\ntags: [a]\n---\n\n# Trip\n", "k7q2m9x4fd"))
        assertEquals("k7q2m9x4fd", MapOrbitId.read("\n---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n"))
        // A byte order mark stays the text's very first character.
        assertEquals("\uFEFF---\ntags: [a]\norbitId: k7q2m9x4fd\n---\n# Trip\n", MapOrbitId.write("\uFEFF---\ntags: [a]\n---\n# Trip\n", "k7q2m9x4fd"))
        assertEquals("\uFEFF---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n", MapOrbitId.write("\uFEFF# Trip\n", "k7q2m9x4fd"))
        assertEquals("k7q2m9x4fd", MapOrbitId.read("\uFEFF---\norbitId: k7q2m9x4fd\n---\n# Trip\n"))
        // Windows line endings stay, on every line.
        assertEquals("---\r\ntags: [a]\r\norbitId: k7q2m9x4fd\r\n---\r\n# Trip\r\n", MapOrbitId.write("---\r\ntags: [a]\r\n---\r\n# Trip\r\n", "k7q2m9x4fd"))
        assertEquals("---\r\norbitId: k7q2m9x4fd\r\n---\r\n\r\n# Trip\r\n", MapOrbitId.write("# Trip\r\n", "k7q2m9x4fd"))
        assertEquals("k7q2m9x4fd", MapOrbitId.read("---\r\norbitId: k7q2m9x4fd\r\n---\r\n# Trip\r\n"))
        // A YAML map after a byte order mark is still one, its keys at its top.
        assertEquals("\uFEFF---\norbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n", MapOrbitId.write("\uFEFF---\ntitle: Trip\nnodes:\n  - text: Trip\n", "k7q2m9x4fd"))
        assertEquals("\uFEFForbitId: k7q2m9x4fd\nnodes:\n  - text: Trip\n", MapOrbitId.write("\uFEFFnodes:\n  - text: Trip\n", "k7q2m9x4fd"))
        // A YAML map that starts with a document's `---` keeps it first.
        assertEquals("---\norbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n", MapOrbitId.write("---\ntitle: Trip\nnodes:\n  - text: Trip\n", "k7q2m9x4fd"))
        // Said twice, the id is the last, as Orbit reads it; a copy loses both.
        assertEquals("b000000000", MapOrbitId.read("---\norbitId: a000000000\norbitId: b000000000\n---\n# Trip\n"))
        assertEquals("# Trip\n", MapOrbitId.remove("---\norbitId: a000000000\norbitId: b000000000\n---\n\n# Trip\n"))
        assertEquals("\uFEFF# Trip\n", MapOrbitId.remove("\uFEFF---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n"))
    }

    @Test
    fun `a copy loses the id, and an empty frontmatter with it`() {
        assertEquals("# Map\n", MapOrbitId.remove("---\norbitId: k7q2m9x4fd\n---\n\n# Map\n"))
        assertEquals("---\ntitle: Map\n---\n# Map\n", MapOrbitId.remove("---\ntitle: Map\norbitId: k7q2m9x4fd\n---\n# Map\n"))
        assertEquals("title: Map\nnodes:\n  - text: Map\n", MapOrbitId.remove("title: Map\norbitId: k7q2m9x4fd\nnodes:\n  - text: Map\n"))
        assertEquals("# Map\n", MapOrbitId.remove("# Map\n"))
    }
}
