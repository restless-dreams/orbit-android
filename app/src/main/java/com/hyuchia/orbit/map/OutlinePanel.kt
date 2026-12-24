package com.hyuchia.orbit.map

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.rememberWords
import com.hyuchia.orbit.theme.parseCssColor
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.WavyProgress
import com.hyuchia.orbit.ui.rememberTimeWords
import kotlinx.serialization.json.JsonPrimitive
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/** How far an outline row is indented for each level it's under the map's center. */
private val OutlineStep = 18.dp

/** What an outline row has beside its name, whatever its level: the list's sides, its fold button, dot, checkbox and their gaps. */
private val OutlineRowFixed = 150.dp

/** The least an outline row leaves its name, however deep it is: enough for a word or two on each of its two lines. */
private val OutlineNameWidth = 120.dp

/**
 * The map as a native list: every idea, its color and status, with checkboxes
 * to tick tasks off and progress for each branch. Tap a row to fly there; it
 * is also how screen readers and keyboards get around the map. On a map that
 * can only be looked at, rows open no editor and checkboxes only show.
 */
@Composable
fun OutlinePanel(model: MapViewModel, ui: MapUi, sheet: Boolean, outline: MapOutline) {
    val nodes = ui.map?.nodes.orEmpty()
    val untitled = stringResource(R.string.common_untitled)
    val fallbackColor = MaterialTheme.colorScheme.primaryContainer.toArgb()

    val actions = OutlineActions(
        onDismiss = { model.show(null) },
        onFocus = { node -> model.focus(node.id, point = true) },
        onEdit = { node -> model.show(Panel.Editor(node.id)) },
        onCheck = { node, checked -> model.update(node.id, "status", JsonPrimitive(if (checked) "done" else "todo")) },
        onDragOut = { view, node ->
            val started = model.drops.canDragOut && startIdeaDrag(view, model.id, nodes, node.id, untitled, parseCssColor(node.drawnColor)?.toArgb() ?: fallbackColor)

            if (started) {
                model.drops.wentOut()
            }

            started
        },
    )

    OutlinePanel(ui, sheet, outline, actions)
}

/**
 * The outline while its panel is open, kept above the panel: the ideas
 * folded in it, where its list is, and the idea in focus it last showed. The
 * panel moves between a sheet over the map and the map's side as a phone or
 * tablet turns, and is made anew there: the outline stays as it was.
 */
@Stable
class MapOutline internal constructor(folded: Collection<String> = emptyList(), val place: ListPlace = ListPlace(), shownSun: String? = null) {
    /** The ideas folded, their own ideas out of the list, by id. */
    val folded: SnapshotStateMap<String, Boolean> = mutableStateMapOf<String, Boolean>().apply { folded.forEach { put(it, true) } }

    /** The idea in focus the list last brought into view, or null before it has. */
    internal var shownSun: String? = shownSun

    companion object {
        /** Keeps the folds, where the list is and the idea it showed when the activity is made again. */
        val Saver: Saver<MapOutline, Any> = listSaver(
            save = { listOf(ArrayList(it.folded.filterValues { folded -> folded }.keys), it.place.index, it.place.offset, it.shownSun) },
            restore = {
                @Suppress("UNCHECKED_CAST")
                MapOutline(it[0] as List<String>, ListPlace(it[1] as Int, it[2] as Int), it[3] as String?)
            },
        )
    }
}

/** The map's outline, for its panel ([OutlinePanel]): a new one each time it opens (`open`). */
@Composable
fun rememberMapOutline(open: Boolean): MapOutline = rememberSaveable(open, saver = MapOutline.Saver) { MapOutline() }

/**
 * What the outline's rows do, to the map: close the panel, fly to an idea,
 * open its editor, tick it off, and drag it out of the outline (true once
 * the drag has started).
 */
internal class OutlineActions(
    val onDismiss: () -> Unit,
    val onFocus: (MapNode) -> Unit,
    val onEdit: (MapNode) -> Unit,
    val onCheck: (MapNode, Boolean) -> Unit,
    val onDragOut: (View, MapNode) -> Boolean,
)

/** The outline's panel, as a sheet over the map or beside it (`sheet` false), with what's kept of it in `outline`. */
@Composable
internal fun OutlinePanel(ui: MapUi, sheet: Boolean, outline: MapOutline, actions: OutlineActions) {
    val nodes = ui.map?.nodes.orEmpty()
    val progress = ui.progress
    val locale = LocalConfiguration.current.locales[0]
    val words = rememberWords()
    // One for the list: each idea's date is written with it, against the time now, moved on as one comes due.
    val timeWords = rememberTimeWords()
    val now = rememberDatesNow(nodes, timeWords.zone)
    val folded = outline.folded

    val hidden = remember(nodes, folded.toMap()) {
        val hiddenIds = mutableSetOf<String>()

        nodes.forEach { node ->
            val parent = node.parentId

            if (parent != null && (parent in hiddenIds || folded[parent] == true)) {
                hiddenIds += node.id
            }
        }

        hiddenIds
    }

    val visible = nodes.filter { it.id !in hidden }
    // Beside the map on a tablet, the list starts afresh once the panes stop moving (see PaneListState). Moved between
    // a sheet and the map's side, it starts where it was.
    val pane = rememberPaneListState(outline.place)
    val sunId = ui.sun?.id

    // The idea in focus is in view as the outline opens, and comes into view each time it changes; the outline moved
    // with the screen turning leaves its list where it was.
    LaunchedEffect(sunId) {
        val index = visible.indexOfFirst { it.id == sunId }
        val opening = outline.shownSun == null

        if (!opening && outline.shownSun == sunId) {
            return@LaunchedEffect
        }

        outline.shownSun = sunId

        if (index < 0) {
            return@LaunchedEffect
        }

        val list = pane.list

        if (opening) {
            if (index > 2) {
                list.scrollToItem(index - 2)
            }
        } else if (!list.showsWhole(index)) {
            list.animateScrollToItem((index - 2).coerceAtLeast(0))
        }
    }

    val total = nodes.firstOrNull()?.let { progress.under(it) }
    val changeable = ui.readOnly == null

    PanelFrame(title = stringResource(R.string.common_outline), sheet = sheet, onDismiss = actions.onDismiss, partial = true, scrim = false) {
        if (total != null && total.total > 0) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    GoalNumbers.progress(total, words, locale),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                WavyProgress(progress = { total.share.toFloat() }, modifier = Modifier.fillMaxWidth())
            }
        }

        key(pane.list) {
            // Each level indents its rows a step, as deep as leaves their names a column to read in, on a phone's sheet as
            // beside the map: deeper rows say their level instead.
            BoxWithConstraints {
                val levels = outlineLevels(maxWidth, LocalDensity.current.fontScale)

                LazyColumn(state = pane.list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp), modifier = Modifier.paneList(pane)) {
                    items(visible, key = { it.id }) { node ->
                        OutlineRow(
                            node = node,
                            levels = levels,
                            current = node.id == sunId,
                            folded = folded[node.id] == true,
                            under = progress.under(node),
                            ring = progress.followsItsIdeas(node),
                            date = shownDate(node, timeWords, now),
                            onFold = { folded[node.id] = !(folded[node.id] ?: false) },
                            onOpen = {
                                if (sheet) {
                                    actions.onDismiss()
                                }

                                actions.onFocus(node)
                            },
                            // A map that can only be looked at has no editor to open, and its to-dos stay as they are.
                            onEdit = if (changeable) ({ actions.onEdit(node) }) else null,
                            onCheck = if (changeable) ({ checked -> actions.onCheck(node, checked) }) else null,
                            onDragOut = { view ->
                                val started = actions.onDragOut(view, node)

                                // A sheet is a window over the map: it steps aside, so the idea can land on the map as well as in another app.
                                if (started && sheet) {
                                    actions.onDismiss()
                                }

                                started
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * How many levels an outline `width` wide indents its rows by, a step each,
 * leaving every row's name its column ([OutlineNameWidth], as much wider as
 * the phone's text is larger, `fontScale`): two at least.
 */
internal fun outlineLevels(width: Dp, fontScale: Float = 1f): Int =
    ((width - OutlineRowFixed - OutlineNameWidth * fontScale.coerceAtLeast(1f)) / OutlineStep).toInt().coerceAtLeast(2)

/**
 * A row of the outline. Tapped, it flies to its idea; held, it lifts, as an
 * idea does on the map: let go, its editor opens (`onEdit`, none on a map
 * that can only be looked at), and moved on, the idea is dragged out to
 * other apps (or back onto the map, into another idea). It's indented a step
 * for each of its idea's levels up to `levels`; deeper, it says its level.
 */
@Composable
private fun OutlineRow(
    node: MapNode,
    levels: Int,
    current: Boolean,
    folded: Boolean,
    under: Rollup,
    ring: Boolean,
    date: ShownDate?,
    onFold: () -> Unit,
    onOpen: () -> Unit,
    onEdit: (() -> Unit)?,
    onCheck: ((Boolean) -> Unit)?,
    onDragOut: (View) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val done = node.isDone
    val goal = remember(node) { Goal.of(node) }
    val locale = LocalConfiguration.current.locales[0]
    val words = rememberWords()
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    var lifted by remember { mutableStateOf(false) }
    val lift by animateFloatAsState(if (lifted) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow), label = "lift")
    val edit by rememberUpdatedState(onEdit)
    val dragOut by rememberUpdatedState(onDragOut)
    // A press on the fold's button is the button's: held, it shows its hint, rather than lifting the idea to edit it.
    var pressOnFold by remember { mutableStateOf(false) }

    val textColor = when {
        current -> colors.onSecondaryContainer
        done -> colors.onSurfaceVariant
        else -> colors.onSurface
    }

    val mutedColor = if (current) colors.onSecondaryContainer.copy(alpha = 0.78f) else colors.onSurfaceVariant
    val editLabel = stringResource(R.string.common_edit)

    val ideas = when {
        node.childCount == 0 -> null
        folded -> pluralStringResource(R.plurals.map_folded_ideas, node.childCount, node.childCount)
        else -> pluralStringResource(R.plurals.map_ideas, node.childCount, node.childCount)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            // Lifted, it rises off the list, as an idea held on the map does.
            .graphicsLayer {
                scaleX = 1f + 0.02f * lift
                scaleY = 1f + 0.02f * lift
                shadowElevation = 8.dp.toPx() * lift
                shape = RoundedCornerShape(16.dp)
                clip = true
            }
            .background(
                when {
                    lifted -> colors.surfaceContainerHighest
                    current -> colors.secondaryContainer
                    else -> Color.Transparent
                },
            )
            .clickable(onClickLabel = stringResource(R.string.map_fly_to_it), onClick = onOpen)
            .pointerInput(node.id) {
                liftThenDrag(
                    onLift = { up ->
                        lifted = up

                        if (up) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        }
                    },
                    onLetGo = { edit?.invoke() },
                    onDragOut = { dragOut(view) },
                    ours = { !pressOnFold.also { pressOnFold = false } },
                )
            }
            .semantics {
                if (ideas != null) {
                    stateDescription = ideas
                }

                onEdit?.let { open ->
                    onLongClick(label = editLabel) {
                        open()
                        true
                    }

                    customActions = listOf(CustomAccessibilityAction(editLabel) { open(); true })
                }
            }
            .padding(end = 4.dp),
    ) {
        val indent = OutlineStep * minOf(node.depth, levels)

        if (node.depth > levels) {
            // Deeper than the row can go and keep its name: its level, where its indent ends.
            Box(Modifier.widthIn(min = indent), contentAlignment = Alignment.CenterEnd) { OutlineLevel(node.depth, locale) }
        } else {
            Spacer(Modifier.size(indent, 0.dp))
        }

        if (node.childCount > 0) {
            val fold = stringResource(if (folded) R.string.map_show_its_ideas else R.string.map_fold_its_ideas)

            Hint(fold) {
                // The button hears a press before the row does, and tells the row the press is its own.
                val heard = Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        pressOnFold = true
                    }
                }

                IconButton(onClick = onFold, modifier = Modifier.size(48.dp).then(heard)) {
                    Icon(if (folded) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Filled.KeyboardArrowDown, contentDescription = fold)
                }
            }
        } else {
            Spacer(Modifier.size(48.dp))
        }

        NodeDot(node, 14.dp)
        Spacer(Modifier.size(12.dp))

        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(
                node.label,
                style = if (node.depth == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                fontWeight = if (node.depth <= 1) FontWeight.SemiBold else null,
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val details = listOfNotNull(
                // A goal without a target that follows the ideas under it shows their share instead, as its ring does.
                goal?.takeIf { it.target != null || under.total == 0 }?.let { GoalNumbers.brief(it, words, locale) },
                under.takeIf { ring && it.total > 0 }?.let { NumberFormat.getPercentInstance(locale).format((it.share * 100).roundToInt() / 100.0) },
                under.takeIf { it.total > 0 }?.let { pluralStringResource(R.plurals.map_done_of_total, it.finished, it.finished, it.total) },
                // A status that isn't a to-do's, such as "primary key", is a label: it reads with the tags.
                node.shownStatus?.takeIf { !node.isToDo }?.let { statusLabel(it) },
                node.tags.takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" },
                node.note?.lineSequence()?.map { it.trim().trimStart('#', '>', '-', '*', ' ') }?.firstOrNull { it.isNotEmpty() },
            )

            // Its date first, past and not done in the error color, saying so in words too.
            val dateText = date?.let { if (it.overdue) stringResource(R.string.map_date_overdue_label, it.text) else it.text }

            if (dateText != null || details.isNotEmpty()) {
                val line = buildAnnotatedString {
                    if (date != null && dateText != null) {
                        withStyle(SpanStyle(color = if (date.overdue) colors.error else mutedColor, fontWeight = if (date.overdue) FontWeight.SemiBold else null)) {
                            append(dateText)
                        }

                        if (details.isNotEmpty()) {
                            append(" · ")
                        }
                    }

                    append(details.joinToString(" · "))
                }

                Text(line, style = MaterialTheme.typography.bodySmall, color = mutedColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (node.isToDo) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                // On a map that can only be looked at, it shows whether the to-do is done, and takes no tap.
                Checkbox(checked = done, onCheckedChange = { checked -> onCheck?.invoke(checked) }, enabled = onCheck != null)
            }
        } else if (goal?.target != null) {
            // A goal's ring, as on the map: a check once it's reached.
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (goal.reached) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = stringResource(R.string.map_reached), tint = colors.primary)
                } else {
                    val ofTheWay = stringResource(R.string.map_of_the_way, GoalNumbers.percent(goal, locale))
                    CircularProgressIndicator(
                        progress = { goal.share.toFloat() },
                        strokeWidth = 3.dp,
                        modifier = Modifier
                            .size(22.dp)
                            .semantics { contentDescription = ofTheWay },
                    )
                }
            }
        }
    }
}

/** The level of an idea deeper than its outline row can indent, as a small badge: "Level 24" to screen readers. */
@Composable
private fun OutlineLevel(depth: Int, locale: Locale) {
    val said = stringResource(R.string.map_outline_level, depth)

    Text(
        NumberFormat.getIntegerInstance(locale).format(depth),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .padding(end = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .semantics { contentDescription = said },
    )
}
