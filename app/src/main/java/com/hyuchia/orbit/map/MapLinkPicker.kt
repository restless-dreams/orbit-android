package com.hyuchia.orbit.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.R
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.IdeaPlace
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.home.MapThumbnail
import com.hyuchia.orbit.privacy.CountsOverTheMap
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.privacy.privateSheetProperties
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.ListRow
import com.hyuchia.orbit.ui.foldCase
import kotlinx.coroutines.launch

/**
 * The maps an idea of map `here` can link to, as Home shows them, newest
 * first: every map but this one and private maps that are locked, which
 * aren't listed at all (`hides`). Those with every word of `query` in their
 * title, tags or text.
 */
internal fun linkableMaps(maps: List<MapSummary>, here: String, hides: (MapSummary) -> Boolean, query: String = ""): List<MapSummary> {
    val words = foldCase(query).split(Regex("""\s+""")).filter { it.isNotEmpty() }

    return maps
        .filter { it.id != here && !hides(it) }
        .filter { map ->
            val title = foldCase(map.title)
            val text = foldCase(map.searchText)
            val tags = foldCase(map.outline.tags.joinToString("\n"))
            words.all { it in title || it in tags || it in text }
        }
        .sortedByDescending { it.modified }
}

/** A map's ideas to link to, its center aside (that's "The whole map"), with `query`'s words in their names. */
internal fun linkableIdeas(ideas: List<IdeaPlace>, query: String = ""): List<IdeaPlace> {
    val words = foldCase(query).split(Regex("""\s+""")).filter { it.isNotEmpty() }
    return ideas.filter { it.path.isNotEmpty() && words.all { word -> word in foldCase(it.name) } }
}

/** How many ideas a map has before the ideas' list gets a field to find one. */
private const val IDEAS_WITHOUT_SEARCH = 8

/**
 * Links idea `ideaName` to another map, or to an idea in it, in a sheet:
 * the maps first, found by a few words, then the one picked's "The whole
 * map" and its ideas, from its light reading (`ideas`; null when Orbit can't
 * read them). `link` makes the link, and the sheet closes once it's made, or
 * says why it wasn't, and lists the map's ideas again when they changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLinkPicker(
    ideaName: String,
    here: String,
    ideas: suspend (map: String) -> List<IdeaPlace>?,
    link: suspend (map: MapSummary, idea: IdeaPlace?) -> Linking,
    onDismiss: () -> Unit,
) {
    val container = LocalContext.current.container
    val summaries by container.maps.maps.collectAsStateWithLifecycle()
    val privacy by container.privateMaps.view.collectAsStateWithLifecycle()
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val maps = remember(summaries, privacy, query) { linkableMaps(summaries.orEmpty(), here, privacy::hides, query) }
    // A map picked that's gone, or locked meanwhile, takes the sheet back to the maps.
    val pickedMap = picked?.let { id -> summaries?.firstOrNull { it.id == id }?.takeUnless(privacy::hides) }
    // Unlocked private maps' names, pictures and ideas show here: Recents gets no picture of them.
    PrivateOnScreen(maps.any { it.metadata.isPrivate } || pickedMap?.metadata?.isPrivate == true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, properties = privateSheetProperties()) {
        EscapeCloses(onDismiss)
        // A window of its own, naming the idea and maps: a lock covers it.
        CountsOverTheMap()

        AnimatedContent(
            targetState = pickedMap,
            contentKey = { it?.id },
            transitionSpec = {
                val forward = targetState != null
                (fadeIn() + slideInHorizontally { width -> if (forward) width / 4 else -width / 4 }) togetherWith
                    (fadeOut() + slideOutHorizontally { width -> if (forward) -width / 4 else width / 4 })
            },
            label = "picker",
        ) { map ->
            if (map == null) {
                MapsToLink(ideaName, maps, loading = summaries == null, query = query, onQuery = { query = it }, onPick = { picked = it.id }, onDismiss = onDismiss)
            } else {
                IdeasToLink(map, ideas, link, onBack = { picked = null }, onDone = onDismiss)
            }
        }
    }
}

/** The maps to pick one from, with a field to find one. */
@Composable
private fun MapsToLink(
    ideaName: String,
    maps: List<MapSummary>,
    loading: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onPick: (MapSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
        SheetHeader(stringResource(R.string.links_link_idea_to_a_map, ideaName), onClose = onDismiss)
        FindField(query, onQuery, stringResource(R.string.links_find_a_map), Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(8.dp))

        when {
            loading -> Waiting()
            maps.isEmpty() && query.isBlank() -> Empty(stringResource(R.string.links_no_other_maps), stringResource(R.string.links_no_other_maps_body))
            maps.isEmpty() -> Empty(stringResource(R.string.links_no_maps_found, query.trim()), null)
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.weight(1f, fill = false)) {
                items(maps, key = { it.id }) { map -> MapToLink(map, onClick = { onPick(map) }) }
            }
        }
    }
}

/** A map to link to, as Home shows it: its picture, its name and its tags. */
@Composable
private fun MapToLink(map: MapSummary, onClick: () -> Unit) {
    val context = LocalContext.current
    val tags = map.outline.tags

    ListRow(
        headline = { Text(map.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supporting = if (map.unreadable) {
            // Orbit only shows a map it can't read all of, and writes nothing into it: nothing can link to it until its text is fixed.
            { Text(stringResource(R.string.links_map_unreadable), color = MaterialTheme.colorScheme.error) }
        } else if (tags.isEmpty()) {
            null
        } else {
            {
                val said = stringResource(R.string.ui_tags_list, tags.joinToString(", "))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.clearAndSetSemantics { contentDescription = said },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null, modifier = Modifier.size(14.dp))
                    Text(tags.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        leading = {
            val frame = Modifier
                .width(72.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))

            if (map.unreadable) {
                Box(frame.background(MaterialTheme.colorScheme.errorContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = stringResource(R.string.home_unreadable_map_file), tint = MaterialTheme.colorScheme.onErrorContainer)
                }
            } else {
                MapThumbnail(id = map.id, pictureKey = map.pictureKey, style = map.outline.style, branches = map.outline.branches, modifier = frame) { context.container.maps.read(map.id) }
            }
        },
        trailing = if (map.metadata.isPrivate) {
            { Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.private_badge), modifier = Modifier.size(18.dp)) }
        } else {
            null
        },
        headlineColor = if (map.unreadable) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.clickable(enabled = !map.unreadable, onClick = onClick),
    )
}

/**
 * The map picked: the whole of it, or one of its ideas, found by a few
 * words when it has many. While the link is made, the choice made shows it;
 * a link that wasn't made says why above them.
 */
@Composable
private fun IdeasToLink(
    map: MapSummary,
    ideas: suspend (map: String) -> List<IdeaPlace>?,
    link: suspend (map: MapSummary, idea: IdeaPlace?) -> Linking,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // Read again when the map changed since, as its ideas are picked again.
    var reading by remember { mutableIntStateOf(0) }
    val read by produceState<IdeasRead>(IdeasRead.Reading, map.id, reading) { value = IdeasRead.Read(ideas(map.id)) }
    var query by rememberSaveable(map.id) { mutableStateOf("") }
    // The choice being linked: the whole map (an empty path), or an idea.
    var linking by remember { mutableStateOf<List<Int>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun pick(idea: IdeaPlace?) {
        if (linking != null) {
            return
        }

        linking = idea?.path ?: emptyList()
        problem = null

        scope.launch {
            when (val made = link(map, idea)) {
                Linking.Made -> onDone()
                is Linking.NotMade -> {
                    problem = made.why.text(resources)

                    if (made.pickAgain) {
                        reading++
                    }
                }
            }

            linking = null
        }
    }

    Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
        SheetHeader(map.title, onBack = onBack)

        AnimatedVisibility(problem != null) {
            problem?.let { Problem(it) }
        }

        val listed = (read as? IdeasRead.Read)?.ideas

        // A map whose ideas Orbit can't read can't be linked to at all: the whole map can't either. While they're read, it's
        // offered as it most likely is (making the link reads the map again anyway), so it doesn't flash dim.
        val readable = read == IdeasRead.Reading || (read as? IdeasRead.Read)?.ideas != null
        val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)

        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.weight(1f, fill = false)) {
            item(key = "whole") {
                ListRow(
                    headline = { Text(stringResource(R.string.links_the_whole_map)) },
                    supporting = { Text(stringResource(R.string.links_the_whole_map_body), color = if (readable) Color.Unspecified else dim) },
                    leading = { ChoiceMark(Icons.Outlined.Hub) },
                    trailing = if (linking?.isEmpty() == true) ({ LoadingIndicator(Modifier.size(32.dp)) }) else null,
                    headlineColor = if (readable) MaterialTheme.colorScheme.onSurface else dim,
                    modifier = Modifier.clickable(enabled = linking == null && readable) { pick(null) },
                )
            }

            item(key = "ideas") {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Text(
                    stringResource(R.string.links_or_one_of_its_ideas),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp).semantics { heading() },
                )

                if (listed != null && linkableIdeas(listed).size > IDEAS_WITHOUT_SEARCH) {
                    FindField(query, { query = it }, stringResource(R.string.map_find_an_idea), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp))
                }
            }

            when (val now = read) {
                IdeasRead.Reading -> item(key = "reading") { Waiting() }
                is IdeasRead.Read -> {
                    val shown = now.ideas?.let { linkableIdeas(it, query) }

                    when {
                        now.ideas == null -> item(key = "unreadable") { Empty(stringResource(R.string.links_ideas_unreadable), null) }
                        now.ideas.none { it.path.isNotEmpty() } -> item(key = "none") { Empty(stringResource(R.string.links_no_ideas_yet), null) }
                        shown.isNullOrEmpty() -> item(key = "unfound") { Empty(stringResource(R.string.links_no_ideas_found, query.trim()), null) }
                        else -> items(shown, key = { it.path.joinToString("/") }) { idea ->
                            ListRow(
                                headline = { Text(idea.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                leading = {
                                    // Ideas further out stand further in, as the outline has them.
                                    Spacer(Modifier.width((12 * (idea.path.size - 1).coerceAtMost(6)).dp))
                                    Box(Modifier.size(12.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f + 0.5f / idea.path.size), CircleShape))
                                },
                                trailing = if (linking == idea.path) ({ LoadingIndicator(Modifier.size(32.dp)) }) else null,
                                modifier = Modifier.clickable(enabled = linking == null) { pick(idea) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A map's ideas as they're read: still being read, or read (null when Orbit can't read them). */
private sealed interface IdeasRead {
    data object Reading : IdeasRead
    data class Read(val ideas: List<IdeaPlace>?) : IdeasRead
}

/** The sheet's title, with the way back to the maps, or the way to close it. */
@Composable
internal fun SheetHeader(title: String, onBack: (() -> Unit)? = null, onClose: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = if (onBack != null) 8.dp else 24.dp, end = 8.dp, bottom = 8.dp),
    ) {
        onBack?.let { back ->
            val label = stringResource(R.string.common_back)

            Hint(label) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = label) }
            }
        }

        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 0.dp).semantics { heading() },
        )

        onClose?.let { close ->
            val label = stringResource(R.string.common_close)

            Hint(label) {
                IconButton(onClick = close) { Icon(Icons.Outlined.Close, contentDescription = label) }
            }
        }
    }
}

/** A field to find maps or ideas by a few words, as Home's search looks. */
@Composable
private fun FindField(query: String, onQuery: (String) -> Unit, description: String, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current

    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                val clear = stringResource(R.string.map_clear)

                Hint(clear) {
                    IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = clear) }
                }
            }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
    )
}

/** A choice's mark, in a tonal circle, where a map's picture would be. */
@Composable
internal fun ChoiceMark(icon: ImageVector) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) }
    }
}

/** While the maps or a map's ideas are read. */
@Composable
internal fun Waiting() {
    Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
        LoadingIndicator(Modifier.size(48.dp))
    }
}

/** Nothing to list, and why. */
@Composable
internal fun Empty(title: String, body: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        body?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Why the link wasn't made, above the choices, to pick another. */
@Composable
private fun Problem(text: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(16.dp)) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
