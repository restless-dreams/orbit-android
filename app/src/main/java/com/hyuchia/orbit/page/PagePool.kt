package com.hyuchia.orbit.page

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.WeakHashMap

/** How long after a map opens, or closes with no spare page left, the pool makes the next page, once the screen has settled. */
private const val REWARM_DELAY = 2_000L

/**
 * Keeps one Orbit page ready, so a map draws the moment it opens instead of
 * waiting for a WebView to start. The spare page also does the work no screen
 * shows: thumbnails, pictures to export and conversions, and the assistant's
 * map tools on maps no screen shows. It's always a page no screen has shown,
 * which WebView counts as one that shows, so Chromium never freezes it
 * ([give]). Its jobs are watched while it has them
 * ([OrbitPage.watchesJobs]): one that stops answering is let go at once, its
 * jobs failing as ones a new page can do, so a tool waiting behind a
 * thumbnail on it doesn't wait out its own minute too. `troubles` keeps a
 * line about each job that ended without its answer, nothing of a map's in it;
 * `sight` says whether Orbit is in sight, as the pages' waits count only then.
 */
class PagePool(
    context: Context,
    private val mapsDirectory: File,
    private val troubles: (String) -> Unit = {},
    private val sight: Lifecycle = ProcessLifecycleOwner.get().lifecycle,
) {
    private val application = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var spare: OrbitPage? = null
    private val rewarm = Runnable { warm() }

    /** The spare page let go of while it was busy ([release]): it goes once its last job ends, unless Orbit is back first. */
    private var leaving: OrbitPage? = null

    /** Every page the pool made that's still about, wherever it went: the spare, the screens' and the audiences'. */
    private val made = WeakHashMap<OrbitPage, Unit>()

    /** Makes the spare page, if there isn't one. Call it when the app is idle. */
    fun warm() {
        // Back in sight: the spare stays, its work done or not.
        leaving = null
        spareReady()
    }

    /** The spare page, made anew when there's none, or the one there can't be used: its process stopped, or it didn't load. */
    private fun spareReady(): OrbitPage {
        spare?.takeIf { it.isAlive }?.let { return it }
        spare?.destroy()

        return OrbitPage(application, mapsDirectory, sight = sight, troubles = troubles).also { page ->
            made[page] = Unit
            keep(page)
        }
    }

    /** Keeps `page` as the spare: it goes once its work is done if Orbit left meanwhile ([release]), and at once if it stops answering. */
    private fun keep(page: OrbitPage) {
        spare = page
        // Posted, so the page isn't destroyed in the middle of its last job's last step.
        page.onIdle = { handler.post { leaveWhenDone(page) } }
        page.onStuck = { letGo(page) }
        page.watchesJobs = true
    }

    /** Lets `page` go at once, as one that stopped answering: what waited on it has failed already, and the next work has a new page. */
    private fun letGo(page: OrbitPage) {
        if (spare === page) {
            spare = null
        }

        if (leaving === page) {
            leaving = null
        }

        page.destroy()
    }

    /**
     * Lets the spare page go while the app is out of sight: a page and its WebView hold tens
     * of megabytes that Android needs more then. One busy with work no screen shows, as a
     * thumbnail or a widget's picture, goes once its last job ends. The next [warm] makes another.
     */
    fun release() {
        handler.removeCallbacks(rewarm)
        val page = spare ?: return

        if (page.busy) {
            leaving = page
            return
        }

        spare = null
        page.destroy()
    }

    /** Lets `page` go if it was to go once its work was done, and is still the spare with none left. */
    private fun leaveWhenDone(page: OrbitPage) {
        if (leaving !== page || page.busy) {
            return
        }

        leaving = null

        if (spare === page) {
            spare = null
            page.destroy()
        }
    }

    /**
     * Lets `page` go as the spare, as one that failed a job: the next work has a new page. One still busy with
     * other work goes once that's done.
     */
    fun retire(page: OrbitPage) {
        if (spare !== page) {
            return
        }

        spare = null

        if (page.busy) {
            page.onIdle = { handler.post { page.destroy() } }
        } else {
            page.destroy()
        }
    }

    /** A page for a screen to show, never one that can't be used. Give it back with [give] when the screen goes. */
    fun take(): OrbitPage {
        // A screen takes it: it's back in sight.
        leaving = null
        val page = spareReady()
        spare = null
        // A screen's page says when its map can't be drawn: what it's asked is waited for in its own time.
        page.watchesJobs = false
        page.onStuck = null
        handler.removeCallbacks(rewarm)
        handler.postDelayed(rewarm, REWARM_DELAY)
        return page
    }

    /**
     * Takes a page back: it lets go of one a screen showed, which is never the spare, since out of its window its page
     * is hidden for good, and Chromium freezes a page hidden for five minutes, so the work no screen shows would wait
     * on it until the pool let it go as stuck ([OrbitPage.wasInWindow]); a new spare, when there's none, is made once
     * the screen has gone, as after a map opens. A page that never got into a window becomes the spare if there's none
     * alive and it can be used again, a spare that didn't load making way for it; otherwise it goes too.
     */
    fun give(page: OrbitPage) {
        page.listener = null
        page.detach()

        if (!page.isAlive || page.wasInWindow || spare?.isAlive == true) {
            page.destroy()

            if (spare?.isAlive != true && sight.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                handler.removeCallbacks(rewarm)
                handler.postDelayed(rewarm, REWARM_DELAY)
            }

            return
        }

        page.send(MapCommand.Unload)
        // A spare that can't be used, as one that didn't load, still has its view: it goes before this one takes its place.
        spare?.destroy()
        keep(page)
    }

    /** A page for an audience to watch on another screen, made in that screen's context so it's sized for it. */
    fun audiencePage(screen: Context): OrbitPage = OrbitPage(screen, mapsDirectory, AUDIENCE_URL).also { made[it] = Unit }

    /**
     * Calls off, on every page, the jobs drawing pictures of the maps `hides`
     * names ([OrbitPage.revokeJobs]): private maps, as they lock. On the main
     * thread, as the pages' work is.
     */
    fun revokeJobs(hides: (mapId: String) -> Boolean) {
        made.keys.toList().forEach { page -> page.revokeJobs(hides) }
    }

    /** Runs work on the spare page, making one if needed. */
    suspend fun <T> work(job: suspend (OrbitPage) -> T): T = withContext(Dispatchers.Main) {
        job(spareReady())
    }
}
