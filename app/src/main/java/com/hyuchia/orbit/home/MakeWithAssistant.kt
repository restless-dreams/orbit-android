package com.hyuchia.orbit.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyuchia.orbit.AppContainer
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.UncleanedKind
import com.hyuchia.orbit.assistant.assistant
import com.hyuchia.orbit.map.Added
import com.hyuchia.orbit.map.AskUncleaned
import com.hyuchia.orbit.map.AssistantAttachments
import com.hyuchia.orbit.map.AssistantStart
import com.hyuchia.orbit.map.NotAdded
import com.hyuchia.orbit.map.Thumbnail
import com.hyuchia.orbit.map.aiName
import com.hyuchia.orbit.map.shownFileName
import com.hyuchia.orbit.map.unnamedPhoto
import com.hyuchia.orbit.map.words
import com.hyuchia.orbit.ui.orbitViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The most of a description a new map's center takes as its title, at a word's end: the assistant names it better. */
private const val TITLE_FROM_DESCRIPTION = 60

/**
 * A new map's title from what the person wrote to make it: its first line,
 * at most [TITLE_FROM_DESCRIPTION] characters, cut at a word with an
 * ellipsis, without the punctuation it ends in.
 */
internal fun titleFrom(description: String): String {
    val line = description.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().replace(Regex("\\s+"), " ")

    if (line.length <= TITLE_FROM_DESCRIPTION) {
        return line.trimEnd('.', ':', ';', ',', ' ')
    }

    val cut = line.take(TITLE_FROM_DESCRIPTION).substringBeforeLast(' ').ifBlank { line.take(TITLE_FROM_DESCRIPTION) }
    return cut.trimEnd('.', ':', ';', ',', ' ') + "…"
}

/**
 * What New map's "Make it with the assistant" holds while the person
 * describes the map: the words, and the files, made ready for the AI
 * connected by default, which the new map's conversation goes on with.
 */
class MakeWithAssistantDraft(container: AppContainer) : ViewModel() {
    val description = TextFieldState()

    /** The AI new conversations go on with. */
    val connection: StateFlow<Connection?> = container.settings.settings.map { it.assistant }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val attachments = AssistantAttachments(viewModelScope, container.appTools.files) { connection.value }

    /** Why the last file wasn't added, until another is. */
    var notAdded by mutableStateOf<Pair<String, NotAdded>?>(null)

    /** The question for map `mapId`, made for it: what was written, with the files. */
    fun start(mapId: String): AssistantStart = AssistantStart(mapId, description.text.toString().trim(), attachments.added.toList())

    fun clear() {
        description.clearText()
        attachments.clear()
        notAdded = null
    }
}

/**
 * New map's "Make it with the assistant": the person describes the map,
 * and adds files if they like; `onMake` makes it with only its center,
 * titled from the description, and opens it, the question going to the
 * assistant in its panel, the ideas flying in as they're added.
 */
@Composable
fun MakeWithAssistantSheet(onMake: (title: String, start: (String) -> AssistantStart) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val draft = orbitViewModel(key = "make-with-assistant") { MakeWithAssistantDraft(it) }
    val connection by draft.connection.collectAsStateWithLifecycle()
    val ai = aiName(connection)
    val attachments = draft.attachments
    val colors = MaterialTheme.colorScheme
    val photo = stringResource(R.string.assistant_photo)
    val onNotAdded = { name: String, why: NotAdded -> draft.notAdded = (if (unnamedPhoto(name, null)) photo else name) to why }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> attachments.add(uris, context.contentResolver, onNotAdded) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> attachments.add(uris, context.contentResolver, onNotAdded) }
    val canMake = draft.description.text.isNotBlank() && attachments.adding == 0 && attachments.askFirst.isEmpty() && connection != null

    // A file Orbit can't clean is added only once the person says yes, as sharing one asks.
    attachments.askFirst.firstOrNull()?.let { file ->
        AskUncleaned(file.name, file.uncleaned ?: UncleanedKind.Other, ai) { yes -> attachments.addUncleaned(file, yes) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).background(colors.primaryContainer, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }

                Text(
                    stringResource(R.string.assistant_make_it),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 16.dp).weight(1f).semantics { heading() },
                )
            }

            Text(stringResource(R.string.assistant_make_it_line, ai), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)

            OutlinedTextField(
                state = draft.description,
                label = { Text(stringResource(R.string.assistant_make_it_describe)) },
                placeholder = { Text(stringResource(R.string.assistant_make_it_example), color = colors.onSurfaceVariant) },
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                AssistChip(
                    onClick = {
                        draft.notAdded = null
                        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    label = { Text(stringResource(R.string.assistant_add_photos)) },
                    leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                )
                AssistChip(
                    onClick = {
                        draft.notAdded = null
                        files.launch(arrayOf("image/*", "application/pdf", "text/*", "application/json"))
                    },
                    label = { Text(stringResource(R.string.assistant_add_a_file)) },
                    leadingIcon = { Icon(Icons.Outlined.AttachFile, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                )

                attachments.added.forEach { file -> AddedChip(file) { attachments.remove(file) } }

                if (attachments.adding > 0) {
                    Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
                }
            }

            // A long text goes cut to what an AI takes at once; a file that wasn't added says why.
            attachments.added.filter { it.file.cut != null }.forEach { file ->
                Text(stringResource(R.string.assistant_text_cut, shownFileName(file.name, file.file.original.mediaType)), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }

            AnimatedVisibility(draft.notAdded != null) {
                draft.notAdded?.let { (name, why) -> Text(resources.getString(why.words, name, ai), style = MaterialTheme.typography.bodySmall, color = colors.error) }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.assistant_make_it_goes, ai), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))

                Button(
                    onClick = {
                        val title = titleFrom(draft.description.text.toString())
                        onMake(title) { id -> draft.start(id).also { draft.clear() } }
                    },
                    enabled = canMake,
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.assistant_make_the_map), modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** A file added to the description, as a chip that a tap removes: a picture shows itself, small, as it does in the assistant's field. */
@Composable
private fun AddedChip(file: Added, onRemove: () -> Unit) {
    val type = file.file.original.mediaType
    val name = shownFileName(file.name, type)
    val picture = file.file.forTheAi.mediaType.startsWith("image/")

    InputChip(
        selected = false,
        onClick = onRemove,
        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
        avatar = if (picture) ({ Thumbnail(file.file.forTheAi, InputChipDefaults.AvatarSize, CircleShape) }) else null,
        leadingIcon = if (picture) {
            null
        } else {
            {
                val icon = when {
                    type.startsWith("image/") -> Icons.Outlined.Image
                    type == "application/pdf" -> Icons.Outlined.PictureAsPdf
                    else -> Icons.Outlined.Description
                }

                Icon(icon, contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize))
            }
        },
        trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.assistant_remove_file, name), modifier = Modifier.size(InputChipDefaults.IconSize)) },
    )
}
