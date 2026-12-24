package com.hyuchia.orbit.map

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.page.ViewMode
import com.hyuchia.orbit.ui.MinimumMapWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A phone's status bar, with the cutout for its camera, and its navigation bar of gestures, as a Pixel has them. */
private val PhoneBars = WindowBars(top = 50.dp, bottom = 24.dp)

/** A phone on its side: its status bar, the cutout for its camera at one side, and its navigation bar of gestures. */
private val PhoneOnItsSideBars = WindowBars(top = 32.dp, bottom = 24.dp, sides = 50.dp)

/** A phone on its side with a navigation bar of three buttons, which stands at the other side. */
private val PhoneOnItsSideWithButtons = WindowBars(top = 32.dp, sides = 50.dp + 48.dp)

/** The map screen on a phone and a tablet, each both ways up, with what's open on it. */
class MapLayoutTest {
    private val phone = Screen(411.dp, 914.dp, PhoneBars)
    private val phoneOnItsSide = Screen(914.dp, 411.dp, PhoneOnItsSideBars)
    private val mediumPhone = Screen(393.dp, 873.dp, PhoneBars)
    private val narrowPhone = Screen(360.dp, 800.dp, PhoneBars)
    private val narrowPhoneOnItsSide = Screen(800.dp, 360.dp, PhoneOnItsSideBars)
    private val tablet = Screen(800.dp, 1280.dp)
    private val tabletOnItsSide = Screen(1280.dp, 800.dp)
    private val nothingOpen = MapUi()
    private val editing = MapUi(panel = Panel.Editor("porto"))

    @Test
    fun `a phone keeps the map's tools under it, and its panels over it`() {
        val layout = phone.layout(nothingOpen)

        assertFalse(layout.short)
        assertFalse(layout.wide)
        assertTrue(layout.crumbsOver)
        assertTrue(layout.styleInToolbar)
        assertFalse(layout.labeledPresent)
        assertEquals(0.dp, layout.beside)
    }

    @Test
    fun `a phone on its side has a rail, the breadcrumbs in the top bar, and room beside the map`() {
        val layout = phoneOnItsSide.layout(nothingOpen)

        assertTrue(layout.short)
        assertTrue(layout.wide)
        assertFalse(layout.crumbsOver)
        // Style and layout moves into the menu: the rail holds the idea's own buttons.
        assertFalse(layout.styleInToolbar)
        assertTrue(layout.labeledPresent)
    }

    @Test
    fun `a tablet on its side has room beside the map, and a tablet upright doesn't`() {
        assertTrue(tabletOnItsSide.layout(nothingOpen).wide)
        assertFalse(tabletOnItsSide.layout(nothingOpen).short)
        assertFalse(tablet.layout(nothingOpen).wide)
        assertFalse(tablet.layout(nothingOpen).short)
    }

    @Test
    fun `the editor lifts the map where there's no room beside it, and stands beside it where there is`() {
        listOf(phone, tablet).forEach { screen ->
            val layout = screen.layout(editing)

            assertTrue(layout.lifted)
            assertFalse(layout.panelBeside)
            assertEquals(0.dp, layout.beside)
        }

        listOf(phoneOnItsSide, tabletOnItsSide).forEach { screen ->
            val layout = screen.layout(editing)

            assertFalse(layout.lifted)
            assertTrue(layout.panelBeside)
            assertEquals(SidePanelWidth + 1.dp, layout.beside)
        }
    }

    @Test
    fun `search goes beside the map, or over it without lifting it`() {
        val searching = MapUi(panel = Panel.Search)

        assertTrue(tabletOnItsSide.layout(searching).panelBeside)
        assertFalse(tablet.layout(searching).panelBeside)
        assertFalse(tablet.layout(searching).lifted)
    }

    @Test
    fun `a panel is over the map as a sheet only while one is open and there's no room for it beside the map`() {
        val searching = MapUi(panel = Panel.Search)

        listOf(phone, tablet).forEach { screen ->
            assertTrue("$screen", screen.layout(searching).panelOver)
            assertTrue("$screen", screen.layout(editing).panelOver)
            // Picking a result closes the search at once: no panel, so no sheet's top counts (rememberSheetTop).
            assertFalse("$screen", screen.layout(nothingOpen).panelOver)
            assertFalse("$screen", screen.layout(MapUi(panel = Panel.Menu("porto", 10f, 20f))).panelOver)
        }

        listOf(phoneOnItsSide, tabletOnItsSide).forEach { screen ->
            assertFalse("$screen", screen.layout(searching).panelOver)
            assertFalse("$screen", screen.layout(editing).panelOver)
            // Exporting stays a sheet over the map wherever it opens.
            assertTrue("$screen", screen.layout(MapUi(panel = Panel.Export)).panelOver)
        }
    }

    @Test
    fun `the map makes room for a keyboard that's its own, or for a panel that lifts it, on phones and tablets both ways up`() {
        val menu = MapUi(panel = Panel.Menu("porto", 120f, 300f))
        val lifting = listOf(editing, MapUi(panel = Panel.Details("porto")), MapUi(panel = Panel.Outline), MapUi(panel = Panel.Style), MapUi(panel = Panel.History))

        listOf(phone, phoneOnItsSide, tablet, tabletOnItsSide).forEach { screen ->
            // Typing on the map, in a planet or the + in an orbit, with an idea's menu open at most.
            assertTrue(screen.layout(nothingOpen).roomForKeyboard)
            assertTrue(screen.layout(menu).roomForKeyboard)
            // A panel that lifts the map over it, or stands beside it, keeps the idea it's about in view above the keyboard.
            lifting.forEach { ui -> assertTrue("${ui.panel} on $screen", screen.layout(ui).roomForKeyboard) }
        }
    }

    @Test
    fun `the map makes no room for a keyboard that's another field's, on phones and tablets both ways up`() {
        val searching = MapUi(panel = Panel.Search)
        val exporting = MapUi(panel = Panel.Export)
        val source = MapUi(source = SourceState("# Cities"))
        val sketching = MapUi(sketch = SketchUi("porto", SketchPhase.Describing))

        listOf(phone, phoneOnItsSide, tablet, tabletOnItsSide).forEach { screen ->
            // The search keeps its own field above the keyboard, as a sheet over the map or beside it.
            assertFalse("search on $screen", screen.layout(searching).roomForKeyboard)
            assertFalse("export on $screen", screen.layout(exporting).roomForKeyboard)
            // The map's text has its own room for the keyboard, and a sketch's description rides over it.
            assertFalse("the map's text on $screen", screen.layout(source).roomForKeyboard)
            assertFalse("a sketch on $screen", screen.layout(sketching).roomForKeyboard)
            // A sheet or dialog with a field of its own: an idea's icon being picked, the map's tags.
            assertFalse("a field over the map on $screen", screen.layout(nothingOpen, fieldOver = true).roomForKeyboard)
            // Over a panel that lifts the map too: the icon's search, opened from the editor.
            assertFalse("a field over the editor on $screen", screen.layout(editing, fieldOver = true).roomForKeyboard)
        }
    }

    @Test
    fun `the map keeps its size until another field's keyboard has gone`() {
        // The search opens, and the keyboard comes up for its field.
        var elsewhere = keyboardElsewhere(before = false, roomForKeyboard = false, keyboardUp = false)
        assertFalse(elsewhere)
        elsewhere = keyboardElsewhere(elsewhere, roomForKeyboard = false, keyboardUp = true)
        assertTrue(elsewhere)

        // An idea found is picked, with the keyboard still up: the map has room for a keyboard again, but not for this one.
        elsewhere = keyboardElsewhere(elsewhere, roomForKeyboard = true, keyboardUp = true)
        assertTrue(elsewhere)

        // Once it has gone, the next keyboard is the map's, for typing on a planet.
        elsewhere = keyboardElsewhere(elsewhere, roomForKeyboard = true, keyboardUp = false)
        assertFalse(elsewhere)
        assertFalse(keyboardElsewhere(elsewhere, roomForKeyboard = true, keyboardUp = true))
    }

    @Test
    fun `the map's text stands beside the map, wider than a panel, where there's room`() {
        val source = MapUi(source = SourceState("# Cities"))

        assertTrue(tabletOnItsSide.layout(source).sourceBeside)
        assertEquals(SidePanelWidth + SourceExtraWidth + 1.dp, tabletOnItsSide.layout(source).beside)
        assertFalse(phone.layout(source).sourceBeside)
        assertEquals(0.dp, phone.layout(source).beside)
    }

    @Test
    fun `beside a panel or its text, the map keeps a phone's width, on a window just wide enough for them`() {
        val window = Screen(760.dp, 500.dp)

        for (ui in listOf(editing, MapUi(panel = Panel.Outline), MapUi(source = SourceState("# Cities")))) {
            val layout = window.layout(ui)

            assertTrue(layout.panelBeside || layout.sourceBeside)
            assertTrue("The map keeps ${window.width - layout.beside} beside what's open", window.width - layout.beside >= MinimumMapWidth)
        }

        // The text takes what the map leaves: narrower than its own width, as wide as a panel at least.
        assertEquals(760.dp - 1.dp - MinimumMapWidth, window.layout(MapUi(source = SourceState("# Cities"))).sourceWidth)
        assertEquals(SidePanelWidth, Screen(741.dp, 500.dp).layout(MapUi(source = SourceState("# Cities"))).sourceWidth)
        // A window too narrow to leave the map its width beside a panel has the panel over the map instead.
        assertFalse(Screen(740.dp, 500.dp).layout(editing).panelBeside)
    }

    @Test
    fun `the toolbar keeps Style and layout only while the map beside an open panel has room for it`() {
        val outline = MapUi(panel = Panel.Outline)

        // With nothing open the window's width is the map's, and it has room; beside the outline it hasn't.
        assertTrue(Screen(760.dp, 500.dp).layout(nothingOpen).styleInToolbar)
        assertFalse(Screen(760.dp, 500.dp).layout(outline).styleInToolbar)
        // On a tablet on its side, the map beside the outline still has room.
        assertTrue(tabletOnItsSide.layout(outline).styleInToolbar)
    }

    @Test
    fun `the top bar has room for Redo and the lock on a tablet, and not on a phone or a phone's width of map beside the list`() {
        assertFalse(phone.layout(nothingOpen).roomyTopBar)
        assertFalse(phoneOnItsSide.layout(nothingOpen).roomyTopBar)
        assertTrue(tablet.layout(nothingOpen).roomyTopBar)
        assertTrue(tabletOnItsSide.layout(nothingOpen).roomyTopBar)
        // A tablet upright, the map beside the list.
        assertFalse(Screen(416.dp, 1232.dp).layout(nothingOpen).roomyTopBar)
    }

    @Test
    fun `making a path, the breadcrumbs float over the map on a short screen too`() {
        assertTrue(phoneOnItsSide.layout(MapUi(pathMaking = true)).crumbsOver)
    }

    @Test
    fun `a map with pictures and sounds needs more width for Style and layout in its toolbar`() {
        val map = MapState(
            "Cities",
            listOf(
                MapNode("cities", "Cities"),
                MapNode("porto", "Porto", parentId = "cities", image = Media("porto.jpg")),
                MapNode("lisbon", "Lisbon", parentId = "cities", audio = Media("fado.m4a")),
            ),
        )

        assertTrue(phone.layout(MapUi(map = MapState("Cities", listOf(MapNode("cities", "Cities"))))).styleInToolbar)
        assertFalse(phone.layout(MapUi(map = map)).styleInToolbar)
        assertTrue(tablet.layout(MapUi(map = map)).styleInToolbar)
    }

    @Test
    fun `the toolbar fits the map's width on phones and beside a panel on a tablet, whatever the map holds`() {
        val details = MapUi(panel = Panel.Details("porto"))
        val screens = listOf(narrowPhone to nothingOpen, mediumPhone to nothingOpen, phone to nothingOpen, tabletOnItsSide to details, Screen(760.dp, 500.dp) to details)

        for ((screen, open) in screens) {
            for (holds in Holds.every()) {
                for (changeable in listOf(true, false)) {
                    val ui = holds.ui(open, changeable)
                    val layout = screen.layout(ui, assistant = holds.assistant)
                    val map = screen.width - layout.beside - screen.bars.sides
                    val case = "$holds on $screen${if (changeable) "" else ", only to look at"}"

                    assertFalse(case, layout.short)
                    assertTrue("The toolbar takes ${toolbarLength(layout, holds, changeable)} of $map, $case", toolbarLength(layout, holds, changeable) <= map - 8.dp)

                    // The idea's editor and Search never wait in the menu.
                    assertFalse(case, ToolbarAction.Edit in layout.toolbarMenu)
                    assertFalse(case, ToolbarAction.Search in layout.toolbarMenu)

                    // Style and layout goes to the map's menu, not the toolbar's, and only once it has gone does anything wait there.
                    assertFalse(case, ToolbarAction.Style in layout.toolbarMenu)
                    assertTrue(case, layout.toolbarMenu.isEmpty() || !layout.styleInToolbar)
                }
            }
        }
    }

    @Test
    fun `what waits in the toolbar's menu gives way in its order, the map's tools before the idea's own buttons`() {
        val picture = Holds(pictures = true)
        val linkAndPicture = Holds(link = true, pictures = true)

        // 0.5.1's toolbar for a map with pictures fits a 393 dp phone and a 411 dp one as it did, Style and layout in the menu.
        assertEquals(emptySet<ToolbarAction>(), phone.layout(picture.ui()).toolbarMenu)
        assertFalse(phone.layout(picture.ui()).styleInToolbar)
        assertEquals(emptySet<ToolbarAction>(), mediumPhone.layout(picture.ui()).toolbarMenu)

        // A link's Go to as well doesn't fit a 411 dp phone: the overview and the outline wait in the menu.
        assertEquals(setOf(ToolbarAction.View, ToolbarAction.Outline), phone.layout(linkAndPicture.ui()).toolbarMenu)

        // On a 360 dp phone a picture alone is enough for that.
        assertEquals(setOf(ToolbarAction.View, ToolbarAction.Outline), narrowPhone.layout(picture.ui()).toolbarMenu)
        assertEquals(emptySet<ToolbarAction>(), narrowPhone.layout(Holds().ui()).toolbarMenu)

        // The assistant's sparkle is the first of the map's tools to wait.
        assertEquals(setOf(ToolbarAction.Assistant, ToolbarAction.View), phone.layout(picture.ui(), assistant = true).toolbarMenu)
        assertEquals(setOf(ToolbarAction.Assistant, ToolbarAction.View, ToolbarAction.Outline), phone.layout(linkAndPicture.ui(), assistant = true).toolbarMenu)

        // With everything on a 360 dp phone the idea's sound and link wait too, while its picture, what it holds and its editor stay, with Search.
        val everything = Holds(link = true, pictures = true, sound = true, assistant = true)
        assertEquals(
            setOf(ToolbarAction.Assistant, ToolbarAction.View, ToolbarAction.Outline, ToolbarAction.Sound, ToolbarAction.FollowLink),
            narrowPhone.layout(everything.ui(), assistant = true).toolbarMenu,
        )

        // Beside a panel on a tablet on its side, everything fits, Style and layout too.
        assertEquals(emptySet<ToolbarAction>(), tabletOnItsSide.layout(everything.ui(MapUi(panel = Panel.Details("porto"))), assistant = true).toolbarMenu)
        assertTrue(tabletOnItsSide.layout(everything.ui(MapUi(panel = Panel.Details("porto"))), assistant = true).styleInToolbar)
    }

    @Test
    fun `what waits in the toolbar's menu stays the same whichever idea is in focus, as the map is flown through`() {
        val map = MapState(
            "Weekend in CDMX",
            listOf(
                MapNode("weekend", "Weekend in CDMX"),
                MapNode("teotihuacan", "Teotihuacan", parentId = "weekend", link = "orbit:pyramids", note = "Early", image = Media("sun.jpg")),
                MapNode("coyoacan", "Coyoacán", parentId = "weekend", audio = Media("organ.m4a")),
                MapNode("tacos", "Tacos", parentId = "weekend"),
            ),
        )

        listOf(narrowPhone, mediumPhone, phone).forEach { screen ->
            val menus = map.nodes.map { idea ->
                val path = listOfNotNull("weekend", idea.id.takeIf { it != "weekend" })
                screen.layout(MapUi(map = map.copy(path = path))).toolbarMenu
            }

            assertEquals("$screen", 1, menus.distinct().size)
        }
    }

    @Test
    fun `with the whole map on screen the toolbar holds only the map's tools, and they fit`() {
        val everything = Holds(link = true, pictures = true, sound = true, assistant = true)

        listOf(narrowPhone, mediumPhone, phone).forEach { screen ->
            val ui = everything.ui()
            val wholeMap = ui.copy(map = ui.map?.copy(mode = ViewMode.OVERVIEW))

            assertEquals("$screen", emptySet<ToolbarAction>(), screen.layout(wholeMap, assistant = true).toolbarMenu)
        }
    }

    @Test
    fun `on a phone on its side the rail fits under the top bar, and the idea's buttons fit the top bar`() {
        val withButtons = listOf(Screen(914.dp, 411.dp, PhoneOnItsSideWithButtons), Screen(800.dp, 360.dp, PhoneOnItsSideWithButtons))

        for (screen in listOf(phoneOnItsSide, narrowPhoneOnItsSide) + withButtons) {
            for (holds in Holds.every()) {
                val layout = screen.layout(holds.ui(), assistant = holds.assistant)
                val case = "$holds on $screen"
                val rail = screen.height - screen.bars.top - 64.dp - screen.bars.bottom

                assertTrue(case, layout.short)
                assertTrue("The rail takes ${railLength(layout, holds)} of $rail, $case", railLength(layout, holds) <= rail - 8.dp)

                // The top bar of a phone on its side has room for all the idea's buttons.
                assertEquals(case, emptySet<ToolbarAction>(), layout.topBarMenu)
            }
        }

        // A 360 dp phone on its side has no room for the assistant's sparkle and the overview in the rail, beside the outline and Search.
        assertEquals(setOf(ToolbarAction.Assistant, ToolbarAction.View), narrowPhoneOnItsSide.layout(Holds().ui(), assistant = true).toolbarMenu)
        assertEquals(emptySet<ToolbarAction>(), narrowPhoneOnItsSide.layout(Holds().ui()).toolbarMenu)
        assertEquals(emptySet<ToolbarAction>(), phoneOnItsSide.layout(Holds().ui(), assistant = true).toolbarMenu)
    }

    @Test
    fun `a short window a phone's width, as half a phone's screen, keeps the way to the idea in its top bar`() {
        val halfPhone = Screen(411.dp, 400.dp, WindowBars(top = 50.dp))
        val everything = Holds(link = true, pictures = true, sound = true)
        val layout = halfPhone.layout(everything.ui())

        // Back, Undo, Present and the map's menu, then the idea's buttons that don't wait in the menu, with the line after them.
        val shown = 5 - layout.topBarMenu.size
        val bar = 8.dp + 48.dp * 4 + (if (shown > 0) 48.dp * shown + 13.dp else 0.dp)

        assertTrue(layout.short)
        assertTrue("The top bar takes $bar of ${halfPhone.width}, leaving the breadcrumbs ${halfPhone.width - bar}", halfPhone.width - bar >= 96.dp)

        // What waits goes in the map's menu, which the bar has already: its sound, its link, then what it holds.
        assertEquals(setOf(ToolbarAction.Sound, ToolbarAction.FollowLink, ToolbarAction.Details), layout.topBarMenu)
    }

    @Test
    fun `buttons give way only as far as they must, with room for the menu's own button`() {
        val buttons = listOf(ToolbarAction.Outline, ToolbarAction.Search, ToolbarAction.View, ToolbarAction.Details, ToolbarAction.Edit)

        assertEquals(emptySet<ToolbarAction>(), givingWay(buttons, 240.dp))

        // One too many: two wait, as the menu's button takes the room of one.
        assertEquals(setOf(ToolbarAction.View, ToolbarAction.Outline), givingWay(buttons, 239.dp))

        // In the top bar, whose menu is there already, one.
        assertEquals(setOf(ToolbarAction.View), givingWay(buttons, 239.dp, menuButton = false))

        // No room at all: everything waits in the menu.
        assertEquals(buttons.toSet(), givingWay(buttons, 0.dp))
    }

    /**
     * How long the toolbar is, as Material lays it out: its padding, the + and
     * the gap before it on a map that can change, and 48 dp for each button
     * an idea holding all the map holds has in it, the menu's included, with
     * the line before the idea's buttons.
     */
    private fun toolbarLength(layout: MapLayout, holds: Holds, changeable: Boolean): Dp {
        val tools = listOfNotNull(
            ToolbarAction.Outline,
            ToolbarAction.Search,
            ToolbarAction.View,
            ToolbarAction.Style.takeIf { layout.styleInToolbar && changeable },
            ToolbarAction.Assistant.takeIf { holds.assistant },
        )
        val ideaButtons = listOfNotNull(
            ToolbarAction.FollowLink.takeIf { holds.link },
            ToolbarAction.Media.takeIf { holds.pictures },
            ToolbarAction.Sound.takeIf { holds.sound },
            ToolbarAction.Details,
            ToolbarAction.Edit.takeIf { changeable },
        )
        val shown = (tools + ideaButtons).filter { it !in layout.toolbarMenu }
        val menu = if (layout.toolbarMenu.isEmpty()) 0 else 1
        val line = if (shown.any { it in ideaButtons }) 13.dp else 0.dp

        return 16.dp + (if (changeable) 64.dp else 0.dp) + 48.dp * (shown.size + menu) + line
    }

    /** How long the rail is on a short screen: the map's tools, the menu's button with what waits in it, and the +. */
    private fun railLength(layout: MapLayout, holds: Holds): Dp {
        val tools = listOfNotNull(ToolbarAction.Outline, ToolbarAction.Search, ToolbarAction.View, ToolbarAction.Assistant.takeIf { holds.assistant })
        val shown = tools.count { it !in layout.toolbarMenu }
        val menu = if (layout.toolbarMenu.isEmpty()) 0 else 1

        return 16.dp + 64.dp + 48.dp * (shown + menu)
    }

    /**
     * What a map holds that the toolbar has buttons for: an idea linking to
     * another map, a picture, a sound, and the assistant connected. Its idea
     * in focus, Porto, holds them all, and a note.
     */
    private data class Holds(val link: Boolean = false, val pictures: Boolean = false, val sound: Boolean = false, val assistant: Boolean = false) {
        fun ui(open: MapUi = MapUi(), changeable: Boolean = true): MapUi {
            val porto = MapNode(
                "porto",
                "Porto",
                parentId = "cities",
                note = "Port wine",
                link = if (link) "orbit:lisbon" else null,
                image = if (pictures) Media("porto.jpg") else null,
                audio = if (sound) Media("fado.m4a") else null,
            )
            val map = MapState("Cities", listOf(MapNode("cities", "Cities"), porto), path = listOf("cities", "porto"))

            return open.copy(map = map, readOnly = if (changeable) null else ReadOnly.Deleted)
        }

        override fun toString() = listOfNotNull("a link".takeIf { link }, "pictures".takeIf { pictures }, "sounds".takeIf { sound }, "the assistant".takeIf { assistant })
            .ifEmpty { listOf("nothing") }
            .joinToString(", ", prefix = "a map with ")

        companion object {
            /** Each of the sixteen ways a map can hold a link, pictures, sounds and the assistant, or not. */
            fun every(): List<Holds> = (0 until 16).map { bits -> Holds(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0) }
        }
    }

    private class Screen(val width: Dp, val height: Dp, val bars: WindowBars = WindowBars()) {
        fun layout(ui: MapUi, fieldOver: Boolean = false, assistant: Boolean = false): MapLayout = mapLayout(width, height, ui, fieldOver, assistant, bars)

        override fun toString() = "a screen $width by $height"
    }
}
