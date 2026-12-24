package com.hyuchia.orbit.map

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hyuchia.orbit.R
import com.hyuchia.orbit.media.LiveMark
import com.hyuchia.orbit.page.GOAL_VERSION
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.rememberWords
import com.hyuchia.orbit.sketch.isSketchName
import com.hyuchia.orbit.theme.parseCssColor
import com.hyuchia.orbit.ui.ColorChoices
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.MarkdownNote
import com.hyuchia.orbit.ui.MediaWords
import com.hyuchia.orbit.ui.ToggleRow
import com.hyuchia.orbit.ui.offeredCustomColors
import com.hyuchia.orbit.ui.withNoteBox
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.NumberFormat

/** A kind of idea, drawn its own way by the map page's node types, which draw its ideas written for up to `version`. */
data class NodeKind(val type: String?, @StringRes val label: Int, val icon: String, val version: Int = 1)

val NodeKinds = listOf(
    NodeKind(null, R.string.map_kind_idea, "💡"),
    NodeKind("milestone", R.string.map_kind_milestone, "🏁"),
    NodeKind("question", R.string.map_kind_question, "❓"),
    NodeKind("decision", R.string.map_kind_decision, "⚖️"),
    NodeKind("risk", R.string.map_kind_risk, "⚠️"),
    NodeKind("source", R.string.map_kind_source, "📚"),
    NodeKind("person", R.string.map_kind_person, "👤"),
    NodeKind("progress", R.string.map_kind_progress, "📊"),
    NodeKind("goal", R.string.map_kind_goal, "🎯", GOAL_VERSION),
)

/**
 * The kind `node` is, as the map's page draws it: its type whatever its spaces and capitals, as Orbit reads it, and
 * the idea kind when it has none. Null for a kind the app doesn't know, or for one written for a newer version of
 * its kind than the page draws, which the page draws as an idea of no kind: the editor and the details say no kind
 * of it either, as the app steps no goal it can't read ([MapNode.isGoal]).
 */
internal fun kindOf(node: MapNode): NodeKind? {
    val type = node.type?.trim().orEmpty()

    if (type.isEmpty()) {
        return NodeKinds.first { it.type == null }
    }

    return NodeKinds.firstOrNull { it.type.equals(type, ignoreCase = true) }?.takeIf { (node.typeVersion ?: 1) <= it.version }
}

/**
 * Everything an idea can be, edited live: each change shows on the map
 * behind as it's made. The fields start over each time the editor is
 * `opened` on an idea (see [Panel.Editor]), but not when the idea's new
 * text gives it a new id. Back from a sketch begun in it (`afterSketch`), a
 * keyboard's focus is where it was, on the button that began the sketch.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NodeEditor(
    model: MapViewModel,
    ui: MapUi,
    node: MapNode,
    opened: Int,
    sheet: Boolean,
    onPickIcon: (String) -> Unit,
    onPickColor: (String) -> Unit,
    onPickDate: (DatePick) -> Unit,
    afterSketch: Boolean = false,
) {
    val context = LocalContext.current
    var linking by remember { mutableStateOf(false) }
    var linkingMap by rememberSaveable { mutableStateOf(false) }
    val sketchButton = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current

    LaunchedEffect(afterSketch) {
        if (afterSketch && inputMode.inputMode == InputMode.Keyboard) {
            // The button comes into view as it takes the focus, wherever the editor is scrolled to now.
            try {
                sketchButton.requestFocus()
            } catch (notShown: IllegalStateException) {
                // The idea has no picture section now, as when its sketch was taken off: the focus stays with the editor.
            }
        }
    }

    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            model.addPicture(node.id, uri, context.contentResolver)
        }
    }

    // The movie an iPhone took with a picture, which makes it a live photo.
    val pickMotion = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            model.addMotion(node.id, uri, context.contentResolver)
        }
    }

    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            model.addVideo(node.id, uri, context.contentResolver)
        }
    }

    // Any files, of any kind, several at once: Android's document picker.
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.addFiles(node.id, uris, context.contentResolver)
    }

    val opening = rememberFileOpening(model)

    fun set(key: String, value: JsonElement?) = model.update(node.id, key, value)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // What's typed in the goal's fields and not saved yet: a change of the idea's kind saves it first (see FieldDrafts).
    val goalDrafts = remember(opened) { FieldDrafts() }

    // The sheet stops halfway and leaves the map clear, so each change shows on it as it's made.
    PanelFrame(title = stringResource(if (node.isRoot) R.string.map_editor_title_center else R.string.map_editor_title_idea), sheet = sheet, onDismiss = { model.show(null) }, partial = true, scrim = false) {
        Column(
            verticalArrangement = Arrangement.spacedBy(22.dp),
            modifier = Modifier
                .verticalScroll(scroll)
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp, bottom = 32.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = parseCssColor(node.drawnColor) ?: MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClickLabel = stringResource(R.string.map_choose_an_icon)) { onPickIcon(node.id) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (node.icon != null) {
                            Text(node.icon, style = MaterialTheme.typography.headlineMedium)
                        } else {
                            Icon(Icons.Outlined.EmojiEmotions, contentDescription = stringResource(R.string.map_add_an_icon), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                }

                EditorField(
                    key = "$opened",
                    value = node.text,
                    label = stringResource(R.string.map_text),
                    onCommit = { text ->
                        if (text.isNotBlank()) {
                            set("text", JsonPrimitive(text.replace('\n', ' ').trim()))
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            // A goal's numbers are what it's about: they come first.
            if (node.isGoal) {
                Section(stringResource(R.string.map_section_goal)) {
                    GoalSection(node, ui.progress.under(node), goalDrafts, opened) { changes -> model.setGoal(node.id, changes) }
                }
            }

            Section(stringResource(R.string.common_color)) {
                val mapColors = remember(ui.map?.nodes, node.color) { offeredCustomColors(ui.map?.nodes.orEmpty().map { it.color }, node.color) }

                ColorChoices(
                    current = node.color,
                    automatic = parseCssColor(node.drawnColor).takeIf { node.color == null },
                    onPick = { color -> set("color", color?.let(::JsonPrimitive)) },
                    mapColors = mapColors,
                    onCustom = { onPickColor(node.id) },
                )
            }

            Section(stringResource(R.string.common_status)) {
                StatusChoices(node) { word -> set("status", word?.let(::JsonPrimitive)) }
            }

            Section(stringResource(R.string.map_section_priority)) {
                PriorityChoice(node.priority) { level -> set("priority", level?.let(::JsonPrimitive)) }
            }

            Section(stringResource(R.string.map_section_date)) {
                DateEditor(node, onPick = { part -> onPickDate(DatePick(node.id, part)) }, onClear = { set("due", null) })
            }

            Section(stringResource(R.string.map_section_kind)) {
                KindChoices(node) { kind ->
                    val changes = kindChanges(node, kind)

                    if (changes.isEmpty()) {
                        return@KindChoices
                    }

                    // A goal's number typed a moment ago is saved before the change, never after it, over it.
                    goalDrafts.saveNow()
                    model.update(node.id, changes)

                    if (kind.type == GOAL_TYPE && !node.isGoal) {
                        // Its numbers come at the top.
                        scope.launch { scroll.animateScrollTo(0) }
                    }
                }
            }

            Section(stringResource(R.string.map_section_tags)) {
                TagEditor(node, opened, allTags(ui)) { tags -> set("tags", if (tags.isEmpty()) null else JsonArray(tags.map(::JsonPrimitive))) }
            }

            Section(stringResource(R.string.map_section_note)) {
                NoteEditor(
                    node,
                    opened,
                    onMapLink = { url, words -> model.linking.follow(url, node.id, words) },
                    mapLinkName = rememberMapLinkNames(model),
                ) { note -> set("note", note.ifBlank { null }?.let(::JsonPrimitive)) }
            }

            Section(stringResource(R.string.map_section_link)) {
                val target = node.link?.takeIf { it.startsWith("#") }?.let { ui.nodes[it.removePrefix("#")] }
                // A link to another map says where it goes, by the map's cover while it's a locked private one.
                val mapTarget = rememberLinkTarget(model, node.link)

                if (target != null || mapTarget != null) {
                    InputChip(
                        selected = false,
                        onClick = {
                            if (mapTarget != null) {
                                linkingMap = true
                            } else {
                                linking = true
                            }
                        },
                        label = {
                            Text(
                                if (mapTarget != null) goesTo(mapTarget, LocalResources.current) else stringResource(R.string.map_goes_to, target?.label.orEmpty()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = { Icon(if (mapTarget != null) Icons.Outlined.NearMe else Icons.Outlined.Link, contentDescription = null, Modifier.size(18.dp)) },
                        trailingIcon = {
                            Icon(
                                Icons.Outlined.LinkOff,
                                contentDescription = stringResource(R.string.map_remove_the_link),
                                modifier = Modifier
                                    .size(InputChipDefaults.AvatarSize)
                                    .clickable { set("link", null) },
                            )
                        },
                    )
                } else {
                    EditorField(
                        key = "$opened",
                        value = node.link.orEmpty(),
                        label = stringResource(R.string.map_web_address),
                        placeholder = "https://",
                        singleLine = true,
                        keyboardType = KeyboardType.Uri,
                        onCommit = { url -> set("link", url.trim().ifEmpty { null }?.let(::JsonPrimitive)) },
                    )

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { linking = true }) {
                            Icon(Icons.Outlined.Link, contentDescription = null, Modifier.size(18.dp))
                            Text("  ${stringResource(R.string.map_link_to_another_idea)}")
                        }

                        TextButton(onClick = { linkingMap = true }) {
                            Icon(Icons.Outlined.AddLink, contentDescription = null, Modifier.size(18.dp))
                            Text("  ${stringResource(R.string.links_link_to_another_map)}")
                        }
                    }
                }
            }

            Section(stringResource(R.string.map_section_picture)) {
                val image = node.image

                if (image != null) {
                    var failed by remember(image.src) { mutableStateOf(false) }

                    // A picture that can't load says so in a line, above the ways to replace or remove it.
                    if (failed) {
                        PictureProblem()
                    } else {
                        Box {
                            AsyncImage(
                                model = model.mediaModel(image.src),
                                contentDescription = image.alt,
                                // A sketch is round, as its planet: all of it shows.
                                contentScale = if (isSketchName(image.src)) ContentScale.Fit else ContentScale.Crop,
                                onError = { failed = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            )

                            if (image.motion != null) {
                                LiveMark(onPlay = null, modifier = Modifier.align(Alignment.TopStart).padding(12.dp))
                            }
                        }
                    }

                    if (image.motion == null && ui.iphoneStill == node.id) {
                        IphoneMotionOffer { pickMotion.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                    }

                    EditorField(
                        key = "$opened ${image.src}",
                        value = image.alt.orEmpty(),
                        label = stringResource(R.string.map_describe_the_picture),
                        onCommit = { alt -> set("image", mediaChange("alt", alt.ifBlank { null })) },
                    )
                    EditorField(
                        key = "$opened ${image.src}",
                        value = image.caption.orEmpty(),
                        label = stringResource(R.string.map_caption),
                        onCommit = { caption -> set("image", mediaChange("caption", caption.ifBlank { null })) },
                    )

                    // A sketch is drawn on further; another picture can make way for one.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { model.sketch(node.id) }, modifier = Modifier.focusRequester(sketchButton)) {
                            Icon(Icons.Outlined.Draw, contentDescription = null, Modifier.size(18.dp))
                            Text("  ${stringResource(if (isSketchName(image.src)) R.string.sketch_keep_sketching else R.string.sketch_sketch)}")
                        }

                        OutlinedButton(onClick = { pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Text(stringResource(R.string.map_replace))
                        }

                        TextButton(onClick = { set("image", null) }) { Text(stringResource(R.string.common_remove)) }
                    }

                    MediaProblemText(ui, node, video = false)
                } else {
                    // A picture from the phone, or one drawn on the planet itself.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, Modifier.size(18.dp))
                            Text("  ${stringResource(R.string.map_add_a_photo)}")
                        }

                        FilledTonalButton(onClick = { model.sketch(node.id) }, modifier = Modifier.focusRequester(sketchButton)) {
                            Icon(Icons.Outlined.Draw, contentDescription = null, Modifier.size(18.dp))
                            Text("  ${stringResource(R.string.sketch_sketch)}")
                        }
                    }

                    MediaProblemText(ui, node, video = false)
                    EditorField(
                        key = "$opened",
                        value = "",
                        label = stringResource(R.string.map_or_a_picture_web_address),
                        placeholder = "https://",
                        singleLine = true,
                        keyboardType = KeyboardType.Uri,
                        onCommit = { url -> url.trim().takeIf { it.startsWith("http") }?.let { set("image", media(Media(it))) } },
                    )
                }
            }

            Section(stringResource(R.string.map_section_video)) {
                val video = node.video
                val fromPhone = video != null && model.mediaModel(video.src) is File
                val chooseVideo = { pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                VideoPreview(model, video, ui.videoCopy?.takeIf { it.nodeId == node.id }, onPlay = { model.play(node.id) }, onCancel = model::cancelVideo)

                if (video == null) {
                    FilledTonalButton(onClick = chooseVideo) {
                        Icon(Icons.Outlined.VideoLibrary, contentDescription = null, Modifier.size(18.dp))
                        Text("  ${stringResource(R.string.map_choose_a_video)}")
                    }

                    MediaProblemText(ui, node, video = true)
                }

                // The same field before and after an address is first set, so typing one goes on uninterrupted.
                key("address") {
                    if (!fromPhone) {
                        EditorField(
                            key = "$opened",
                            value = video?.src.orEmpty(),
                            label = stringResource(if (video == null) R.string.map_or_a_video_address else R.string.map_video_address),
                            placeholder = "https://youtu.be/…",
                            singleLine = true,
                            keyboardType = KeyboardType.Uri,
                            // A new address may be another kind of video: only the caption stays.
                            onCommit = { url -> set("video", url.trim().ifEmpty { null }?.let { media(Media(it, caption = video?.caption)) }) },
                        )
                    }
                }

                if (video != null) {
                    EditorField(
                        key = "$opened ${video.src}",
                        value = video.caption.orEmpty(),
                        label = stringResource(R.string.map_caption),
                        onCommit = { caption -> set("video", mediaChange("caption", caption.ifBlank { null })) },
                    )

                    VideoNoteText(ui, node)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = chooseVideo) { Text(stringResource(R.string.map_replace)) }
                        TextButton(onClick = { set("video", null) }) { Text(stringResource(R.string.common_remove)) }
                    }

                    MediaProblemText(ui, node, video = true)
                }
            }

            Section(stringResource(R.string.audio_section)) {
                SoundSection(model, ui, node, opened, ::set)
            }

            Section(stringResource(R.string.files_title)) {
                EditorFiles(model, ui, node, opening, heading = false, onAdd = { pickFiles.launch(arrayOf("*/*")) })
            }

            Section(stringResource(R.string.common_web_page)) {
                EditorField(
                    key = "$opened",
                    value = node.embed?.src.orEmpty(),
                    label = stringResource(R.string.map_page_to_show),
                    placeholder = "https://",
                    singleLine = true,
                    keyboardType = KeyboardType.Uri,
                    onCommit = { url -> set("embed", url.trim().ifEmpty { null }?.let { media((node.embed ?: Media(it)).copy(src = it)) }) },
                )
            }

            if (node.childCount > 0 && !node.isRoot) {
                ToggleRow(
                    title = stringResource(R.string.map_fold_its_ideas_away),
                    description = stringResource(R.string.map_folded_description),
                    checked = node.collapsed,
                    onChange = { folded -> set("collapsed", if (folded) JsonPrimitive(true) else null) },
                )
            }

            if (!node.isRoot) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { model.duplicate(node.id) }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, Modifier.size(18.dp))
                        Text("  ${stringResource(R.string.common_duplicate)}")
                    }

                    TextButton(onClick = { model.remove(node.id) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        Text("  ${stringResource(R.string.common_delete)}", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (linking) {
        NodePicker(
            title = stringResource(R.string.map_link_to_an_idea),
            nodes = ui.map?.nodes.orEmpty().filter { it.id != node.id },
            onPick = { target ->
                linking = false
                set("link", JsonPrimitive("#${target.id}"))
            },
            onDismiss = { linking = false },
        )
    }

    if (linkingMap) {
        MapLinkPicker(
            ideaName = node.label,
            here = model.id,
            ideas = model.linking::ideas,
            link = { map, idea -> model.linking.linkTo(node.id, map.id, map.title, idea?.path, idea?.name) },
            onDismiss = { linkingMap = false },
        )
    }
}

/** A new picture, video or page for an idea: another file, which takes nothing from the one before but what it's given. */
private fun media(value: Media): JsonElement = buildJsonObject {
    put("src", value.src)
    value.alt?.let { put("alt", it) }
    value.caption?.let { put("caption", it) }
    value.provider?.let { put("provider", it) }
    value.thumbnail?.let { put("thumbnail", it) }
    value.motion?.let { put("motion", motionValue(it.src, it.still)) }
}

private fun allTags(ui: MapUi): List<String> = ui.map?.nodes.orEmpty().flatMap { it.tags }.distinct().sorted()

/** What came of the big video just chosen for this idea: made smaller, from how big to how big, or kept as it is on a phone that can't. */
@Composable
private fun VideoNoteText(ui: MapUi, node: MapNode) {
    val note = ui.videoNote?.takeIf { it.nodeId == node.id } ?: return

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(Icons.Outlined.Compress, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(note.message.text(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Why the last picture or video chosen for this idea didn't join it. */
@Composable
private fun MediaProblemText(ui: MapUi, node: MapNode, video: Boolean) {
    val problem = ui.mediaProblem?.takeIf { it.nodeId == node.id && it.video == video && !it.sound } ?: return
    Text(
        problem.message.text(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * The idea's video, to play, or how far along one from the phone is as it's
 * copied in, or made smaller, from how big to about how big, with a way to
 * stop it. Nothing when there's neither.
 */
@Composable
private fun VideoPreview(model: MapViewModel, video: Media?, copying: VideoCopy?, onPlay: () -> Unit, onCancel: () -> Unit) {
    if (copying != null) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 20.dp)) {
                val smaller = copying.smaller

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val locale = LocalConfiguration.current.locales[0]
                    val copied = copying.progress
                    // Whole percents, rounded down, as the copy or the making goes.
                    val percent = copied?.let { NumberFormat.getPercentInstance(locale).format((it * 100).toInt() / 100.0) }

                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                        Text(
                            when {
                                smaller != null && percent != null -> stringResource(R.string.map_making_the_video_smaller_percent, percent)
                                smaller != null -> stringResource(R.string.map_making_the_video_smaller)
                                percent != null -> stringResource(R.string.map_copying_the_video_percent, percent)
                                else -> stringResource(R.string.map_copying_the_video)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                        )

                        if (smaller != null) {
                            val words = rememberWords()

                            Text(
                                stringResource(R.string.map_smaller_from_to, MediaWords.size(smaller.from, words), MediaWords.size(smaller.about, words)),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Making it smaller takes a while: it's stopped, as a copy is cancelled, and nothing of it stays.
                    TextButton(onClick = onCancel) { Text(stringResource(if (smaller != null) R.string.map_stop_making_smaller else R.string.common_cancel)) }
                }

                val progress = copying.progress

                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(end = 12.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(end = 12.dp))
                }
            }
        }
    } else if (video != null) {
        VideoCard(model, video, onPlay)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

/** An idea's status, as chips: none, or one of [Statuses]. */
@Composable
internal fun StatusChoices(node: MapNode, onPick: (String?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
        Choice(stringResource(R.string.map_status_none), node.shownStatus == null) { onPick(null) }

        Statuses.forEach { (word, label, icon) ->
            Choice(stringResource(label), node.hasStatus(word), icon = { Icon(icon, contentDescription = null, Modifier.size(18.dp)) }) { onPick(word) }
        }
    }
}

/** The kind an idea is, as chips: the one its type names ([kindNamed]), none of them for a kind the app doesn't know. */
@Composable
internal fun KindChoices(node: MapNode, onPick: (NodeKind) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
        NodeKinds.forEach { kind ->
            // The emoji shows before the name, and screen readers say the name alone ("Milestone", not "chequered flag, Milestone").
            val icon = @Composable { Text(kind.icon, modifier = Modifier.clearAndSetSemantics {}) }

            Choice(stringResource(kind.label), kindNamed(node) == kind, icon) { onPick(kind) }
        }
    }
}

/**
 * The kind `node`'s type names, whatever its spaces and capitals, and
 * whatever version of it it was written for: the one the editor shows as
 * chosen. Unlike [kindOf], a goal written for a newer version (`goal@2`) is
 * a goal here, which picking Goal leaves as it is.
 */
internal fun kindNamed(node: MapNode): NodeKind? = NodeKinds.firstOrNull { it.type.orEmpty().equals(node.type?.trim().orEmpty(), ignoreCase = true) }

/**
 * What picking `kind` changes in `node`: nothing when its type names that
 * kind already, even for a newer version of it, whose fields stay as that
 * version wrote them; otherwise its type, and, for a goal that becomes
 * another kind, its numbers, in one step to undo. The version of its type's
 * fields it was written for (`task@2`) was its old type's, and goes with
 * it: kept, the page would draw the kind picked as no kind at all, written
 * for a version of it the page doesn't know.
 */
internal fun kindChanges(node: MapNode, kind: NodeKind): Map<String, JsonElement?> {
    if (kindNamed(node) == kind) {
        return emptyMap()
    }

    return buildMap {
        put("type", kind.type?.let(::JsonPrimitive))

        if (node.typeVersion != null) {
            put("typeVersion", null)
        }

        if (node.isGoal && kind.type != GOAL_TYPE) {
            // An idea that stops being a goal takes its numbers with it.
            put("attrs", JsonObject(Goal.removed))
        }
    }
}

/**
 * One of several choices, as a chip. Material's filter chips are checkboxes
 * to TalkBack, for picking several: these are radio buttons, in their row's
 * group, for picking one.
 */
@Composable
private fun Choice(label: String, selected: Boolean, icon: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    // Outside the chip's own checkbox role, so it's the one TalkBack hears.
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) }, leadingIcon = icon, modifier = Modifier.semantics { role = Role.RadioButton })
}

/**
 * An idea's priority, none or 1 to 5, as one connected row: as chips, "5"
 * wrapped onto a row of its own beside a wider "None" or "Ninguna".
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PriorityChoice(selected: Int?, onPick: (Int?) -> Unit) {
    val levels = listOf(null) + (1..5).toList()

    Row(
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
    ) {
        levels.forEachIndexed { index, level ->
            ToggleButton(
                checked = level == selected,
                onCheckedChange = { onPick(level) },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    levels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier
                    .weight(if (level == null) NO_PRIORITY_WIDTH else 1f)
                    .semantics { role = Role.RadioButton },
            ) {
                Text(level?.toString() ?: stringResource(R.string.map_priority_none), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** How much wider than a number "None" is in the priority's row: room for its word, "Ninguna" too. */
private const val NO_PRIORITY_WIDTH = 2f

/**
 * Fields whose drafts a change saves first ([saveNow]). Each field saves
 * what's typed in it a moment after typing stops, and as it leaves; a
 * change that would make that mean something else, such as a goal counting
 * another way or an idea becoming another kind, saves it first, as it was
 * typed. The fields that leave with the change then have nothing left to
 * save, which would land after the change and undo it.
 */
class FieldDrafts {
    private val savers = LinkedHashMap<String, () -> Unit>()

    /** Field `key` saves its draft with `save`, until it [unregister]s. */
    fun register(key: String, save: () -> Unit) {
        savers[key] = save
    }

    fun unregister(key: String, save: () -> Unit) {
        if (savers[key] === save) {
            savers.remove(key)
        }
    }

    /** Saves what's typed in each field and not saved yet, now. */
    fun saveNow() {
        savers.values.toList().forEach { it() }
    }
}

/**
 * A text field that saves a moment after typing stops, when the keyboard's
 * action is pressed, and when it leaves the screen. `key` starts it over
 * with the value, and typing waiting to be saved then goes where it was
 * typed. A value changed from outside the field (an undo, a change made
 * elsewhere) shows in it, unless something typed waits to be saved. Among
 * `drafts`, a change that would make what's typed mean something else
 * saves it first.
 */
@Composable
fun EditorField(
    key: String,
    value: String,
    label: String,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = if (keyboardType == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
    drafts: FieldDrafts? = null,
) {
    var text by remember(key) { mutableStateOf(value) }
    var committed by remember(key) { mutableStateOf(value) }
    val commit by remember(key) { mutableStateOf(onCommit) }.apply { this.value = onCommit }

    fun save() {
        if (text != committed) {
            committed = text
            commit(text)
        }
    }

    LaunchedEffect(key, text) {
        delay(700)
        save()
    }

    LaunchedEffect(key, value) {
        followedText(value, text, committed)?.let { followed ->
            text = followed
            committed = followed
        }
    }

    DisposableEffect(key, drafts) {
        val saver = ::save
        drafts?.register(key, saver)

        onDispose {
            drafts?.unregister(key, saver)
            save()
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = singleLine,
        minLines = minLines,
        keyboardOptions = KeyboardOptions(
            capitalization = capitalization,
            keyboardType = keyboardType,
            imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
        ),
        keyboardActions = KeyboardActions(onDone = { save() }),
        modifier = modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagEditor(node: MapNode, opened: Int, known: List<String>, onTags: (List<String>) -> Unit) {
    var draft by remember(opened) { mutableStateOf("") }

    fun add(tag: String) {
        val clean = tag.trim().removePrefix("#").trim()

        if (clean.isNotEmpty() && clean !in node.tags) {
            onTags(node.tags + clean)
        }

        draft = ""
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        node.tags.forEach { tag ->
            InputChip(
                selected = true,
                onClick = { onTags(node.tags - tag) },
                label = { Text("#$tag") },
                trailingIcon = { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.map_remove_tag, tag), Modifier.size(InputChipDefaults.AvatarSize)) },
            )
        }

        known.filter { it !in node.tags }.take(8).forEach { tag ->
            FilterChip(selected = false, onClick = { add(tag) }, label = { Text("+ #$tag") })
        }
    }

    OutlinedTextField(
        value = draft,
        onValueChange = { text ->
            if (text.endsWith(",") || text.endsWith("\n")) {
                add(text.dropLast(1))
            } else {
                draft = text
            }
        },
        label = { Text(stringResource(R.string.map_add_a_tag)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { add(draft) }),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * The note, in markdown, with buttons for the marks people forget and a
 * preview of how it reads. It starts over each time the editor is `opened`,
 * and shows a note changed from outside it, as [EditorField] does. A link to
 * another map in the preview is followed through `onMapLink`, with the words
 * it's written with, and named for screen readers by `mapLinkName`.
 */
@Composable
private fun NoteEditor(node: MapNode, opened: Int, onMapLink: (url: String, words: String) -> Unit, mapLinkName: (String) -> String, onNote: (String) -> Unit) {
    val note = node.note.orEmpty()
    var previewing by remember(opened) { mutableStateOf(false) }
    var field by remember(opened) { mutableStateOf(TextFieldValue(note)) }
    var committed by remember(opened) { mutableStateOf(note) }
    val commit by remember(opened) { mutableStateOf(onNote) }.apply { this.value = onNote }

    fun save() {
        if (field.text != committed) {
            committed = field.text
            commit(field.text)
        }
    }

    LaunchedEffect(opened, field.text) {
        delay(800)
        save()
    }

    LaunchedEffect(opened, note) {
        followedText(note, field.text, committed)?.let { followed ->
            field = TextFieldValue(followed, TextRange(field.selection.start.coerceAtMost(followed.length)))
            committed = followed
        }
    }

    DisposableEffect(opened) {
        onDispose { save() }
    }

    fun wrap(mark: String) {
        val selection = field.selection
        val text = field.text
        val chosen = text.substring(selection.min, selection.max)
        val next = text.substring(0, selection.min) + mark + chosen + mark + text.substring(selection.max)
        field = TextFieldValue(next, TextRange(selection.min + mark.length, selection.max + mark.length))
    }

    fun bullet() {
        val text = field.text
        val lineStart = text.lastIndexOf('\n', (field.selection.min - 1).coerceAtLeast(0)).let { if (it < 0 || field.selection.min == 0) 0 else it + 1 }
        val next = text.substring(0, lineStart) + "- " + text.substring(lineStart)
        field = TextFieldValue(next, TextRange(field.selection.min + 2))
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        val bold = stringResource(R.string.map_bold)
        val italic = stringResource(R.string.map_italic)
        val list = stringResource(R.string.map_bulleted_list)

        Hint(bold) { IconButton(onClick = { wrap("**") }, enabled = !previewing) { Icon(Icons.Outlined.FormatBold, contentDescription = bold) } }
        Hint(italic) { IconButton(onClick = { wrap("*") }, enabled = !previewing) { Icon(Icons.Outlined.FormatItalic, contentDescription = italic) } }
        Hint(list) { IconButton(onClick = ::bullet, enabled = !previewing) { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = list) } }
        Box(Modifier.weight(1f))
        FilterChip(
            selected = previewing,
            onClick = {
                save()
                previewing = !previewing
            },
            label = { Text(stringResource(if (previewing) R.string.common_edit else R.string.map_preview)) },
            leadingIcon = { Icon(if (previewing) Icons.Outlined.Edit else Icons.Outlined.Visibility, contentDescription = null, Modifier.size(18.dp)) },
        )
    }

    if (previewing) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            Box(Modifier.padding(16.dp)) {
                if (field.text.isBlank()) {
                    Text(stringResource(R.string.map_nothing_written_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    // A box checked here is a change to the note being written, saved with it.
                    MarkdownNote(
                        field.text,
                        plain = node.noteFormat == "plain",
                        onNodeLink = {},
                        onCheck = { check -> withNoteBox(field.text, check.line, check.checked)?.let { checked -> field = field.copy(text = checked) } },
                        onMapLink = { url -> onMapLink(url, linkWords(field.text, url)) },
                        mapLinkName = mapLinkName,
                    )
                }
            }
        }
    } else {
        OutlinedTextField(
            value = field,
            onValueChange = { field = it },
            placeholder = { Text(stringResource(R.string.map_note_placeholder)) },
            minLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 140.dp),
        )
    }
}

/**
 * What a field editing `committed` (with `text` in it now) shows once the
 * value it edits is `value`: the value, after a change from outside the
 * field (an undo, a change made elsewhere), unless something typed waits to
 * be saved; or null to stay as it is, as when the value is the field's own
 * save, tidied (the spaces it ended with trimmed, say).
 */
internal fun followedText(value: String, text: String, committed: String): String? =
    if (text == committed && tidy(value) != tidy(committed)) value else null

/** The text without spaces or line breaks at its ends, and every run of them inside as one space. */
private fun tidy(text: String): String = text.trim().replace(Regex("""\s+"""), " ")

/** A list of the map's ideas to choose one from. */
@Composable
fun NodePicker(title: String, nodes: List<MapNode>, onPick: (MapNode) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = nodes.filter { query.isBlank() || it.text.contains(query, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            EscapeCloses(onDismiss)
            Text(title)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(stringResource(R.string.map_find_an_idea)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(shown, key = { it.id }) { node ->
                        ListItem(
                            onClick = { onPick(node) },
                            leadingContent = { NodeDot(node) },
                            modifier = Modifier.padding(start = (node.depth * 12).dp),
                        ) {
                            Text(node.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/** The small colored disc an idea is drawn as, for lists. */
@Composable
fun NodeDot(node: MapNode, size: Dp = 14.dp) {
    Box(
        Modifier
            .size(size)
            .background(parseCssColor(node.drawnColor) ?: MaterialTheme.colorScheme.primaryContainer, CircleShape),
    )
}

/**
 * For a picture that just came from an iPhone: an iPhone keeps a live
 * photo's motion in a movie of its own, which this offers to add.
 */
@Composable
private fun IphoneMotionOffer(onAdd: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.MotionPhotosOn, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(20.dp))
                Text(stringResource(R.string.map_iphone_motion_offer), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
            }

            TextButton(onClick = onAdd, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.map_add_its_movie))
            }
        }
    }
}
