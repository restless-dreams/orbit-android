package com.hyuchia.orbit.map

import com.hyuchia.orbit.data.FileStamp
import com.hyuchia.orbit.data.Uncleaned
import com.hyuchia.orbit.page.AudienceCommand
import com.hyuchia.orbit.present.Audience
import com.hyuchia.orbit.ui.AsTheyAre
import com.hyuchia.orbit.ui.AsTheyAreChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which screen a presentation's audience watches on, as TVs and second screens come and go and the presenter answers for the pictures. */
class AudienceJoiningTest {
    /** A second screen, or with `carriesPictures` a TV, as presenting makes one for each that arrives. */
    private class Screen(override val carriesPictures: Boolean) : Audience {
        override val name: String = if (carriesPictures) "Living room TV" else "HDMI screen"

        override fun send(command: AudienceCommand) = Unit

        override fun close() = Unit
    }

    private val stamp = FileStamp("/maps/journal/media/lisbon.heic", 2_048, 1_000, 1_000, "1:10")

    /** A map with a photo that can't go clean, as checking the map's files finds it. */
    private val uncleaned = Uncleaned(pictures = setOf("lisbon.heic"), stamps = mapOf("lisbon.heic" to stamp))

    private val asTheyAre = AsTheyAre(AsTheyAreChoice())

    /** Every screen the presentation went to, in order, null for none. */
    private val attached = mutableListOf<Audience?>()

    /** The presentation's questions as its screen has them now. */
    private var current = asTheyAre

    private val joining = AudienceJoining({ current }) { attached += it }

    @Test
    fun `dismissing a TV's picture question leaves no one watching, and the TV that connects again is asked and joins`() {
        val tv = Screen(carriesPictures = true)
        joining.checked(uncleaned)
        joining.arrived(tv)
        assertNotNull(asTheyAre.question)
        assertNull(joining.watching)

        // Back, or a tap outside the question: the presenter's screen says no one watches on the TV, and the presentation doesn't go there.
        asTheyAre.forget()
        assertNull(asTheyAre.question)
        assertNull(joining.watching)
        assertTrue(attached.isEmpty())

        // The presenter stops casting and casts again: the TV that comes is asked afresh, and joins with the answer.
        joining.arrived(null)
        val again = Screen(carriesPictures = true)
        joining.arrived(again)
        val question = asTheyAre.question
        assertNotNull(question)
        assertNull(joining.watching)

        asTheyAre.answer(question!!, share = false)
        assertSame(again, joining.watching)
        assertEquals(listOf(null, again), attached)
        assertTrue(asTheyAre.chosen.chosen.isEmpty())
    }

    @Test
    fun `a TV connected before the map's files are checked is asked once they are, and leaving the pictures out joins it`() {
        val tv = Screen(carriesPictures = true)
        joining.arrived(tv)
        assertNull(asTheyAre.question)
        assertNull(joining.watching)
        assertTrue(attached.isEmpty())

        joining.checked(uncleaned)
        val question = asTheyAre.question
        assertNotNull(question)
        assertEquals(setOf("lisbon.heic"), question!!.files.pictures)

        asTheyAre.answer(question, share = false)
        assertSame(tv, joining.watching)
        assertEquals(listOf<Audience?>(tv), attached)
        assertEquals(setOf(stamp), asTheyAre.chosen.asked)
        assertTrue(asTheyAre.chosen.chosen.isEmpty())
    }

    @Test
    fun `a TV connected before the map's files are checked is asked once they are, and sharing the pictures as they are joins it`() {
        val tv = Screen(carriesPictures = true)
        joining.arrived(tv)
        joining.checked(uncleaned)
        asTheyAre.answer(asTheyAre.question!!, share = true)
        assertSame(tv, joining.watching)
        assertEquals(listOf<Audience?>(tv), attached)
        assertEquals(setOf(stamp), asTheyAre.chosen.chosen)

        // Checking the files again as the map changes asks nothing more.
        joining.checked(uncleaned)
        assertNull(asTheyAre.question)
        assertEquals(listOf<Audience?>(tv), attached)
    }

    @Test
    fun `an answer for a TV that went meanwhile starts nothing`() {
        val tv = Screen(carriesPictures = true)
        joining.checked(uncleaned)
        joining.arrived(tv)
        val question = asTheyAre.question!!
        joining.arrived(null)
        asTheyAre.answer(question, share = false)
        assertNull(joining.watching)
        assertEquals(listOf<Audience?>(null), attached)
    }

    @Test
    fun `a TV with nothing to ask about joins once the files are checked, and a second screen at once`() {
        val tv = Screen(carriesPictures = true)
        joining.arrived(tv)
        assertNull(joining.watching)
        joining.checked(Uncleaned())
        assertNull(asTheyAre.question)
        assertSame(tv, joining.watching)

        joining.arrived(null)
        val screen = Screen(carriesPictures = false)
        joining.arrived(screen)
        assertSame(screen, joining.watching)
        assertEquals(listOf(tv, null, screen), attached)
    }

    @Test
    fun `new questions for the presentation keep the TV watching, and the next TV is asked with them`() {
        val tv = Screen(carriesPictures = true)
        joining.checked(uncleaned)
        joining.arrived(tv)
        asTheyAre.answer(asTheyAre.question!!, share = false)
        assertSame(tv, joining.watching)

        current = AsTheyAre(AsTheyAreChoice())
        assertSame(tv, joining.watching)

        joining.arrived(null)
        val again = Screen(carriesPictures = true)
        joining.arrived(again)
        assertNull(asTheyAre.question)
        current.answer(current.question!!, share = false)
        assertSame(again, joining.watching)
    }
}
