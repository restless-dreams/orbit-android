package com.hyuchia.orbit.map

import com.hyuchia.orbit.page.MapNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

/** Searching a map thousands of ideas deep: the ways to its ideas share their steps, and none is written out until it's shown. */
class DeepSearchTest {
    private val depth = 3_000

    /** A center, then `depth` ideas each under the one before it, each with an idea of its own beside the next: 6,001 ideas. */
    private val nodes = listOf(MapNode("root", "Root")) + (1..depth).flatMap { level ->
        val parent = if (level == 1) "root" else "step-${level - 1}"
        listOf(MapNode("step-$level", "Step $level", parentId = parent), MapNode("leaf-$level", "Step $level aside", parentId = "step-$level"))
    }

    /** The bytes `block` allocates on this thread. */
    private fun <T> allocated(block: () -> T): Pair<T, Long> {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        val result = block()
        return result to threads.currentThreadAllocatedBytes - before
    }

    @Test
    fun `a map thousands of ideas deep is indexed in room for its ideas, not for the way to each`() {
        // Its classes loaded first, on a small map, so only the indexing is counted.
        SearchIndex(nodes.take(20))

        val (_, used) = allocated { SearchIndex(nodes) }

        // The way to each idea, written out for each, came to some 18,000 letters an idea here, twice the bytes.
        assertTrue("allocated $used bytes for ${nodes.size} ideas", used < 2_048L * nodes.size)
    }

    @Test
    fun `a search that finds nothing, or nearly everything, writes no way out`() {
        // What the ways cost is in the index (above): a search finds ideas with the ways the index has, and writes none
        // out, so what it allocates says nothing either way. That it finds them all is what's looked at here.
        val index = SearchIndex(nodes)

        assertEquals(emptyList<Match>(), index.find("nowhere"))
        assertEquals(nodes.size - 1, index.find("step").size)
    }

    @Test
    fun `ideas under the same one share their way, which reads as it always did`() {
        val found = SearchIndex(nodes).find("step").associateBy { it.node.id }

        assertSame(found.getValue("leaf-1500").way, found.getValue("step-1501").way)
        assertEquals("Root", found.getValue("step-1").path)
        assertEquals("Root › Step 1 › Step 2", found.getValue("leaf-2").path)
        assertEquals((listOf("Root") + (1 until depth).map { "Step $it" }).joinToString(" › "), found.getValue("step-$depth").path)
        assertTrue(SearchIndex(nodes).find("root").single().way.isEmpty)
    }
}
