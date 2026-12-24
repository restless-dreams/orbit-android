package com.hyuchia.orbit.map

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.ui.Hint
import com.hyuchia.orbit.ui.Keys
import com.hyuchia.orbit.ui.showsMenuKeys

/**
 * A button that waits in a menu for want of room in its bar ([MapLayout.toolbarMenu],
 * [MapLayout.topBarMenu]): its icon and name, as the button has them, the keys
 * that do the same, what it does, and whether it shows a dot, as the
 * assistant's does while a question of its own waits.
 */
internal class WaitingButton(val icon: ImageVector, val name: String, val keys: Keys?, val onClick: () -> Unit, val dot: Boolean = false)

/**
 * The toolbar's menu (⋮), at its end: the `buttons` that wait in it for want
 * of room, in the toolbar's order. With the assistant's button among them,
 * its dot for a question waiting shows on the menu's button, and its pulse
 * while it works (`asking`, `working`), as they would on its own.
 */
@Composable
internal fun ToolbarMenu(buttons: List<WaitingButton>, asking: Boolean = false, working: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(if (asking) R.string.map_more_tools_asking else R.string.map_more_tools)

    Box {
        Hint(name) {
            IconButton(onClick = { open = true }) {
                Box {
                    PulsingIcon(Icons.Outlined.MoreVert, name, pulsing = working && !asking)

                    if (asking) {
                        Badge(Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        }

        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            WaitingButtonRows(buttons, onPick = { open = false })
        }
    }
}

/**
 * The rows of the `buttons` waiting in a menu, each with its icon, its name
 * and, with a keyboard connected, its keys, as the map's menu shows them.
 * A name takes up to two lines, as the assistant's asking one and a link's
 * "Go to …" need on a phone. Screen readers hear each row by its button's
 * name. `onPick` closes the menu, before the button does what it does.
 */
@Composable
internal fun WaitingButtonRows(buttons: List<WaitingButton>, onPick: () -> Unit) {
    val keys = showsMenuKeys()

    buttons.forEach { button ->
        DropdownMenuItem(
            text = { Text(button.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            leadingIcon = {
                Box {
                    Icon(button.icon, contentDescription = null)

                    if (button.dot) {
                        Badge(Modifier.align(Alignment.TopEnd))
                    }
                }
            },
            trailingIcon = button.keys?.takeIf { keys }?.let { shortcut -> { Text(shortcut.caps.joinToString("+"), style = MaterialTheme.typography.labelLarge) } },
            onClick = {
                onPick()
                button.onClick()
            },
        )
    }
}

/**
 * The idea in focus's buttons among `waiting`, for a menu, in the toolbar's
 * order: where its link to another map goes, its picture or video, its
 * sound, what it holds and its editor, each where it has one.
 */
@Composable
internal fun waitingIdeaButtons(
    idea: MapNode,
    waiting: Set<ToolbarAction>,
    linkTarget: LinkTarget?,
    onFollowLink: (() -> Unit)?,
    onMedia: (() -> Unit)?,
    onSound: (() -> Unit)?,
    soundPlaying: Boolean,
    onDetails: (() -> Unit)?,
    onEdit: (() -> Unit)?,
): List<WaitingButton> {
    val resources = LocalResources.current
    val media = mediaName(idea)
    val sound = soundName(idea, soundPlaying)
    val holds = stringResource(R.string.map_what_the_idea_holds, idea.text)
    val edit = stringResource(R.string.map_edit_the_idea, idea.text)

    return listOfNotNull(
        linkTarget?.takeIf { ToolbarAction.FollowLink in waiting }?.let { target -> onFollowLink?.let { follow -> WaitingButton(Icons.Outlined.NearMe, goTo(target, resources), null, follow) } },
        onMedia?.takeIf { ToolbarAction.Media in waiting }?.let { view -> WaitingButton(mediaIcon(idea), media, null, view) },
        onSound?.takeIf { ToolbarAction.Sound in waiting }?.let { play -> WaitingButton(soundIcon(soundPlaying), sound, null, play) },
        onDetails?.takeIf { ToolbarAction.Details in waiting }?.let { open -> WaitingButton(Icons.Outlined.Description, holds, null, open) },
        onEdit?.takeIf { ToolbarAction.Edit in waiting }?.let { open -> WaitingButton(Icons.Outlined.Edit, edit, MapKeys.Edit, open) },
    )
}

/** The idea's picture's button, or its video's when it has no picture. */
internal fun mediaIcon(idea: MapNode): ImageVector = if (idea.image != null) Icons.Outlined.Image else Icons.Outlined.PlayCircle

/** What the idea's picture's button is called, or its video's when it has no picture. */
@Composable
internal fun mediaName(idea: MapNode): String =
    if (idea.image != null) stringResource(R.string.map_view_the_picture_in, idea.text) else stringResource(R.string.map_play_the_video_in, idea.text)

/** The idea's sound's button: play, or pause while it's `playing`. */
internal fun soundIcon(playing: Boolean): ImageVector = if (playing) Icons.Outlined.PauseCircle else Icons.Outlined.GraphicEq

/** What the idea's sound's button is called: play, or pause while it's `playing`. */
@Composable
internal fun soundName(idea: MapNode, playing: Boolean): String =
    stringResource(if (playing) R.string.audio_pause_the_sound_in else R.string.audio_play_the_sound_in, idea.text)

/** An icon with a gentle pulse while `pulsing`, as the assistant's while it works, drawing no frames otherwise. */
@Composable
internal fun PulsingIcon(icon: ImageVector, contentDescription: String?, pulsing: Boolean) {
    if (pulsing) {
        val alpha by rememberInfiniteTransition(label = "pulse").animateFloat(1f, 0.4f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.graphicsLayer { this.alpha = alpha })
    } else {
        Icon(icon, contentDescription = contentDescription)
    }
}
