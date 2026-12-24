package com.hyuchia.orbit.sketch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SketchSessionTest {
    private val paper = 0xFF6750A4.toInt()
    private val black = 0xFF1C1B1F.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun session(start: List<SketchStroke> = emptyList()) = SketchSession(paper, start, listOf(black, white))

    private fun sample(x: Float, y: Float, time: Long, pressure: Float? = null) = InkSample(x, y, pressure, 0f, time)

    /** A stroke from `from` to `to`, a sample every 10 units, as a pointer of `tool` draws it. */
    private fun SketchSession.draw(
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        tool: TouchTool = TouchTool.Finger,
        pointer: Int = 0,
        start: Long = 0,
        pressure: Float? = null,
        lift: Boolean = true,
    ) {
        val steps = 20
        touch(SketchTouch.Down(pointer, tool, sample(from.first, from.second, start, pressure)))

        val samples = (1..steps).map { step ->
            val share = step.toFloat() / steps
            sample(from.first + (to.first - from.first) * share, from.second + (to.second - from.second) * share, start + step * 8L, pressure)
        }

        touch(SketchTouch.Move(pointer, samples))

        if (lift) {
            touch(SketchTouch.Up(pointer, samples.last()))
        }
    }

    @Test
    fun `a stroke drawn joins the sketch in the pen's color, with undo and redo`() {
        val sketching = session()
        assertFalse(sketching.changed)

        sketching.draw(200f to 500f, 800f to 500f)

        assertEquals(1, sketching.strokes.size)
        assertEquals(black, sketching.strokes.single().color)
        assertTrue(sketching.strokes.single().shape!!.contains(SketchPoint(500f, 500f)))
        assertTrue(sketching.changed)
        assertTrue(sketching.canUndo)
        assertNull(sketching.ink)

        sketching.undo()
        assertEquals(0, sketching.strokes.size)
        assertFalse(sketching.changed)
        assertTrue(sketching.canRedo)

        sketching.redo()
        assertEquals(1, sketching.strokes.size)
    }

    @Test
    fun `the stroke being drawn shows as it goes, ahead to where the touch is going`() {
        val sketching = session()
        sketching.touch(SketchTouch.Down(0, TouchTool.Finger, sample(300f, 500f, 0)))
        sketching.touch(SketchTouch.Move(0, listOf(sample(400f, 500f, 8)), predicted = listOf(sample(600f, 500f, 24))))

        val drawing = sketching.ink as InkInProgress.Drawing
        val shape = StrokeShape.parse(StrokeOutline.pathData(drawing.outline))!!
        assertTrue(shape.contains(SketchPoint(590f, 500f)))
        assertEquals(0, sketching.strokes.size)
    }

    @Test
    fun `the eraser takes the strokes it passes over, in one step undo brings back`() {
        val sketching = session()
        sketching.draw(200f to 300f, 800f to 300f)
        sketching.draw(200f to 700f, 800f to 700f)
        sketching.erasing = true

        sketching.draw(500f to 200f, 500f to 400f)

        assertEquals(1, sketching.strokes.size)
        assertTrue(sketching.strokes.single().shape!!.contains(SketchPoint(500f, 700f)))

        sketching.undo()
        assertEquals(2, sketching.strokes.size)
    }

    @Test
    fun `an eraser that touches nothing changes nothing, and leaves nothing to undo`() {
        val sketching = session()
        sketching.draw(200f to 300f, 800f to 300f)
        sketching.erasing = true
        sketching.draw(200f to 800f, 300f to 800f)
        sketching.undo()
        assertEquals(0, sketching.strokes.size)
    }

    @Test
    fun `a stylus's other end erases whichever tool is chosen`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f)
        sketching.draw(500f to 400f, 500f to 600f, tool = TouchTool.StylusEraser, start = 1000)
        assertEquals(0, sketching.strokes.size)
    }

    @Test
    fun `clear takes every stroke, with undo`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f)
        sketching.draw(500f to 200f, 500f to 800f)
        sketching.clear()
        assertEquals(0, sketching.strokes.size)
        sketching.undo()
        assertEquals(2, sketching.strokes.size)
    }

    @Test
    fun `a sketch reopened keeps its strokes, draws on top of them, and goes back to them`() {
        val earlier = listOf(SketchStroke(white, StrokeOutline.pathData(listOf(StrokePoint(500f, 500f, 30f)))))
        val sketching = session(earlier)
        assertFalse(sketching.changed)
        sketching.draw(200f to 500f, 800f to 500f)
        assertEquals(listOf(white, black), sketching.strokes.map { it.color })
        sketching.undo()
        assertSame(earlier, sketching.strokes)
        assertFalse(sketching.changed)
    }

    @Test
    fun `a stylus's pressure makes its stroke thinner or wider`() {
        val light = session().apply { draw(200f to 500f, 800f to 500f, tool = TouchTool.Stylus, pressure = 0.1f) }.strokes.single().shape!!
        val heavy = session().apply { draw(200f to 500f, 800f to 500f, tool = TouchTool.Stylus, pressure = 0.9f) }.strokes.single().shape!!
        assertTrue(heavy.bounds.bottom - heavy.bounds.top > 2 * (light.bounds.bottom - light.bounds.top))
    }

    @Test
    fun `a finger draws nothing while a stylus is near, or just after it leaves`() {
        val sketching = session()
        sketching.touch(SketchTouch.Hover(near = true, time = 0))
        sketching.draw(200f to 500f, 800f to 500f, start = 100)
        assertEquals(0, sketching.strokes.size)

        sketching.touch(SketchTouch.Hover(near = false, time = 1000))
        sketching.draw(200f to 500f, 800f to 500f, start = 1000 + SketchSession.STYLUS_GRACE / 2)
        assertEquals(0, sketching.strokes.size)

        sketching.draw(200f to 500f, 800f to 500f, start = 1000 + SketchSession.STYLUS_GRACE + 1)
        assertEquals(1, sketching.strokes.size)
    }

    @Test
    fun `a palm resting before the stylus comes down draws nothing`() {
        val sketching = session()
        // The palm lands first, and drags a little…
        sketching.draw(600f to 700f, 650f to 720f, tool = TouchTool.Finger, pointer = 1, lift = false)
        // …then the stylus draws.
        sketching.draw(200f to 300f, 400f to 300f, tool = TouchTool.Stylus, pointer = 2, start = 200, pressure = 0.5f)
        sketching.touch(SketchTouch.Up(1, null))

        assertEquals(1, sketching.strokes.size)
        assertTrue(sketching.strokes.single().shape!!.contains(SketchPoint(300f, 300f)))
    }

    @Test
    fun `a touch the screen takes for a palm, or takes back as one, draws nothing`() {
        val sketching = session()
        sketching.touch(SketchTouch.Down(0, TouchTool.Finger, sample(500f, 500f, 0), palm = true))
        sketching.touch(SketchTouch.Up(0, sample(500f, 500f, 10)))
        assertEquals(0, sketching.strokes.size)

        sketching.draw(200f to 500f, 800f to 500f, lift = false)
        sketching.touch(SketchTouch.Cancel(0))
        assertEquals(0, sketching.strokes.size)
        assertNull(sketching.ink)
    }

    @Test
    fun `one stroke at a time, and none from far off the paper`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f, pointer = 0, lift = false)
        sketching.draw(200f to 300f, 800f to 300f, pointer = 1)
        sketching.touch(SketchTouch.Up(0, null))
        assertEquals(1, sketching.strokes.size)

        sketching.draw(-200f to 500f, 300f to 500f)
        assertEquals(1, sketching.strokes.size)
    }

    @Test
    fun `a stroke still being drawn as the drawing changes hands is kept as drawn, and its pointer draws no more`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f, lift = false)

        sketching.finishInk()
        assertEquals(1, sketching.strokes.size)
        assertNull(sketching.ink)
        assertTrue(sketching.canUndo)

        // The finger that drew it moves on, and lifts: nothing more comes of it.
        sketching.touch(SketchTouch.Move(0, listOf(sample(900f, 900f, 400))))
        sketching.touch(SketchTouch.Up(0, sample(900f, 900f, 420)))
        assertEquals(1, sketching.strokes.size)

        // The next stroke draws.
        sketching.draw(200f to 300f, 800f to 300f, start = 1_000)
        assertEquals(2, sketching.strokes.size)
    }

    @Test
    fun `a sweep of the eraser still going as the drawing changes hands is one step undo takes back`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f)
        sketching.erasing = true
        sketching.draw(500f to 300f, 500f to 700f, start = 1_000, lift = false)
        assertEquals(0, sketching.strokes.size)

        sketching.finishInk()
        assertNull(sketching.ink)
        sketching.undo()
        assertEquals(1, sketching.strokes.size)
    }

    @Test
    fun `a stroke let go where the session didn't see doesn't keep the next one from drawing`() {
        val sketching = session()
        // Its finger lifted while the canvas took no touches: the session still has it down.
        sketching.draw(200f to 500f, 800f to 500f, lift = false)

        // The next touch is the first down: the one before was let go, and is kept as drawn.
        sketching.touch(SketchTouch.Down(3, TouchTool.Finger, sample(200f, 300f, 1_000), first = true))
        sketching.touch(SketchTouch.Move(3, (1..20).map { step -> sample(200f + step * 30f, 300f, 1_000 + step * 8L) }))
        sketching.touch(SketchTouch.Up(3, sample(800f, 300f, 1_200)))
        assertEquals(2, sketching.strokes.size)
    }

    @Test
    fun `undo while the next stroke is drawn takes back the one before, and undoing the new stroke leaves neither`() {
        val sketching = session()
        sketching.draw(200f to 300f, 800f to 300f)
        val first = sketching.strokes.single()

        // A second finger, or Ctrl+Z, while the next stroke is still being drawn: the first goes, the new one goes on.
        sketching.draw(200f to 700f, 800f to 700f, pointer = 1, start = 1_000, lift = false)
        sketching.undo()
        assertTrue(sketching.strokes.isEmpty())
        assertTrue(sketching.changed)

        sketching.touch(SketchTouch.Up(1, sample(800f, 700f, 1_200)))
        val second = sketching.strokes.single()
        assertNotSame(first, second)

        // Undoing the new stroke leaves the paper as Undo left it, without the first; Redo brings the new one back, alone.
        sketching.undo()
        assertTrue(sketching.strokes.isEmpty())
        sketching.redo()
        assertEquals(listOf(second), sketching.strokes)
        assertFalse(sketching.canRedo)
        sketching.undo()
        assertTrue(sketching.strokes.isEmpty())
        assertFalse(sketching.canUndo)
    }

    @Test
    fun `redo while the next stroke is drawn brings back the one undone, under the new one`() {
        val sketching = session()
        sketching.draw(200f to 300f, 800f to 300f)
        val first = sketching.strokes.single()
        sketching.undo()

        sketching.draw(200f to 700f, 800f to 700f, pointer = 1, start = 1_000, lift = false)
        sketching.redo()
        assertEquals(listOf(first), sketching.strokes)

        sketching.touch(SketchTouch.Up(1, sample(800f, 700f, 1_200)))
        assertEquals(2, sketching.strokes.size)
        assertSame(first, sketching.strokes.first())

        // The new stroke is a step of its own, and the first one's after it.
        sketching.undo()
        assertEquals(listOf(first), sketching.strokes)
        sketching.undo()
        assertTrue(sketching.strokes.isEmpty())
    }

    @Test
    fun `undo during a sweep of the eraser goes on erasing from where undo leaves the sketch, one step again`() {
        val sketching = session()
        sketching.draw(200f to 300f, 800f to 300f)
        val top = sketching.strokes.single()
        sketching.draw(200f to 700f, 800f to 700f, start = 1_000)
        val bottom = sketching.strokes.last()

        // The eraser takes the bottom stroke, and while it's still down, Undo takes the bottom stroke's drawing back.
        sketching.erasing = true
        sketching.draw(500f to 650f, 500f to 750f, start = 2_000, lift = false)
        assertEquals(listOf(top), sketching.strokes)
        sketching.undo()
        assertEquals(listOf(top), sketching.strokes)

        // Lifted, the sweep took nothing more than Undo had: no step of its own. Redo brings the bottom stroke back.
        sketching.touch(SketchTouch.Up(0, sample(500f, 750f, 2_200)))
        assertEquals(listOf(top), sketching.strokes)
        sketching.redo()
        assertEquals(listOf(top, bottom), sketching.strokes)
        sketching.undo()
        sketching.undo()
        assertTrue(sketching.strokes.isEmpty())
    }

    @Test
    fun `a stroke still being drawn counts as a change`() {
        val sketching = session()
        sketching.draw(200f to 500f, 800f to 500f, lift = false)
        assertTrue(sketching.strokes.isEmpty())
        assertTrue(sketching.changed)

        // The eraser at work over nothing isn't one.
        val erasing = session()
        erasing.erasing = true
        erasing.draw(200f to 500f, 800f to 500f, lift = false)
        assertFalse(erasing.changed)
    }

    @Test
    fun `undo goes back a hundred changes`() {
        val sketching = session()

        repeat(SketchSession.MOST_STEPS + 5) { index ->
            sketching.draw(200f to 100f + index * 5, 800f to 100f + index * 5, start = index * 1000L)
        }

        repeat(SketchSession.MOST_STEPS + 5) { sketching.undo() }
        assertEquals(5, sketching.strokes.size)
    }
}
