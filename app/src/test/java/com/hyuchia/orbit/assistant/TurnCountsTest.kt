package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a turn's footer counts: the ideas it changed, each once, and the tokens of a request stopped before its maker said. */
class TurnCountsTest {
    private fun turn(vararg steps: Step, changes: List<TurnChange> = emptyList()) = Turn(
        "t1",
        ChatMessage.User("Tidy it"),
        "",
        TurnPlace("trip", null, null),
        0,
        steps = steps.mapIndexed { index, step -> TurnStep("c$index", 0, step) },
        changes = changes,
    )

    @Test
    fun `an idea moved and given an icon is one idea changed`() {
        val moved = Step(StepKind.PlacedIdea, listOf("Visa", "Plans"), 0, "trip", listOf("visa"))
        val icon = Step(StepKind.ChangedIcon, listOf("Visa", "🛂"), mapId = "trip", nodeIds = listOf("visa"))

        assertEquals(1, turn(moved, icon).changedIdeas)
    }

    @Test
    fun `an idea added, then retitled, is one idea, as one moved, then retitled, is`() {
        val added = Step(StepKind.AddedIdeas, listOf("Plans"), 1, "trip", listOf("book-bus"))
        val retitled = Step(StepKind.ChangedIdea, listOf("Book bus and hotel", "Book bus"), mapId = "trip", nodeIds = listOf("book-bus-and-hotel"), renamed = mapOf("book-bus" to "book-bus-and-hotel"))
        val moved = Step(StepKind.MovedIdea, listOf("Visa", "Plans"), mapId = "trip", nodeIds = listOf("visa"))
        val visaRetitled = Step(StepKind.ChangedIdea, listOf("Visa and passport", "Visa"), mapId = "trip", nodeIds = listOf("visa-and-passport"), renamed = mapOf("visa" to "visa-and-passport"))

        assertEquals(1, turn(added, retitled).changedIdeas)
        assertEquals(1, turn(moved, visaRetitled).changedIdeas)
        assertEquals(2, turn(added, moved, retitled, visaRetitled).changedIdeas)
        // An idea that takes the id another had before its rename is another idea.
        assertEquals(2, turn(added, retitled, Step(StepKind.AddedIdeas, listOf("Plans"), 1, "trip", listOf("book-bus"))).changedIdeas)
        // A rename on another map follows only that map's ideas.
        assertEquals(2, turn(added, retitled.copy(mapId = "budget")).changedIdeas)
    }

    @Test
    fun `ideas added count each, the same id on two maps twice, and a removal as many as went`() {
        val added = Step(StepKind.AddedIdeas, listOf("Plans"), 3, "trip", listOf("a", "b", "c"))
        val renamed = Step(StepKind.ChangedIdea, listOf("B2", "B"), mapId = "trip", nodeIds = listOf("b"))
        val elsewhere = Step(StepKind.ChangedIdea, listOf("B"), mapId = "budget", nodeIds = listOf("b"))
        // The removal's step names the idea the removed ones were under, which counts no more for it.
        val removed = Step(StepKind.RemovedIdea, listOf("Hotels"), 4, "trip", listOf("plans"))
        val declined = Step(StepKind.AddedIdeas, count = 2, mapId = "trip", status = StepStatus.Declined)

        assertEquals(3 + 1 + 4, turn(added, renamed, elsewhere, removed, declined).changedIdeas)
    }

    @Test
    fun `ideas a turn added, then removed, leave nothing to count, as Claude's four added, one changed and three removed leave one`() {
        val added = Step(StepKind.AddedIdeas, listOf("Plans and goals"), 4, "trip", listOf("a", "b", "c", "d"))
        val changed = Step(StepKind.ChangedIdea, listOf("A"), mapId = "trip", nodeIds = listOf("a"))
        val removed = listOf("b", "c", "d").map { id -> Step(StepKind.RemovedIdea, listOf(id.uppercase()), 1, "trip", listOf("plans-and-goals"), removed = listOf(id)) }
        val turn = turn(added, changed, *removed.toTypedArray(), changes = listOf(TurnChange("trip", "v1", Revision("before"), Revision("after"))))

        assertEquals(1, turn.changedIdeas)
        assertFalse(turn.leftNothing)
    }

    @Test
    fun `an idea counts once whatever the turn did to it, and a removal counts the ideas that were there before it`() {
        val added = Step(StepKind.AddedIdeas, listOf("Plans"), 1, "trip", listOf("swim"))
        val marked = Step(StepKind.MarkedIdea, listOf("Swim", "done", ""), mapId = "trip", nodeIds = listOf("swim"))
        val visa = Step(StepKind.ChangedIdea, listOf("Visa"), mapId = "trip", nodeIds = listOf("visa"))
        val visaRemoved = Step(StepKind.RemovedIdea, listOf("Visa"), 1, "trip", listOf("plans"), removed = listOf("visa"))

        // Hotels was there before the turn, with one idea of its own; the turn added another under it, then removed it all.
        val underHotels = Step(StepKind.AddedIdeas, listOf("Hotels"), 1, "trip", listOf("casa-oaxaca"))
        val hotelsRemoved = Step(StepKind.RemovedIdea, listOf("Hotels"), 3, "trip", listOf("trip"), removed = listOf("hotels", "kyoto-inn", "casa-oaxaca"))

        // Added, then changed; changed, then removed: one idea each.
        assertEquals(1, turn(added, marked).changedIdeas)
        assertEquals(1, turn(visa, visaRemoved).changedIdeas)
        assertEquals(2, turn(added, marked, visa, visaRemoved).changedIdeas)
        assertEquals(2, turn(underHotels, hotelsRemoved).changedIdeas)

        // A removal followed across a rename: the idea it took is the one the turn added.
        val renamed = Step(StepKind.ChangedIdea, listOf("Swim at noon", "Swim"), mapId = "trip", nodeIds = listOf("swim-at-noon"), renamed = mapOf("swim" to "swim-at-noon"))
        assertEquals(0, turn(added, renamed, Step(StepKind.RemovedIdea, listOf("Swim at noon"), 1, "trip", listOf("plans"), removed = listOf("swim-at-noon"))).changedIdeas)

        // The same id on another map is another idea.
        assertEquals(2, turn(added, Step(StepKind.RemovedIdea, listOf("Swim"), 1, "budget", listOf("budget"), removed = listOf("swim"))).changedIdeas)
    }

    @Test
    fun `a turn that only added ideas, then removed them, left nothing, unless it changed maps another way`() {
        val added = Step(StepKind.AddedIdeas, listOf("Plans"), 2, "trip", listOf("a", "b"))
        val removed = Step(StepKind.RemovedIdea, listOf("A"), 2, "trip", listOf("plans"), removed = listOf("a", "b"))
        val changes = listOf(TurnChange("trip", "v1", Revision("before"), Revision("after")))

        assertEquals(0, turn(added, removed, changes = changes).changedIdeas)
        assertTrue(turn(added, removed, changes = changes).leftNothing)
        assertFalse(turn(added, removed, Step(StepKind.LinkedMaps, listOf("Plans", "Budget"), mapId = "trip"), changes = changes).leftNothing)
        assertFalse(turn(added, changes = changes).leftNothing)
        assertFalse(turn(changes = changes).leftNothing)
    }

    @Test
    fun `what a turn put on a map it made is the making of it`() {
        val added = Step(StepKind.AddedIdeas, listOf("Oaxaca"), 2, "oaxaca", listOf("food", "stay"))
        assertEquals(0, turn(added, changes = listOf(TurnChange("oaxaca", null, null, Revision("after"), made = true))).changedIdeas)
    }

    @Test
    fun `a stopped request's estimate counts the whole conversation it sent, and what came back`() {
        val schema = Json.parseToJsonElement("""{"type":"object"}""").jsonObject
        val picture = Attachment("photo.jpg", "image/jpeg", ByteArray(50_000))
        val notes = Attachment("notes.txt", "text/plain", ByteArray(400) { 'a'.code.toByte() })
        val kept = Kept("kimi", "https://api.moonshot.ai/v1", Json.parseToJsonElement("""{"role":"assistant","reasoning_content":"${"r".repeat(380)}"}"""), "kimi-k3")

        val request = TurnRequest(
            model = "kimi-k3",
            system = "s".repeat(800),
            messages = listOf(
                ChatMessage.User("u".repeat(200), listOf(picture, notes)),
                ChatMessage.Assistant("ignored, as its record goes instead", kept = kept),
                ChatMessage.ToolResults(listOf(ToolResult("c1", "read_map", "m".repeat(392)))),
            ),
            tools = listOf(ToolDefinition("read_map", "d".repeat(91), schema, readOnly = true, destructive = false)),
        )

        val usage = estimatedUsage(request, received = 2_000)
        val characters = 800 + (8 + 91 + schema.toString().length) + 200 + 400 + kept.raw.toString().length + (8 + 392)

        assertTrue(usage.estimated)
        assertEquals(characters / 4 + 1_000L, usage.input)
        assertEquals(500L, usage.output)
        assertTrue((Usage(100, 10) + usage).estimated)
    }
}
