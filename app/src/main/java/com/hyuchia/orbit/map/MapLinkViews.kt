package com.hyuchia.orbit.map

import android.content.res.Resources
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.privacy.PrivateOnScreen
import com.hyuchia.orbit.privacy.coverTitle
import com.hyuchia.orbit.ui.Hint

/**
 * Where a link between maps goes, in words: the map's name, and its idea's
 * after it ("🌮 Trip to Oaxaca › Flights"), or only the map's for a link to
 * the whole map, or to an idea only the map's page can find (a `#flights`
 * written by hand). A locked private map is only its cover ("📓 Journal").
 * Null for a locked private map without a cover, and a map that isn't here.
 */
internal fun linkPlace(target: LinkTarget, resources: Resources): String? = when (target) {
    is LinkTarget.Found -> target.idea?.let { resources.getString(R.string.links_map_and_idea, target.title, it.name) } ?: target.title
    is LinkTarget.Locked -> target.cover?.takeUnless { it.isEmpty }?.let(resources::coverTitle)
    is LinkTarget.Trashed -> target.title ?: target.cover?.takeUnless { it.isEmpty }?.let(resources::coverTitle)
    LinkTarget.NotHere, LinkTarget.NotALink -> null
}

/** What an idea's link to another map says where it goes, in its editor's chip: "Goes to 🌮 Trip to Oaxaca › Flights". */
internal fun goesTo(target: LinkTarget, resources: Resources): String = said(
    target,
    resources,
    place = R.string.map_goes_to,
    inTrash = R.string.links_goes_to_in_trash,
    privateMap = R.string.links_goes_to_private_map,
    privateInTrash = R.string.links_goes_to_private_map_in_trash,
    notHere = R.string.links_goes_to_map_not_here,
)

/** What following a link to another map is called, on its buttons and for screen readers: "Go to 🌮 Trip to Oaxaca › Flights". */
internal fun goTo(target: LinkTarget, resources: Resources): String = said(
    target,
    resources,
    place = R.string.map_go_to,
    inTrash = R.string.links_go_to_in_trash,
    privateMap = R.string.links_go_to_private_map,
    privateInTrash = R.string.links_go_to_private_map_in_trash,
    notHere = R.string.links_go_to_map_not_here,
)

/** Where `target` is, in the sentence each case has: a place, one in the trash, a private map without a cover (in the trash or not), or none here. */
private fun said(target: LinkTarget, resources: Resources, place: Int, inTrash: Int, privateMap: Int, privateInTrash: Int, notHere: Int): String {
    val named = linkPlace(target, resources)

    return when {
        target is LinkTarget.Trashed -> if (named != null) resources.getString(inTrash, named) else resources.getString(privateInTrash)
        target is LinkTarget.Locked && named == null -> resources.getString(privateMap)
        named == null -> resources.getString(notHere)
        else -> resources.getString(place, named)
    }
}

/**
 * Where `url`, a link on this map, goes now, if it's a link to another map:
 * found again as maps change, go to the trash, lock and unlock. While private
 * maps are locked and Settings hides them, a private one is a map that isn't
 * on this device. Null for any other link, and for none. Where it names a
 * private map that's unlocked, Recents gets no picture of the screen.
 */
@Composable
internal fun rememberLinkTarget(model: MapViewModel, url: String?): LinkTarget? {
    val targets by model.linkTargets.collectAsStateWithLifecycle()
    val mapLink = url?.takeIf(MapLink::isMapLink)
    val target = remember(mapLink, targets) { mapLink?.let(targets) }
    PrivateOnScreen(remember(target, targets) { model.linking.namesPrivate(target) })
    return target
}

/**
 * What screen readers call a note's links to other maps: where each goes
 * ([goTo]), found again as maps change, go to the trash, lock and unlock, a
 * hidden private map as one that isn't here.
 */
@Composable
internal fun rememberMapLinkNames(model: MapViewModel): (String) -> String {
    val resources = LocalResources.current
    val targets by model.linkTargets.collectAsStateWithLifecycle()
    return remember(targets, resources) { { url -> goTo(targets(url), resources) } }
}

/**
 * The words a link in `note` is written with, `[these](orbit:…)`, for what's
 * said when it can't be followed; the address itself when they can't be found.
 */
internal fun linkWords(note: String?, url: String): String {
    val written = note?.let { Regex("""\[([^\]]*)\]\(\s*<?${Regex.escape(url)}""").find(it) }?.groupValues?.get(1)
    return written?.replace(Regex("""[*_`~]"""), "")?.trim()?.ifEmpty { null } ?: url
}

/**
 * The Details panel's way along an idea's link to another map, styled as a
 * link to another idea's "Go to" is: "Go to 🌮 Trip to Oaxaca › Flights". A
 * link that can only say why it can't be followed (in the trash, or not on
 * this device) is a quieter button, which says so when pressed.
 */
@Composable
internal fun GoToMapButton(target: LinkTarget, onClick: () -> Unit) {
    val label = goTo(target, LocalResources.current)
    val followable = target is LinkTarget.Found || target is LinkTarget.Locked

    if (followable) {
        FilledTonalButton(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(Icons.Outlined.NearMe, contentDescription = null, Modifier.size(ButtonDefaults.IconSize))
            Text("  $label", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(Icons.Outlined.TravelExplore, contentDescription = null, Modifier.size(ButtonDefaults.IconSize))
            Text("  $label", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The toolbar's button for the idea in focus's link to another map: it
 * follows it, and its tooltip and screen readers say where it goes, by the
 * locked private map's cover while it's locked.
 */
@Composable
internal fun FollowLinkButton(target: LinkTarget, onClick: () -> Unit) {
    val label = goTo(target, LocalResources.current)

    Hint(label) {
        IconButton(onClick = onClick) { Icon(Icons.Outlined.NearMe, contentDescription = label) }
    }
}
