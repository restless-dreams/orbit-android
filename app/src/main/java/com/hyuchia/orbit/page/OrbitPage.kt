package com.hyuchia.orbit.page

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebResourceErrorCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.hyuchia.orbit.BuildConfig
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.R
import com.hyuchia.orbit.media.isPlayerHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.SecureRandom
import kotlin.time.Duration.Companion.seconds

/** The longest a map waits for its page's first frame before it shows anyway (see [OrbitPage.drawn]). */
private val DRAWN_WAIT = 2.seconds

/** Pages are served from the app under a secure origin, so they can use the web's modern APIs. */
const val PAGE_HOST = "appassets.androidplatform.net"
private const val PAGE_URL = "https://$PAGE_HOST/assets/map/index.html"
/** The page an audience watches on a second screen while a map is presented. */
const val AUDIENCE_URL = "https://$PAGE_HOST/assets/map/audience.html"

/** Where a map's pictures are served from: its folder, as `baseUrl` for Orbit. */
fun mapBaseUrl(mapId: String): String = "https://$PAGE_HOST$MAPS_PATH$mapId/"

/** The players the audience's page frames for a map's YouTube and Vimeo videos, as Orbit's media viewer embeds them. */
private const val PLAYER_FRAMES = "https://www.youtube-nocookie.com https://player.vimeo.com"

/**
 * What the app's pages may load: their own scripts and nothing else to run,
 * no plugins and no forms; their own styles; pictures, videos and fonts of
 * their own or from the web; and YouTube's and Vimeo's players, framed.
 * Whatever is at an `http` address is asked for over `https`: WebView would
 * otherwise refuse a map's picture there, since nothing goes over the web
 * in the clear.
 */
internal const val PAGE_POLICY = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
    "img-src 'self' https: data: blob:; media-src 'self' https: blob:; font-src 'self' data:; connect-src 'self' https: data: blob:; " +
    "frame-src $PLAYER_FRAMES; object-src 'none'; base-uri 'none'; form-action 'none'; upgrade-insecure-requests"

/**
 * A job the page couldn't do, and why ([kind]): the page can't do any, or couldn't do this one. `crashed`, for a
 * page that [Kind.Stopped], when its process crashed rather than being stopped by Android or the page closed: the
 * job may be what crashed it, and would again.
 */
class PageException(message: String, val kind: Kind = Kind.JobFailed, val crashed: Boolean = false) : Exception(message) {
    enum class Kind(
        /** Whether no page can do jobs for a while: another try now, or for the next map, would fail the same. */
        val lasting: Boolean,
    ) {
        /** The phone's WebView is too old to draw maps: no page does anything. */
        TooOld(lasting = true),

        /** The page didn't load. */
        DidNotLoad(lasting = true),

        /** The page didn't answer in time: it's stuck, or the phone is too busy for it. */
        DidNotAnswer(lasting = true),

        /** The page's process stopped, or the page closed: a new page can do the job. */
        Stopped(lasting = false),

        /** The page stopped answering while it had jobs, and was let go ([OrbitPage.watchesJobs]): a new page can do the job. */
        WentQuiet(lasting = false),

        /** The page answered this job with an error of its own, in its words, maybe not the app's language. */
        Refused(lasting = false),

        /** The page answered this job with nothing, or with what the app can't read. */
        JobFailed(lasting = false),
    }
}

/**
 * A WebView with Orbit's page loaded, and the channel to it. Pages are made
 * ahead of time by [PagePool], so a map draws as soon as it opens; the
 * context wrapper lets a page made before any screen move into one.
 *
 * The page says hello when its script runs, on the `orbitNative` channel
 * the app adds; commands go back to it on the same channel, as messages it
 * reads as JSON, never as code to run. Commands sent before the hello wait
 * ([WaitingCommands]). Everything here runs on the main thread. `pageUrl` is
 * the map's page, or the audience's ([AUDIENCE_URL]). Either speaks the
 * app's language ([speak]).
 */
class OrbitPage internal constructor(
    private val application: Context,
    mapsDirectory: File,
    private val pageUrl: String = PAGE_URL,

    /** Whether Orbit is in sight: the page's watchdogs count only that time. */
    private val sight: Lifecycle = ProcessLifecycleOwner.get().lifecycle,

    /**
     * Keeps a line about a job that ended without its answer: what kind of
     * job, how long it waited, and why. Never anything of a map's, so
     * release builds keep it ([com.hyuchia.orbit.data.CrashLog.note]).
     */
    private val troubles: (String) -> Unit = {},
) : MapPage {
    /** The page's path: the only one of the app's own this view loads as a page. */
    private val pagePath: String? = pageUrl.toUri().path

    private val context = MutableContextWrapper(application)

    /**
     * Whether what's typed into the page should stay out of keyboards'
     * learning: while it shows a private map, words typed there would come
     * back as suggestions in other apps.
     */
    @Volatile
    override var incognito = false

    private var ready = false
    private val waiting = WaitingCommands()
    private var nextJob = 1
    private val jobs = mutableMapOf<Int, CompletableDeferred<JsonElement?>>()

    /** Each job's kind and when it was asked, by its number, while it lasts: what a line about its trouble says ([troubles]). */
    private val jobsAsked = mutableMapOf<Int, AskedJob>()

    /** Where commands go once the page said hello: back to its own frame, on the channel it said hello on. */
    private var channel: ((String) -> Unit)? = null

    /** The map the page draws, whose pictures it shows. */
    private var showing: String? = null

    /** The map whose pictures the audience's page shows, while it shows one. */
    private var audienceMap: String? = null

    /**
     * The maps whose pictures and videos the page may load at their own
     * addresses: the one it shows, and the audience's. Read as files are
     * asked for, off the main thread.
     */
    @Volatile
    private var readableMaps: Set<String> = emptySet()

    /**
     * The maps jobs are drawing pictures of, by the key each job was given,
     * while it lasts: a job reads its own map's pictures, at its own address
     * ([jobBaseUrl]), and none of another map's, whatever its text points at
     * and whatever else the page does meanwhile. Read off the main thread too.
     */
    @Volatile
    private var jobGrants: Map<String, JobGrant> = emptyMap()

    /** Who hears the page's messages: the screen showing it. */
    override var listener: ((MapMessage) -> Unit)? = null

    /** The map the page was last asked to draw; messages about any other one arrived late, and go nowhere. */
    private var expectedMap: String? = null

    /** Whether the page's process stopped, or the page was destroyed. */
    private var stopped = false

    /** Whether the page's process stopped as it crashed, rather than Android stopping it. */
    private var crashed = false

    /** Whether the page itself didn't load: every job fails at once, rather than waiting for it. */
    private var loadFailed = false

    /** False once the page can't be used again: its process stopped, it didn't load, or it was destroyed. */
    val isAlive: Boolean
        get() = !stopped && !loadFailed

    /** Whether the view is destroyed already: by the page's process stopping, or by [destroy]. */
    private var destroyed = false

    /** Where the waits for the page run: the main thread's own, since a view out of every window, as the spare page is, runs none of its own. */
    private val watching = Handler(Looper.getMainLooper())

    /**
     * Gives up on a page that hasn't said hello by now: its HTML may load but its script never run, or the page
     * never finish loading. Waited for from the page's start ([START_WAIT]), and for less once it has loaded
     * ([HELLO_WAIT]), when the hello should be on its way already. Only time Orbit is in sight counts.
     */
    private val notStarted = SightedWait(watching) { if (!ready) didNotLoad("The page didn't say hello") }

    /** Gives up on a page that hasn't said the map it was sent is ready ([READY_WAIT]), as one stuck drawing it. */
    private val notReady = SightedWait(watching) { didNotLoad("The page didn't say the map was ready") }

    /**
     * Whether the page's jobs are watched for a page that stopped answering:
     * the pool's spare page's, which no screen shows ([PagePool]). While it
     * has jobs, a page that said nothing for [JOB_SILENCE] since its last job
     * was sent is asked to answer, and one that doesn't answer in
     * [ANSWER_WAIT] is given up on ([onStuck]), however many jobs came after
     * the ask, which waits ahead of them: every job on it fails then,
     * rather than each waiting out its own [REQUEST_TIMEOUT]. The page answers
     * between its jobs' steps, so the ask waits behind any step that doesn't
     * pause (a map tool on the biggest map, a picture's layout), and the
     * other pages' too, as they share one renderer: [ANSWER_WAIT] is far past
     * the longest measured. A job that's merely slow, as a picture of a map
     * waiting on the web, is on a page that answers, and keeps its time; and
     * while a job that can work long without a pause is on the page ([runsLong]:
     * a picture bigger than a thumbnail, an import, a conversion), the page is
     * never given up on: its jobs keep their own time.
     */
    var watchesJobs = false
        set(value) {
            field = value

            if (value) {
                watchJobs()
            } else {
                stopWatchingJobs()
            }
        }

    /** Hears that the page stopped answering, its jobs failed already: whoever keeps it lets it go. Without one, it's destroyed. */
    var onStuck: (() -> Unit)? = null

    /** Whether the page said anything since its jobs' watch last looked. */
    private var heard = false

    /** Looks whether a page with jobs said anything for a while, and asks one that didn't to answer. */
    private val quiet = SightedWait(watching) { lookAtQuiet() }

    /** Gives up on a page asked to answer that didn't. */
    private val unanswered = SightedWait(watching) { stuck() }

    /** Pauses the waits while Orbit is out of sight, and counts again once it's back. */
    private val sightWatcher = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> {
                notStarted.pause()
                notReady.pause()
                quiet.pause()
                unanswered.pause()
            }
            Lifecycle.Event.ON_START -> {
                notStarted.resume()
                notReady.resume()
                quiet.resume()
                unanswered.resume()
            }
            else -> Unit
        }
    }

    /** Whether Orbit is in sight now: the waits count. */
    private val inSight: Boolean get() = sight.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** The listener waiting for the window's focus to bring the keyboard up, while one waits. */
    private var focusWaiter: Pair<ViewTreeObserver, ViewTreeObserver.OnWindowFocusChangeListener>? = null

    /** Whether the page is still working on something it was asked for. */
    val busy: Boolean
        get() = jobs.isNotEmpty()

    /** Hears that the page has nothing left to work on: its last job answered, given up on, or no longer wanted. */
    var onIdle: (() -> Unit)? = null

    /** Whether the phone's WebView can draw maps. When it can't, the page isn't loaded and every job fails at once. */
    private val drawsMaps = SystemWebView.of(application).drawsMaps

    /** What the page says when the phone's WebView can't draw maps (see [SystemWebView]). */
    private val tooOld: String get() = application.getString(R.string.page_webview_too_old)

    /** The language and words the page last heard from [speak]. */
    private var spoken: PageWords? = null

    /**
     * Whether the view has been in a window, as a screen's page is. WebView
     * counts a view that never was as one that shows, so its page works off
     * screen; but one that was only while it's in a window that shows. Out
     * of it, the page is hidden for good, and Chromium freezes a page that's
     * hidden for five minutes: what's sent to it then waits until it shows
     * again, which off screen it never does. So the pool never keeps such a
     * page as its spare ([PagePool.give]).
     */
    var wasInWindow = false
        private set

    val webView: WebView = createView(application, mapsDirectory)

    init {
        speak()

        if (drawsMaps) {
            sight.addObserver(sightWatcher)
            notStarted.start(START_WAIT.inWholeMilliseconds, inSight)
        }
    }

    override fun send(command: MapCommand) {
        send(command, job = null)
    }

    /** Sends a command, `job` its number for a job's, and returns it as it went. */
    private fun send(command: MapCommand, job: Int?): String {
        val kind = when (command) {
            is MapCommand.Load -> {
                expectedMap = command.mapId
                showing = command.mapId ?: mapIdOf(command.baseUrl)
                // Read in the language the app speaks now: a map that's just a list gets its top idea named in it.
                speak()
                WaitingCommands.Kind.NewMap
            }
            MapCommand.Unload -> {
                expectedMap = null
                showing = null
                WaitingCommands.Kind.NewMap
            }
            else -> if (job != null) WaitingCommands.Kind.Job else WaitingCommands.Kind.Map
        }

        updateReadableMaps()
        val encoded = protocolJson.encodeToString(MapCommand.serializer(), command)
        sendEncoded(encoded, kind, job)

        if (kind == WaitingCommands.Kind.NewMap) {
            awaitReady()
        }

        return encoded
    }

    private fun updateReadableMaps() {
        readableMaps = setOfNotNull(showing, audienceMap)
    }

    /** A job's map, which it may read while it lasts. */
    private class JobGrant(val job: Int, val mapId: String)

    /** The map whose picture or video the page asks for at `path`, when it may read it: see [readableMaps] and [jobGrants]. */
    private fun readable(path: String): MapMedia? {
        mapMedia(path)?.let { media -> return media.takeIf { it.mapId in readableMaps } }
        val asked = jobMedia(path) ?: return null
        return jobGrants[asked.key]?.let { MapMedia(it.mapId, asked.name) }
    }

    /**
     * Calls off the jobs drawing pictures of maps `hides` names, as private
     * maps lock: what they were given to read, they read no more, and whoever
     * waits for them hears they stopped. Nothing of a private map is read
     * once it's locked, however long a picture of it takes.
     */
    fun revokeJobs(hides: (mapId: String) -> Boolean) {
        val revoked = jobGrants.filterValues { hides(it.mapId) }

        if (revoked.isEmpty()) {
            return
        }

        jobGrants = jobGrants - revoked.keys

        for (grant in revoked.values) {
            jobs[grant.job]?.completeExceptionally(PageException(application.getString(R.string.page_stopped)))
        }
    }

    /**
     * Tells the page the app's language, with the words the page says itself
     * ([PageWords]), when they changed since it last heard them: the language
     * of the screen the page is in, or the app's while it's in none. Orbit's
     * own words follow it. The page hears it as it starts, as it moves into a
     * screen, before each map and job, and whenever its screen's language
     * changes while it shows a map (see `MapCanvas`).
     */
    fun speak() {
        val words = pageWords(context)

        if (words == spoken) {
            return
        }

        spoken = words
        sendEncoded(protocolJson.encodeToString(LanguageCommand.serializer(), LanguageCommand(words)), WaitingCommands.Kind.Words)
    }

    fun send(command: AudienceCommand) {
        val kind = when (command) {
            is AudienceCommand.Show -> {
                audienceMap = mapIdOf(command.baseUrl)
                WaitingCommands.Kind.NewMap
            }
            AudienceCommand.End -> {
                audienceMap = null
                WaitingCommands.Kind.NewMap
            }
            else -> WaitingCommands.Kind.Map
        }

        updateReadableMaps()
        sendEncoded(protocolJson.encodeToString(AudienceCommand.serializer(), command), kind)
    }

    /** Sends a command now, or once the page says hello. A page that didn't load never will, so nothing waits for it. */
    private fun sendEncoded(encoded: String, kind: WaitingCommands.Kind, job: Int? = null) {
        if (!isAlive || !drawsMaps) {
            return
        }

        val channel = channel

        if (!ready || channel == null) {
            waiting.add(encoded, kind, job)
            return
        }

        channel(encoded)
    }

    /**
     * Waits for the page to say the map it's sent is ready ([MapMessage.Ready]), or why it can't draw it
     * ([MapMessage.Error]), from when it's sent: once the page said hello. A map unloaded waits for nothing.
     */
    private fun awaitReady() {
        notReady.cancel()

        if (ready && expectedMap != null && isAlive) {
            notReady.start(READY_WAIT.inWholeMilliseconds, inSight)
        }
    }

    /** Sends a command on the page's channel, which exists only where WebView has message listeners: the page loads nowhere else. */
    private fun post(channel: JavaScriptReplyProxy, encoded: String) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            channel.postMessage(encoded)
        }
    }

    /** Sends a job and waits for its answer. */
    override suspend fun <T> request(answer: DeserializationStrategy<T>, command: (job: Int) -> MapCommand): T {
        if (stopped) {
            throw PageException(application.getString(R.string.page_stopped), PageException.Kind.Stopped, crashed)
        }

        if (!drawsMaps) {
            throw PageException(tooOld, PageException.Kind.TooOld)
        }

        if (loadFailed) {
            throw PageException(application.getString(R.string.page_did_not_load), PageException.Kind.DidNotLoad)
        }

        val job = nextJob++
        val result = CompletableDeferred<JsonElement?>()
        jobs[job] = result
        // Pictures, conversions and ideas caught on the go name what they make up, and say what went wrong, in the app's language.
        speak()
        val asked = command(job)

        // A picture of a map, or ideas caught for it, loads that map's pictures, and only while it's being drawn: from an address of its own.
        val sent = jobBaseUrl(asked)?.let(::mapIdOf)?.let { mapId ->
            val granted = grant(job, mapId)

            when (asked) {
                is MapCommand.Snapshot -> asked.copy(baseUrl = granted)
                is MapCommand.AddIdeas -> asked.copy(baseUrl = granted)
                else -> asked
            }
        } ?: asked

        // An answer that never comes (a message lost, a page stuck) is given up on, rather than waited for forever.
        val value = try {
            jobsAsked[job] = AskedJob(commandKind(send(sent, job)), SystemClock.uptimeMillis(), runsLong(sent))

            // The page's silence counts from its latest job, one it's working on may hold the others up a while; but a
            // check already sent keeps its time, as it's ahead of this job in the page's queue: on a page that's stuck,
            // jobs coming one after another would otherwise put off finding it out for good.
            if (!unanswered.waiting) {
                quiet.cancel()
                watchJobs()
            }

            withTimeout(REQUEST_TIMEOUT) { result.await() }
        } catch (late: TimeoutCancellationException) {
            troubled(job, "got no answer")
            throw PageException(application.getString(R.string.page_did_not_answer), PageException.Kind.DidNotAnswer)
        } finally {
            // Answered, given up on, or no longer wanted by whoever asked: a job left behind would keep the page busy for good.
            val unanswered = jobs.remove(job) != null
            val unsent = waiting.forget(job)
            jobsAsked.remove(job)

            // One the page has, it calls off: its parsing, drawing and pictures would go on for no one.
            if (unanswered && !unsent) {
                sendEncoded(protocolJson.encodeToString(MapCommand.serializer(), MapCommand.Cancel(job)), WaitingCommands.Kind.Map)
            }

            jobGrants = jobGrants.filterValues { it.job != job }

            if (jobs.isEmpty()) {
                stopWatchingJobs()
                onIdle?.invoke()
            }
        }

        val answered = value ?: throw PageException(application.getString(R.string.page_sent_nothing_back))

        // An answer the app can't read fails as the page's, as one that never came does: whoever asked says the job didn't happen.
        return try {
            protocolJson.decodeFromJsonElement(answer, answered)
        } catch (unreadable: IllegalArgumentException) {
            Logs.error(TAG, "The page's answer to job $job can't be read")
            Logs.warn(TAG, "Unreadable answer from the page", unreadable)
            throw PageException(application.getString(R.string.page_sent_unreadable_answer))
        }
    }

    /** Gives job `job` its map `mapId` to read, at an address of its own, by a key no one could guess: the address. */
    private fun grant(job: Int, mapId: String): String {
        val key = ByteArray(16).also(keys::nextBytes).joinToString("") { "%02x".format(it) }
        jobGrants = jobGrants + (key to JobGrant(job, mapId))
        return jobBaseUrl(key)
    }

    /**
     * A job's kind, as the protocol names its command (`mapTool`, `snapshot`), when it was asked, by the uptime clock,
     * and whether it can work long without a pause ([runsLong]).
     */
    private class AskedJob(val kind: String, val at: Long, val long: Boolean)

    /** How long `asked` has waited, in whole seconds. */
    private fun waited(asked: AskedJob): Long = (SystemClock.uptimeMillis() - asked.at) / 1_000

    /** Keeps a line about job `job`, which `ended` without its answer: its kind and how long it waited, nothing of its map. */
    private fun troubled(job: Int, ended: String) {
        val each = jobsAsked[job] ?: return
        trouble("Job ${each.kind} $ended after ${waited(each)} s")
    }

    /** Keeps `line`, about the page's jobs and never a map, in the phone's log in every build, and where [troubles] keeps it. */
    private fun trouble(line: String) {
        Logs.error(TAG, line)
        troubles(line)
    }

    /** Watches the page's jobs, if it has any to watch, from its hello: see [watchesJobs]. */
    private fun watchJobs() {
        if (!watchesJobs || !ready || !isAlive || destroyed || jobs.isEmpty() || quiet.waiting || unanswered.waiting) {
            return
        }

        heard = false
        quiet.start(JOB_SILENCE.inWholeMilliseconds, inSight)
    }

    private fun stopWatchingJobs() {
        quiet.cancel()
        unanswered.cancel()
    }

    /**
     * A while after the watch last looked: a page that said something since,
     * or that has a job that can work long without a pause, is left to its
     * jobs; one that said nothing is asked to answer, with a check of no text,
     * which the page answers as soon as what it's working on pauses.
     */
    private fun lookAtQuiet() {
        if (!watchesJobs || !isAlive || destroyed || jobs.isEmpty()) {
            return
        }

        if (heard || jobsAsked.values.any { it.long }) {
            watchJobs()
            return
        }

        val ping = nextJob++
        sendEncoded(protocolJson.encodeToString(MapCommand.serializer(), MapCommand.Check(ping, "")), WaitingCommands.Kind.Job, ping)
        unanswered.start(ANSWER_WAIT.inWholeMilliseconds, inSight)
    }

    /**
     * The page didn't answer, though asked: its jobs fail now, as ones a new
     * page can do ([PageException.Kind.WentQuiet]), and whoever keeps the page
     * lets it go ([onStuck]). The line kept says each job's kind and wait.
     */
    private fun stuck() {
        if (!isAlive || destroyed || jobs.isEmpty()) {
            return
        }

        // One that can work long without a pause came meanwhile: the page keeps it, and its time.
        if (jobsAsked.values.any { it.long }) {
            watchJobs()
            return
        }

        trouble("The page stopped answering, with jobs waiting (${jobsAsked.values.joinToString { "${it.kind} ${waited(it)} s" }}): let go")
        abandon(application.getString(R.string.page_did_not_answer), PageException.Kind.WentQuiet)
        (onStuck ?: ::destroy).invoke()
    }

    private var attachment = 0

    /**
     * Moves the page into a screen, so menus, selection and the keyboard work
     * in it. Returns the attachment, for [detach]: when a screen changes its
     * layout, the new place can take the page before the old one lets go.
     */
    fun attach(screen: Context): Int {
        (webView.parent as? ViewGroup)?.removeView(webView)
        context.baseContext = screen
        attachment += 1
        // The page speaks the screen's language: a screen made again as the app's language changes takes the page it had.
        speak()
        return attachment
    }

    /** Takes the page out of its screen, unless another place took it since `attachment`. */
    fun detach(attachment: Int = this.attachment) {
        if (attachment != this.attachment) {
            return
        }

        // A keyboard still waiting for the screen's focus doesn't come up on the next screen.
        stopWaitingForFocus()
        (webView.parent as? ViewGroup)?.removeView(webView)
        context.baseContext = application
    }

    fun destroy() {
        detach()
        abandon(application.getString(R.string.page_closed), PageException.Kind.Stopped, ended = "lost its page, which closed")
        destroyView()
        stopped = true
        listener = null
    }

    /**
     * Destroys the view once: a page whose process stopped destroyed it already, and older WebViews don't take a
     * second. Nothing waits on the page from then on: a watchdog would touch a view that's gone.
     */
    private fun destroyView() {
        if (!destroyed) {
            destroyed = true
            stopWatching()
            webView.destroy()
        }
    }

    /** Stops waiting for the page to start, to say its map is ready, or to answer while it has jobs. */
    private fun stopWatching() {
        notStarted.cancel()
        notReady.cancel()
        stopWatchingJobs()
        sight.removeObserver(sightWatcher)
    }

    /**
     * The page won't draw maps: it didn't load, or it loaded but never started or never drew its map. What waits
     * for it fails now, what's asked of it later fails at once, and the screen showing it says so, with the way to
     * load it again, rather than waiting for the map for good. What the page says from then on goes nowhere: a map
     * it says is ready after all, or a save, would come to a screen that has given it up, and whose commands it no
     * longer takes. `why` is for the log alone.
     */
    private fun didNotLoad(why: String) {
        if (!isAlive || destroyed) {
            return
        }

        Logs.warn(TAG, why)
        loadFailed = true
        ready = false
        channel = null
        stopWatching()
        abandon(application.getString(R.string.page_did_not_load), ended = "lost its page, which didn't load")
        listener?.invoke(MapMessage.DidNotLoad)
    }

    /**
     * Brings the keyboard up for the field the page focused: a page can't,
     * without a tap of its own. A menu that just closed may still hold the
     * window's focus, and Android ignores the keyboard until it comes back.
     */
    fun showKeyboard() {
        // A view that's gone has no field to type in.
        if (destroyed) {
            return
        }

        val view = webView

        val show = Runnable {
            if (!view.hasFocus()) {
                view.requestFocus()
            }

            view.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(view, 0)
        }

        stopWaitingForFocus()

        if (view.hasWindowFocus()) {
            view.post(show)
            return
        }

        val observer = view.viewTreeObserver

        val waiter = object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (hasFocus) {
                    stopWaitingForFocus()
                    view.post(show)
                }
            }
        }

        observer.addOnWindowFocusChangeListener(waiter)
        focusWaiter = observer to waiter
    }

    fun hideKeyboard() {
        // A keyboard still waiting for the window's focus doesn't come up after the field closed.
        stopWaitingForFocus()
        webView.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(webView.windowToken, 0)
    }

    /**
     * Waits until what the page shows now is ready to be drawn, so the next
     * frame shows it: a big map paints a moment after the page says it's
     * ready. A page out of sight is never drawn, so the wait ends after
     * [DRAWN_WAIT] whatever happens.
     */
    override suspend fun drawn() {
        // A view that's gone draws nothing more, and never says so.
        if (destroyed) {
            return
        }

        val drawn = CompletableDeferred<Unit>()

        webView.postVisualStateCallback(
            0,
            object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    drawn.complete(Unit)
                }
            },
        )
        withTimeoutOrNull(DRAWN_WAIT) { drawn.await() }
    }

    private fun stopWaitingForFocus() {
        focusWaiter?.let { (observer, waiter) ->
            if (observer.isAlive) {
                observer.removeOnWindowFocusChangeListener(waiter)
            }
        }

        focusWaiter = null
    }

    /**
     * A message from the page, said on its channel: `reply` sends commands
     * back on it, to the page's own frame. Internal for tests, which say what
     * a page would.
     */
    internal fun receive(data: String, reply: (String) -> Unit) {
        // A page given up on says nothing more (see [didNotLoad]).
        if (loadFailed) {
            return
        }

        // Whatever it says, the page is answering: its jobs' watch starts again ([watchesJobs]).
        heard = true

        if (unanswered.waiting) {
            unanswered.cancel()
            watchJobs()
        }

        val element = try {
            protocolJson.parseToJsonElement(data).jsonObject
        } catch (error: IllegalArgumentException) {
            unreadable(null, error)
            return
        }

        val message = try {
            protocolJson.decodeFromJsonElement(MapMessage.serializer(), element)
        } catch (error: IllegalArgumentException) {
            unreadable(element, error)
            return
        }

        // A message about a map the page drew before this one (a save that arrived late, say) never reaches this one's screen.
        val about = (element["map"] as? JsonPrimitive)?.contentOrNull

        if (message !is MapMessage.Result && about != null && about != expectedMap) {
            return
        }

        when (message) {
            MapMessage.Hello -> {
                channel = reply
                ready = true
                notStarted.cancel()
                waiting.take().forEach(reply)
                // A map sent before the hello reaches the page only now, and so do its jobs.
                awaitReady()
                watchJobs()
            }
            is MapMessage.Ready, is MapMessage.Error -> notReady.cancel()
            is MapMessage.Result -> {
                val job = jobs.remove(message.job) ?: return

                if (message.error != null) {
                    job.completeExceptionally(PageException(message.error, PageException.Kind.Refused))
                } else {
                    job.complete(message.value)
                }

                return
            }
            is MapMessage.EditorOpen -> showKeyboard()
            MapMessage.EditorClose -> hideKeyboard()
            else -> Unit
        }

        listener?.invoke(message)
    }

    /**
     * A message the app can't read, which means it and its pages disagree on
     * what they say (ProtocolTest checks they don't): a save in it would be
     * lost, so it's an error in every build. Release builds log its kind
     * alone, since the rest can be a map's text.
     */
    private fun unreadable(element: JsonObject?, error: IllegalArgumentException) {
        Logs.error(TAG, "The page sent a ${messageKind(element)} message the app can't read")
        Logs.warn(TAG, "Unreadable message from the page", error)
    }

    /**
     * The page will do nothing more: every job fails with `reason`, as `kind` (a page that didn't load, unless it
     * stopped or closed), and nothing waits for a hello that won't come. A line is kept for each job, saying it
     * `ended` so, unless the page's own line said it already.
     */
    private fun abandon(reason: String, kind: PageException.Kind = PageException.Kind.DidNotLoad, ended: String? = null) {
        ended?.let { jobs.keys.forEach { job -> troubled(job, it) } }
        jobs.values.forEach { it.completeExceptionally(PageException(reason, kind, crashed)) }
        jobs.clear()
        waiting.clear()
        stopWatchingJobs()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView(application: Context, mapsDirectory: File): WebView {
        val assets = WebViewAssetLoader.Builder()
            .setDomain(PAGE_HOST)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(application))
            // The app's font, for the map: res/font/google_sans_flex.ttf is /res/font/google_sans_flex.ttf.
            .addPathHandler("/res/", WebViewAssetLoader.ResourcesPathHandler(application))
            .build()
        // The map's page draws an animated picture's first frame: drawn moving, its planet would keep the page drawing.
        // The audience's screen, like the room's browsers and web pages, plays it. Both draw a HEIC picture as a JPEG,
        // which Chromium draws, as web pages, prints and a TV carry it.
        val files = MapFiles(mapsDirectory, FirstFrames(File(application.cacheDir, FIRST_FRAMES_DIRECTORY)), animations = pageUrl != AUDIENCE_URL)

        return object : WebView(context) {
            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
                val connection = super.onCreateInputConnection(outAttrs)

                if (incognito) {
                    outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }

                return connection
            }
        }.apply {
            // The page is transparent: Compose paints the background, so there is never a white flash.
            setBackgroundColor(Color.TRANSPARENT)
            // A map has no forms to fill in, so the phone's autofill service, which can be another
            // company's, never sees what's typed into one.
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            // The app plays its own haptics; the view's long-press buzz would double them.
            isHapticFeedbackEnabled = false
            setOnLongClickListener { true }
            // With a keyboard, the map shows which idea has the focus itself: no tint over the whole view.
            defaultFocusHighlightEnabled = false
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            // The audience's screen has no one to touch it: its videos start, with their sound, as the presenter starts them.
            // Every other page waits for a tap.
            settings.mediaPlaybackRequiresUserGesture = pageUrl != AUDIENCE_URL
            // The page sizes its own text, and maps zoom: the phone's font size would only make labels outgrow their planets.
            settings.textZoom = 100
            // Taking the focus from a keyboard, the page keeps its own: by default, the view would move
            // the page's focus to its first node, out of a field the map just opened. The page puts the
            // focus on the map itself when a key needs it.
            settings.setNeedInitialFocus(false)
            // Pages work while no screen shows them: thumbnails are drawn off screen.
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)

            // Once in a window, the page is hidden whenever it's out of one (see wasInWindow).
            addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        wasInWindow = true
                    }

                    override fun onViewDetachedFromWindow(view: View) = Unit
                },
            )

            webViewClient = PageClient(assets, files)
            webChromeClient = QuietChrome(players = pageUrl == AUDIENCE_URL)

            if (drawsMaps && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                // Only the page itself talks to the app: a frame inside it, even one of the app's own files, doesn't.
                WebViewCompat.addWebMessageListener(this, "orbitNative", setOf("https://$PAGE_HOST")) { _, message, _, isMainFrame, replyProxy ->
                    if (isMainFrame) {
                        message.data?.let { data -> receive(data) { encoded -> post(replyProxy, encoded) } }
                    }
                }

                loadUrl(pageUrl)
            } else {
                post { listener?.invoke(MapMessage.Error(tooOld)) }
            }
        }
    }

    /**
     * Keeps the page's console out of the phone's log in release builds: its
     * messages can quote a map (a link it blocked, say). Like a view with no
     * such client, it shows no alert, confirm or prompt dialogs. With
     * `players`, for the audience's page, YouTube's and Vimeo's players may
     * play protected videos, as Vimeo's are; nothing else is granted.
     */
    internal class QuietChrome(private val players: Boolean) : WebChromeClient() {
        override fun onConsoleMessage(message: ConsoleMessage): Boolean = !BuildConfig.DEBUG

        override fun onPermissionRequest(request: PermissionRequest) {
            val protectedMedia = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID

            if (players && isPlayerHost(request.origin.host) && request.resources.contentEquals(arrayOf(protectedMedia))) {
                request.grant(arrayOf(protectedMedia))
            } else {
                request.deny()
            }
        }

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
            result.cancel()
            return true
        }
    }

    /**
     * Serves the page, with its content policy, and the pictures and videos
     * of the maps it draws, a video the parts it asks for; sends other links
     * out, and survives the page's process stopping.
     */
    private inner class PageClient(private val assets: WebViewAssetLoader, private val files: MapFiles) : WebViewClientCompat() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url

            if (url.host == PAGE_HOST && url.path.orEmpty().let { it.startsWith(MAPS_PATH) || it.startsWith(JOBS_PATH) }) {
                val range = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
                return files.answer(url, range, ::readable)
            }

            val response = assets.shouldInterceptRequest(url) ?: return null
            // The page itself comes with what it may load; nothing of the app's is ever read as another type than its own.
            val policy = if (request.isForMainFrame && url.path == pagePath) mapOf("Content-Security-Policy" to PAGE_POLICY) else emptyMap()
            response.responseHeaders = response.responseHeaders.orEmpty() + policy + ("X-Content-Type-Options" to "nosniff")
            return response
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // The audience's page frames YouTube's and Vimeo's players, which load in their frames.
            if (!request.isForMainFrame && pageUrl == AUDIENCE_URL && isPlayerHost(request.url.host)) {
                return false
            }

            if (request.url.host == PAGE_HOST) {
                // Only the page itself loads here. Anything else of the app's own, such as a file in a
                // map's media folder, would run beside the page with its messages to the app.
                return !(request.isForMainFrame && request.url.path == pagePath)
            }

            listener?.invoke(MapMessage.Open(request.url.toString()))
            return true
        }

        // Keys the page didn't use, such as Ctrl+Z on the map, go to the app's shortcuts.
        override fun onUnhandledKeyEvent(view: WebView, event: KeyEvent) {
            if ((view.context.findActivity() as? MainActivity)?.dispatchUnusedKey(event) == true) {
                return
            }

            super.onUnhandledKeyEvent(view, event)
        }

        // The system can stop the page's process to free memory: lose the map, not the app.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Logs.warn(TAG, "The page's process stopped (crashed: ${detail.didCrash()})")
            stopped = true
            crashed = detail.didCrash()
            ready = false
            channel = null
            abandon(application.getString(R.string.page_stopped), PageException.Kind.Stopped, ended = "lost its page, whose process stopped")
            stopWaitingForFocus()
            (view.parent as? ViewGroup)?.removeView(view)
            destroyView()
            listener?.invoke(MapMessage.Stopped)
            return true
        }

        // The page itself didn't load: what waits for it fails now, what's asked of it later fails at once, and the screen
        // showing it says so, with the way to load it again, rather than waiting for the map for good.
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceErrorCompat) {
            if (request.isForMainFrame && isAlive) {
                val code = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_RESOURCE_ERROR_GET_CODE)) error.errorCode else null
                didNotLoad("The page didn't load (error $code)")
            }
        }

        // The page loaded, its script with it, which says hello as it runs: one that hasn't soon after never will.
        override fun onPageFinished(view: WebView, url: String) {
            if (!ready && isAlive && !destroyed && url.toUri().path == pagePath) {
                notStarted.start(HELLO_WAIT.inWholeMilliseconds, inSight)
            }
        }
    }

    private companion object {
        const val TAG = "OrbitPage"

        /** Where jobs' keys come from: no map's text can guess one. */
        val keys = SecureRandom()

        /** How long a job may take before the page is taken for stuck: the biggest maps draw in seconds on slow phones, never a minute. */
        val REQUEST_TIMEOUT = 60.seconds

        /** How long a page has to say hello from its start: it loads from the app itself, in a second or two even on a slow phone. */
        val START_WAIT = 90.seconds

        /** How long a page that has loaded has to say hello: its script says it as it runs, before the page has loaded. */
        val HELLO_WAIT = 15.seconds

        /** How long the page has to say the map it was sent is ready: the biggest draw in seconds on slow phones, never a minute and a half. */
        val READY_WAIT = 90.seconds

        /** How long a watched page with jobs may say nothing before it's asked to answer ([watchesJobs]): a map tool answers in a second. */
        val JOB_SILENCE = 10.seconds

        /**
         * How long a page asked to answer has to. The longest step a page takes without a pause, measured on Android
         * 10's emulator with Chromium 101, was 4 seconds (add_nodes on the city library, 250,000 characters; a
         * thumbnail of it, or of a map of 2,000 ideas, under half a second): this is many times that, for slower phones.
         */
        val ANSWER_WAIT = 30.seconds
    }
}

/**
 * Whether `command` is a job that can work long without a pause, in which a page answers nothing: a picture bigger
 * than a thumbnail (an export's), reading a file to open or import it, or a conversion.
 */
internal fun runsLong(command: MapCommand): Boolean = when (command) {
    is MapCommand.ImportFile, is MapCommand.Convert, is MapCommand.Check, is MapCommand.MapFromText -> true
    is MapCommand.Snapshot -> {
        val width = command.width
        val height = command.height
        val scale = command.scale ?: 2.0
        width == null || height == null || width * height * scale * scale > THUMBNAIL_WIDTH * THUMBNAIL_HEIGHT * 4.0
    }
    else -> false
}

/** A command's kind, as the protocol names it (`mapTool`, say): the first field of `encoded`, or `unknown`, so a line about it never holds a map's text. */
internal fun commandKind(encoded: String): String = COMMAND_KIND.find(encoded)?.groupValues?.get(1) ?: "unknown"

/** The kind a command, encoded, starts with. */
private val COMMAND_KIND = Regex("""^\{"type":"([A-Za-z]{1,32})"""")

/** A message's kind (`saved`, say), or `unknown` for anything that isn't one of the protocol's words, so a log never holds a map's text. */
internal fun messageKind(element: JsonObject?): String =
    (element?.get("type") as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(MESSAGE_KIND) } ?: "unknown"

/** What the protocol's kinds of messages look like: a word or two, run together. */
private val MESSAGE_KIND = Regex("[A-Za-z]{1,32}")

/** The activity a context belongs to, through the wrappers around it. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
