package com.hyuchia.orbit.data

import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.page.EditedMap
import com.hyuchia.orbit.page.KeptText
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.LinkedIdea
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PagePool
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/** How many times a link's target is written again when it changed while it was being written. */
private const val LINK_TRIES = 3

/**
 * Where a link to a map leads now ([MapLinks.resolve]). Nothing of a locked
 * private map comes out of it but its cover; a map's `mapId` is for opening
 * it, never to show or send: it's made from the map's first name.
 */
sealed interface LinkTarget {
    /**
     * A map here: its title, and, for a link to one of its ideas, the idea
     * the light reading found by its anchor, or none when only the page can
     * find it (a `#flights` written by hand), which [fragment] then asks for
     * as the map opens ([com.hyuchia.orbit.page.MapCommand.Load.fragment]).
     * `throughStub` when the idea was found one step further, in the map an
     * idea of the linked one leads to whole: a branch made a map of its own.
     */
    data class Found(
        val mapId: String,
        val title: String,
        val idea: AnchoredIdea? = null,
        val fragment: String? = null,
        val throughStub: Boolean = false,
    ) : LinkTarget

    /** A private map, locked: only its cover shows, if its owner chose one, and the screen lock opens it. */
    data class Locked(val mapId: String, val cover: LockedCover?) : LinkTarget

    /** In the trash (the one deleted last, of several), to restore: its title, or, while it's a locked private map's, only its cover. */
    data class Trashed(val mapId: String, val deleted: Long, val title: String?, val cover: LockedCover?) : LinkTarget

    /** No map here has that id: made on another phone, or deleted for good. */
    data object NotHere : LinkTarget

    /** Not a link to a map Orbit reads ([MapLink.parse]). */
    data object NotALink : LinkTarget
}

/**
 * A map that links to another, or to an idea in it ([MapLinks.backlinks]):
 * its idea that holds the link, and the anchor of the idea it leads to (none
 * for the whole map, or a fragment only the page finds). A locked private
 * map is only its cover: no title, no idea, once however many links it holds.
 */
data class Backlink(
    val mapId: String,

    /** Its title; null while it's a locked private map's. */
    val title: String?,

    /** What a locked private map shows instead, if its owner chose a cover. */
    val cover: LockedCover? = null,

    /** Where its idea that holds the link is, and that idea's name; null while it's locked. */
    val path: List<Int>? = null,

    val ideaName: String? = null,

    val inNote: Boolean = false,

    /** The anchor of the linked map's idea the link goes to; null for the whole map. */
    val to: String? = null,
) {
    val locked: Boolean get() = title == null
}

/** What came of making a link ([MapLinks.linkTo]). */
sealed interface LinkResult {
    /** The link to put in place: the target has the id and the anchor it names. */
    data class Linked(val link: MapLink) : LinkResult

    /** The target is a private map, locked: it's unlocked first. */
    data object Locked : LinkResult

    /** The idea isn't where the map was read, or is named otherwise now: the map changed meanwhile, and the idea is picked again. */
    data object IdeaChanged : LinkResult

    /**
     * The target couldn't be given its id or anchor, and why: Orbit can only
     * show it ([MapEditResult.Newer], [MapEditResult.Unreadable]), its file
     * can't be read or the maps only read ([MapEditResult.Refused]), it's gone
     * ([MapEditResult.Missing]), the storage didn't take it, it kept changing,
     * or the page couldn't make the change ([MapEditResult.PageFailed]).
     */
    data class NotLinked(val why: MapEditResult) : LinkResult
}

/** Links' edits of a map's text on the spare page, for a map no screen shows. */
interface MapLinkEditor {
    /** Writes a link's id and anchor into the map ([MapCommand.EditMap]'s `link`). */
    suspend fun link(markdown: String, edit: LinkEdit): EditedMap

    /** Puts back the anchors and id `from` gave ideas still there ([MapCommand.KeepLinksOf]); null when nothing needs it. */
    suspend fun keep(markdown: String, from: List<String>): String?

    companion object {
        /** The page's own edits, on the spare page. A page that failed one is let go, so another try has a new one. */
        fun onPages(pages: PagePool) = object : MapLinkEditor {
            override suspend fun link(markdown: String, edit: LinkEdit): EditedMap = onPage(pages) { job -> MapCommand.EditMap(job, markdown, link = edit) }

            override suspend fun keep(markdown: String, from: List<String>): String? =
                pages.work { page ->
                    try {
                        page.request(KeptText.serializer()) { job -> MapCommand.KeepLinksOf(job, markdown, from) }.markdown
                    } catch (failed: PageException) {
                        pages.retire(page)
                        throw failed
                    }
                }

            private suspend fun onPage(pages: PagePool, command: (Int) -> MapCommand): EditedMap = pages.work { page ->
                try {
                    page.request(EditedMap.serializer(), command)
                } catch (failed: PageException) {
                    pages.retire(page)
                    throw failed
                }
            }
        }
    }
}

/**
 * How a map's screen writes a link's id and anchor on its own map, through
 * its page ([MapCommand.Link]), as a link to it is made while it's open: a
 * write from the spare page would come back to it as a change from elsewhere.
 */
interface ScreenLinking {
    /** The map's text as the screen has it now, its latest edits included, which may not be written yet. */
    suspend fun text(): String

    /**
     * Makes `edit` on the map through the page, which answers with the map's
     * id and the idea's anchor now, once the screen has the change. A map the
     * screen can only show answers `refused` with why, as its page says it
     * (`newer`, `unreadable`, `deleted`, `storage`), and one whose change
     * crossed a change from elsewhere, which took its place, `changed`.
     */
    suspend fun link(edit: LinkEdit): LinkedIdea
}

/** The maps by the id links name them by, live and in the trash: worked out once for each list of them. */
private class LinkIndex(val summaries: List<MapSummary>, val trash: List<TrashedMap>) {
    val live: Map<String, List<MapSummary>> = summaries.filter { it.outline.orbitId != null }.groupBy { it.outline.orbitId!! }
    val trashed: Map<String, List<TrashedMap>> = trash.filter { it.orbitId != null }.groupBy { it.orbitId!! }

    /**
     * The live map a link leads to, of the maps with its id: the one it's
     * in (`from`), as a map's links to itself stay in it; else, of those with
     * the idea the fragment names by its anchor, or all, the one made first,
     * since copies are made after what they copy. Never by title.
     */
    fun target(link: MapLink, from: String?, hidingPrivate: Boolean): MapSummary? {
        val candidates = live[link.orbitId].orEmpty().filterNot { hidingPrivate && it.metadata.isPrivate }

        if (candidates.isEmpty()) {
            return null
        }

        candidates.firstOrNull { it.id == from }?.let { return it }
        val anchored = link.fragment?.let { fragment -> candidates.filter { map -> map.outline.anchors.any { it.anchor == fragment } } }.orEmpty()
        return anchored.ifEmpty { candidates }.minWith(compareBy<MapSummary> { it.metadata.created }.thenBy { it.id })
    }

    fun resolve(link: MapLink, from: String?, view: PrivateView, hidingPrivate: Boolean): LinkTarget {
        val map = target(link, from, hidingPrivate) ?: return trashedTarget(link, view, hidingPrivate)

        if (view.hides(map)) {
            return LinkTarget.Locked(map.id, map.metadata.cover)
        }

        val fragment = link.fragment ?: return LinkTarget.Found(map.id, map.title)
        map.outline.anchors.firstOrNull { it.anchor == fragment }?.let { return LinkTarget.Found(map.id, map.title, it, fragment) }

        // One step further: the maps its ideas lead to whole, as a branch made a map of its own leaves a stub that does.
        for (stub in map.outline.links) {
            val whole = MapLink.parse(stub.url)?.takeIf { !stub.inNote && it.fragment == null } ?: continue
            val next = target(whole, null, hidingPrivate)?.takeIf { it.id != map.id } ?: continue
            val idea = next.outline.anchors.firstOrNull { it.anchor == fragment } ?: continue

            if (view.hides(next)) {
                return LinkTarget.Locked(next.id, next.metadata.cover)
            }

            return LinkTarget.Found(next.id, next.title, idea, fragment, throughStub = true)
        }

        return LinkTarget.Found(map.id, map.title, fragment = fragment)
    }

    /** The map in the trash a link leads to when no live map has its id: the one deleted last. */
    private fun trashedTarget(link: MapLink, view: PrivateView, hidingPrivate: Boolean): LinkTarget {
        val item = trashed[link.orbitId].orEmpty().filterNot { hidingPrivate && it.isPrivate }.maxByOrNull { it.deleted } ?: return LinkTarget.NotHere
        val locked = item.isPrivate && view.hides(item.id)
        return LinkTarget.Trashed(item.id, item.deleted, item.title.takeUnless { locked }, item.cover?.takeIf { item.isPrivate })
    }

    /** A new link id, unlike any map's here or in the trash. */
    fun freshId(random: Random): String {
        while (true) {
            val id = MapLink.newOrbitId(random)

            if (id !in live && id !in trashed) {
                return id
            }
        }
    }
}

/**
 * Links between maps, kept as the maps are: an index of the ids and anchors
 * links name maps and ideas by, read from each map's text as Home reads it
 * ([MapOutline]), so it changes whenever a map does (saves, arrivals, the
 * folder, restores, the trash). It says where a link leads ([resolve]), what
 * links to a map ([backlinks]), and makes the address a new link holds,
 * writing its target's id and anchor first ([linkTo]): through the screen
 * showing that map, if one does, else through the spare page. Locked
 * private maps show only their covers, and an assistant kept from private
 * maps (`hidingPrivate`) finds them exactly as maps that aren't here.
 */
class MapLinks(
    private val maps: MapRepository,
    private val privateView: StateFlow<PrivateView>,
    private val editor: MapLinkEditor,
    private val words: Words,
    private val random: Random = SecureRandom().asKotlinRandom(),
) {
    /** The screens showing maps, by map, which write links to their own maps through their pages. */
    private val screens = ConcurrentHashMap<String, ScreenLinking>()

    /** One link made at a time: two made to one map at once would give it two ids. */
    private val making = Mutex()

    @Volatile
    private var index: LinkIndex? = null

    /** The index for the maps and the trash as they are now, worked out again only once either has changed. */
    private fun index(summaries: List<MapSummary> = maps.maps.value.orEmpty(), trash: List<TrashedMap> = maps.trash.value): LinkIndex {
        index?.takeIf { it.summaries === summaries && it.trash === trash }?.let { return it }
        return LinkIndex(summaries, trash).also { index = it }
    }

    /** Map `mapId`'s screen writes links to it through its page while it shows it ([ScreenLinking]). */
    fun showing(mapId: String, linking: ScreenLinking) {
        screens[mapId] = linking
    }

    /** Map `mapId`'s screen with `linking` is gone: links to it are written on the spare page again. */
    fun notShowing(mapId: String, linking: ScreenLinking) {
        screens.remove(mapId, linking)
    }

    /**
     * Where `url` leads now, as followed from map `from` (a link to the map
     * it's in stays in it): the map and the idea, a locked private map's cover,
     * a map in the trash, or none here. A fragment no idea of the map has as
     * its anchor is looked for one step further, in the maps its ideas lead
     * to whole, and then left to the page as the map opens.
     */
    fun resolve(url: String, from: String? = null, hidingPrivate: Boolean = false): LinkTarget {
        val link = MapLink.parse(url) ?: return LinkTarget.NotALink
        return index().resolve(link, from, privateView.value, hidingPrivate)
    }

    /**
     * Where `url` leads, as [resolve] says, as it changes: as maps change,
     * go to the trash, and as private maps lock and unlock, so a link shown
     * while a private map was open hides its title once it locks. Null while
     * the maps are still being read.
     */
    fun resolving(url: String, from: String? = null, hidingPrivate: Boolean = false): Flow<LinkTarget?> =
        combine(maps.maps, maps.trash, privateView) { summaries, trash, view ->
            summaries?.let {
                val link = MapLink.parse(url) ?: return@let LinkTarget.NotALink
                index(it, trash).resolve(link, from, view, hidingPrivate)
            }
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    /**
     * The maps that link to map `mapId`, or to an idea in it, as they change:
     * each link with the idea that holds it, the maps in order. Not the map's
     * own links, nor those of maps in the trash; a locked private map once,
     * as its cover.
     */
    fun backlinks(mapId: String, hidingPrivate: Boolean = false): Flow<List<Backlink>> =
        combine(maps.maps, maps.trash, privateView) { summaries, trash, view -> backlinks(mapId, summaries.orEmpty(), trash, view, hidingPrivate) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private fun backlinks(mapId: String, summaries: List<MapSummary>, trash: List<TrashedMap>, view: PrivateView, hidingPrivate: Boolean): List<Backlink> {
        val target = summaries.firstOrNull { it.id == mapId } ?: return emptyList()
        val index = index(summaries, trash)

        return summaries.flatMap { source ->
            if (source.id == target.id || source.outline.links.isEmpty() || hidingPrivate && source.metadata.isPrivate) {
                return@flatMap emptyList()
            }

            val leading = source.outline.links.mapNotNull { link ->
                val parsed = MapLink.parse(link.url) ?: return@mapNotNull null

                when (val found = index.resolve(parsed, source.id, view, hidingPrivate)) {
                    is LinkTarget.Found -> (found.idea?.anchor to link).takeIf { found.mapId == target.id }
                    is LinkTarget.Locked -> (null to link).takeIf { found.mapId == target.id }
                    else -> null
                }
            }

            when {
                leading.isEmpty() -> emptyList()
                view.hides(source) -> listOf(Backlink(source.id, title = null, cover = source.metadata.cover))
                else -> leading.map { (anchor, link) -> Backlink(source.id, source.title, path = link.path, ideaName = link.name, inNote = link.inNote, to = anchor) }
            }
        }
    }

    /**
     * Map `mapId`'s ideas to pick one to link to, with their names, places
     * and anchors; null while it's a locked private map, when it can't be
     * read, and for a private map when `hidingPrivate`.
     */
    suspend fun ideas(mapId: String, hidingPrivate: Boolean = false): List<IdeaPlace>? {
        val summary = maps.summary(mapId) ?: return null

        if (privateView.value.hides(summary) || summary.unreadable || hidingPrivate && summary.metadata.isPrivate) {
            return null
        }

        return try {
            MapText.places(maps.read(mapId))
        } catch (unreadable: IOException) {
            null
        }
    }

    /**
     * The link to map `mapId`, or to its idea at `path` (its place among its
     * parent's ideas at each level from the center's) named `name` as it was
     * read, writing first what the link needs: the map's id, when it has none
     * or its id leads to another map (a copy's), and the idea's anchor, when
     * it has none of its own. That's one change to the map, with its own
     * version in its history ([VersionReason.Linked]), made through the
     * screen showing the map, if one does ([showing]), which finds the idea
     * by its Orbit id `ideaId` first. A locked private map isn't linked to,
     * nor one Orbit can only show or can't read; an idea that isn't where it
     * was read, or is named otherwise now, is picked again. With
     * `hidingPrivate`, a private map is one that isn't here. `from` is the
     * map the link goes in: when it has the same id as the target (a copy kept
     * both ways and the map it copies), the one of the two that id doesn't
     * lead to gets an id of its own first, so the links that lead to the
     * other stay with it, and this one doesn't lead back to `from`.
     */
    suspend fun linkTo(
        mapId: String,
        path: List<Int>? = null,
        name: String? = null,
        ideaId: String? = null,
        hidingPrivate: Boolean = false,
        from: String? = null,
    ): LinkResult = making.withLock {
        val summary = maps.summary(mapId) ?: return@withLock LinkResult.NotLinked(MapEditResult.Missing)

        if (hidingPrivate && summary.metadata.isPrivate) {
            return@withLock LinkResult.NotLinked(MapEditResult.Missing)
        }

        if (privateView.value.hides(summary)) {
            return@withLock LinkResult.Locked
        }

        if (summary.unreadable) {
            return@withLock LinkResult.NotLinked(MapEditResult.Refused)
        }

        val screen = screens[mapId]
        val targetId = screen?.let { MapOrbitId.read(it.text()) } ?: summary.outline.orbitId
        val sourceId = from?.takeIf { it != mapId }?.let { maps.summary(it)?.outline?.orbitId }

        // Two maps with one id, a copy kept both ways and the map it copies: a link from one to the other would stay in the
        // map it's in (see [resolve]). When the id leads to the target, the source gets one of its own first, and the target,
        // and the other maps' links to it, keep theirs; otherwise the target gets one of its own (see [keepsId]).
        if (sourceId != null && sourceId == targetId && index().target(MapLink(sourceId), from = null, hidingPrivate = false)?.id == mapId) {
            val source = from!!
            val renewed = screens[source]?.let { onScreen(source, it, null, null, null, sourceId) } ?: onSparePage(source, null, null, sourceId)

            if (renewed !is LinkResult.Linked) {
                return@withLock renewed
            }

            return@withLock if (screen != null) onScreen(mapId, screen, path, name, ideaId, null) else onSparePage(mapId, path, name, null)
        }

        if (screen != null) {
            onScreen(mapId, screen, path, name, ideaId, sourceId)
        } else {
            onSparePage(mapId, path, name, sourceId)
        }
    }

    /** A new link id, unlike any map's here or in the trash: a new map's that links will name, such as a branch made a map of its own. */
    fun newId(): String = index().freshId(random)

    /**
     * The link id links into map `mapId`, its text being `text` (the screen's),
     * name it by: the one it has, unless another map is the one that id leads
     * to (a copy's), and then a new one; with the id it has, which the new one
     * takes the place of ([LinkEdit.replacing]). Nothing is written.
     */
    fun ownId(mapId: String, text: String): Pair<String, String?> {
        val here = MapOrbitId.read(text) ?: maps.summary(mapId)?.outline?.orbitId
        return (if (keepsId(mapId, here, null)) here!! else index().freshId(random)) to here
    }

    /**
     * Whether a map whose text has link id `here` keeps it for a new link:
     * unless another map is the one that id leads to (the map copied, when
     * this is a copy), or the link's own map has it too, `sourceId`. One no
     * map is known by yet, as one just given to this map and not saved, is
     * this map's.
     */
    private fun keepsId(mapId: String, here: String?, sourceId: String?): Boolean =
        here != null && here != sourceId && (index().target(MapLink(here), from = null, hidingPrivate = false)?.id ?: mapId) == mapId

    /**
     * What a link to map `mapId` asks of its text: the id it keeps or a new
     * one in place of the one it was read with, `here`, and an anchor none of
     * its ideas has, for an idea.
     */
    private fun edit(mapId: String, text: String, here: String?, fresh: String, path: List<Int>?, name: String?, ideaId: String?, sourceId: String?): LinkEdit {
        val taken = MapText.places(text).mapNotNullTo(HashSet()) { it.anchor }
        val anchor = if (path != null || ideaId != null) MapLink.newAnchor(taken, random) else null
        return LinkEdit(orbitId = if (keepsId(mapId, here, sourceId)) here else fresh, replacing = here, path = path, id = ideaId, name = name, anchor = anchor)
    }

    /**
     * Writes a link's id and anchor through the screen showing its map,
     * which its page answers once the screen has the change: on the map as
     * the screen has it, its edits not written yet included. Text typed in
     * Edit as text that lost the id line still has the map's id, as its file
     * has it: a link never gives the map a new one for that.
     */
    private suspend fun onScreen(mapId: String, screen: ScreenLinking, path: List<Int>?, name: String?, ideaId: String?, sourceId: String?): LinkResult {
        val answer = try {
            val text = screen.text()
            val here = MapOrbitId.read(text) ?: maps.summary(mapId)?.outline?.orbitId
            screen.link(edit(mapId, text, here, index().freshId(random), path, name, ideaId, sourceId))
        } catch (failed: PageException) {
            return LinkResult.NotLinked(failed.result())
        }

        return when (answer.refused) {
            null -> answer.orbitId?.let { LinkResult.Linked(MapLink(it, answer.anchor)) } ?: LinkResult.NotLinked(MapEditResult.Refused)
            "idea" -> LinkResult.IdeaChanged
            "changed" -> LinkResult.NotLinked(MapEditResult.KeptChanging)
            else -> LinkResult.NotLinked(refusal(answer.refused))
        }
    }

    /**
     * Writes a link's id and anchor into its map's text on the spare page,
     * until the map stays that text while it's written. Each try reads the
     * map's id from the text as it is then, so an id another device gave it
     * meanwhile stays.
     */
    private suspend fun onSparePage(mapId: String, path: List<Int>?, name: String?, sourceId: String?): LinkResult {
        val fresh = index().freshId(random)

        repeat(LINK_TRIES) {
            val text = try {
                maps.read(mapId)
            } catch (unreadable: IOException) {
                return LinkResult.NotLinked(if (maps.summary(mapId) == null) MapEditResult.Missing else MapEditResult.Refused)
            }

            val here = MapOrbitId.read(text)

            // Nothing to write when the map has its id and the idea its anchor, the first idea with it.
            if (keepsId(mapId, here, sourceId)) {
                if (path == null) {
                    return LinkResult.Linked(MapLink(here!!))
                }

                val places = MapText.places(text)
                val anchored = places.firstOrNull { it.path == path }?.takeIf { place -> place.anchor != null && places.first { it.anchor == place.anchor } == place }

                if (anchored != null && (name == null || plain(anchored.name) == plain(name))) {
                    return LinkResult.Linked(MapLink(here!!, anchored.anchor))
                }
            }

            val edited = try {
                onPage { editor.link(text, edit(mapId, text, here, fresh, path, name, ideaId = null, sourceId = sourceId)) }
            } catch (failed: PageException) {
                return LinkResult.NotLinked(failed.result())
            }

            when (edited.refused) {
                null -> Unit
                "idea" -> return LinkResult.IdeaChanged
                else -> return LinkResult.NotLinked(refusal(edited.refused))
            }

            val markdown = edited.markdown ?: return LinkResult.NotLinked(MapEditResult.Refused)
            val link = MapLink(edited.orbitId ?: return LinkResult.NotLinked(MapEditResult.Refused), edited.anchor)

            if (markdown == text) {
                return LinkResult.Linked(link)
            }

            when (maps.change(mapId, markdown, base = text, reason = VersionReason.Linked)) {
                WriteResult.Written -> return LinkResult.Linked(link)
                WriteResult.Changed -> Unit
                WriteResult.Refused -> return LinkResult.NotLinked(MapEditResult.Refused)
                WriteResult.Missing -> return LinkResult.NotLinked(MapEditResult.Missing)
                WriteResult.NotWritten -> return LinkResult.NotLinked(MapEditResult.NotWritten)
            }
        }

        return LinkResult.NotLinked(MapEditResult.KeptChanging)
    }

    /**
     * Puts back the anchors map `mapId` had, in `before`, on ideas still there
     * in `after`, the text that just took its place from elsewhere (an Update
     * from a zip, the folder's version), when `after` lacks some, through the
     * spare page. A map a screen shows keeps them itself as it catches up. A
     * page that can't, or a map that changed again meanwhile, keeps `after`.
     */
    suspend fun keepAnchors(mapId: String, before: String, after: String) {
        if (screens[mapId] != null || !losesAnchors(after, before)) {
            return
        }

        val kept = try {
            onPage { editor.keep(after, listOf(before)) }
        } catch (failed: PageException) {
            Logs.warn("MapLinks", "Couldn't keep a map's anchors as another version took its place", failed)
            return
        }

        if (kept != null && kept != after) {
            maps.write(mapId, kept, base = after)
        }
    }

    /** What `make` makes on a page, tried once more when the page failed but a new one may not, as [MapEdits] tries its changes. */
    private suspend fun <T> onPage(make: suspend () -> T): T = try {
        make()
    } catch (failed: PageException) {
        if (failed.kind.lasting) {
            throw failed
        }

        make()
    }

    /** Why a page left a map as it is: Orbit can only show it, as a newer Orbit made it, or it can't read all of it; or the app keeps it from changes. */
    private fun refusal(why: String): MapEditResult = when (why) {
        "newer" -> MapEditResult.Newer
        "unreadable" -> MapEditResult.Unreadable
        else -> MapEditResult.Refused
    }

    /** The page couldn't make the change: its own reason, in its words, is told as the app's "couldn't make the change". */
    private fun PageException.result(): MapEditResult {
        val reason = if (kind == PageException.Kind.Refused) words.string(R.string.page_could_not_make_change) else message.orEmpty()
        return MapEditResult.PageFailed(reason, kind.lasting, kind)
    }

    companion object {
        /** A name by its letters and figures alone, in lowercase: the light reading and Orbit may keep other marks of it. */
        private fun plain(name: String): String = name.filter(Char::isLetterOrDigit).lowercase()

        /**
         * Whether `text`, earlier text of a map coming back over `from` (the
         * map as it was), lacks anchors `from` has: the page is asked to put
         * back those of ideas still there ([com.hyuchia.orbit.page.KeepLinks]).
         * A map without anchors is told at a glance.
         */
        fun losesAnchors(text: String, from: String): Boolean {
            if (!from.contains(ANCHOR_KEY)) {
                return false
            }

            val before = MapText.places(from).mapNotNullTo(HashSet()) { it.anchor }
            return before.isNotEmpty() && !MapText.places(text).mapNotNullTo(HashSet()) { it.anchor }.containsAll(before)
        }
    }
}
