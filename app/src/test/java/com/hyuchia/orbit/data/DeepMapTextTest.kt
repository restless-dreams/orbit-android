package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.Locale

/** The light reading of a map thousands of ideas deep, as the home screen reads every map: no way to an idea copied unless it's asked for. */
class DeepMapTextTest {
    private val words = FileWords(Locale.US)

    /** A map `depth` ideas deep, each under the one before it, its center a heading: `name` gives each its line. */
    private fun deep(depth: Int, name: (Int) -> String = { "Idea $it" }): String = buildString {
        append("# Root\n")

        for (level in 1..depth) {
            repeat(level - 1) { append("  ") }
            append("- ").append(name(level)).append('\n')
        }
    }

    /** The bytes `block` allocates on this thread. */
    private fun allocated(block: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        block()
        return threads.currentThreadAllocatedBytes - before
    }

    @Test
    fun `the outline of a map thousands of ideas deep copies no way to its ideas`() {
        val depth = 3_000
        val text = deep(depth)
        // Its classes loaded and patterns made first, on a small map, so only the reading is counted.
        MapText.outline(deep(20), words)

        val used = allocated { assertEquals(depth, MapText.outline(text, words).ideas) }

        // Every idea's way from the center, each a copy of its parent's and one more, came to four bytes for each letter
        // of the text here, on top of the four or so that reading its lines takes.
        assertTrue("allocated $used bytes for ${text.length} letters", used < 6L * text.length)
    }

    @Test
    fun `the deepest idea with an anchor or a date still says where it is`() {
        val depth = 3_000
        val text = deep(depth) { level -> if (level == depth) "Last <!-- orbit anchor: x3f9k2, due: 2026-12-24 -->" else "Idea $level" }
        MapText.outline(deep(20), words)
        MapText.dates(deep(20))

        lateinit var outline: MapOutline
        lateinit var dates: List<DatedIdea>
        val used = allocated { outline = MapText.outline(text, words) }
        val dating = allocated { dates = MapText.dates(text) }

        assertEquals(List(depth) { 0 }, outline.anchors.single().path)
        assertEquals("x3f9k2", outline.anchors.single().anchor)
        assertEquals(List(depth) { 0 }, dates.single().path)
        assertTrue("allocated $used bytes for ${text.length} letters", used < 6L * text.length)
        assertTrue("allocated $dating bytes for ${text.length} letters", dating < 6L * text.length)
    }

    @Test
    fun `ideas beside each other and under each other are where they were`() {
        val text = """
            # Trip <!-- orbit anchor: trip -->
            ## Food <!-- orbit anchor: food -->
            - Market <!-- orbit anchor: market -->
              - Cheese <!-- orbit anchor: cheese, due: 2026-12-01 -->
            - Bakery <!-- orbit anchor: bakery -->
            ## Sights <!-- orbit anchor: sights -->
            - [Museum](orbit:map/museum) <!-- orbit anchor: museum -->
        """.trimIndent()

        val outline = MapText.outline(text, words)
        val expected = mapOf("trip" to emptyList(), "food" to listOf(0), "market" to listOf(0, 0), "cheese" to listOf(0, 0, 0), "bakery" to listOf(0, 1), "sights" to listOf(1), "museum" to listOf(1, 0))
        assertEquals(expected, outline.anchors.associate { it.anchor to it.path })
        assertEquals(expected, MapText.places(text).associate { it.anchor to it.path })
        assertEquals(listOf(listOf(0, 0, 0)), MapText.dates(text).map { it.path })
    }
}
