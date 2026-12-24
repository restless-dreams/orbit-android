package com.hyuchia.orbit.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Why a map tool's call failed, as its step says it, read from what Orbit
 * told the AI: each of Orbit's sentences as it writes them (its map tools'
 * errors, the page's refusal), the first four as Claude met them in a real
 * conversation.
 */
class ToolFailuresTest {
    @Test
    fun `an idea the call names that isn't there, or that more than one idea could be`() {
        assertEquals(StepFailure.NoSuchIdea, failureIn("No node has the id \"welcome-to-orbit\". read_map and find_nodes give every node's id. Nothing changed."))
        assertEquals(StepFailure.NoSuchIdea, failureIn("No node has the id \"plans\". Did you mean \"Plans and goals\" #plans-and-goals? read_map and find_nodes give every node's id. Nothing changed."))
        assertEquals(StepFailure.NoSuchIdea, failureIn("parent_id names #tamales, but \"Tamales\" was removed. Nothing changed."))
        assertEquals(StepFailure.NoSuchIdea, failureIn("\"Kiwis\" isn't a child of \"Fruit\" #fruit. Its children: \"Apples\" #apples, \"Pears\" #pears. Nothing changed."))
        assertEquals(StepFailure.NoSuchIdea, failureIn("link #tamale points at no node. Did you mean #tamales? Node links are # and a node's id. Nothing changed."))
        assertEquals(StepFailure.UnclearIdea, failureIn("2 nodes are called \"Food\": \"Food\" #food under \"Trip\", \"Food\" #food-2 under \"Budget\". Give node_id one of their ids. Nothing changed."))
        assertEquals(StepFailure.UnclearIdea, failureIn("#stays has named two nodes this session: \"Stays\" #stays has it now, and \"Hotels\" #hotels had it before. Give node_id the id the node you mean has now, or its title. Nothing changed."))
    }

    @Test
    fun `what the call left out, gave in a shape Orbit doesn't take, or wrote as ideas Orbit can't read`() {
        assertEquals(StepFailure.LeftOut, failureIn("move_node needs where to move the node: parent_id, index, or both. Nothing changed."))
        assertEquals(StepFailure.LeftOut, failureIn("add_nodes needs parent_id: the node to add them under, by its id. Nothing changed."))
        assertEquals(StepFailure.LeftOut, failureIn("update_node needs something to change: text, note, status, priority, due, tags, icon, color, link, image, video, audio, embed and collapsed, or clear to remove attributes. Nothing changed."))
        assertEquals(StepFailure.LeftOut, failureIn("find_nodes needs something to look for: query, status, tag, or more than one."))
        assertEquals(StepFailure.LeftOut, failureIn("order needs all 3 children of \"Trip\" #trip, and leaves out \"Food\" #food. Nothing changed."))

        assertEquals(
            StepFailure.OutlineUnreadable,
            failureIn(
                "outline doesn't read cleanly. Fix this, and send it again:\n" +
                    "- Line 2: This comment is hidden, so it sets nothing: to set \"note\", write <!-- orbit note: placeholder -->.\n" +
                    "Lines count from the outline's first line. Nothing changed.",
            ),
        )

        assertEquals(StepFailure.OutlineUnreadable, failureIn("outline has no nodes: write them as a markdown list, like \"- Social media\\n- Newsletter\". Nothing changed."))
        assertEquals(StepFailure.OutlineUnreadable, failureIn("Line 3 of outline has an item without a title. Nothing changed."))

        assertEquals(StepFailure.NotTaken, failureIn("update_node has no field \"titel\". Did you mean \"title\"? It takes node_id, text and note. Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("add_nodes's input isn't valid JSON (Unexpected end). Send an object, like {\"parent_id\": \"…\"}. Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("priority takes a number, like 1, not \"high\". Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("icon takes an emoji, such as 🚀, not \"rocket\". Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("\"2026-02-30\" isn't a date: give one such as 2026-11-20, or a date and a time such as 2026-11-20 09:30. Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("\"blurple\" isn't a CSS color. Use a color name, such as tomato, or a code, such as #E8A33D. Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("order lists \"Food\" #food twice: list each child once. Nothing changed."))
        assertEquals(StepFailure.NotTaken, failureIn("text can't be empty: every node has a title. To take the node out of the map, use remove_node. Nothing changed."))
    }

    @Test
    fun `a shape the map can't take, a map that can't change now, and what Orbit couldn't do`() {
        assertEquals(StepFailure.CantArrange, failureIn("\"Trip\" #trip is the root: it can't move, as every other node is under it. Nothing changed."))
        assertEquals(StepFailure.CantArrange, failureIn("\"Trip\" #trip is the root, and the map is all under it: it can't be removed. Nothing changed."))
        assertEquals(StepFailure.CantArrange, failureIn("\"Food\" #food can't go under \"Tacos\" #tacos, which is inside it. Move \"Tacos\" #tacos out of it first. Nothing changed."))
        assertEquals(StepFailure.CantArrange, failureIn("\"Food\" #food has no children to reorder. Nothing changed."))

        assertEquals(StepFailure.MapLocked, failureIn("The map can't be changed right now: the person is presenting it. Nothing changed. You can still read it, and tell the person what you would change."))
        assertEquals(StepFailure.MapLocked, failureIn("add_nodes isn't available: this map can only be read."))
        assertEquals(StepFailure.MapNotChanged, failureIn("This map was written for a newer version of Orbit, and changing it here could lose what this version doesn't read. It can be read, but not changed."))

        assertEquals(StepFailure.CouldNotDo, failureIn("Nothing could be added under \"Trip\" #trip. Nothing changed."))
        assertEquals(StepFailure.CouldNotDo, failureIn("\"Trip\" #trip couldn't be removed. Nothing changed."))
        assertEquals(StepFailure.CouldNotDo, failureIn("Orbit couldn't carry out add_nodes: x is undefined Read the map again before you change it."))
    }

    @Test
    fun `a sentence that starts with an idea is read by what it says of it, whatever its title says`() {
        assertEquals(StepFailure.CantArrange, failureIn("\"Mom needs a ride\" #mom-needs-a-ride can't go under itself. Give parent_id another node. Nothing changed."))
        assertEquals(StepFailure.CouldNotDo, failureIn("\"Mom needs a ride\" #mom-needs-a-ride couldn't be moved. Nothing changed."))
        assertEquals(StepFailure.CouldNotDo, failureIn("\"Dad takes kids\" #dad-takes-kids couldn't be changed. Nothing changed."))
        assertEquals(StepFailure.CantArrange, failureIn("\"Pack: it has no field \"x\"\" #pack is the root: it can't move, as every other node is under it. Nothing changed."))
        assertEquals(StepFailure.CantArrange, failureIn("\"Kids\" #kids can't go under \"Mom needs a ride\" #mom-needs-a-ride, which is inside it. Move it out of it first. Nothing changed."))
    }

    @Test
    fun `a sentence Orbit doesn't write, or one an idea's title starts, is no reason at all`() {
        assertNull(failureIn(""))
        assertNull(failureIn("Something new a later Orbit says."))
        // The step's reason comes from the start of what Orbit says, never from a title further in.
        assertNull(failureIn("Added 1 node under \"No node has the id\" #x."))
    }
}
