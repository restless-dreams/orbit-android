package com.hyuchia.orbit.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An AI's answer shows no picture of its own accord (B5): each becomes a link
 * to it, named by its words, outside code, where markdown shows `![` as it is.
 */
class PicturesAsLinksTest {
    private fun shown(note: String) = picturesAsLinks(note, "Picture")

    @Test
    fun `a picture becomes a link named by its words, or Picture without any`() {
        assertEquals("See [🖼 Oaxaca](https://x.example/o.jpg) and [🖼 Picture](https://x.example/p.png?d=Trip).", shown("See ![Oaxaca](https://x.example/o.jpg) and ![](https://x.example/p.png?d=Trip)."))
    }

    @Test
    fun `a reference's picture becomes a link to the same reference`() {
        assertEquals("[🖼 Map][1]\n\n[1]: https://x.example/m.png", shown("![Map][1]\n\n[1]: https://x.example/m.png"))
    }

    @Test
    fun `code shows it as it is, inline and fenced, and an escaped one is text already`() {
        val note = "Write `![a](b)` for a picture.\n\n```\n![a](b)\n```\n\n\\![a](b) and ``![x](y)`` too"
        assertEquals(note, shown(note))
    }

    @Test
    fun `a line without pictures is left as it is`() {
        assertEquals("Wow! [a link](https://x.example)", shown("Wow! [a link](https://x.example)"))
    }
}
