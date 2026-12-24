package com.hyuchia.orbit.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.R
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.ANCHOR_KEY
import com.hyuchia.orbit.data.Backlink
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.home.MapThumbnail
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.privacy.CountsOverTheMap
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.privacy.coverTitle
import com.hyuchia.orbit.privacy.privateSheetProperties
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.ListRow
import kotlinx.serialization.json.JsonPrimitive

/** The links of `backlinks` by the map they're on, the maps in their order. */
internal fun bySource(backlinks: List<Backlink>): List<List<Backlink>> = backlinks.groupBy { it.mapId }.values.toList()

/**
 * This map's ideas by their anchors, which the links to them name: of ideas
 * that share one, the first in reading order (`nodes`' order), the one a
 * link to it lands on ([com.hyuchia.orbit.data.MapLinks.resolve]).
 */
internal fun anchoredIdeas(nodes: List<MapNode>): Map<String, MapNode> =
    nodes.mapNotNull { node -> (node.attrs?.get(ANCHOR_KEY) as? JsonPrimitive)?.content?.let { it to node } }.distinctBy { it.first }.toMap()

/**
 * "Linked from": the ideas on other maps that link to this one, or to its
 * ideas, in a sheet, by the map they're on, each saying where it leads here.
 * A locked private map shows only its cover, once. Picking one opens its map
 * at that idea, in this one's place ([MapViewModel.openBacklink]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BacklinksSheet(model: MapViewModel, ui: MapUi, onDismiss: () -> Unit) {
    val container = LocalContext.current.container
    val backlinks by model.backlinks.collectAsStateWithLifecycle()
    val summaries by container.maps.maps.collectAsStateWithLifecycle()
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val sources = remember(backlinks) { backlinks?.let(::bySource) }
    val maps = remember(summaries) { summaries.orEmpty().associateBy { it.id } }
    val anchored = remember(ui.map) { anchoredIdeas(ui.map?.nodes.orEmpty()) }
    // Unlocked private maps' names and pictures show here: Recents gets no picture of them.
    PrivateOnScreen(backlinks.orEmpty().any { !it.locked && maps[it.mapId]?.metadata?.isPrivate == true })

    fun open(backlink: Backlink) {
        onDismiss()
        model.openBacklink(backlink)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, properties = privateSheetProperties()) {
        EscapeCloses(onDismiss)
        // A window of its own, naming maps and ideas: a lock covers it.
        CountsOverTheMap()

        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            SheetHeader(stringResource(R.string.links_linked_from), onClose = onDismiss)

            when {
                sources == null -> Waiting()
                sources.isEmpty() -> Empty(stringResource(R.string.links_nothing_links_here), stringResource(R.string.links_nothing_links_here_body))
                else -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), modifier = Modifier.weight(1f, fill = false)) {
                    items(sources, key = { it.first().mapId }) { links ->
                        Source(links, maps[links.first().mapId], anchored, ::open)
                    }
                }
            }
        }
    }
}

/**
 * One map's links here, together, as Material 3 Expressive groups a list:
 * the map, as Home shows it, then each of its ideas that links here, saying
 * where it leads. A locked private map is its cover alone.
 */
@Composable
private fun Source(links: List<Backlink>, map: MapSummary?, anchored: Map<String, MapNode>, onOpen: (Backlink) -> Unit) {
    val first = links.first()

    // A step up from the sheet's own color, so each map's links read as one group.
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column {
            if (first.locked) {
                ListRow(
                    headline = { Text(coverTitle(first.cover), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supporting = { Text(stringResource(R.string.links_backlink_locked)) },
                    leading = { CoverMark(first.cover?.icon) },
                    // Its cover's emoji in front, the lock after it; without one, the lock in front says it alone.
                    trailing = if (first.cover?.icon.isNullOrBlank()) {
                        null
                    } else {
                        { Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.private_badge), modifier = Modifier.size(18.dp)) }
                    },
                    modifier = Modifier.clickable { onOpen(first) },
                )

                return@Column
            }

            SourceMap(first, map)
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            links.forEach { link -> SourceIdea(link, anchored, onOpen) }
        }
    }
}

/** The map links come from, as the picker shows maps: its picture and its name. */
@Composable
private fun SourceMap(link: Backlink, map: MapSummary?) {
    val context = LocalContext.current

    ListRow(
        headline = { Text(link.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leading = {
            val frame = Modifier.width(60.dp).height(40.dp).clip(RoundedCornerShape(10.dp))

            if (map != null && !map.unreadable) {
                MapThumbnail(id = map.id, pictureKey = map.pictureKey, style = map.outline.style, branches = map.outline.branches, modifier = frame) { context.container.maps.read(map.id) }
            } else {
                Box(frame)
            }
        },
        trailing = if (map?.metadata?.isPrivate == true) {
            { Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.private_badge), modifier = Modifier.size(18.dp)) }
        } else {
            null
        },
    )
}

/** An idea that links here, by its name, and where here it leads: this map, or one of its ideas. Picked, its map opens at it. */
@Composable
private fun SourceIdea(link: Backlink, anchored: Map<String, MapNode>, onOpen: (Backlink) -> Unit) {
    val untitled = stringResource(R.string.common_untitled)
    val target = link.to?.let { anchored[it] }?.label

    val where = when {
        link.inNote && target != null -> stringResource(R.string.links_backlink_note_to_idea, target)
        link.inNote -> stringResource(R.string.links_backlink_note_to_map)
        target != null -> stringResource(R.string.links_backlink_to_idea, target)
        else -> stringResource(R.string.links_backlink_to_map)
    }

    ListRow(
        headline = { Text(link.ideaName?.takeIf { it.isNotBlank() } ?: untitled, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supporting = { Text(where, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leading = { ChoiceMark(if (link.inNote) Icons.AutoMirrored.Outlined.Notes else Icons.Outlined.Link) },
        modifier = Modifier.clickable { onOpen(link) },
    )
}

/** A locked private map's mark: its cover's emoji in a tonal circle, or a lock. */
@Composable
private fun CoverMark(icon: String?) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            if (icon.isNullOrBlank()) {
                Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.private_badge), modifier = Modifier.size(20.dp))
            } else {
                Text(icon, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
