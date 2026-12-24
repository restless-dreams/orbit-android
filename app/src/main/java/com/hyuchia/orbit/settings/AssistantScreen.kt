package com.hyuchia.orbit.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.DataUse
import com.hyuchia.orbit.assistant.Maker
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.ListRow
import com.hyuchia.orbit.ui.orbitViewModel

/** Settings → Assistant, with its model made from the app's connections, settings, conversations and clipboard. */
@Composable
fun AssistantScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext

    val model = orbitViewModel { container ->
        val conversations = object : AssistantConversations {
            override suspend fun any(): Boolean = container.conversations.mapIds().isNotEmpty() || container.conversations.summaries(null).isNotEmpty()

            override suspend fun deleteAll() = container.assistantSession.deleteAll()
        }

        AssistantModel(container.assistant, container.settings, conversations, AndroidKeyClipboard(context))
    }

    AssistantSettings(model, onBack)
}

/**
 * The Assistant screen: what bringing your own AI means, the AIs
 * connected, connecting another, what the assistant may do, and its
 * conversations; the connect sheet and a connection's sheet over it.
 */
@Composable
internal fun AssistantSettings(model: AssistantModel, onBack: () -> Unit) {
    val snackbars = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(model) {
        model.said.collect { said ->
            snackbars.showSnackbar(
                when (said) {
                    is AssistantSaid.Connected -> resources.getString(R.string.assistant_connected, said.name)
                    is AssistantSaid.Disconnected -> resources.getString(R.string.assistant_disconnected, said.name)
                    AssistantSaid.ConversationsDeleted -> resources.getString(R.string.assistant_conversations_deleted)
                },
            )
        }
    }

    SettingsScaffold(stringResource(R.string.assistant_title), onBack, snackbars = snackbars) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp)
                .wrapContentWidth(Alignment.CenterHorizontally)
                .widthIn(max = ReadingWidth),
        ) {
            Introduction(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

            if (model.loaded) {
                Connections(model)
                WhatItMayDo(model)
                Conversations(model)
            }
        }
    }

    model.connect?.let { flow -> ConnectSheet(model, flow) }

    model.opened?.let { flow ->
        model.connected.firstOrNull { it.connection.id == flow.id }?.let { ai -> ConnectionSheet(model, flow, ai) }
    }
}

/** What bringing your own AI means, before anything else: who Orbit talks to, where the key is, and what goes where. */
@Composable
private fun Introduction(modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(
                    stringResource(R.string.assistant_intro_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.semantics { heading() },
                )
            }

            IntroductionLine(Icons.Outlined.PhoneAndroid, stringResource(R.string.assistant_intro_direct))
            IntroductionLine(Icons.Outlined.Key, stringResource(R.string.assistant_intro_key))
            IntroductionLine(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.assistant_intro_terms))
            IntroductionLine(Icons.Outlined.Route, stringResource(R.string.assistant_intro_steps))
        }
    }
}

@Composable
private fun IntroductionLine(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** The AIs connected, each opening its sheet, and "Connect an AI". */
@Composable
private fun Connections(model: AssistantModel) {
    if (model.connected.isNotEmpty()) {
        Heading(stringResource(R.string.assistant_connected_heading))
    }

    model.connected.forEach { ai -> ConnectionRow(ai, onOpen = { model.open(ai.connection) }) }

    val connect: @Composable RowScope.() -> Unit = {
        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.assistant_connect_an_ai))
    }

    // With nothing connected it's what the screen is for; beside AIs connected, one more.
    if (model.connected.isEmpty()) {
        Button(onClick = model::startConnecting, contentPadding = ButtonDefaults.ButtonWithIconContentPadding, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp), content = connect)
    } else {
        FilledTonalButton(onClick = model::startConnecting, contentPadding = ButtonDefaults.ButtonWithIconContentPadding, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp), content = connect)
    }
}

/** An AI connected: its name, who it talks to, its key as it may be shown (or that it needs adding again), and whether it's the default. */
@Composable
private fun ConnectionRow(ai: ConnectedAi, onOpen: () -> Unit) {
    val connection = ai.connection

    ListRow(
        headline = { Text(connectionName(connection), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supporting = {
            Column {
                Text(connectionMaker(connection))

                if (!ai.hasKey) {
                    Text(stringResource(R.string.assistant_add_the_key_again), color = MaterialTheme.colorScheme.error)
                } else {
                    Text(shownKey(ai))
                }
            }
        },
        leading = { MakerMark(connection.maker) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ai.isDefault) {
                    DefaultBadge()
                }

                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
        },
        modifier = Modifier
            .padding(horizontal = 8.dp)
            .clickable(onClick = onOpen)
            .semantics { role = Role.Button },
    )
}

/** A key as it may be shown, once kept: `sk-…a1b2`, or "No key" for a server connected without one. */
@Composable
internal fun shownKey(ai: ConnectedAi): String {
    val shown = ai.shownKey ?: return ""
    return if (ai.connection.maker?.customAddress == true && shown == "…") stringResource(R.string.assistant_no_key) else shown
}

/** "Default", on the connection new conversations use. */
@Composable
internal fun DefaultBadge() {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp)) {
        Text(
            stringResource(R.string.assistant_default),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * A maker's mark: its first letter in a circle (the makers' logos are
 * theirs), each maker in the next of the theme's three container tones, so
 * Claude and ChatGPT, or Gemini and Grok, aren't the same circle; a
 * server's for an OpenAI-compatible one.
 */
@Composable
internal fun MakerMark(maker: Maker?, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val colors = MaterialTheme.colorScheme
    val tones = listOf(colors.tertiaryContainer to colors.onTertiaryContainer, colors.secondaryContainer to colors.onSecondaryContainer, colors.primaryContainer to colors.onPrimaryContainer)
    val (container, content) = if (maker == null || maker.customAddress) colors.surfaceContainerHighest to colors.onSurfaceVariant else tones[Makers.all.indexOfFirst { it.id == maker.id }.coerceAtLeast(0) % tones.size]

    Box(contentAlignment = Alignment.Center, modifier = modifier.size(size).background(container, CircleShape)) {
        if (maker == null || maker.customAddress) {
            Icon(Icons.Outlined.Dns, contentDescription = null, tint = content, modifier = Modifier.size(size / 2))
        } else {
            // Smaller, as in the assistant's model chip, the letter is too.
            Text(maker.product.take(1), style = if (size < 32.dp) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium, color = content)
        }
    }
}

/** The four things the assistant may do, as switches; changing other maps needs reading them. */
@Composable
private fun WhatItMayDo(model: AssistantModel) {
    val settings = model.current

    Heading(stringResource(R.string.assistant_what_it_may_do))

    SettingToggle(
        stringResource(R.string.assistant_reads_other_maps),
        stringResource(R.string.assistant_reads_other_maps_description),
        settings.assistantReadsOtherMaps,
        onChange = model::allowReadingOtherMaps,
    )

    SettingToggle(
        stringResource(R.string.assistant_changes_other_maps),
        stringResource(R.string.assistant_changes_other_maps_description),
        settings.assistantReadsOtherMaps && settings.assistantChangesOtherMaps,
        onChange = model::allowChangingOtherMaps,
        enabled = settings.assistantReadsOtherMaps,
    )

    SettingToggle(
        stringResource(R.string.assistant_uses_web),
        stringResource(R.string.assistant_uses_web_description),
        settings.assistantUsesWeb,
        onChange = model::allowTheWeb,
    )

    SettingToggle(
        stringResource(R.string.assistant_private_maps),
        stringResource(R.string.assistant_private_maps_description),
        settings.assistantPrivateMaps,
        onChange = model::allowPrivateMaps,
    )

    // A free tier whose maker's people may read what's sent: a private map's words would go there too.
    if (model.connected.any { it.connection.maker?.dataUse == DataUse.FreeTierReviewed }) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        ) {
            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.assistant_private_maps_free_tier), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Where the conversations are kept, and deleting them all, asked first. */
@Composable
private fun Conversations(model: AssistantModel) {
    var asking by remember { mutableStateOf(false) }

    Heading(stringResource(R.string.assistant_conversations_heading))

    Text(
        stringResource(R.string.assistant_conversations_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp),
    )

    TextButton(
        onClick = { asking = true },
        enabled = model.hasConversations,
        contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.assistant_delete_conversations))
    }

    if (asking) {
        val dismiss = { asking = false }

        AlertDialog(
            onDismissRequest = dismiss,
            icon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
            title = {
                EscapeCloses(dismiss)
                Text(stringResource(R.string.assistant_delete_conversations_question))
            },
            text = { Text(stringResource(R.string.assistant_delete_conversations_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = false
                        model.deleteConversations()
                    },
                ) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

/** The AI the Settings row names: the default connection's name and who it talks to, or nothing connected. */
@Composable
internal fun AssistantSettingRow(connections: Int, default: Connection?, onOpen: () -> Unit) {
    ListItem(
        onClick = onOpen,
        supportingContent = {
            Text(
                when {
                    default == null -> stringResource(R.string.assistant_setting_description)
                    connections > 1 -> pluralStringResource(R.plurals.assistant_setting_and_more, connections - 1, connectionMaker(default), connections - 1)
                    else -> connectionMaker(default)
                },
            )
        },
        leadingContent = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        modifier = Modifier.padding(horizontal = 8.dp),
    ) {
        Text(if (default == null) stringResource(R.string.assistant_setting_connect) else connectionName(default))
    }
}
