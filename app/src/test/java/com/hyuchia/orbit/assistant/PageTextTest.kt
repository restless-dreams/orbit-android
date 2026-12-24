package com.hyuchia.orbit.assistant

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A web page as the assistant reads it: what it says, as markdown, without what it draws or runs. */
class PageTextTest {
    private val base = "https://example.com/guides/oaxaca".toHttpUrl()

    @Test
    fun `a page's words come without its scripts, styles, navigation or forms, its title apart`() {
        val html = """
            <!doctype html><html><head><title>Oaxaca &amp; more</title><style>p { color: red }</style>
            <script>var secret = "<p>not text</p>";</script></head>
            <body><nav><a href="/">Home</a> <a href="/about">About</a></nav>
            <h1>Oaxaca in November</h1><p>Día de Muertos fills the streets&nbsp;&mdash; plan&#160;ahead.</p>
            <form><input name="q"><button>Search</button></form>
            <noscript>Turn scripts on</noscript><!-- a comment --></body></html>
        """.trimIndent()

        val page = PageText.of(html, base)
        assertEquals("Oaxaca & more", page.title)
        assertEquals("# Oaxaca in November\n\nDía de Muertos fills the streets — plan ahead.", page.text)
    }

    @Test
    fun `links and pictures keep their whole addresses, headings, lists, quotes and code read as markdown`() {
        val html = """
            <h2>Where to stay</h2>
            <ul><li>Near <a href="/zocalo?x=1&amp;y=2">the Zócalo</a></li><li>In <a href="https://jalatlaco.example/">Jalatlaco</a>
            <ul><li>Quiet</li></ul></li></ul>
            <img src="pics/market.jpg" alt="The market"><blockquote>Go early.</blockquote>
            <pre>line one
              line two</pre>
            <a href="javascript:alert(1)">Click</a> <a href="mailto:hi@example.com">Mail</a>
        """.trimIndent()

        val text = PageText.of(html, base).text
        assertTrue(text, "## Where to stay" in text)
        assertTrue(text, "- Near [the Zócalo](https://example.com/zocalo?x=1&y=2)" in text)
        assertTrue(text, "- In [Jalatlaco](https://jalatlaco.example/)" in text)
        assertTrue(text, "  - Quiet" in text)
        assertTrue(text, "![The market](https://example.com/guides/pics/market.jpg)" in text)
        assertTrue(text, "line one\n  line two" in text)
        assertFalse(text, "javascript:" in text || "mailto:" in text)
        assertTrue(text, "Click" in text && "Mail" in text)
    }

    @Test
    fun `a page's marked content is what's read, unless it's hardly anything`() {
        val words = "Mole negro is the dish to try. ".repeat(10)
        val marked = "<header><p>Site menu and sign in</p></header><main><p>$words</p></main><footer><p>Copyright</p></footer>"
        assertEquals(words.trim(), PageText.of(marked, base).text)

        val thin = "<p>${"All about mole. ".repeat(30)}</p><article><p>Ad</p></article>"
        assertTrue(PageText.of(thin, base).text.startsWith("All about mole."))
    }

    @Test
    fun `a stray angle bracket is text, and an unclosed comment ends the page`() {
        assertEquals("1 < 2 and 3 > 2", PageText.of("<p>1 < 2 and 3 > 2</p>", base).text)
        assertEquals("Before", PageText.of("<p>Before</p><!-- never closed <p>After</p>", base).text)
    }

    @Test
    fun `a page without its head's end tag still reads, and a byte order mark is left out`() {
        val page = PageText.of("<html><head><meta charset=utf-8><title>T</title><body><p>Hello world, this is the page.</p>", base)
        assertEquals("T", page.title)
        assertEquals("Hello world, this is the page.", page.text)
        assertEquals("<p>Hi</p>", PageText.decode("\uFEFF<p>Hi</p>".toByteArray(), null))
    }

    @Test(timeout = 5_000)
    fun `links left open by the thousand are read in one pass, and reading stops when asked`() {
        val depth = 100_000
        val nested = "<a href=x>".repeat(depth) + "words ".repeat(50_000) + "</a>".repeat(depth)
        assertTrue(PageText.of(nested, base).text.startsWith("words words"))

        var heard = 0

        try {
            PageText.of(nested, base) {
                if (++heard == 3) {
                    throw java.util.concurrent.CancellationException("Stopped")
                }
            }

            fail("It didn't stop")
        } catch (stopped: java.util.concurrent.CancellationException) {
            assertEquals(3, heard)
        }
    }
}
