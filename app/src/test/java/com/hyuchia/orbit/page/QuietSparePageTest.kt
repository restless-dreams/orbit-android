package com.hyuchia.orbit.page

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewClientCompat
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.assistant.MapToolRun
import com.hyuchia.orbit.assistant.MapToolRunner
import com.hyuchia.orbit.assistant.MapToolsOnText
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.Locale

/**
 * The spare page as the pool watches it while it has jobs, on Robolectric's
 * WebView, which never loads the page itself, so the test says what the page
 * would: one that stops answering, as the release build's did on Home while
 * it drew the cards and the assistant looked through another map, is let go
 * at once, every job on it failing as one a new page can do, and the map
 * tool goes on on a new page; one that's only slow keeps its jobs' time.
 */
@RunWith(AndroidJUnit4::class)
class QuietSparePageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files: File = Files.createTempDirectory("orbit-quiet-pages").toFile()

    /** Where the test's jobs run: the main thread, as the app's do. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * What [sight] belongs to, held for the whole test: the registry keeps only a weak reference to it, and once the
     * garbage collector takes it, the registry throws on a change of state and quietly ignores new observers.
     */
    private val sightOwner = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = sight
    }

    /** Orbit in sight, as Android says it: the pages' waits count only that time. */
    private val sight: LifecycleRegistry = LifecycleRegistry.createUnsafe(sightOwner).also { it.currentState = Lifecycle.State.STARTED }

    /** The lines the pool's pages keep about their troubles. */
    private val troubles = mutableListOf<String>()

    private val pool = PagePool(context, files, troubles = { troubles += it }, sight = sight)

    @After
    fun cleanUp() {
        scope.cancel()
        idle()
        files.deleteRecursively()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Lets the main thread's clock run on by `seconds`, doing what's due meanwhile. */
    private fun pass(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    }

    /** The pool's spare page now, made if there's none. */
    private fun spare(): OrbitPage {
        var page: OrbitPage? = null
        scope.launch { pool.work { page = it } }
        idle()
        return requireNotNull(page)
    }

    /** The page says hello on its channel: what it's sent from then on, in order, goes into the list returned. */
    private fun sayHello(page: OrbitPage): MutableList<String> {
        val sent = mutableListOf<String>()
        page.receive("""{"type":"hello"}""") { sent += it }
        return sent
    }

    private fun commands(sent: List<String>): List<MapCommand> =
        sent.mapNotNull { runCatching { protocolJson.decodeFromString(MapCommand.serializer(), it) }.getOrNull() }

    /** The checks of no text the page was asked to answer, to show it's still answering. */
    private fun asked(sent: List<String>): List<MapCommand.Check> = commands(sent).filterIsInstance<MapCommand.Check>().filter { it.text.isEmpty() }

    /** A thumbnail's picture, asked of the spare page as Home's cards ask for one, until it's answered or fails. */
    private fun thumbnail(failure: (Throwable?) -> Unit) = scope.launch {
        failure(runCatching { pool.work { page -> page.request(String.serializer()) { MapCommand.Snapshot(it, "webp", markdown = "# Trip\n- Book a venue", width = 480, height = 300) } } }.exceptionOrNull())
    }

    @Test
    fun `a spare page that stops answering is let go at once, every job on it failing as one a new page can do`() {
        val page = spare()
        val sent = sayHello(page)
        var picture: Throwable? = Throwable("not yet")
        var tool: Throwable? = Throwable("not yet")
        thumbnail { picture = it }
        pass(3)

        // The assistant looks through another map while the card is drawn, on the same page.
        scope.launch {
            tool = runCatching {
                MapToolRunner.onPages(pool).run("# Plan\n## Launch\n- Book a venue", "find_nodes", JsonObject(mapOf("query" to JsonPrimitive("venue"))), emptyList())
            }.exceptionOrNull()
        }

        pass(9)

        // The page's silence counts from the latest job sent to it.
        assertEquals(emptyList<MapCommand.Check>(), asked(sent))

        pass(2)

        // Ten seconds without a word since: the page is asked to answer.
        assertEquals(1, asked(sent).size)
        assertTrue(page.isAlive)

        pass(28)

        assertTrue(page.isAlive)

        pass(2)

        // It didn't, in half a minute: both jobs fail now, not each after its own minute, as ones a new page can do.
        assertEquals(PageException.Kind.WentQuiet, (picture as? PageException)?.kind)
        assertEquals(PageException.Kind.WentQuiet, (tool as? PageException)?.kind)
        assertFalse(PageException.Kind.WentQuiet.lasting)
        assertFalse(page.isAlive)
        assertTrue(shadowOf(page.webView).wasDestroyCalled())
        assertNotSame(page, spare())

        // One line, with each job's kind and wait: nothing of the maps.
        assertEquals(listOf("The page stopped answering, with jobs waiting (snapshot 43 s, mapTool 40 s): let go"), troubles)
    }

    @Test
    fun `a map tool that waited on a spare page that stopped answering is carried out on a new page`() {
        val maps = MapRepository(File(files, "maps"), File(files, "trash"), NO_STARTERS, FileWords(Locale.US)).also { runBlocking { it.load() } }
        val plan = runBlocking { maps.add("# Plan\n\n## Launch\n\n- Book a venue\n") }
        val first = spare()
        val sentFirst = sayHello(first)
        var ran: MapToolRun? = null
        thumbnail {}

        scope.launch {
            ran = MapToolsOnText(maps, MapToolRunner.onPages(pool)).run(plan, "find_nodes", JsonObject(mapOf("query" to JsonPrimitive("venue"))), emptyList(), beforeChanging = {})
        }

        // The map is read off the main thread, then the call goes to the page.
        until { commands(sentFirst).any { it is MapCommand.MapTool } }
        pass(41)

        // The first page was let go, and the call went to the next one, which answers it as soon as it starts.
        val next = spare()
        assertNotSame(first, next)
        assertNull(ran)
        val sent = sayHello(next)
        val job = commands(sent).filterIsInstance<MapCommand.MapTool>().single().job
        next.receive("""{"type":"result","job":$job,"value":{"ok":true,"text":"1 node matches:\n- Book a venue  #book-a-venue","names":["venue"],"count":1}}""") {}
        idle()

        val answer = requireNotNull(ran).answer
        assertTrue(answer.ok)
        assertEquals("1 node matches:\n- Book a venue  #book-a-venue", answer.text)
        assertNull(requireNotNull(ran).failure)
    }

    @Test
    fun `jobs sent after the page was asked to answer never put that off, so a map tool behind a card's picture goes on on a new page`() {
        val maps = MapRepository(File(files, "maps"), File(files, "trash"), NO_STARTERS, FileWords(Locale.US)).also { runBlocking { it.load() } }
        val plan = runBlocking { maps.add("# Plan\n\n## Launch\n\n- Book a venue\n") }
        val first = spare()
        val sentFirst = sayHello(first)
        var ran: MapToolRun? = null
        // A card's picture on a page that has stopped answering: it's asked to answer at ten seconds.
        thumbnail {}
        pass(36)

        assertEquals(1, asked(sentFirst).size)

        // The assistant looks through another map on the same page meanwhile, as on Home in the release check.
        scope.launch {
            ran = MapToolsOnText(maps, MapToolRunner.onPages(pool)).run(plan, "find_nodes", JsonObject(mapOf("query" to JsonPrimitive("venue"))), emptyList(), beforeChanging = {})
        }

        until { commands(sentFirst).any { it is MapCommand.MapTool } }
        pass(3)

        assertTrue(first.isAlive)

        // Half a minute after it was asked, whatever came since: the page is let go, and the call goes to the next page.
        pass(2)

        assertFalse(first.isAlive)
        assertEquals(1, asked(sentFirst).size)
        val next = spare()
        assertNotSame(first, next)
        val sent = sayHello(next)
        val job = commands(sent).filterIsInstance<MapCommand.MapTool>().single().job
        next.receive("""{"type":"result","job":$job,"value":{"ok":true,"text":"1 node matches:\n- Book a venue  #book-a-venue","names":["venue"],"count":1}}""") {}
        until { ran != null }

        assertTrue(requireNotNull(ran).answer.ok)
        assertEquals(listOf("The page stopped answering, with jobs waiting (snapshot 40 s, mapTool 4 s): let go"), troubles)
    }

    @Test
    fun `a slow job on a spare page that answers keeps the page, and its own minute`() {
        val page = spare()
        val sent = sayHello(page)
        var picture: Throwable? = Throwable("not yet")
        thumbnail { picture = it }

        // The picture waits on the web, as one of a map's pictures from a slow site would: the page answers whenever it's asked.
        repeat(6) {
            pass(10)

            asked(sent).forEach { check -> page.receive("""{"type":"result","job":${check.job},"value":{"title":"","nodes":1,"diagnostics":[],"markdown":""}}""") {} }
        }

        pass(1)

        assertEquals(PageException.Kind.DidNotAnswer, (picture as? PageException)?.kind)
        assertTrue(page.isAlive)
        assertSame(page, spare())
        assertEquals(listOf("Job snapshot got no answer after 60 s"), troubles)
    }

    @Test
    fun `a page busy with a job that works long without a pause is never let go, each job keeping its own minute`() {
        val page = spare()
        val sent = sayHello(page)
        var picture: Throwable? = Throwable("not yet")
        var exported: Throwable? = Throwable("not yet")
        // A card's picture waits on the web, saying nothing.
        thumbnail { picture = it }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9_500))

        // A picture of a whole big map to share: its layout and encoding take the page a while without a pause, in which it
        // answers nothing, nor a check.
        scope.launch {
            exported = runCatching { pool.work { it.request(String.serializer()) { job -> MapCommand.Snapshot(job, "png", markdown = "# Trip", width = 1600, height = 1100, scale = 2.0) } } }.exceptionOrNull()
        }

        pass(55)

        // Never asked to answer, never let go: the card's picture gave up in its own minute, and the export goes on.
        assertEquals(emptyList<MapCommand.Check>(), asked(sent))
        assertEquals(PageException.Kind.DidNotAnswer, (picture as? PageException)?.kind)
        assertEquals("not yet", exported?.message)
        assertTrue(page.isAlive)

        pass(10)

        assertEquals(PageException.Kind.DidNotAnswer, (exported as? PageException)?.kind)
        assertTrue(page.isAlive)
        assertSame(page, spare())
        assertEquals(listOf("Job snapshot got no answer after 60 s", "Job snapshot got no answer after 60 s"), troubles)
    }

    /** Lets the main thread work until `done`, as what runs off it (decoding a picture, writing it) comes back to it. */
    private fun until(done: () -> Boolean) {
        val giveUp = System.currentTimeMillis() + 10_000

        while (!done() && System.currentTimeMillis() < giveUp) {
            idle()
            Thread.sleep(10)
        }

        assertTrue(done())
    }

    /** The page's process stops: it crashed, or Android stopped it. */
    private fun processGone(page: OrbitPage, crashed: Boolean) {
        val client = shadowOf(page.webView).webViewClient as WebViewClientCompat

        client.onRenderProcessGone(
            page.webView,
            object : RenderProcessGoneDetail() {
                override fun didCrash() = crashed

                override fun rendererPriorityAtExit() = 0
            },
        )
    }

    /** The page answers its picture's job with a picture, as a data address. */
    private fun answerPicture(page: OrbitPage, sent: List<String>) {
        val job = commands(sent).filterIsInstance<MapCommand.Snapshot>().single().job
        page.receive("""{"type":"result","job":$job,"value":"data:image/webp;base64,UklGRg=="}""") {}
    }

    @Test
    fun `a card's picture whose page went away is drawn once more on a new page, unless the page's process crashed`() {
        val pictures = MapPictures(pool, File(files, "cache"), "orbit")
        val theme = AppTheme(dark = false, tokens = emptyMap())
        val first = spare()
        sayHello(first)
        var trip: Result<File?>? = null
        scope.launch { trip = runCatching { pictures.thumbnail("trip", "1", null, theme) { "# Trip" } } }

        // The page stops answering: the picture is drawn again on the next page, as soon as it starts.
        pass(41)
        assertFalse(first.isAlive)
        val second = spare()
        answerPicture(second, sayHello(second))
        until { trip != null }

        assertEquals("RIFF", trip?.getOrNull()?.readText())

        // Android stops the page's process, as it does for memory: drawn again too.
        var plan: Result<File?>? = null
        scope.launch { plan = runCatching { pictures.thumbnail("plan", "1", null, theme) { "# Plan" } } }
        until { second.busy }
        processGone(second, crashed = false)
        idle()
        val third = spare()
        answerPicture(third, sayHello(third))
        until { plan != null }

        assertEquals("RIFF", plan?.getOrNull()?.readText())

        // The page's process crashed drawing it: drawing it again may crash it again, taking a map open beside Home with it.
        var library: Result<File?>? = null
        scope.launch { library = runCatching { pictures.thumbnail("library", "1", null, theme) { "# Library" } } }
        until { third.busy }
        processGone(third, crashed = true)
        until { library != null }

        assertNull(library?.getOrNull())
        assertEquals(emptyList<MapCommand.Snapshot>(), commands(sayHello(spare())).filterIsInstance<MapCommand.Snapshot>())
    }

    @Test
    fun `the jobs that can work long without a pause are pictures bigger than a thumbnail, opening and importing files, and conversions`() {
        val long = listOf(
            MapCommand.Snapshot(1, "png", markdown = "# Trip", width = 1600, height = 1100, scale = 2.0),
            MapCommand.Snapshot(2, "png", markdown = "# Trip"),
            MapCommand.ImportFile(3, "PG9wbWwvPg==", "plan.opml"),
            MapCommand.Convert(4, "# Trip", "yaml"),
            MapCommand.Check(5, "# Trip"),
            MapCommand.MapFromText(6, "Trip\n  Lisbon"),
        )

        val short = listOf(
            MapCommand.Snapshot(7, "webp", markdown = "# Trip", width = THUMBNAIL_WIDTH, height = THUMBNAIL_HEIGHT, scale = 2.0),
            MapCommand.Snapshot(8, "webp", markdown = "# Trip", width = 420, height = 280, scale = 1.0),
            MapCommand.MapTool(9, "# Trip", "find_nodes", JsonObject(mapOf("query" to JsonPrimitive("venue")))),
            MapCommand.EditMap(10, "# Trip", title = "Voyage"),
        )

        assertEquals(long.map { true }, long.map(::runsLong))
        assertEquals(short.map { false }, short.map(::runsLong))
    }

    @Test
    fun `a page a screen took isn't watched, as its map says when it can't be drawn`() {
        val page = pool.take()
        val sent = sayHello(page)
        var converted: Throwable? = Throwable("not yet")
        scope.launch { converted = runCatching { page.request(String.serializer()) { MapCommand.Convert(it, "# Trip", "yaml") } }.exceptionOrNull() }

        pass(30)

        assertEquals(emptyList<MapCommand.Check>(), asked(sent))
        assertTrue(page.isAlive)
        assertEquals("not yet", converted?.message)
        page.destroy()
    }

    @Test
    fun `a map's page is let go as another map replaces it, and the next spare is one no screen showed`() {
        val replaced = pool.take()
        sayHello(replaced)
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        replaced.attach(screen)
        screen.setContentView(replaced.webView)
        idle()

        assertTrue(replaced.wasInWindow)

        // The next map takes the spare, then the one it replaces gives its page back, to a pool with no spare.
        val next = pool.take()
        pool.give(replaced)

        // Out of its window, its page is hidden for good, and Chromium freezes a page hidden for five minutes: the
        // work no screen shows would wait on it until it was let go as stuck, as the release build's did on Home.
        assertFalse(replaced.webView.isAttachedToWindow)
        assertFalse(replaced.isAlive)
        assertTrue(shadowOf(replaced.webView).wasDestroyCalled())

        // The next spare is made once the screens have settled, and no screen has shown it.
        pass(2)
        val spare = spare()
        assertNotSame(replaced, spare)
        assertNotSame(next, spare)
        assertTrue(spare.isAlive)
        assertFalse(spare.wasInWindow)
        next.destroy()
    }

    @Test
    fun `a map's page given back to a pool with no spare has the next one made two seconds later, while Orbit is in sight`() {
        val shown = pool.take()
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        shown.attach(screen)
        screen.setContentView(shown.webView)

        // The spare made after the map opened fails a job, and goes: the pool has none.
        pass(3)
        pool.retire(spare())
        idle()

        // Every page alive watches whether Orbit is in sight: here, only the map's.
        assertEquals(1, sight.observerCount)

        pool.give(shown)

        assertEquals(0, sight.observerCount)

        pass(1)

        assertEquals(0, sight.observerCount)

        // Made once the screen has gone, with nothing asking for it.
        pass(1)

        assertEquals(1, sight.observerCount)
    }

    @Test
    fun `a map's page given back while Orbit is out of sight leaves the next one for its return`() {
        val shown = pool.take()
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        shown.attach(screen)
        screen.setContentView(shown.webView)
        pass(3)
        pool.retire(spare())
        idle()
        sight.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

        pool.give(shown)
        pass(5)

        assertEquals(0, sight.observerCount)
    }

    @Test
    fun `a page given back that never got into a window is watched again as the spare`() {
        val page = pool.take()
        val sent = sayHello(page)
        pool.give(page)

        assertSame(page, spare())
        thumbnail {}

        pass(41)

        assertEquals(1, asked(sent).size)
        assertFalse(page.isAlive)
        assertEquals(1, troubles.size)
    }

    @Test
    fun `time Orbit spends out of sight doesn't count against a quiet page`() {
        val page = spare()
        val sent = sayHello(page)
        thumbnail {}
        pass(5)

        // Away for half a minute: Android may freeze the page meanwhile.
        sight.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        pass(30)

        assertEquals(emptyList<MapCommand.Check>(), asked(sent))
        assertTrue(page.isAlive)

        // Back, the page has the five seconds it had left.
        sight.handleLifecycleEvent(Lifecycle.Event.ON_START)
        pass(4)

        assertEquals(emptyList<MapCommand.Check>(), asked(sent))

        pass(2)

        assertEquals(1, asked(sent).size)
    }

    private companion object {
        val NO_STARTERS = object : StarterMaps {
            override fun samples() = emptyList<String>()

            override fun welcome(): StarterMap? = null
        }
    }
}
