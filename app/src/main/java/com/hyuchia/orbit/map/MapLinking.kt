package com.hyuchia.orbit.map

import android.os.Build
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.IdeaPlace
import com.hyuchia.orbit.data.LinkResult
import com.hyuchia.orbit.data.LinkTarget
import com.hyuchia.orbit.data.LockedCover
import com.hyuchia.orbit.data.MapEditResult
import com.hyuchia.orbit.data.MapLink
import com.hyuchia.orbit.data.MapLinks
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.page.PageException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What following a link between maps does, from map `here` ([MapLinking.follow]). */
internal sealed interface LinkStep {
    /** The map is presented, studied, made into a path or shows an earlier version: the link stays where it is, and the screen says why, as `why`. */
    data class Stays(val why: Int) : LinkStep

    /** The link goes to this same map: it flies to the idea `fragment` names, or to its center, as a `#id` link flies. */
    data class InPlace(val fragment: String?) : LinkStep

    /** Map `map` opens in this one's place, at the idea `fragment` names: through its lock first, when it's a locked private map. */
    data class Opens(val map: String, val fragment: String?) : LinkStep

    /** The map it goes to is in the trash: the screen says so, by `name` (null while it's a locked private one without a cover), and offers to restore it. */
    data class InTrash(val map: String, val deleted: Long, val name: String?, val cover: LockedCover?) : LinkStep

    /** No map here has that id: made on another device, or deleted for good. */
    data object NotHere : LinkStep
}

/** Why a map's screen keeps a link between maps from leaving it now, as the screen says it; null when nothing does. */
internal fun stayingBecause(ui: MapUi): Int? = when {
    ui.presentation != null -> R.string.links_stay_presenting
    ui.study != null -> R.string.links_stay_studying
    ui.pathMaking -> R.string.links_stay_making_path
    ui.showingVersion -> R.string.links_stay_showing_version
    else -> null
}

/**
 * What following `url` from map `here` does, as `target` resolved it: a link
 * to this same map flies in place, as a `#id` link does, but while it's
 * studied; one to another map leaves it, unless the map is busy with
 * something a new map would end (`staying`, see [stayingBecause]), which
 * keeps a map in the trash there too.
 */
internal fun linkStep(url: String, target: LinkTarget, here: String, staying: Int?): LinkStep {
    val fragment = MapLink.parse(url)?.fragment

    return when (target) {
        is LinkTarget.Found -> when {
            // Studying, the map shows only the card it's on: a link doesn't fly over it to another idea either.
            staying == R.string.links_stay_studying -> LinkStep.Stays(staying)
            target.mapId == here -> LinkStep.InPlace(target.fragment)
            staying != null -> LinkStep.Stays(staying)
            else -> LinkStep.Opens(target.mapId, target.fragment)
        }
        is LinkTarget.Locked -> if (staying != null) LinkStep.Stays(staying) else LinkStep.Opens(target.mapId, fragment)
        // Restore isn't offered for a map that couldn't be opened once it's back.
        is LinkTarget.Trashed -> if (staying != null) LinkStep.Stays(staying) else LinkStep.InTrash(target.mapId, target.deleted, target.title, target.cover)
        LinkTarget.NotHere, LinkTarget.NotALink -> LinkStep.NotHere
    }
}

/** A locked private map's cover in words, its emoji and its name ("📓 Journal"), or null when its owner chose none. */
internal fun coverName(cover: LockedCover?): String? =
    listOfNotNull(cover?.icon?.takeIf { it.isNotBlank() }, cover?.name?.takeIf { it.isNotBlank() }).joinToString(" ").ifEmpty { null }

/**
 * Why a link to map `name` wasn't made (`result`), as the screen says it;
 * null when it was. A page that couldn't make the change says why itself.
 */
internal fun notLinkedMessage(result: LinkResult, name: String): ShownText? = when (result) {
    is LinkResult.Linked -> null
    LinkResult.Locked -> ShownText.Resource(R.string.links_not_linked_locked)
    LinkResult.IdeaChanged -> ShownText.Resource(R.string.links_not_linked_idea_changed)
    is LinkResult.NotLinked -> when (val why = result.why) {
        MapEditResult.Newer -> ShownText.Resource(R.string.links_not_linked_newer, listOf(name))
        MapEditResult.Unreadable -> ShownText.Resource(R.string.links_not_linked_unreadable, listOf(name))
        MapEditResult.NotWritten -> ShownText.Resource(R.string.links_not_linked_storage)
        MapEditResult.Missing -> ShownText.Resource(R.string.links_not_linked_missing, listOf(name))
        MapEditResult.KeptChanging -> ShownText.Resource(R.string.links_not_linked_kept_changing, listOf(name))
        is MapEditResult.PageFailed -> ShownText.Resource(R.string.links_not_linked_page, listOf(name, why.reason))
        MapEditResult.Refused, MapEditResult.Written -> ShownText.Resource(R.string.links_not_linked_refused, listOf(name))
    }
}

/** How making a link from an idea to another map went ([MapLinking.linkTo]): made, or not, and why, for the picker to say. */
internal sealed interface Linking {
    data object Made : Linking

    /** Not made, and why. `pickAgain` when the map changed since its ideas were listed: they're listed again. */
    data class NotMade(val why: ShownText, val pickAgain: Boolean = false) : Linking
}

/**
 * Links between maps on map `mapId`'s screen: following one from an idea or
 * its note ([follow]), linking an idea to another map or an idea in it
 * ([linkTo]), and copying a link to an idea of this map ([copyLink]). The
 * app's [MapLinks] finds where links go and gives their targets the id and
 * anchor they name (`links`; none in a test that doesn't need them, and
 * every link then goes to a map that isn't here). This map's own link is an
 * edit like any other (`change`), with Undo; the target keeps its id and
 * anchor whatever happens to it.
 */
internal class MapLinking(
    private val mapId: String,
    private val links: MapLinks?,
    private val ui: StateFlow<MapUi>,
    private val scope: CoroutineScope,

    /** Says something on the screen, or has it open another map. */
    private val say: (MapEvent) -> Unit,

    /** An untitled idea's name, in the app's language. */
    private val untitled: () -> String,

    /** Sets an idea's attributes, as [MapViewModel.change] does: true once it has them. */
    private val change: suspend (nodeId: String, changes: Map<String, JsonElement?>) -> Boolean,

    /** Flies to an idea, pointing at it. */
    private val focus: (nodeId: String) -> Unit,

    /** The Orbit id of the idea a link's fragment names on this map, as its page finds it; null for none. */
    private val findFragment: suspend (fragment: String) -> String?,

    /** A link to this map, or to its idea with that Orbit id, its id and anchor written through its own page. */
    private val linkHere: suspend (ideaId: String?) -> LinkResult,

    /** Copies a link to an idea, as `label`, `text` on the clipboard: false when it couldn't. Marked sensitive on a private map. */
    private val copy: (label: String, text: String) -> Boolean,

    /** Whether this map locked since private maps had locked that many times: what was copied from it then isn't put on the clipboard. */
    private val lockedSince: (locks: Int) -> Boolean,

    /** How many times private maps have locked. */
    private val locks: () -> Int,

    /** Brings a map back from the trash: its id then, or null when it couldn't come back. */
    private val restore: suspend (TrashedMap) -> String?,

    /** The maps in the trash. */
    private val trash: () -> List<TrashedMap>,

    /** A map's summary, as Home has it: whether it's private, or Orbit can't read it, and its title. */
    private val summary: (mapId: String) -> MapSummary?,

    /**
     * Whether private maps answer as maps that aren't on this device now: while
     * they're locked and Settings hides them ([com.hyuchia.orbit.privacy.conceals]).
     */
    private val hiding: () -> Boolean,
) {
    /** Whether the screen has said once already why links to other maps stay on the map while it's busy. */
    private var saidStaying = false

    /**
     * Where `url` leads from this map now: nothing of a locked private map but
     * its cover, and, while private maps are hidden (`hidingPrivate`), a
     * private map answers as one that isn't on this device.
     */
    fun target(url: String, hidingPrivate: Boolean = hiding()): LinkTarget = links?.resolve(url, from = mapId, hidingPrivate = hidingPrivate) ?: LinkTarget.NotHere

    /**
     * Whether what the screen says of `target` names a private map that's
     * unlocked, its title or its ideas: the screen then keeps it out of Recents,
     * and a message saying it goes as private maps lock. A locked one shows
     * only the cover its owner chose to show.
     */
    fun namesPrivate(target: LinkTarget?): Boolean = when (target) {
        is LinkTarget.Found -> summary(target.mapId)?.metadata?.isPrivate == true
        is LinkTarget.Trashed -> target.title != null && trashed(target.mapId, target.deleted)?.isPrivate == true
        else -> false
    }

    private fun trashed(map: String, deleted: Long): TrashedMap? = trash().firstOrNull { it.id == map && it.deleted == deleted }

    /** Map `map`'s ideas, center first, to link to one of them: null while it's locked or hidden, or Orbit can't read it. */
    suspend fun ideas(map: String): List<IdeaPlace>? = links?.ideas(map, hidingPrivate = hiding())

    /**
     * Follows `url`, a link between maps held by idea `idea` (its link, or
     * a link in its note whose words are `text`): to another map, which opens
     * in this one's place, at the idea it names, or to an idea of this one.
     * One that can't be followed says why: its map is in the trash (with
     * Restore), isn't on this device, or this map is presented, studied,
     * made into a path or shows an earlier version (said once). Returns
     * what it did.
     */
    fun follow(url: String, idea: String?, text: String): LinkStep {
        val step = linkStep(url, target(url), mapId, stayingBecause(ui.value))

        when (step) {
            is LinkStep.Stays -> if (!saidStaying) {
                saidStaying = true
                say(MapEvent.Snackbar(ShownText.Resource(step.why)))
            }
            is LinkStep.InPlace -> flyTo(step.fragment)
            is LinkStep.Opens -> say(MapEvent.Follow(step.map, step.fragment, idea))
            is LinkStep.InTrash -> {
                val name = step.name ?: coverName(step.cover)
                val message = if (name != null) ShownText.Resource(R.string.links_target_in_trash, listOf(name)) else ShownText.Resource(R.string.links_private_target_in_trash)
                val private = step.name != null && trashed(step.map, step.deleted)?.isPrivate == true

                say(MapEvent.Offer(message, ShownText.Resource(R.string.common_restore), private) { restoreAndFollow(step, url, idea, text) })
            }
            LinkStep.NotHere -> say(MapEvent.Snackbar(ShownText.Resource(R.string.links_target_not_here, listOf(text.ifBlank { untitled() }))))
        }

        return step
    }

    /** A link to this same map flies to the idea `fragment` names, or, with none or one gone, to the center, saying so. */
    private fun flyTo(fragment: String?) {
        val root = ui.value.map?.root?.id

        if (fragment == null) {
            root?.let(focus)
            return
        }

        scope.launch {
            val found = try {
                findFragment(fragment)
            } catch (failed: PageException) {
                null
            }

            if (found != null) {
                focus(found)
            } else {
                root?.let(focus)
                say(MapEvent.Snackbar(ShownText.Resource(R.string.links_idea_gone)))
            }
        }
    }

    /** Brings the map a link goes to back from the trash, then follows the link there; says so when it couldn't come back. */
    private fun restoreAndFollow(step: LinkStep.InTrash, url: String, idea: String?, text: String) {
        scope.launch {
            val item = trashed(step.map, step.deleted)

            if (item == null || restore(item) == null) {
                val name = step.name ?: coverName(step.cover)
                val message = if (name != null) ShownText.Resource(R.string.links_not_restored, listOf(name)) else ShownText.Resource(R.string.links_private_not_restored)
                say(MapEvent.Snackbar(message, private = step.name != null && item?.isPrivate == true))
                return@launch
            }

            follow(url, idea, text)
        }
    }

    /**
     * Links idea `nodeId` to map `map` (named `name`, for what's said), or
     * to its idea at `path`, named `ideaName` as its outline was read: the
     * map gets its id, and the idea its anchor, then the idea here its link,
     * with Undo, which takes the link off and leaves the target as it is.
     */
    suspend fun linkTo(nodeId: String, map: String, name: String, path: List<Int>?, ideaName: String?): Linking {
        val node = ui.value.nodes[nodeId] ?: return Linking.NotMade(ShownText.Resource(R.string.links_not_linked_idea_gone))

        // A map Orbit can't read is only shown, and nothing is written into it.
        if (summary(map)?.unreadable == true) {
            return Linking.NotMade(ShownText.Resource(R.string.links_not_linked_unreadable, listOf(name)))
        }

        // From this map: a map sharing its id (a copy kept both ways) gets one of its own first, or the link would stay here.
        val made = links?.linkTo(map, path, ideaName, hidingPrivate = hiding(), from = mapId) ?: LinkResult.NotLinked(MapEditResult.Missing)

        if (made !is LinkResult.Linked) {
            val why = notLinkedMessage(made, name) ?: ShownText.Resource(R.string.links_not_linked_refused, listOf(name))
            return Linking.NotMade(why, pickAgain = made == LinkResult.IdeaChanged)
        }

        val linked = try {
            change(nodeId, mapOf("link" to JsonPrimitive(made.link.url)))
        } catch (failed: PageException) {
            return Linking.NotMade(ShownText.Resource(R.string.links_not_linked_page, listOf(name, failed.message.orEmpty())))
        }

        if (!linked) {
            return Linking.NotMade(ShownText.Resource(R.string.links_not_linked_idea_gone))
        }

        val to = if (path != null && ideaName != null) ShownText.Resource(R.string.links_map_and_idea, listOf(name, ideaName)) else ShownText.Plain(name)
        say(MapEvent.Snackbar(ShownText.Resource(R.string.links_linked, listOf(node.label(untitled()), to)), undo = true, private = summary(map)?.metadata?.isPrivate == true))
        return Linking.Made
    }

    /**
     * Copies a link to idea `nodeId` of this map (the whole map, from its
     * center) as markdown, `[Flights](orbit:…#x3f9k2)`: pasted on another
     * map, it makes an idea that links here. This map gets its id, and the
     * idea its anchor, first; from a private map, the clip is marked
     * sensitive, and one that locks meanwhile copies nothing.
     */
    fun copyLink(nodeId: String) {
        val node = ui.value.nodes[nodeId] ?: return
        val locked = locks()

        scope.launch {
            val made = try {
                linkHere(node.id.takeUnless { node.isRoot })
            } catch (failed: PageException) {
                LinkResult.NotLinked(MapEditResult.PageFailed(failed.message.orEmpty()))
            }

            if (lockedSince(locked)) {
                return@launch
            }

            // Why the link wasn't made is about this map, named as its top bar names it.
            if (made !is LinkResult.Linked) {
                val here = ui.value.map?.title?.takeIf { it.isNotBlank() } ?: summary(mapId)?.title ?: node.label(untitled())
                notLinkedMessage(made, here)?.let { say(MapEvent.Snackbar(it)) }
                return@launch
            }

            val label = node.label(untitled())

            if (!copy(label, MapLink.markdown(label, made.link))) {
                say(MapEvent.Snackbar(ShownText.Resource(R.string.map_too_much_to_copy)))
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                // From Android 13 on, Android shows what was copied itself.
                say(MapEvent.Snackbar(ShownText.Resource(R.string.links_copied_link, listOf(label))))
            }
        }
    }
}
