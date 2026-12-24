package com.hyuchia.orbit.map

import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.WriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A talk's ideas as the map takes them in ([SpokenIdeas]), with a page that
 * answers when the test says, and an undo stack of the test's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpokenIdeasTest {
    /** The map's text, as each change leaves it. */
    private var map = "# Trip"

    /** What undo would bring back, newest last. */
    private val undoStack = ArrayDeque<String>()

    /** The changes asked of the page, by their ideas, each waiting for its answer: how many joined, or null when it couldn't. */
    private val asked = mutableListOf<Pair<List<String>, CompletableDeferred<Int?>>>()

    private val said = mutableListOf<MapEvent>()

    /** How many saves the screen took. */
    private var saves = 0

    private var undone = 0
    private var locked = false

    private val TestScope.spoken: SpokenIdeas
        get() = SpokenIdeas(
            scope = backgroundScope,
            join = { _, ideas -> CompletableDeferred<Int?>().also { asked += ideas to it }.await() },
            lastChange = { undoStack.lastOrNull() },
            undo = { undone += 1 },
            say = { said += it },
            locked = { locked },
        )

    /**
     * The page makes the oldest change asked of it, saving the map as the
     * map's screen does, then answers how many ideas joined. A save that's
     * not `taken`, made on the map as it was before a change from
     * elsewhere, goes into the history instead, as the screen sets it aside;
     * one taken is written as `written` says.
     */
    private fun TestScope.answer(spoken: SpokenIdeas, count: Int = asked.first().first.size, taken: Boolean = true, written: WriteResult = WriteResult.Written) {
        val (ideas, answer) = asked.removeAt(0)

        if (taken) {
            saves += 1

            spoken.taken("add") { undoStack.addLast(map) }?.apply {
                saving(0, saves)
                heard(0, saves, written)
            }

            map += ideas.joinToString("") { "\n- $it" }.takeIf { count > 0 && written == WriteResult.Written }.orEmpty()
        }

        answer.complete(count)
        runCurrent()
    }

    /** The page couldn't make the oldest change asked of it, as when it stopped. */
    private fun TestScope.fail() {
        asked.removeAt(0).second.complete(null)
        runCurrent()
    }

    private val offered: List<MapEvent.Snackbar> get() = said.filterIsInstance<MapEvent.Snackbar>()

    @Test
    fun `a talk's changes are made one at a time, and go back with one undo`() = runTest {
        val spoken = spoken
        spoken.start()
        assertTrue(spoken.add("tokyo", listOf("Ramen")))
        assertTrue(spoken.add("tokyo", listOf("Sushi", "Tempura")))
        runCurrent()

        // The second waits for the first to be made: each save is known for the change it is.
        assertEquals(1, asked.size)
        answer(spoken)
        assertEquals(listOf("Sushi", "Tempura"), asked.single().first)
        answer(spoken)

        assertEquals(listOf("# Trip"), undoStack.toList())
        // An edit of the person's own, after: kept for undo on its own.
        spoken.taken("update") { undoStack.addLast(map) }
        assertEquals(listOf("# Trip", "# Trip\n- Ramen\n- Sushi\n- Tempura"), undoStack.toList())
    }

    @Test
    fun `its Undo comes once the talk is over and its last ideas are saved`() = runTest {
        val spoken = spoken
        spoken.start()
        spoken.add("tokyo", listOf("Ramen"))
        runCurrent()
        spoken.over()
        assertTrue(offered.isEmpty())

        answer(spoken)
        assertEquals(ShownText.Plural(R.plurals.map_added_ideas, 1), offered.single().message)

        // The talk is still the last change: Undo takes it back.
        offered.single().onUndo!!.invoke()
        assertEquals(1, undone)
    }

    @Test
    fun `its Undo takes back the talk alone, never a change made after it`() = runTest {
        val spoken = spoken
        spoken.start()
        spoken.add("tokyo", listOf("Ramen"))
        runCurrent()
        answer(spoken)
        spoken.over()

        undoStack.addLast(map)
        offered.single().onUndo!!.invoke()
        assertEquals(0, undone)
    }

    @Test
    fun `nothing said after the talk is over is taken, however late it comes`() = runTest {
        val spoken = spoken
        assertFalse(spoken.add("tokyo", listOf("Before any talk")))
        spoken.start()
        spoken.over()
        assertFalse(spoken.add("tokyo", listOf("Too late")))
        runCurrent()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a talk whose ideas didn't join, or that ended behind the lock, offers nothing to undo`() = runTest {
        val spoken = spoken
        spoken.start()
        spoken.add("tokyo", listOf("Ramen"))
        runCurrent()
        spoken.over()
        answer(spoken, count = 0)
        assertTrue(offered.isEmpty())

        spoken.start()
        spoken.add("tokyo", listOf("Sushi"))
        runCurrent()
        locked = true
        spoken.over()
        answer(spoken)
        assertTrue(offered.isEmpty())

        // Unlocked later, with the recorder opening, which ends talks: that talk is long over, and isn't offered then.
        locked = false
        spoken.over()
        assertTrue(offered.isEmpty())
    }

    @Test
    fun `a change saved on the map as it was before a change from elsewhere joins nothing, and its talk offers nothing to undo`() = runTest {
        val spoken = spoken
        val joined = mutableListOf<Int>()
        // The change from elsewhere, which undo would take back.
        undoStack.addLast("# Trip before the change from elsewhere")
        spoken.start()
        spoken.add("tokyo", listOf("Ramen")) { joined += it }
        runCurrent()
        spoken.over()
        answer(spoken, taken = false)

        assertEquals(listOf(0), joined)
        assertTrue(offered.isEmpty())
        assertEquals(0, undone)
    }

    @Test
    fun `a change the page couldn't make is said, beside the ideas that did join`() = runTest {
        val spoken = spoken
        val joined = mutableListOf<Int>()
        spoken.start()
        spoken.add("tokyo", listOf("Ramen")) { joined += it }
        spoken.add("tokyo", listOf("Sushi", "Tempura")) { joined += it }
        runCurrent()
        answer(spoken)
        fail()
        spoken.over()

        assertEquals(listOf(1, 0), joined)
        val message = offered.single()
        assertEquals(ShownText.Plural(R.plurals.map_added_ideas_rest_not, 1), message.message)
        message.onUndo!!.invoke()
        assertEquals(1, undone)

        // A talk that joined nothing at all says it couldn't, with nothing to undo.
        said.clear()
        spoken.start()
        spoken.add("tokyo", listOf("Udon"))
        runCurrent()
        fail()
        spoken.over()

        assertEquals(ShownText.Resource(R.string.map_spoken_ideas_not_added), offered.single().message)
        assertFalse(offered.single().undo)
    }

    @Test
    fun `its Undo is offered only while the talk is still the last change, never for a change from elsewhere after it`() = runTest {
        val spoken = spoken
        spoken.start()
        spoken.add("tokyo", listOf("Ramen"))
        runCurrent()
        answer(spoken)
        // A change from elsewhere the screen kept for undo, before the talk is over.
        undoStack.addLast("# Trip from elsewhere")
        spoken.over()

        assertEquals(ShownText.Plural(R.plurals.map_added_ideas, 1), offered.single().message)
        assertFalse(offered.single().undo)
        offered.single().onUndo?.invoke()
        assertEquals(0, undone)
    }

    @Test
    fun `a change whose save was written as the file changed elsewhere, or went, joins nothing`() = runTest {
        for (written in listOf(WriteResult.Changed, WriteResult.Missing)) {
            said.clear()
            val spoken = spoken
            val joined = mutableListOf<Int>()
            spoken.start()
            spoken.add("tokyo", listOf("Ramen")) { joined += it }
            runCurrent()
            spoken.over()
            answer(spoken, written = written)

            assertEquals(listOf(0), joined)
            assertTrue(offered.isEmpty())
        }
    }

    @Test
    fun `a change counts once its save is written, not as the screen takes it`() = runTest {
        val spoken = spoken
        val joined = mutableListOf<Int>()
        spoken.start()
        spoken.add("tokyo", listOf("Ramen")) { joined += it }
        runCurrent()
        spoken.over()
        val (_, answer) = asked.removeAt(0)
        val write = spoken.taken("add") { undoStack.addLast(map) }!!
        write.saving(0, 1)
        answer.complete(1)
        runCurrent()
        assertTrue(joined.isEmpty())
        assertTrue(offered.isEmpty())

        // A later save holding it is written.
        write.heard(0, 2, WriteResult.Written)
        runCurrent()
        assertEquals(listOf(1), joined)
        assertEquals(ShownText.Plural(R.plurals.map_added_ideas, 1), offered.single().message)
    }
}
