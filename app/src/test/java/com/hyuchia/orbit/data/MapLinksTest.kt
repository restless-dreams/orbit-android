package com.hyuchia.orbit.data

import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.page.EditedMap
import com.hyuchia.orbit.page.LinkEdit
import com.hyuchia.orbit.page.LinkedIdea
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random

/**
 * Links between maps in the data: where a link leads, what links to a map,
 * and making a link, which writes its target's id and anchor. The page's
 * own edit is held to Orbit in web/map-edits.test.ts; here a light stand-in
 * makes it on maps of headings, as the page would.
 */
class MapLinksTest {
    private val files: File = Files.createTempDirectory("orbit-links").toFile()
    private val maps = File(files, "maps")
    private var now = 1_000_000_000_000L
    private val words = FileWords(Locale.US)
    private val view = MutableStateFlow(PrivateView(locked = false))

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome(): StarterMap? = null
    }

    /** The texts the spare page was asked to edit. */
    private val asked = mutableListOf<String>()

    /** What the spare page does instead of editing, when a test says. */
    private var failing: PageException? = null

    /**
     * The spare page's link edit on a map of headings: the id in the
     * frontmatter (over none, or over the one the app read it with), and the
     * anchor on the line of the idea at its place among the center's, unless
     * it has one; an idea named otherwise is refused, and a map a newer Orbit
     * made is only shown.
     */
    private val editor = object : MapLinkEditor {
        override suspend fun keep(markdown: String, from: List<String>): String? = keeping(markdown, from)

        override suspend fun link(markdown: String, edit: LinkEdit): EditedMap = linking(markdown, edit)
    }

    /** The texts the spare page was asked to keep anchors in. */
    private val keptIn = mutableListOf<String>()

    /** The spare page's keeping on a map of headings: each anchor of `from` back on the idea of the same name, the same place. */
    private fun keeping(markdown: String, from: List<String>): String? {
        keptIn += markdown
        var text = markdown
        val places = MapText.places(markdown)

        for (anchored in from.flatMap { MapText.places(it) }.filter { it.anchor != null }) {
            val place = places.firstOrNull { it.path == anchored.path && it.name == anchored.name && it.anchor == null } ?: continue
            text = text.replace("## ${place.name}\n", "## ${place.name} <!-- orbit anchor: ${anchored.anchor} -->\n")
        }

        return text.takeIf { it != markdown }
    }

    private suspend fun linking(markdown: String, edit: LinkEdit): EditedMap {
        asked += markdown
        failing?.let { throw it }
        meanwhile?.invoke()
        meanwhile = null

        if (MapText.formatVersion(markdown) > 1) {
            return EditedMap(refused = "newer")
        }

        val current = MapOrbitId.read(markdown)
        val orbitId = if (edit.orbitId != null && (current == null || current == edit.replacing)) edit.orbitId else current
        var text = orbitId?.takeIf { it != current }?.let { MapOrbitId.write(markdown, it) } ?: markdown
        var anchor: String? = null

        edit.path?.let { path ->
            val place = MapText.places(text).firstOrNull { it.path == path }

            if (place == null || edit.name != null && place.name != edit.name) {
                return EditedMap(refused = "idea")
            }

            anchor = place.anchor ?: edit.anchor
            val lines = text.lines().toMutableList()
            val line = lines.indexOfFirst { it.startsWith("## ") && it.removePrefix("## ").startsWith(place.name) }

            if (place.anchor == null) {
                lines[line] = "${lines[line]} <!-- orbit anchor: $anchor -->"
            }

            text = lines.joinToString("\n")
        }

        return EditedMap(markdown = text, anchor = anchor, orbitId = orbitId)
    }

    /** Something to do as the spare page makes its edit, as a change landing meanwhile would, once. */
    private var meanwhile: (suspend () -> Unit)? = null

    /** A screen showing a map with `text`, whose page answers `answer` to each link. */
    private fun screen(text: () -> String, answer: (LinkEdit) -> LinkedIdea) = object : ScreenLinking {
        override suspend fun text(): String = text()

        override suspend fun link(edit: LinkEdit): LinkedIdea = answer(edit)
    }

    private suspend fun loaded(): Pair<MapRepository, MapLinks> {
        val repository = MapRepository(maps, File(files, "trash"), starters, words, clock = { now }).also { it.load() }
        val links = MapLinks(repository, view, editor, words, Random(11))
        repository.keepAnchorsWith(links::keepAnchors)
        return repository to links
    }

    /** A map with `markdown`, made a minute after the one before. */
    private suspend fun MapRepository.made(markdown: String): String {
        now += 60_000
        return add(markdown)
    }

    @After
    fun cleanUp() {
        files.deleteRecursively()
    }

    @Test
    fun `a link leads to its map and to the idea with its anchor, or leaves a fragment to the page`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# 🌮 Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n")

        assertEquals(LinkTarget.Found(trip, "🌮 Trip"), links.resolve("orbit:k7q2m9x4fd"))
        assertEquals(LinkTarget.Found(trip, "🌮 Trip", AnchoredIdea("x3f9k2", listOf(0), "Flights"), "x3f9k2"), links.resolve("orbit:k7q2m9x4fd#x3f9k2"))
        assertEquals(LinkTarget.Found(trip, "🌮 Trip", fragment = "flights"), links.resolve("orbit:k7q2m9x4fd#flights"))
        assertEquals(LinkTarget.NotHere, links.resolve("orbit:a000000000"))
        assertEquals(LinkTarget.NotALink, links.resolve("https://example.com"))
    }

    @Test
    fun `a map in the trash says so, live maps come first, and a locked private one shows only its cover`() = runTest {
        val (repository, links) = loaded()
        val journal = repository.made("---\norbitId: j0j0j0j0j0\n---\n\n# Dear diary\n\n## Secret <!-- orbit anchor: s1s1s1 -->\n")
        repository.setPrivate(journal, true)
        repository.setCover(journal, LockedCover("📓", "Journal"))
        val old = repository.made("---\norbitId: t0t0t0t0t0\n---\n\n# Old trip\n")
        val trashed = repository.delete(old)!!

        assertEquals(LinkTarget.Trashed(old, trashed.deleted, "Old trip", null), links.resolve("orbit:t0t0t0t0t0"))

        view.value = PrivateView(locked = true)
        assertEquals(LinkTarget.Locked(journal, LockedCover("📓", "Journal")), links.resolve("orbit:j0j0j0j0j0#s1s1s1"))

        // An assistant kept from private maps finds it exactly as a map that isn't here, locked or not; in the trash too.
        assertEquals(LinkTarget.NotHere, links.resolve("orbit:j0j0j0j0j0", hidingPrivate = true))
        view.value = PrivateView(locked = false)
        assertEquals(LinkTarget.NotHere, links.resolve("orbit:j0j0j0j0j0#s1s1s1", hidingPrivate = true))

        repository.delete(journal)
        view.value = PrivateView(locked = true)
        val gone = links.resolve("orbit:j0j0j0j0j0") as LinkTarget.Trashed
        assertNull(gone.title)
        assertEquals(LockedCover("📓", "Journal"), gone.cover)
    }

    @Test
    fun `of several maps with one id, a link goes to a live one, then the one with its anchor, then the one made first`() = runTest {
        val (repository, links) = loaded()
        val original = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n")
        val kept = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip (changed elsewhere)\n\n## Hotels <!-- orbit anchor: h7q2p1 -->\n")

        assertEquals(original, (links.resolve("orbit:k7q2m9x4fd") as LinkTarget.Found).mapId)
        assertEquals(kept, (links.resolve("orbit:k7q2m9x4fd#h7q2p1") as LinkTarget.Found).mapId)
        // A map's links to its own id stay in it.
        assertEquals(kept, (links.resolve("orbit:k7q2m9x4fd", from = kept) as LinkTarget.Found).mapId)

        repository.delete(original)
        assertEquals(kept, (links.resolve("orbit:k7q2m9x4fd") as LinkTarget.Found).mapId)
    }

    @Test
    fun `an idea that went to a map of its own is found one step further, through the idea left in its place`() = runTest {
        val (repository, links) = loaded()
        val branch = repository.made("---\norbitId: n0n0n0n0n0\n---\n\n# Hotels\n\n## Casa <!-- orbit anchor: c4c4c4 -->\n")
        repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## [Hotels](orbit:n0n0n0n0n0)\n")

        assertEquals(LinkTarget.Found(branch, "Hotels", AnchoredIdea("c4c4c4", listOf(0), "Casa"), "c4c4c4", throughStub = true), links.resolve("orbit:k7q2m9x4fd#c4c4c4"))
    }

    @Test
    fun `a map lists what links to it as it changes, without its own links, the trash's, or a locked map's ideas`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## [Back](orbit:k7q2m9x4fd)\n")
        val plans = repository.made("# Plans\n\n## [Flights](orbit:k7q2m9x4fd#x3f9k2)\n\nSee [the trip](orbit:k7q2m9x4fd).\n")

        assertEquals(
            listOf(
                Backlink(plans, "Plans", path = listOf(0), ideaName = "Flights", to = "x3f9k2"),
                Backlink(plans, "Plans", path = listOf(0), ideaName = "Flights", inNote = true),
            ),
            links.backlinks(trip).first(),
        )

        val journal = repository.made("# Journal\n\n## [Trip](orbit:k7q2m9x4fd)\n\n## [Again](orbit:k7q2m9x4fd#x3f9k2)\n")
        repository.setPrivate(journal, true)
        view.value = PrivateView(locked = true)
        // Once, however many links it holds, as its cover.
        val locked = links.backlinks(trip).first().filter { it.mapId == journal }
        assertEquals(listOf(Backlink(journal, title = null)), locked)
        assertTrue(locked.single().locked)
        assertEquals(2, links.backlinks(trip, hidingPrivate = true).first().size)

        // A save that takes the link away, and a map gone to the trash, link here no more.
        repository.write(plans, "# Plans\n\n## Flights\n")
        repository.delete(journal)
        assertEquals(emptyList<Backlink>(), links.backlinks(trip).first())
    }

    @Test
    fun `linking to a map gives it an id and its idea an anchor, once, as a change of its own`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("# Trip\n\n## Flights\n\n## Hotels\n")

        val linked = links.linkTo(trip, listOf(0), "Flights") as LinkResult.Linked
        val text = repository.read(trip)

        assertTrue(Regex("[a-z][a-z0-9]{9}").matches(linked.link.orbitId))
        assertEquals(linked.link.orbitId, MapOrbitId.read(text))
        assertTrue(text.contains("## Flights <!-- orbit anchor: ${linked.link.fragment} -->"))
        assertEquals(VersionReason.Linked, repository.versions(trip).single().reason)
        assertEquals(LinkTarget.Found(trip, "Trip", AnchoredIdea(linked.link.fragment!!, listOf(0), "Flights"), linked.link.fragment), links.resolve(linked.link.url))

        // Linked again, the map and the idea have what the link needs: nothing is written.
        asked.clear()
        assertEquals(linked, links.linkTo(trip, listOf(0), "Flights"))
        assertEquals(LinkResult.Linked(linked.link.toMap), links.linkTo(trip))
        assertEquals(emptyList<String>(), asked)

        // Another idea keeps the map's id.
        val hotels = links.linkTo(trip, listOf(1), "Hotels") as LinkResult.Linked
        assertEquals(linked.link.orbitId, hotels.link.orbitId)
        assertNotEquals(linked.link.fragment, hotels.link.fragment)
    }

    @Test
    fun `an id the map got from elsewhere while a link was made stays, and the link names it`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("# Trip\n\n## Flights\n")
        // The folder brings another device's id as the spare page makes its edit: the write finds the map changed, and the
        // next try keeps that id.
        meanwhile = { repository.write(trip, "---\norbitId: a000000000\n---\n\n# Trip\n\n## Flights\n") }

        val linked = links.linkTo(trip) as LinkResult.Linked

        assertEquals(MapLink("a000000000"), linked.link)
        assertEquals("a000000000", MapOrbitId.read(repository.read(trip)))
    }

    @Test
    fun `a private map is one that isn't here to an assistant kept from them`() = runTest {
        val (repository, links) = loaded()
        val journal = repository.made("# Journal\n\n## Today\n")
        repository.setPrivate(journal, true)

        assertEquals(LinkResult.NotLinked(MapEditResult.Missing), links.linkTo(journal, hidingPrivate = true))
        assertNull(links.ideas(journal, hidingPrivate = true))
        assertEquals(listOf("Journal", "Today"), links.ideas(journal)!!.map { it.name })
    }

    @Test
    fun `where a link leads changes as private maps lock, and is unknown until the maps are read`() = runTest {
        val repository = MapRepository(maps, File(files, "trash"), starters, words, clock = { now })
        val links = MapLinks(repository, view, editor, words, Random(11))

        assertNull(links.resolving("orbit:j0j0j0j0j0").first())

        repository.load()
        val journal = repository.made("---\norbitId: j0j0j0j0j0\n---\n\n# Dear diary\n")
        repository.setPrivate(journal, true)

        assertEquals(LinkTarget.Found(journal, "Dear diary"), links.resolving("orbit:j0j0j0j0j0").first())
        view.value = PrivateView(locked = true)
        assertEquals(LinkTarget.Locked(journal, null), links.resolving("orbit:j0j0j0j0j0").first())
    }

    @Test
    fun `a link between two maps that share an id gives the one it doesn't lead to an id of its own, in either direction`() = runTest {
        val (repository, links) = loaded()
        val original = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights\n")
        val kept = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip (changed elsewhere)\n\n## Flights\n")
        val budget = repository.made("# Budget\n\n## [The trip](orbit:k7q2m9x4fd)\n")

        // From the copy kept both ways to the original, made first, which the id leads to: the copy gets one of its own, so
        // the original keeps the id, and the budget's link to it still leads there.
        val toOriginal = links.linkTo(original, listOf(0), "Flights", from = kept) as LinkResult.Linked
        assertEquals("k7q2m9x4fd", toOriginal.link.orbitId)
        assertNotEquals("k7q2m9x4fd", MapOrbitId.read(repository.read(kept)))
        assertEquals(original, (links.resolve(toOriginal.link.url, from = kept) as LinkTarget.Found).mapId)
        assertEquals(original, (links.resolve("orbit:k7q2m9x4fd", from = budget) as LinkTarget.Found).mapId)
        assertEquals(setOf(budget), links.backlinks(original).first().map { it.mapId }.toSet())

        // The other way, from an original to its copy: the copy gets its own, the original keeps the one they shared.
        val plans = repository.made("---\norbitId: p0p0p0p0p0\n---\n\n# Plans\n")
        val plansCopy = repository.made("---\norbitId: p0p0p0p0p0\n---\n\n# Plans (changed elsewhere)\n")
        val toCopy = links.linkTo(plansCopy, from = plans) as LinkResult.Linked
        assertNotEquals("p0p0p0p0p0", toCopy.link.orbitId)
        assertEquals(plansCopy, (links.resolve(toCopy.link.url, from = plans) as LinkTarget.Found).mapId)
        assertEquals("p0p0p0p0p0", MapOrbitId.read(repository.read(plans)))

        // A link from a map to itself keeps its id.
        assertEquals(LinkResult.Linked(MapLink("p0p0p0p0p0")), links.linkTo(plans, from = plans))
    }

    @Test
    fun `a copy sharing the id of the map it copies gets one of its own as it's linked to`() = runTest {
        val (repository, links) = loaded()
        repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n")
        val copy = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip (copy)\n")

        val linked = links.linkTo(copy) as LinkResult.Linked

        assertNotEquals("k7q2m9x4fd", linked.link.orbitId)
        assertEquals(linked.link.orbitId, MapOrbitId.read(repository.read(copy)))
        assertEquals(copy, (links.resolve(linked.link.url) as LinkTarget.Found).mapId)
    }

    @Test
    fun `a link to a locked map, a moved idea, a map Orbit can only show or a page that can't is refused, saying why`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("# Trip\n\n## Flights\n")
        val newer = repository.made("---\nschemaVersion: 2\n---\n\n# Newer\n")
        val journal = repository.made("# Journal\n")
        repository.setPrivate(journal, true)
        view.value = PrivateView(locked = true)

        assertEquals(LinkResult.IdeaChanged, links.linkTo(trip, listOf(0), "Hotels"))
        assertEquals(LinkResult.IdeaChanged, links.linkTo(trip, listOf(5), null))
        assertEquals(LinkResult.Locked, links.linkTo(journal))
        assertEquals(LinkResult.NotLinked(MapEditResult.Newer), links.linkTo(newer))
        assertEquals(LinkResult.NotLinked(MapEditResult.Missing), links.linkTo("not-a-map"))

        failing = PageException("This device's WebView is too old to draw maps.", PageException.Kind.TooOld)
        assertEquals(LinkResult.NotLinked(MapEditResult.PageFailed("This device's WebView is too old to draw maps.", lasting = true, kind = PageException.Kind.TooOld)), links.linkTo(trip))
        assertNull(MapOrbitId.read(repository.read(trip)))
    }

    @Test
    fun `the map on screen is linked to through its own page, never the spare page`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("# Trip\n\n## Flights\n")
        val edits = mutableListOf<LinkEdit>()
        // The screen has given the map an id its file doesn't have yet: the link keeps that one.
        val screen = screen({ "---\norbitId: s0s0s0s0s0\n---\n\n# Trip\n\n## Flights\n" }) { edit -> LinkedIdea(anchor = "f1f1f1", orbitId = edit.orbitId).also { edits += edit } }
        links.showing(trip, screen)

        val linked = links.linkTo(trip, listOf(0), "Flights", ideaId = "flights") as LinkResult.Linked

        assertEquals(MapLink("s0s0s0s0s0", "f1f1f1"), linked.link)
        assertEquals(listOf(0), edits.single().path)
        assertEquals("flights", edits.single().id)
        assertEquals("s0s0s0s0s0", edits.single().replacing)
        assertEquals(emptyList<String>(), asked)

        // A change that crossed one from elsewhere isn't a link.
        links.showing(trip, screen({ "# Trip\n" }) { LinkedIdea(refused = "changed") })
        assertEquals(LinkResult.NotLinked(MapEditResult.KeptChanging), links.linkTo(trip))

        // One it can only show says why, as its page does.
        val deleted = screen({ "# Trip\n" }) { LinkedIdea(refused = "deleted") }
        links.showing(trip, deleted)
        assertEquals(LinkResult.NotLinked(MapEditResult.Refused), links.linkTo(trip))

        // Gone from the screen, it's linked to on the spare page again.
        links.notShowing(trip, deleted)
        assertTrue(links.linkTo(trip) is LinkResult.Linked)
        assertEquals(1, asked.size)
    }

    @Test
    fun `undoing past a link's making, typing over it or a version from before it never takes the map's id away`() = runTest {
        val (repository, _) = loaded()
        val trip = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n")

        // A screen's save of text without the id, made on text without it: the id goes back, and the next save on that
        // text is still a save on the map as it is.
        assertEquals(WriteResult.Written, repository.write(trip, "# Trip\n\n## A\n", base = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n"))
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## A\n", repository.read(trip))
        assertEquals(WriteResult.Written, repository.write(trip, "# Trip\n\n## A\n\n## B\n", base = "# Trip\n\n## A\n"))
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## A\n\n## B\n", repository.read(trip))

        // Text with another id of its own, typed by hand, keeps it.
        assertEquals(WriteResult.Written, repository.write(trip, "---\norbitId: a000000000\n---\n\n# Trip\n"))
        assertEquals("a000000000", MapOrbitId.read(repository.read(trip)))
    }

    @Test
    fun `the folder's version of a map keeps its id and the anchors of its ideas still there, and a copy gets no id`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## Hotels\n")
        val current = repository.read(trip)

        assertTrue(repository.replaceFromFolder(trip, "# Trip\n\n## Flights\n\n## Car\n", SyncRecord(folder = "f", file = "Trip.md", hash = "h", modified = 1, size = 1), digest(current)))
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## Car\n", repository.read(trip))
        assertEquals(AnchoredIdea("x3f9k2", listOf(0), "Flights"), (links.resolve("orbit:k7q2m9x4fd#x3f9k2") as LinkTarget.Found).idea)

        val copy = repository.duplicate(trip, repository.read(trip))
        assertNull(MapOrbitId.read(repository.read(copy)))
        assertNull(repository.summary(copy)!!.outline.orbitId)
    }

    @Test
    fun `an Update from a zip made before the map had its id, or with another, keeps the id here`() = runTest {
        val (repository, links) = loaded()
        val trip = repository.made("# Trip\n\n## Flights\n")
        val older = ByteArrayOutputStream().also { repository.writeZip(trip, it) }.toByteArray()
        val linked = links.linkTo(trip, listOf(0), "Flights") as LinkResult.Linked

        val bundle = repository.readBundle(ByteArrayInputStream(older))!!
        repository.receive(bundle, replacing = trip)
        assertEquals(linked.link.orbitId, MapOrbitId.read(repository.read(trip)))
        // The link to the idea still lands: the map no screen shows kept the idea's anchor through the spare page.
        assertEquals(AnchoredIdea(linked.link.fragment!!, listOf(0), "Flights"), (links.resolve(linked.link.url) as LinkTarget.Found).idea)

        repository.write(trip, MapOrbitId.write(repository.read(trip), "a000000000"))
        val other = ByteArrayOutputStream().also { repository.writeZip(trip, it) }.toByteArray()
        repository.write(trip, MapOrbitId.write(repository.read(trip), linked.link.orbitId))
        repository.receive(repository.readBundle(ByteArrayInputStream(other))!!, replacing = trip)
        assertEquals(linked.link.orbitId, MapOrbitId.read(repository.read(trip)))
    }

    @Test
    fun `the id goes back where Orbit reads it, keeps the text's line endings, and only when the text then reads the same`() {
        val current = "---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n"

        assertEquals("\n---\ntags: [a]\norbitId: k7q2m9x4fd\n---\n\n# Trip\n", MapOrbitId.kept("\n---\ntags: [a]\n---\n\n# Trip\n", current))
        assertEquals("\uFEFF---\ntags: [a]\norbitId: k7q2m9x4fd\n---\n# Trip\n", MapOrbitId.kept("\uFEFF---\ntags: [a]\n---\n# Trip\n", current))
        assertEquals("---\r\norbitId: k7q2m9x4fd\r\n---\r\n\r\n# Trip\r\n", MapOrbitId.kept("# Trip\r\n", current))
        assertEquals("---\norbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n", MapOrbitId.kept("---\ntitle: Trip\nnodes:\n  - text: Trip\n", current))
        assertEquals("orbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n", MapOrbitId.kept("title: Trip\nnodes:\n  - text: Trip\n", current))
        // A YAML map after a byte order mark keeps it first, and its keys as a YAML map's.
        assertEquals("\uFEFF---\norbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n", MapOrbitId.kept("\uFEFF---\ntitle: Trip\nnodes:\n  - text: Trip\n", current))
        assertEquals("\uFEFForbitId: k7q2m9x4fd\nnodes:\n  - text: Trip\n", MapOrbitId.kept("\uFEFFnodes:\n  - text: Trip\n", current))
        // A frontmatter that never closes, which Orbit reads as part of the map: the id would change how it reads, so it's left.
        assertEquals("---\ntags: [a]\n# Trip\n", MapOrbitId.kept("---\ntags: [a]\n# Trip\n", current))
        // An Update, or the screen's own undo, keeps the id the map has now over another.
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n# Trip\n", MapOrbitId.kept("---\norbitId: a000000000\n---\n# Trip\n", current, replacing = true))
        assertEquals("---\norbitId: a000000000\n---\n# Trip\n", MapOrbitId.kept("---\norbitId: a000000000\n---\n# Trip\n", current))
    }

    @Test
    fun `an id typed that Orbit doesn't read never takes the place of the map's, though another it reads does`() = runTest {
        val current = "---\norbitId: k7q2m9x4fd\n---\n# Trip\n"
        val yaml = "orbitId: k7q2m9x4fd\ntitle: Trip\nnodes:\n  - text: Trip\n"

        for (typed in listOf("null", "true", "12345", "1e5", "\"two words\"", "")) {
            assertEquals(typed, current, MapOrbitId.kept("---\norbitId: $typed\n---\n# Trip\n", current))
            assertEquals(typed, current, MapOrbitId.kept("---\norbitId: $typed\n---\n# Trip\n", current, replacing = true))
            assertEquals(typed, yaml, MapOrbitId.kept("orbitId: $typed\ntitle: Trip\nnodes:\n  - text: Trip\n", yaml))
        }

        // Said twice, Orbit reads the last: that's the line the id goes back on.
        assertEquals("---\norbitId: a000000000\norbitId: k7q2m9x4fd\n---\n# Trip\n", MapOrbitId.kept("---\norbitId: a000000000\norbitId: false\n---\n# Trip\n", current))
        // An id Orbit reads is the person's choice, as before.
        assertEquals("---\norbitId: a000000000\n---\n# Trip\n", MapOrbitId.kept("---\norbitId: a000000000\n---\n# Trip\n", current))

        // Saved from the source editor, the map keeps its id, and links to it still land.
        val (repository, links) = loaded()
        val trip = repository.made(current)

        assertEquals(WriteResult.Written, repository.write(trip, "---\norbitId: null\n---\n# Trip\n- Typed\n", base = current))
        assertEquals("---\norbitId: k7q2m9x4fd\n---\n# Trip\n- Typed\n", repository.read(trip))
        assertEquals(trip, (links.resolve("orbit:k7q2m9x4fd") as LinkTarget.Found).mapId)
    }

    @Test
    fun `earlier text that lacks anchors the map had is told at a glance`() {
        val now = "# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n"

        assertTrue(MapLinks.losesAnchors("# Trip\n\n## Flights\n", now))
        assertFalse(MapLinks.losesAnchors(now, now))
        assertFalse(MapLinks.losesAnchors("# Trip\n", "# Trip\n\n## Flights\n"))
    }

    @Test
    fun `a map in the trash keeps its id`() = runTest {
        val (repository, _) = loaded()
        val trip = repository.made("---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n")

        assertEquals("k7q2m9x4fd", repository.delete(trip)!!.orbitId)
        assertEquals("k7q2m9x4fd", repository.trash.value.single().orbitId)
    }

    @Test
    fun `a version kept before a link reads back, and is none to older versions`() {
        assertEquals(VersionReason.Linked, VersionReason.read(VersionReason.Linked.toJson()))
        assertEquals("linked", VersionReason.Linked.toJson()["why"].toString().trim('"'))
    }
}
