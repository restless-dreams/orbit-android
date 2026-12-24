package com.hyuchia.orbit.journeys

import android.content.Context
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.util.regex.Pattern

/** Orbit's application id, the same in both builds. */
const val ORBIT = "com.hyuchia.orbit"

/**
 * The phone the journeys run on, as people use it: its screen, through UiAutomator, which reads what Orbit's map
 * page shows TalkBack too, and its shell. Maps take a while to draw on an emulator without a GPU, and longer on a
 * busy machine: every wait is long, and checks often, so a journey waits for what it needs and no longer.
 */
object Phone {
    /** The longest Orbit may take to start, or a map's page to draw, on a slow emulator under load. */
    const val PATIENCE = 90_000L

    /** How long a finger rests on the screen for a tap, as UiAutomator's own taps do. */
    private const val TAP_MILLISECONDS = 100L

    /** How long a screen that has drawn nothing new has stopped moving. */
    private const val STILL_MILLISECONDS = 500L

    /** How long each look for something lasts before the journeys look at what else is on screen. */
    private const val LOOK_MILLISECONDS = 2_000L

    /** Android's own dialogs, such as the one for an app that isn't responding. */
    private const val ANDROID = "android"

    private const val LOG_TAG = "Journeys"

    /** The tutorial Pixel's launcher shows on a tablet over the first app opened from it. */
    private val TASKBAR_TUTORIAL = Pattern.compile("Slow-swipe up to show the Taskbar")

    /** The title of Android's dialog for an app that stopped responding: "System UI isn't responding". */
    private val NOT_RESPONDING = Pattern.compile(".+ isn.t responding")

    /**
     * What `dumpsys input_method` says of the keyboard: Android's input method service, whether it has asked the
     * keyboard app to come up (its first "mInputShown"); the keyboard app, whether it's bringing its keys up and
     * whether its window shows; and on Android 14 and later, how many requests to show or hide it are on their way.
     */
    private val INPUT_SHOWN = Regex("""\bmInputShown=(true|false)""")

    private val SHOW_INPUT_REQUESTED = Regex("""\bmShowInputRequested=(true|false)""")

    private val DECOR_VIEW_VISIBLE = Regex("""\bmDecorViewVisible=(true|false)""")

    private val LIVE_REQUESTS = Regex("""\bmLiveEntries: (\d+) elements""")

    /** A fling's moves, and the time between them (ms): a tenth of a second in all. */
    private const val FLING_STEPS = 10

    private const val FLING_STEP = 10L

    /** How long a finger rests where a drag took it before it lifts: long past when a list takes it for stopped. */
    private const val REST_MILLISECONDS = 300L

    val device: UiDevice by lazy {
        // Orbit's map moves now and then, and the screen is never idle for long: the journeys wait for what they
        // look for, not for a still screen.
        Configurator.getInstance().waitForIdleTimeout = 500
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    }

    /** The journeys' own app, which hands Orbit files as another app would. */
    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    fun shell(command: String): String = device.executeShellCommand(command)

    /** Waits until something matching `selector` shows, and returns it; fails saying what didn't come. */
    fun shows(selector: BySelector, what: String = selector.toString(), timeout: Long = PATIENCE): UiObject2 {
        var found: UiObject2? = null

        eventually(what, timeout) {
            found = device.wait(Until.findObject(selector), LOOK_MILLISECONDS)
            found != null
        }

        return found!!
    }

    /** Waits until nothing matching `selector` shows. */
    fun gone(selector: BySelector, what: String = selector.toString(), timeout: Long = PATIENCE) {
        eventually("$what to go", timeout) { device.wait(Until.gone(selector), LOOK_MILLISECONDS) == true }
    }

    /**
     * Waits until `condition` holds, checking a few times a second. A look the phone itself cuts short counts as not
     * yet: Android 10 can throw from its own code as it hands UiAutomator the screen's windows while the launcher
     * pins a widget, say. So does another app's "isn't responding" dialog, closed on the way ([closeAppsNotResponding]).
     */
    fun eventually(what: String, timeout: Long = PATIENCE, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeout
        var cutShort: RuntimeException? = null

        while (true) {
            val holds = try {
                closeAppsNotResponding()
                closeTaskbarTutorial()
                condition()
            } catch (exception: RuntimeException) {
                cutShort = exception
                false
            }

            if (holds) {
                return
            }

            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Waited ${timeout / 1_000} seconds for $what", cutShort)
            }

            Thread.sleep(250)
        }
    }

    /**
     * Answers the dialog Android shows when another app stops responding, as people do, and says which app in the
     * log: on a busy emulator, System UI or the launcher can hang for a while, and their dialog stands over Orbit.
     * System UI is waited for, since closing it would take the shade and Quick Settings away mid-journey, and any
     * other app is closed. Orbit not responding fails the journey.
     */
    fun closeAppsNotResponding() {
        val dialog = device.findObject(By.text(NOT_RESPONDING).pkg(ANDROID)) ?: return
        val title = dialog.text ?: return

        if (title.startsWith("Orbit ")) {
            throw AssertionError(title)
        }

        if (title.startsWith("System UI ")) {
            Log.w(LOG_TAG, "Waited for another app: $title")
            device.findObject(By.res("android:id/aerr_wait"))?.click()
        } else {
            Log.w(LOG_TAG, "Closed another app: $title")
            device.findObject(By.res("android:id/aerr_close"))?.click()
        }
    }

    /** Orbit's process, or null while it isn't running. */
    fun orbitProcess(): String? = shell("pidof $ORBIT").trim().ifEmpty { null }

    /**
     * Where a node of Orbit's WebView with exactly this text is on screen now, or null when there's none, read
     * afresh from the WebView: UiAutomator's cache of a WebView's nodes can stay as they were before the page drew,
     * for good, once the WebView is laid out again (the phone turned) or made anew (Orbit's process started again).
     * A screen reader is told of every change; a test isn't. A field isn't looked in: the words typed in a planet
     * are there before anything holds them. Only a node whose place on screen is `where` counts.
     */
    fun onThePage(text: String, where: (Rect) -> Boolean = { true }): Rect? {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        return automation.windows.mapNotNull { it.root }.firstNotNullOfOrNull { root -> findInWebViews(root, text, where, inWebView = false) }
    }

    private fun findInWebViews(node: AccessibilityNodeInfo, text: String, where: (Rect) -> Boolean, inWebView: Boolean): Rect? {
        val within = inWebView || (node.className?.toString() == "android.webkit.WebView" && node.packageName?.toString() == ORBIT)

        // Inside the WebView, each node is asked for again rather than taken from the cache.
        if (within && (!node.refresh() || node.isEditable)) {
            return null
        }

        // An idea off the map's orbit is still in its outline for screen readers, with no place on screen.
        if (within && node.text?.toString() == text) {
            Rect().also(node::getBoundsInScreen).takeIf(where)?.let { return it }
        }

        return (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let { findInWebViews(it, text, where, within) } }
    }

    /** Words read on screen: what they say, the app whose window they're in, and whether they're on a web page there. */
    class Seen(val words: String, val app: String?, val onAPage: Boolean) {
        override fun toString() = "\"$words\" ($app${if (onAPage) ", on a page" else ""})"
    }

    /**
     * Every word on screen now, in every window Android lets accessibility services read, Orbit's and Android's
     * alike: each node's text, description, hint, pane title and state, read afresh from its app ([onThePage] says
     * why), the map's page and the fields in it included. What a screen reader could read anywhere on the screen. A
     * window that something of Android's covers whole, as the screen lock's prompt covers Orbit's, isn't among them.
     */
    fun everythingOnScreen(): List<Seen> {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        val seen = mutableListOf<Seen>()
        automation.windows.mapNotNull { it.root }.forEach { root -> wordsIn(root, root.packageName?.toString(), onAPage = false, seen) }
        return seen
    }

    private fun wordsIn(node: AccessibilityNodeInfo, app: String?, onAPage: Boolean, seen: MutableList<Seen>) {
        // A node gone since it was found has nothing more to read, and neither have the nodes it held.
        if (!node.refresh()) {
            return
        }

        val page = onAPage || node.className?.toString() == "android.webkit.WebView"

        listOfNotNull(node.text, node.contentDescription, node.hintText, node.paneTitle, node.tooltipText, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription else null)
            .map { it.toString() }
            .filter { it.isNotBlank() }
            .mapTo(seen) { Seen(it, app, page) }

        (0 until node.childCount).forEach { index -> node.getChild(index)?.let { wordsIn(it, app, page, seen) } }
    }

    /** Waits until the map's page shows something with exactly this text, where `where` says, and returns where it is. */
    fun showsOnThePage(text: String, what: String = "\"$text\" on the map's page", timeout: Long = PATIENCE, where: (Rect) -> Boolean = { true }): Rect {
        var found: Rect? = null
        eventually(what, timeout) { onThePage(text, where).also { found = it } != null }
        return found!!
    }

    /**
     * Taps what `selector` finds once it stays where it is ([whereItStays]): a keyboard coming up moves a sheet's
     * buttons, and a tap aimed before it moved would land elsewhere. It's tapped once, where it stayed.
     */
    fun tapWhenStill(selector: BySelector, what: String = selector.toString()) {
        val stayed = whereItStays(selector, what)
        tap(stayed.centerX(), stayed.centerY())
    }

    /**
     * Where what `selector` finds is once two readings a moment apart find it in the same place, as a finger waits
     * for what it aims at to stop moving. Each reading finds it afresh, and one an app has made again since it was
     * found (a list beside the map on a tablet starts afresh once the panes stop moving, a launcher's search results
     * as they settle) is found again on the screen as it is now (see [forgetWhatWasSeen]).
     */
    fun whereItStays(selector: BySelector, what: String = selector.toString()): Rect {
        var before: Rect? = null

        eventually("$what to stay where it is") {
            Thread.sleep(300)

            val now = try {
                shows(selector, what).visibleBounds
            } catch (_: StaleObjectException) {
                forgetWhatWasSeen()
                null
            }

            (now != null && now == before).also { before = now }
        }

        return before!!
    }

    /**
     * Closes the tutorial Pixel's launcher shows on a tablet over the first app opened from it, "Slow-swipe up to show
     * the Taskbar", as people close it: a tap beside it, above its box, which it takes for itself. It shows once per
     * launcher, whenever a journey first leaves the launcher for Orbit, over everything Orbit shows.
     */
    fun closeTaskbarTutorial() {
        val tutorial = device.findObject(By.text(TASKBAR_TUTORIAL)) ?: return
        val above = tutorial.visibleBounds.top / 2
        Log.w(LOG_TAG, "Closed the launcher's tutorial: ${tutorial.text}")
        tap(device.displayWidth / 2, above)

        if (device.wait(Until.gone(By.text(TASKBAR_TUTORIAL)), PATIENCE) != true) {
            throw AssertionError("A tap beside it didn't close the launcher's tutorial \"${tutorial.text}\"")
        }
    }

    /**
     * Where what `selector` finds is on screen, found and read in one look: an app that redraws it between the two has
     * it found again, on the screen as it is now ([forgetWhatWasSeen]). What may still be moving, as a launcher's search
     * results are as they settle, is found where it stays instead ([whereItStays]).
     */
    fun centerOf(selector: BySelector, what: String = selector.toString()): Point {
        var center: Point? = null

        eventually(what) {
            center = try {
                device.findObject(selector)?.visibleCenter
            } catch (_: StaleObjectException) {
                forgetWhatWasSeen()
                null
            }

            center != null
        }

        return center!!
    }

    /**
     * Scrolls `list` down a finger's drag at a time ([drag]), until what `selector` finds shows whole above the
     * phone's bars, and returns it; fails saying what didn't come once a drag moves nothing, at the list's end. Each
     * drag starts and stops where the list shows above the bars: Android 10's navigation bar, with its three buttons,
     * lies over the foot of a sheet Orbit draws edge to edge, and a drag started there, as UiAutomator's own scroll
     * starts one, moves the bar instead; something found under the bar would be tapped through it. Each drag goes
     * three quarters of the way across what shows, so nothing taller than the last quarter goes by unseen, and the
     * screen is read afresh after it ([forgetWhatWasSeen]): Orbit doesn't tell UiAutomator what scrolled into view.
     */
    fun scrollDownTo(list: UiObject2, selector: BySelector, what: String): UiObject2 {
        val bars = aboveTheBars()
        var before: List<Pair<String?, Rect>>? = null

        while (true) {
            forgetWhatWasSeen()
            device.findObject(selector)?.takeIf { it.visibleBounds.bottom <= bars }?.let { return it }
            // What the list shows, and where, to tell a drag that moved it from one that met its end.
            val now = list.findObjects(By.text(Pattern.compile(".+"))).map { it.text to it.visibleBounds }

            if (now == before) {
                throw AssertionError("Scrolled to the end without $what above the phone's bars")
            }

            before = now
            val bounds = list.visibleBounds
            val middle = (bounds.top + minOf(bounds.bottom, bars)) / 2
            val reach = (minOf(bounds.bottom, bars) - bounds.top) * 3 / 8
            drag(bounds.centerX(), middle + reach, bounds.centerX(), middle - reach)
        }
    }

    /**
     * Where the phone's own windows at the bottom of the screen start, over Orbit's: its navigation bar (three
     * buttons, a gesture's handle or a tablet's taskbar) and the keyboard. The screen's bottom when there are none.
     */
    private fun aboveTheBars(): Int {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        val bottom = maxOf(device.displayHeight, automation.windows.maxOfOrNull { window -> Rect().also(window::getBoundsInScreen).bottom } ?: 0)

        return automation.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM || it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .map { Rect().also(it::getBoundsInScreen) }
            .filter { it.bottom >= bottom && it.top > bottom / 2 }
            .minOfOrNull { it.top } ?: bottom
    }

    /**
     * Taps (x, y) as a finger does: down, and up a tenth of a second later, as long as a finger rests on the screen for
     * a tap, each sent as it happens, without waiting for Orbit to take it. UiDevice.click waits for Orbit to have
     * taken the down before its tenth of a second starts: while Orbit's main thread waits on a slow emulator's GPU (a
     * frame of a map's first can take two seconds to reach the screen), its up then reaches the map's page after
     * Chromium's half-second long press has gone off, a long press where a finger's tap, its up already waiting behind
     * its down, would have been a tap. A stall that starts while the finger rests makes a long press of either, as it
     * does of a person's tap.
     */
    fun tap(x: Int, y: Int) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, x, y)
        // How long a finger rests on the screen for a tap, not a wait for Orbit: nothing between down and up waits on it.
        SystemClock.sleep(TAP_MILLISECONDS)
        touch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x, y)
    }

    /**
     * Waits until Orbit's window has drawn no new frame for half a second: a map that has stopped moving, which people
     * wait for before they tap it. On a slow emulator a map's first frames can each take seconds to reach the screen,
     * and Orbit's main thread waits on one that's on its way: a finger's down taken just before, its up waits too, and
     * reaches the page after Chromium's half-second long press has gone off. Android's count of the frames Orbit has
     * drawn, the map's page's among them, is read through the shell.
     */
    fun still(what: String) {
        var before: String? = null

        eventually(what) {
            Thread.sleep(STILL_MILLISECONDS)
            val now = framesDrawn()
            val isStill = now != null && now == before
            before = now
            isStill
        }
    }

    /**
     * How many frames Orbit's windows have drawn since its process started, as Android counts them, or null while
     * Android doesn't say (the line is missing now and then on a slow emulator, or the shell call fails).
     */
    private fun framesDrawn(): String? =
        try {
            shell("dumpsys gfxinfo $ORBIT").lineSequence().firstOrNull { it.trimStart().startsWith("Total frames rendered") }
        } catch (exception: Exception) {
            null
        }

    /**
     * Presses (x, y) and holds it as a finger does a long press, until the app shows it has taken the press as a long
     * one (`taken`: its menu shows, say, or what was pressed lifts), then lets go. A press held for a set time can
     * reach an app whose main thread stalled all along as a down and an up at once, which it takes for a tap.
     */
    fun longPress(x: Int, y: Int, what: String, taken: () -> Boolean) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, x, y)

        try {
            eventually(what, condition = taken)
        } finally {
            touch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x, y)
        }
    }

    /**
     * Flings a finger from (fromX, fromY) to (toX, toY), its events sent at once with the times a quick fling has. A
     * swipe sent a step at a time, as UiAutomator's is, can reach a busy app with a pause after its down, which it
     * takes for a long press.
     */
    fun fling(fromX: Int, fromY: Int, toX: Int, toY: Int) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, fromX, fromY)

        for (step in 1..FLING_STEPS) {
            touch(MotionEvent.ACTION_MOVE, down, down + step * FLING_STEP, fromX + (toX - fromX) * step / FLING_STEPS, fromY + (toY - fromY) * step / FLING_STEPS)
        }

        touch(MotionEvent.ACTION_UP, down, down + FLING_STEPS * FLING_STEP, toX, toY)
    }

    /**
     * Drags a finger from (fromX, fromY) to (toX, toY) as a fling does ([fling]), and rests it there a moment before
     * it lifts: what it moves goes as far as the finger took it and no further, a list without flying on, a sheet to
     * where it's let go, and then to whichever of its stops is nearer (a sheet partway up, taken less than halfway to
     * the top, goes back down).
     */
    fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int) {
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, fromX, fromY)

        for (step in 1..FLING_STEPS) {
            touch(MotionEvent.ACTION_MOVE, down, down + step * FLING_STEP, fromX + (toX - fromX) * step / FLING_STEPS, fromY + (toY - fromY) * step / FLING_STEPS)
        }

        // The rest before it lifts, as a finger that has stopped: nothing between the moves and the lift waits on Orbit.
        SystemClock.sleep(REST_MILLISECONDS)
        touch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), toX, toY)
    }

    /**
     * Sends a finger's event on the touch screen to whichever app is there, without waiting for it to take it: a
     * finger, as UiAutomator's own taps say, which a page sees as a pointer of type "touch".
     */
    private fun touch(action: Int, down: Long, time: Long, x: Int, y: Int) {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)

        val finger = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }

        val where = MotionEvent.PointerCoords().apply {
            this.x = x.toFloat()
            this.y = y.toFloat()
            pressure = 1f
            size = 1f
        }

        val event = MotionEvent.obtain(down, time, action, 1, arrayOf(finger), arrayOf(where), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)

        try {
            if (!automation.injectInputEvent(event, false)) {
                throw AssertionError("A touch at ($x, $y) didn't reach the screen")
            }
        } finally {
            event.recycle()
        }
    }

    /**
     * Whether the keyboard is on screen, as Android tells UiAutomator of the windows there: half a second or more
     * after the keyboard is up on a busy emulator, and a while after it's gone. It says a keyboard waited for is there
     * to type on, never what a key pressed now goes to: [keyboardUp] does.
     */
    fun keyboardShows(): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        return automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }

    /**
     * Whether the keyboard is up, once it has finished coming up or going ([Keyboard.settled]), which this waits
     * for: what decides whether a Back pressed now puts the keyboard away or goes to the app under it. A keyboard
     * still coming up can take a Back meant for the field it came up for.
     */
    fun keyboardUp(): Boolean {
        var up = false

        eventually("the keyboard to finish coming up or going") {
            val now = keyboard()
            up = now?.up == true
            now?.settled == true
        }

        return up
    }

    /** Whether the keyboard has gone, or never came, and isn't on its way. */
    fun keyboardGone(): Boolean = keyboard()?.let { it.settled && !it.up } == true

    /** Puts the keyboard away with Back, as people do, when it's up ([keyboardUp]); Back does nothing else then. */
    fun hideKeyboard() {
        if (keyboardUp()) {
            device.pressBack()
            eventually("the keyboard to go") { keyboardGone() }
        }
    }

    /**
     * The keyboard as Android and the keyboard app say it is, read from Android's input method service (`dumpsys
     * input_method`), or null while they don't say (the keyboard app answers once it has done what it's doing: on a
     * busy emulator, it can take longer than Android waits).
     */
    fun keyboard(): Keyboard? {
        val said = shell("dumpsys input_method")
        val asked = INPUT_SHOWN.find(said)?.groupValues?.get(1)?.toBoolean() ?: return null
        val requested = SHOW_INPUT_REQUESTED.find(said)?.groupValues?.get(1)?.toBoolean() ?: return null
        val visible = DECOR_VIEW_VISIBLE.find(said)?.groupValues?.get(1)?.toBoolean() ?: return null
        val up = requested || visible
        val onTheirWay = LIVE_REQUESTS.find(said)?.groupValues?.get(1)?.toInt()

        val settled = when {
            // The keyboard app has its keys up without Android asking for them: Android has told it to go, and it
            // hasn't yet, or it was read a moment after Android, as it came up.
            up && !asked -> false

            // Android 14 and later follow each request to show or hide the keyboard to its end: shown, hidden, or
            // turned down.
            onTheirWay != null -> onTheirWay == 0

            // Earlier ones don't: Android has asked the keyboard app to come up, and it has, or, on a phone with keys
            // of its own, it doesn't.
            else -> up == asked || hasKeysOfItsOwn()
        }

        Log.i(LOG_TAG, "The keyboard: asked for $asked, up $up, requests on their way ${onTheirWay ?: "untold"}")
        return Keyboard(asked, up, settled)
    }

    /** The keyboard, as [keyboard] reads it. */
    class Keyboard(
        /** Whether Android has asked the keyboard app to come up for an app's field, and not to go since. */
        val asked: Boolean,

        /** Whether the keyboard app has its keys up, or is bringing them up: a Back that reaches it puts them away. */
        val up: Boolean,

        /** Whether it has finished coming up or going: no request to show or hide it is still on its way. */
        val settled: Boolean,
    )

    /** Whether the phone has keys of its own, built in or plugged in: its keyboard app doesn't come up for a field then. */
    fun hasKeysOfItsOwn(): Boolean = context.resources.configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    /**
     * Forgets the nodes the journeys have read, so the next search reads the screen as it is. Compose tells of its
     * changes only when a screen reader or another accessibility service is on, which UiAutomator isn't: until then
     * UiAutomator goes on finding a node Orbit has replaced, whose every reading fails. TalkBack is told, and reads
     * the new one. Android 14 and later can be asked to forget; the journeys run on tablets with Android 15.
     */
    fun forgetWhatWasSeen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags).clearCache()
        }
    }
}

/**
 * Leaves a screenshot and the screen's layout of a journey that fails, as the screen was when it failed, where the
 * scripts collect them: the journeys' own media folder, /sdcard/Android/media/com.hyuchia.orbit.journeys/failures.
 * Then, failed or not, `cleanUp` puts the phone back as the next journey expects it (upright, without a screen
 * lock): in an `@After`, it would run first, and the screenshot would show the phone put back instead.
 */
class CapturesFailures(private val cleanUp: () -> Unit = {}) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } catch (failure: Throwable) {
                // A capture that fails too still leaves the journey's own failure to say what went wrong.
                runCatching { capture(description) }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            } finally {
                cleanUp()
            }
        }
    }

    private fun capture(description: Description) {
        @Suppress("DEPRECATION")
        val folder = File(Phone.context.externalMediaDirs.first(), "failures").apply { mkdirs() }
        val name = "${description.testClass.simpleName}-${description.methodName}".replace(Regex("[^A-Za-z0-9_-]"), "_")
        Phone.device.takeScreenshot(File(folder, "$name.png"))
        Phone.device.dumpWindowHierarchy(File(folder, "$name.xml"))
    }
}
