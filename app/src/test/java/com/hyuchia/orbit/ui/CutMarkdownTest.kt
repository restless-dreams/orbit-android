package com.hyuchia.orbit.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** An answer cut short shows without markdown left open where it stops, and nothing else of it changes. */
class CutMarkdownTest {
    @Test
    fun `emphasis left open closes where the answer stops`() {
        // As Claude's stopped answer ended, showing its asterisks.
        assertEquals("Here's the plan:\n\n**2. Day 1: Check off your first to-d**", closedWhereCut("Here's the plan:\n\n**2. Day 1: Check off your first to-d"))
        assertEquals("1. **Day 1:** pack\n2. **Day 2: fly**", closedWhereCut("1. **Day 1:** pack\n2. **Day 2: fly"))
        assertEquals("_Note: this is_", closedWhereCut("_Note: this is"))
        assertEquals("**Day 1: *pack light***", closedWhereCut("**Day 1: *pack light"))
        assertEquals("Not ~~this~~", closedWhereCut("Not ~~this"))
        assertEquals("## **Packing**", closedWhereCut("## **Packing  "))
    }

    @Test
    fun `code left open closes, and a link or picture cut short shows its words`() {
        assertEquals("Run `npm inst`", closedWhereCut("Run `npm inst"))
        assertEquals("Use `a` and `b **c`", closedWhereCut("Use `a` and `b **c"))
        assertEquals("See Oaxaca's guide", closedWhereCut("See [Oaxaca's guide](https://example.com/oax"))
        assertEquals("See Oaxa", closedWhereCut("See [Oaxa"))
        assertEquals("See Oaxaca", closedWhereCut("See [Oaxaca](https://en.wikipedia.org/wiki/Oaxaca_(city)"))
        assertEquals("See Oaxaca", closedWhereCut("See [Oaxaca](https://en.wikipedia.org/wiki/Oaxaca_(ci"))
        assertEquals("A map", closedWhereCut("A ![map](https://example.com/m"))
        assertEquals("See **Oaxaca** guide", closedWhereCut("See [**Oaxaca** guide](https://exa"))
    }

    @Test
    fun `markers with nothing after them go, and a list's item left empty with them`() {
        assertEquals("The plan:", closedWhereCut("The plan:\n\n**"))
        assertEquals("Then", closedWhereCut("Then **"))
        assertEquals("Plan:", closedWhereCut("Plan:**"))
        assertEquals("Run", closedWhereCut("Run `"))
        assertEquals("- Tickets", closedWhereCut("- Tickets\n- **"))
        assertEquals("The plan:", closedWhereCut("The plan:\n\n1. **"))
        assertEquals("Costs 5", closedWhereCut("Costs 5 *"))
    }

    @Test
    fun `a tilde for about, a marker inside a word and text that ends in a bracket stay as they are`() {
        // One tilde strikes nothing through on the panel: only two do.
        assertEquals("Costs ~\$50 for **the**", closedWhereCut("Costs ~\$50 for **the"))
        assertEquals("Costs ~\$50 for ~~old~~", closedWhereCut("Costs ~\$50 for ~~old"))
        assertEquals("Save it in ~/Documents and **then**", closedWhereCut("Save it in ~/Documents and **then"))

        assertEquals("compute a*b and then add c", closedWhereCut("compute a*b and then add c"))
        assertEquals("Use 2**3 to get", closedWhereCut("Use 2**3 to get"))
        assertEquals("The array is [1, 2, 3]", closedWhereCut("The array is [1, 2, 3]"))
        assertEquals("See [Oaxaca](https://en.wikipedia.org/wiki/Oaxaca_(city))", closedWhereCut("See [Oaxaca](https://en.wikipedia.org/wiki/Oaxaca_(city))"))
    }

    @Test
    fun `a list's last item or a heading is the cut paragraph, as each is a block of its own`() {
        assertEquals("- **Tickets\n- Passports", closedWhereCut("- **Tickets\n- Passports"))
        assertEquals("- ~2 hours\n- Then **lunch**", closedWhereCut("- ~2 hours\n- Then **lunch"))
        assertEquals("Intro *note\n## **Day 2**", closedWhereCut("Intro *note\n## **Day 2"))

        // A paragraph's lines are one block: what opened on the first closes on the last.
        assertEquals("**Day 1: pack\nlight**", closedWhereCut("**Day 1: pack\nlight"))
    }

    @Test
    fun `what was written whole stays as it is`() {
        val whole = "**Day 1** and *pack* and `code` and [Oaxaca](https://example.com) and my_variable, 5 * 3."
        assertEquals(whole, closedWhereCut(whole))
        assertEquals("- [ ] Tickets\n- [x]", closedWhereCut("- [ ] Tickets\n- [x]"))
        assertEquals("""Escaped \*""", closedWhereCut("""Escaped \*"""))

        // Only the last paragraph is the cut one: what came before it ended as the AI wrote it.
        assertEquals("A * B\n\nThen **go**", closedWhereCut("A * B\n\nThen **go"))

        // Code left open in a fenced block shows as code: nothing there is closed.
        val fenced = "Try:\n\n```kotlin\nval x = a **"
        assertEquals(fenced, closedWhereCut(fenced))
        assertEquals("```\nval a = 1\n```\n\nThen **b**", closedWhereCut("```\nval a = 1\n```\n\nThen **b"))
    }
}
