package com.hyuchia.orbit.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.revisionOf
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.MapFileTypes
import com.hyuchia.orbit.data.MapTemplate
import com.hyuchia.orbit.data.MapTemplates
import com.hyuchia.orbit.data.MapText
import com.hyuchia.orbit.data.readTemplate
import com.hyuchia.orbit.map.AssistantStart
import com.hyuchia.orbit.map.StartToAsk
import com.hyuchia.orbit.rememberWords
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.OrbitSnackbarHost
import com.hyuchia.orbit.ui.TitleDialog
import com.hyuchia.orbit.ui.orbitViewModel
import kotlinx.coroutines.launch
import java.io.IOException

/** Ways to start a map: blank, from a template drawn by Orbit, or from a file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewMapScreen(onCreated: (String) -> Unit, onImporting: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = context.container
    val model = orbitViewModel { HomeViewModel(it) }
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    var naming by rememberSaveable { mutableStateOf(false) }
    // The assistant makes maps once an AI is connected.
    val assistant = LocalAppSettings.current.assistantConnections.isNotEmpty()
    var making by rememberSaveable { mutableStateOf(false) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Imported by the app, not this screen: made again meanwhile, as Android does while the file is read, it's
            // imported all the same, and what it brought is said by the screen there is then.
            onImporting(container.intake.importFile(uri))
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // A map that couldn't be made says why.
    LaunchedEffect(model) {
        model.problems.collect { problem ->
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(problem)
        }
    }

    fun start(template: MapTemplate) {
        scope.launch {
            // A map made while Home shows one tag's maps takes the tag.
            model.start(context.readTemplate(template), onCreated)
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { OrbitSnackbarHost(snackbars) },
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.home_start_a_map)) },
                subtitle = { Text(stringResource(R.string.home_start_a_map_subtitle)) },
                navigationIcon = {
                    val back = stringResource(R.string.common_back)

                    Hint(back) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back) }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val direction = LocalLayoutDirection.current

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 168.dp),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction) + 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                end = padding.calculateEndPadding(direction) + 16.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (assistant) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MakeWithAssistantCard { making = true }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                // The two as tall as the taller, whichever's words wrap.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                    StartCard(
                        stringResource(R.string.common_blank_map),
                        stringResource(R.string.home_blank_map_description),
                        Icons.AutoMirrored.Outlined.NoteAdd,
                        Modifier.weight(1f).fillMaxHeight(),
                    ) { naming = true }

                    StartCard(
                        stringResource(R.string.common_open_a_file),
                        stringResource(R.string.home_open_a_file_description),
                        Icons.Outlined.FileOpen,
                        Modifier.weight(1f).fillMaxHeight(),
                    ) {
                        importer.launch(MapFileTypes.FILE_PICKER.toTypedArray())
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.home_templates),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp).semantics { heading() },
                )
            }

            items(MapTemplates, key = { it.file }) { template ->
                TemplateCard(template) { start(template) }
            }
        }
    }

    if (making && assistant) {
        MakeWithAssistantSheet(
            onMake = { title, start ->
                making = false

                // The map, with only its center, opens at once; its panel asks the question, and the ideas fly in. The question
                // is kept first, so Orbit stopping before it's asked doesn't lose it: the map's field offers it again.
                model.create(title) { id ->
                    val question = start(id)

                    scope.launch {
                        // The map as New map made it: while it's still so as the assistant first changes it, Undo sends it to the trash.
                        val made = try {
                            revisionOf(container.maps.read(id))
                        } catch (unreadable: IOException) {
                            null
                        }

                        val asked = AssistantStart(question.mapId, question.text, question.files, made)
                        container.keptStarts.keep(id, question.text, made)
                        container.startToAsk.value = StartToAsk(asked)
                        onCreated(id)
                    }
                }
            },
            onDismiss = { making = false },
        )
    }

    if (naming) {
        TitleDialog(
            heading = stringResource(R.string.common_new_map),
            confirm = stringResource(R.string.home_create),
            initial = "",
            onConfirm = { title ->
                naming = false
                model.create(title, onCreated)
            },
            onDismiss = { naming = false },
        )
    }
}

/** "Make it with the assistant": the first way to start a map once an AI is connected. */
@Composable
private fun MakeWithAssistantCard(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme

    Card(
        onClick = onClick,
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer),
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).background(colors.primary, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(26.dp))
            }

            Column(Modifier.padding(start = 16.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.assistant_make_it), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.assistant_make_it_description), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun StartCard(title: String, description: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, shape = CardShape, modifier = modifier.semantics { role = Role.Button }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TemplateCard(template: MapTemplate, onClick: () -> Unit) {
    val context = LocalContext.current
    val words = rememberWords()
    val markdown by produceState<String?>(null, template) { value = context.readTemplate(template) }

    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable(
                interactionSource = null,
                // With the keyboard, the focus ring follows the card's corners, as on Home.
                indication = ripple(focusRingShape = CardShape),
                role = Role.Button,
                onClickLabel = stringResource(R.string.home_start_a_map_from_template),
                onClick = onClick,
            ),
    ) {
        Column {
            val text = markdown

            if (text != null) {
                val outline = MapText.outline(text, words)
                MapThumbnail(
                    id = "template-${template.file.substringBeforeLast('.')}",
                    pictureKey = text.hashCode().toUInt().toString(16),
                    style = outline.style,
                    branches = outline.branches,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10f)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(19.dp)),
                ) { text }
            } else {
                // Only the picture's place while the template draws: the words below are already there.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10f)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            }

            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(template.title, style = MaterialTheme.typography.titleMedium)
                Text(template.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
