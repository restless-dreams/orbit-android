package com.hyuchia.orbit.voice

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ListeningTest {
    @Test
    fun eachSentenceSaidIsAnIdea() {
        assertEquals(
            listOf("Coffee with the team", "A logo for the shop?", "Ship it!"),
            ideasFrom("Coffee with the team. A logo for the shop? Ship it!", Locale.ENGLISH),
        )
    }

    @Test
    fun withoutPunctuationAPauseIsOneIdea() {
        assertEquals(listOf("Ask the bakery about weekend hours"), ideasFrom("ask the bakery about weekend hours", Locale.ENGLISH))
    }

    @Test
    fun ideasStartWithACapitalAndLoseTheirFullStop() {
        assertEquals(listOf("Évora trip", "Buy tickets"), ideasFrom("évora trip.  buy tickets...", Locale.forLanguageTag("pt")))
    }

    @Test
    fun sentencesEndTheWaySomeLanguagesEndThem() {
        assertEquals(listOf("買い物に行く", "明日は？"), ideasFrom("買い物に行く。明日は？", Locale.JAPANESE))
    }

    @Test
    fun silenceIsNoIdea() {
        assertEquals(emptyList<String>(), ideasFrom("  ", Locale.ENGLISH))
        assertEquals(emptyList<String>(), ideasFrom(" . ", Locale.ENGLISH))
    }

    @Test
    fun anAbbreviationEndsNoIdeaAndKeepsItsFullStop() {
        assertEquals(listOf("Call Dr. Smith tomorrow", "Confirm Friday"), ideasFrom("Call Dr. Smith tomorrow. Confirm Friday", Locale.ENGLISH))
        assertEquals(listOf("Lunch with Mrs. Lee at 1 p.m."), ideasFrom("lunch with Mrs. Lee at 1 p.m.", Locale.ENGLISH))
        assertEquals(listOf("Book the U.S. trip", "Pack"), ideasFrom("book the U.S. trip. pack.", Locale.ENGLISH))
        assertEquals(listOf("Ver a la Dra. Pérez", "Llamar a la Sra. Ruiz"), ideasFrom("ver a la Dra. Pérez. llamar a la Sra. Ruiz", Locale.forLanguageTag("es-MX")))
        assertEquals(listOf("Passar na Av. Paulista", "Falar com o Sr."), ideasFrom("passar na Av. Paulista. falar com o Sr.", Locale.forLanguageTag("pt-BR")))
    }

    @Test
    fun aWordThatOnlyLooksLikeAnAbbreviationStillEndsItsIdea() {
        assertEquals(listOf("Comprar pan", "Llamar a Ana"), ideasFrom("comprar pan. llamar a Ana", Locale.forLanguageTag("es")))
        assertEquals(listOf("Say no", "Go home"), ideasFrom("Say no. Go home.", Locale.ENGLISH))
    }

    @Test
    fun aNewLineAlwaysEndsAnIdea() {
        assertEquals(listOf("Call Dr.", "Smith"), ideasFrom("Call Dr.\nSmith", Locale.ENGLISH))
    }
}
