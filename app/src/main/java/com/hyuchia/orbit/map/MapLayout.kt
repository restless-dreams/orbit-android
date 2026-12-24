package com.hyuchia.orbit.map

import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.map.ToolbarAction.Assistant
import com.hyuchia.orbit.map.ToolbarAction.Details
import com.hyuchia.orbit.map.ToolbarAction.Edit
import com.hyuchia.orbit.map.ToolbarAction.FollowLink
import com.hyuchia.orbit.map.ToolbarAction.Media
import com.hyuchia.orbit.map.ToolbarAction.Outline
import com.hyuchia.orbit.map.ToolbarAction.Search
import com.hyuchia.orbit.map.ToolbarAction.Sound
import com.hyuchia.orbit.map.ToolbarAction.Style
import com.hyuchia.orbit.map.ToolbarAction.View
import com.hyuchia.orbit.ui.MinimumMapWidth
import com.hyuchia.orbit.ui.WideScreen
import com.hyuchia.orbit.ui.isShort

/** A panel beside the map is this wide; [MapLayout.wide] says when one goes beside it. */
internal val SidePanelWidth = 380.dp

/** The map's text, beside the map, is wider than a panel by up to this much, as far as the map keeps its width ([MapLayout.sourceWidth]). */
internal val SourceExtraWidth = 80.dp

/** A button in the toolbar takes this much of its length, its menu's (⋮) too, and so does one in the top bar. */
private val ToolbarButtonWidth = 48.dp

/** Material's floating toolbar keeps this much room inside its ends, both together. */
private val ToolbarPadding = 16.dp

/** The + after the toolbar takes this much of its length, with the gap before it: the smallest of Material's sizes for it, as it is while the toolbar is open. */
private val ToolbarAddLength = 64.dp

/** The line between the map's tools and the idea's buttons, with the room at its sides. */
private val ToolbarDividerWidth = DividerDefaults.Thickness + 12.dp

/** The toolbar keeps at least this far from the ends of the map's edge it floats over. */
private val ToolbarEdge = 4.dp

/** The top bar's room at its ends, both together, outside Back and the map's menu. */
private val TopBarPadding = 8.dp

/**
 * What a short screen's top bar holds besides the idea's buttons, Present
 * aside: Back, Undo and the map's menu. Redo, once something's undone, and
 * the TV being cast to take from the breadcrumbs' room ([BreadcrumbsLeast]).
 */
private val TopBarButtons = ToolbarButtonWidth * 3

/** Present, with its name, at its longest in the app's languages (Apresentar). */
private val LabeledPresentLength = 160.dp

/** On a short screen the way to the idea, in the top bar's title, keeps at least this much room. */
private val BreadcrumbsLeast = 96.dp

/** From this width the top bar's Present button says its name, and the bar has room for Redo and the lock ([MapLayout.roomyTopBar]). */
private val LabeledPresentWidth = 600.dp

/**
 * How the map's screen lays itself out, for a screen of its size and what's
 * open on it: what stands beside the map, what goes over it, and where the
 * tools go ("Phones and tablets, both ways up" in AGENTS.md).
 */
internal data class MapLayout(
    /** A phone on its side: the map's tools stand in a rail at its side, and the idea's buttons join the top bar. */
    val short: Boolean,

    /** Room for a panel or the map's text beside the map, rather than over or under it. */
    val wide: Boolean,

    /** Style and layout has a button in the toolbar, rather than a place in the map's menu. */
    val styleInToolbar: Boolean,

    /**
     * The toolbar's buttons that wait in its menu (⋮), for want of room for
     * them all: the rail's, on a short screen. None while they all fit.
     */
    val toolbarMenu: Set<ToolbarAction>,

    /** On a short screen, the idea's buttons that wait in the map's menu, for want of room for them in the top bar. */
    val topBarMenu: Set<ToolbarAction>,

    /** A sheet that stops halfway over the map lifts the map into the room above it. */
    val lifted: Boolean,

    /**
     * The map makes room for the keyboard: for a field on the map (a planet,
     * the + in an orbit), so it stays above the keyboard, and under a panel
     * that lifts the map, as a sheet or beside it, so the idea it's about
     * stays in view. A keyboard for a field anywhere else isn't the map's:
     * the search's (which keeps its own field above the keyboard, over the
     * map or beside it), the map's text, a sketch's description, or a sheet
     * or dialog over the map. The map stays as it is then, rather than being
     * drawn anew at another size as the keyboard comes up, just as the first
     * keys go in ([keyboardElsewhere] keeps it so until that keyboard goes).
     */
    val roomForKeyboard: Boolean,

    /** The map's text stands beside the map. */
    val sourceBeside: Boolean,

    /** The open panel stands beside the map, rather than over it as a sheet. */
    val panelBeside: Boolean,

    /** The open panel is a sheet over the map: one of the panels ([MapPanels]), not an idea's menu, and not beside the map. */
    val panelOver: Boolean,

    /**
     * How wide the map's text is beside the map, its divider left out: wider
     * than a panel where the map keeps its width beside it, and never
     * narrower than a panel.
     */
    val sourceWidth: Dp,

    /** How wide what stands beside the map is, its divider included, or none. */
    val beside: Dp,

    /** The breadcrumbs float over the map, rather than sit in the top bar: everywhere but a short screen, and while a path is made. */
    val crumbsOver: Boolean,

    /** The top bar's Present button says its name. */
    val labeledPresent: Boolean,

    /**
     * The top bar has room for Redo before anything is undone, and for a
     * private map's lock: a map a tablet's width has. A phone's, either way
     * up, and one a phone's width beside the list, leave that room to the
     * map's name.
     */
    val roomyTopBar: Boolean,
)

/**
 * A button the map's toolbar can hold, in the toolbar's order: the map's
 * tools, then the idea in focus's own.
 */
internal enum class ToolbarAction {
    Outline,
    Search,

    /** The orbit, or the whole map: whichever the map isn't showing. */
    View,

    Style,
    Assistant,

    /** Where the idea's link to another map goes. */
    FollowLink,

    /** Its picture, or its video. */
    Media,

    Sound,
    Details,
    Edit,
}

/**
 * What gives way first where the toolbar can't hold every button. Style and
 * layout goes first, to the map's menu: it changes how the map looks, not
 * where you are on it. The map's tools go before the idea's own buttons, as
 * the idea in focus is what's being looked at: the assistant first, which
 * every idea's long-press menu asks too, then the overview and the outline.
 * Of the idea's buttons, its sound goes first, which its long-press menu and
 * the small player play too; then its link, which its details follow too;
 * then what it holds, which a tap on what its planet shows opens; then its
 * picture. Search, the way to anything on the map, and the idea's editor
 * stay to the last.
 */
private val GivingWay = listOf(Style, Assistant, View, Outline, Sound, FollowLink, Details, Media, Search, Edit)

/**
 * What the system's bars and cutouts take of the window's edges, which the
 * map reaches under: its toolbar, its rail and its top bar keep clear of
 * them. `sides` is the left and the right together.
 */
internal data class WindowBars(val top: Dp = 0.dp, val bottom: Dp = 0.dp, val sides: Dp = 0.dp)

/**
 * Which of `buttons` wait in a menu, for want of room for them all in
 * `room`: none where they fit, or else the first to give way ([GivingWay]),
 * as many as leave room for the rest, and for the menu's own button where
 * one comes with it (`menuButton`; the top bar has its menu already).
 */
internal fun givingWay(buttons: List<ToolbarAction>, room: Dp, menuButton: Boolean = true): Set<ToolbarAction> {
    val fits = (room / ToolbarButtonWidth).toInt().coerceAtLeast(0)

    if (buttons.size <= fits) {
        return emptySet()
    }

    val kept = (fits - if (menuButton) 1 else 0).coerceAtLeast(0)
    return buttons.sortedBy(GivingWay::indexOf).take(buttons.size - kept).toSet()
}

/**
 * The map screen's layout on a screen `width` by `height`, with what `ui`
 * has open, and whether a sheet or dialog with a field of its own is open
 * over the map (`fieldOver`: an idea's icon being picked, the map's tags),
 * whether the toolbar has the assistant's button (`assistant`), and what the
 * system's `bars` take of the window's edges.
 * What stands beside the map leaves it at least a phone's width
 * ([MinimumMapWidth]), and the toolbar, which floats over the map, fits the
 * map's width beside it rather than the screen's: what doesn't fit waits in
 * its menu ([MapLayout.toolbarMenu]).
 */
@OptIn(ExperimentalMaterial3Api::class)
internal fun mapLayout(width: Dp, height: Dp, ui: MapUi, fieldOver: Boolean, assistant: Boolean = false, bars: WindowBars = WindowBars()): MapLayout {
    val short = isShort(height)
    val divider = DividerDefaults.Thickness
    val wide = width >= WideScreen || (width > height && width - SidePanelWidth - divider >= MinimumMapWidth)
    // The text takes what the map leaves, up to its own width: on a screen just wide enough for a panel, a panel's.
    val sourceWidth = (width - divider - MinimumMapWidth).coerceIn(SidePanelWidth, SidePanelWidth + SourceExtraWidth)
    val sourceBeside = ui.source != null && wide
    val panelBeside = wide && ui.panel.showsBeside()

    val beside = when {
        sourceBeside -> sourceWidth + divider
        panelBeside -> SidePanelWidth + divider
        else -> 0.dp
    }

    // The toolbar keeps room for every button an idea in focus has on this map, whichever is in focus, so none comes and
    // goes from it as the map is flown through: a link's where one idea links to another map, a picture's where one has a
    // picture or a video, a sound's where one has a sound. What an idea holds counts on every map, as most ideas hold a note.
    val changeable = ui.readOnly == null
    val tools = listOfNotNull(Outline, Search, View, Assistant.takeIf { assistant })
    val ideaButtons = listOfNotNull(FollowLink.takeIf { ui.hasMapLinks }, Media.takeIf { ui.hasMedia }, Sound.takeIf { ui.hasSounds }, Details, Edit.takeIf { changeable })

    // A map that can only be looked at has no + after its toolbar.
    val frame = ToolbarEdge * 2 + ToolbarPadding + if (changeable) ToolbarAddLength else 0.dp
    val toolbarRoom = width - beside - bars.sides - frame

    // Style and layout stays in the toolbar only where every other button fits beside it, as an idea's buttons do.
    val styleInToolbar = !short && givingWay(tools + Style + ideaButtons, toolbarRoom - ToolbarDividerWidth).isEmpty()

    val toolbarMenu = when {
        // The rail holds the map's tools alone, under the top bar.
        short -> givingWay(tools, height - bars.top - TopAppBarDefaults.TopAppBarExpandedHeight - bars.bottom - frame)
        styleInToolbar -> emptySet()
        ui.focused -> givingWay(tools + ideaButtons, toolbarRoom - ToolbarDividerWidth)

        // The whole map has no idea in focus, and its toolbar holds only the map's tools.
        else -> givingWay(tools, toolbarRoom)
    }

    // A short screen's top bar has the idea's buttons, which wait in the map's menu where they'd crowd out the way to the idea.
    val present = if (width >= LabeledPresentWidth) LabeledPresentLength else ToolbarButtonWidth
    val topBarRoom = width - bars.sides - TopBarPadding - TopBarButtons - present - ToolbarDividerWidth - BreadcrumbsLeast
    val topBarMenu = if (short) givingWay(ideaButtons, topBarRoom, menuButton = false) else emptySet()

    // Nothing is open over the map but an idea's menu, or a panel lifts the map to keep its idea in view; the assistant's
    // keyboard is its own field's, which it keeps above the keyboard itself.
    val panelMakesRoom = ui.panel == null || ui.panel is Panel.Menu || ui.panel.liftsMap() && ui.panel !is Panel.Assistant

    return MapLayout(
        short = short,
        wide = wide,
        styleInToolbar = styleInToolbar,
        toolbarMenu = toolbarMenu,
        topBarMenu = topBarMenu,
        lifted = !wide && ui.panel.liftsMap(),
        roomForKeyboard = panelMakesRoom && ui.source == null && !ui.sketching && !fieldOver,
        sourceBeside = sourceBeside,
        panelBeside = panelBeside,
        panelOver = ui.panel != null && ui.panel !is Panel.Menu && !panelBeside,
        sourceWidth = sourceWidth,
        beside = beside,
        crumbsOver = !short || ui.pathMaking,
        labeledPresent = width >= LabeledPresentWidth,
        roomyTopBar = width >= LabeledPresentWidth && !short,
    )
}

/**
 * Whether the keyboard that's up, or on its way up, came up for a field that
 * isn't the map's: it did `before`, or the map has no room for a keyboard now
 * ([MapLayout.roomForKeyboard]). The map keeps its size until that keyboard
 * has gone. As the search closes with the keyboard up, the map would
 * otherwise make room for it for a moment, while it still belongs to the
 * search's sheet, then grow back as it goes: drawn anew twice, just as it
 * flies to the idea found.
 */
internal fun keyboardElsewhere(before: Boolean, roomForKeyboard: Boolean, keyboardUp: Boolean): Boolean = when {
    !keyboardUp -> false
    !roomForKeyboard -> true
    else -> before
}

/** Sheets that stop halfway over the map, with the map lifted into the space above them. */
internal fun Panel?.liftsMap(): Boolean =
    this is Panel.Editor || this is Panel.Details || this is Panel.Outline || this is Panel.Style || this is Panel.History || this is Panel.Assistant

/** Panels that sit beside the map on wide screens; menus and exports stay over it. */
internal fun Panel?.showsBeside(): Boolean =
    this is Panel.Outline || this is Panel.Editor || this is Panel.Details || this is Panel.Search || this is Panel.Style || this is Panel.History || this is Panel.Assistant

/**
 * How far messages keep from the map screen's end, to sit over the map: what's
 * `beside` the map (a panel or its text, none for 0), less the bars at the
 * screen's end the scaffold keeps them from already (`scaffoldEnd`), and with
 * something beside, the room the `rail` takes at the map's side.
 */
internal fun besideRoom(beside: Dp, scaffoldEnd: Dp, rail: Dp): Dp = if (beside > 0.dp) (beside - scaffoldEnd).coerceAtLeast(0.dp) + rail else 0.dp

/**
 * How far a panel beside the map rises over the top bar, in pixels, to keep
 * the field in use in it clear of the keyboard, `gap` above it: the field
 * from `top` to `bottom` below the panel's top, with `room` of the panel
 * above the keyboard. On a phone on its side the keyboard takes most of the
 * height (261 dp of 411 on a Pixel), and leaves less room under the top bar
 * than the panel's title takes alone. The panel rises only as far as it
 * needs: up to the status bar, `topBar` above it, and on a smaller phone
 * under it too, as far as the field's own top reaching it.
 */
internal fun panelRise(top: Float, bottom: Float, room: Float, topBar: Float, gap: Float): Float =
    (bottom + gap - room).coerceIn(0f, (topBar + top).coerceAtLeast(0f))
