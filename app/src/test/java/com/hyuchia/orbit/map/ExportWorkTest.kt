package com.hyuchia.orbit.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Export panel's ways out, one at a time: a save screen's answer always meets the file it was opened for. */
class ExportWorkTest {
    @Test
    fun `a second export waits while the first is made, waits for its save screen and is saved`() {
        val work = ExportWork()

        // Markdown's file is being made, and YAML's Save is pressed: it doesn't start.
        assertTrue(work.start(Format.Markdown))
        assertFalse(work.start(Format.Yaml))
        assertEquals(Format.Markdown, work.working)

        // Markdown's file waits for its save screen: YAML's still doesn't start, nor does a copy or a print.
        work.awaitSave(Format.Markdown, "/cache/exports/a/Map.md")
        assertFalse(work.start(Format.Yaml))
        assertFalse(work.start(Format.Pdf))

        // The save screen answers with Markdown's file, still at work while it's saved.
        assertEquals(Format.Markdown to "/cache/exports/a/Map.md", work.saveAnswered())
        assertEquals(Format.Markdown, work.working)
        assertFalse(work.start(Format.Yaml))

        // Saved, YAML can go.
        work.done()
        assertNull(work.working)
        assertTrue(work.start(Format.Yaml))
    }

    @Test
    fun `an answer with no file waiting meets none`() {
        val work = ExportWork()

        assertNull(work.saveAnswered())
        assertTrue(work.start(Format.Zip))
        assertNull(work.saveAnswered())
        assertEquals(Format.Zip, work.working)
    }

    @Test
    fun `the file waiting for the save screen outlasts the window made again`() {
        val work = ExportWork()
        work.start(Format.Zip)
        work.awaitSave(Format.Zip, "/cache/exports/b/Map.zip")

        val restored = ExportWork(Format.Zip to "/cache/exports/b/Map.zip")

        assertEquals(work.saving, restored.saving)
        assertFalse(restored.start(Format.Markdown))
        assertEquals(Format.Zip to "/cache/exports/b/Map.zip", restored.saveAnswered())
    }
}
