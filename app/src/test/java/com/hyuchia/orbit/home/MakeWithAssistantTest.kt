package com.hyuchia.orbit.home

import org.junit.Assert.assertEquals
import org.junit.Test

class MakeWithAssistantTest {
    @Test
    fun `a new map's title is the description's first line, cut at a word`() {
        assertEquals("A trip to Oaxaca", titleFrom("  A trip to Oaxaca.\nFlights, hotels and food"))
        assertEquals("Plan the garden", titleFrom("\n\nPlan   the garden:"))
        assertEquals(
            "A trip to Oaxaca for Día de Muertos with my family, five…",
            titleFrom("A trip to Oaxaca for Día de Muertos with my family, five days in November, by bus from Mexico City"),
        )
        assertEquals("", titleFrom("   "))
    }
}
