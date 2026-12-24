package com.hyuchia.orbit.journeys

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiObject2
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.gone
import com.hyuchia.orbit.journeys.Phone.hideKeyboard
import com.hyuchia.orbit.journeys.Phone.keyboardGone
import com.hyuchia.orbit.journeys.Phone.keyboardShows
import com.hyuchia.orbit.journeys.Phone.keyboardUp
import com.hyuchia.orbit.journeys.Phone.onThePage
import com.hyuchia.orbit.journeys.Phone.orbitProcess
import com.hyuchia.orbit.journeys.Phone.shell
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.showsOnThePage
import com.hyuchia.orbit.journeys.Phone.still
import com.hyuchia.orbit.journeys.Phone.tap
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import java.util.concurrent.CountDownLatch

/**
 * Orbit as people use it, in English, as the emulators speak it: its screens by what they say, and its maps by
 * what their page says TalkBack, which doesn't change with a release build's renamed code.
 */
object Orbit {
    /** The map a fresh install has, as its card on Home names it. */
    const val WELCOME_CARD = "👋 Welcome to Orbit"

    /** The welcome map's top idea, as its page names it. */
    const val WELCOME = "Welcome to Orbit"

    /** The map toolbar's menu (⋮), with the buttons there's no room for in it. */
    const val MORE_TOOLS = "More tools"

    /**
     * Orbit as a fresh install has it, with the welcome map and nothing else, and not running. `pm clear` can return
     * before Android has finished: its last step stops Orbit once more, which closes an Orbit started in between. Only
     * after that does Android tell the phone's apps that Orbit's data is cleared, and that's what this waits for.
     */
    fun clear() {
        val cleared = CountDownLatch(1)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.data?.schemeSpecificPart == ORBIT) {
                    cleared.countDown()
                }
            }
        }

        val dataCleared = IntentFilter(Intent.ACTION_PACKAGE_DATA_CLEARED).apply { addDataScheme("package") }
        ContextCompat.registerReceiver(Phone.context, receiver, dataCleared, ContextCompat.RECEIVER_EXPORTED)

        try {
            val said = shell("pm clear $ORBIT")
            check("Success" in said) { "pm clear said: $said" }
            eventually("Android to finish clearing Orbit's data") { cleared.count == 0L }
        } finally {
            Phone.context.unregisterReceiver(receiver)
        }
    }

    /** Starts Orbit as the launcher does: anew, or its screen brought back as Android left it. */
    fun start() {
        shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ORBIT/.MainActivity")
    }

    /** Waits for Home, once its maps are read: its search. */
    fun home(): UiObject2 = shows(By.text("Search your maps").pkg(ORBIT), "Home")

    /**
     * Finds the map with this card with Home's search for `words` (the card's own, unless they're words a keyboard
     * can't type, such as an emoji), wherever its card is in the list, and waits for its card: Enter searches, and
     * the keyboard goes, which on a small screen covers the card's name.
     */
    fun findOnHome(card: String, words: String = card): UiObject2 {
        home().click()
        focusedField()
        type(words)
        device.pressEnter()
        return shows(By.clazz("android.widget.TextView").text(card).pkg(ORBIT), "the card of $card")
    }

    /** Opens the map with this card on Home. */
    fun openMap(card: String) {
        home()
        shows(By.text(card).pkg(ORBIT), "the card of $card").click()
    }

    /**
     * Waits until the map's page has drawn `idea` in the middle, and returns where its + is: the page gives each
     * planet to TalkBack, and the + in the orbit reads "Add an idea to …" as text (the toolbar's + says it in its
     * description).
     */
    fun drawn(idea: String, addTo: String = ADD_TO): Rect = showsOnThePage("$addTo $idea", "the map's page to draw $idea")

    /** What the + in an orbit says before the idea's name, in English. */
    const val ADD_TO = "Add an idea to"

    /** Waits until the map holds an idea with exactly this name, on the page or in its outline for screen readers. */
    fun onTheMap(idea: String): Rect = showsOnThePage(idea, "$idea on the map")

    /**
     * Waits until the map's page shows the planet TalkBack reads as `planet` in its middle, as it shows the idea in
     * focus once it has flown there: the ideas around it are off the middle, and the same words in the map's outline
     * for screen readers have no place on screen. The middle is that of what Orbit's own controls leave of the page
     * ([middleOfTheMap]), where the page fits the idea in focus, read again at each look: a study card or a panel
     * beside the map may still be coming in.
     */
    fun inTheMiddle(planet: String): Rect {
        var found: Rect? = null

        eventually("the map flown to \"$planet\"") {
            found = middleOfTheMap()?.let { middle -> onThePage(planet) { it.contains(middle.x, middle.y) } }
            found != null
        }

        return found!!
    }

    /**
     * The middle of the part of the map's page that Orbit's own controls over it leave in sight, or null while the page
     * isn't on screen. The controls are what Orbit's window shows beside the page, read afresh: the bar above the map,
     * a sheet or a study card below it, a panel, a card or a rail beside it. Each takes the room between it and the
     * edge of the page whose room leaves the most of the page in sight: the top for a bar, the bottom for a sheet, a
     * side for a card beside the map. What isn't over the page, or covers all of it, takes none.
     */
    private fun middleOfTheMap(): Point? {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        val controls = mutableListOf<Rect>()
        val page = automation.windows.mapNotNull { it.root }.firstNotNullOfOrNull { root -> pageAmong(root, controls) }

        if (page == null || page.isEmpty) {
            return null
        }

        val room = Rect(page)

        for (control in controls) {
            val over = Rect(control)

            if (!over.intersect(page) || over == page) {
                continue
            }

            // How much of the page stays in sight if the control takes the room from each of the page's edges to it.
            val takingTheTop = (page.bottom - over.bottom).toFloat() / page.height()
            val takingTheBottom = (over.top - page.top).toFloat() / page.height()
            val takingTheLeft = (page.right - over.right).toFloat() / page.width()
            val takingTheRight = (over.left - page.left).toFloat() / page.width()

            when (maxOf(takingTheTop, takingTheBottom, takingTheLeft, takingTheRight)) {
                takingTheTop -> room.top = maxOf(room.top, over.bottom)
                takingTheBottom -> room.bottom = minOf(room.bottom, over.top)
                takingTheLeft -> room.left = maxOf(room.left, over.right)
                else -> room.right = minOf(room.right, over.left)
            }
        }

        return Point(room.centerX(), room.centerY())
    }

    /**
     * Where the map's page is on screen, if `node` holds it, read afresh; with what's on screen next to the page, or
     * next to a node that holds it, put in `controls` with the place each takes: what Orbit shows over the map or
     * beside it. A node gone since it was found holds nothing.
     */
    private fun pageAmong(node: AccessibilityNodeInfo, controls: MutableList<Rect>): Rect? {
        if (!node.refresh()) {
            return null
        }

        if (node.className?.toString() == "android.webkit.WebView" && node.packageName?.toString() == ORBIT) {
            return Rect().also(node::getBoundsInScreen)
        }

        var page: Rect? = null
        val beside = mutableListOf<Rect>()

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val holds = if (page == null) pageAmong(child, controls) else null

            if (holds != null) {
                page = holds
            } else if (child.refresh() && child.isVisibleToUser) {
                beside += Rect().also(child::getBoundsInScreen)
            }
        }

        return page?.also { controls += beside }
    }

    /**
     * Taps the + in the orbit of `idea`, in the middle of the map, which says `addTo` before its name, once the map
     * has stopped moving, as people wait for it to before they tap ([still]).
     */
    fun tapThePlus(idea: String, addTo: String = ADD_TO) {
        drawn(idea, addTo)
        still("the map of $idea to stop moving")
        val plus = drawn(idea, addTo)

        if (plus.isEmpty) {
            throw AssertionError("The + in the orbit of $idea isn't on screen")
        }

        tap(plus.centerX(), plus.centerY())
    }

    /** Words Orbit's own screens show (a row, a title, a button's label), not a field, nor the map's page. */
    fun label(words: String): UiObject2 = shows(By.clazz("android.widget.TextView").text(words).pkg(ORBIT), "the label \"$words\"")

    /**
     * The open map's text, as Edit as text in its menu shows it, read whole from its field; Edit as text is closed
     * again with its Done, the map drawn as before.
     */
    fun mapText(): String {
        described("More").click()
        label("Edit as text").click()
        val text = shows(By.clazz("android.widget.EditText").textStartsWith("# ").pkg(ORBIT), "the map's text").text
        described("Done").click()
        gone(By.text("Edit as text").pkg(ORBIT), "Edit as text")
        return text
    }

    /**
     * Finds `words` with the map's search, and flies to what it found: the result that reads `result`, which has the
     * idea's icon before its name when it has one ("🧠 Study").
     */
    fun search(words: String, result: String = words) {
        described("Search the map").click()
        focusedField()
        type(words)
        tapWhenStill(By.clazz("android.widget.TextView").text(result).pkg(ORBIT), "the search's result \"$result\"")
        drawn(words)
    }

    /**
     * Whether the map's panels and its editor open beside it on this screen, the way it's turned now, rather than as
     * sheets over it: where the map keeps a phone's width (360 dp) beside a panel (380 dp) on a screen wider than
     * tall, or on a screen 840 dp wide or more, as a tablet's.
     */
    fun panelsBesideTheMap(): Boolean {
        val size = device.displaySizeDp
        return size.x >= 840 || (size.x > size.y && size.x - 381 >= 360)
    }

    /** Something on screen in Orbit described as this: an icon button. */
    fun described(description: String): UiObject2 = shows(By.desc(description).pkg(ORBIT), "the button \"$description\"")

    /**
     * Presses the map's toolbar button described as `name`, as people do: in the toolbar, or, where the toolbar has no
     * room for it, in its More tools menu (⋮), which lists it by the same name. The toolbar shows its buttons and its
     * menu together, so once either is on screen, the button's there or it waits in the menu.
     */
    fun fromTheToolbar(name: String) {
        val button = By.desc(name).pkg(ORBIT)
        val menu = By.desc(MORE_TOOLS).pkg(ORBIT)

        eventually("the button \"$name\", or the toolbar's \"$MORE_TOOLS\"") { device.hasObject(button) || device.hasObject(menu) }

        if (device.hasObject(button)) {
            described(name).click()
        } else {
            described(MORE_TOOLS).click()
            label(name).click()
        }
    }

    /** The field that has the focus in Orbit, once one has it. */
    fun focusedField(): UiObject2 = shows(By.clazz("android.widget.EditText").focused(true).pkg(ORBIT), "a field to type in")

    /**
     * Adds an idea to the idea in the middle of the map as people do: the + in the orbit opens a planet to type in,
     * the words go in (`typing` them: [type] by default, or [typeKeys]), Enter adds it (and opens the next one, unless
     * the field lost the focus meanwhile, which adds it and closes the field), and once the map holds it, Escape hides
     * the keyboard, if it's up once it has finished coming up or going ([keyboardUp]), and once it's gone, closes the
     * next one. The planet's own field, which reads the words before Enter, isn't what's looked for on the map: an
     * Enter that added nothing doesn't pass.
     */
    fun addIdea(to: String, words: String, addTo: String = ADD_TO, typing: (String) -> Unit = ::type) {
        tapThePlus(to, addTo)
        focusedField()
        typing(words)
        device.pressEnter()
        onTheMap(words)
        val field = By.clazz("android.widget.EditText").focused(true).pkg(ORBIT)
        gone(By.clazz("android.widget.EditText").focused(true).text(words).pkg(ORBIT), "the field to let go of \"$words\"")

        if (keyboardUp()) {
            device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
            eventually("the keyboard to go") { keyboardGone() }
        }

        if (device.hasObject(field)) {
            device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        }

        gone(field, "the field for the next idea")
    }

    /**
     * Closes what `shown` finds (a sheet, a panel) with Back, as people do, a Back at a time, each waiting for what it
     * does: with the keyboard up, the first Back hides it; with a field of Orbit's still focused (Home's search, after
     * Enter put the keyboard away), the next takes the focus from it; and then the last closes what's shown. Whether
     * the keyboard is up is read once it has finished coming up or going ([hideKeyboard]): one still on its way takes
     * the Back meant for the field. A keyboard Orbit hasn't asked for yet can't be read: a screen that brings one up
     * is closed once it has.
     */
    fun closeWithBack(shown: BySelector, what: String) {
        val focusedField = By.clazz("android.widget.EditText").focused(true).pkg(ORBIT)
        hideKeyboard()

        if (device.hasObject(shown) && device.hasObject(focusedField)) {
            device.pressBack()
            gone(focusedField, "the focus of the field in $what")
        }

        if (device.hasObject(shown)) {
            device.pressBack()
        }

        gone(shown, what)
    }

    /**
     * Puts `words` in the field with the focus at once, through what the field offers accessibility services (its
     * "set text"), and waits until the field reads them. That's not a keyboard's way: on the map's page the planet's
     * field gets an `input` event alone, without the keys, `beforeinput` or composing a keyboard brings, which
     * [typeKeys] goes through. Keys sent to the phone go through its keyboard app first, which on a busy emulator, as
     * it starts, gives up on some of them (Gboard drops a key when the field takes over half a second to answer it),
     * or hands them on after an Enter sent later: the words would be cut short by the keyboard, not by Orbit.
     */
    fun type(words: String) {
        val field = By.clazz("android.widget.EditText").focused(true)
        shows(field, "a field to type in").text = words
        shows(By.clazz("android.widget.EditText").focused(true).text(words), "the field to read \"$words\"")
    }

    /**
     * Types `words` in the field with the focus as a keyboard's keys do, through the phone's keyboard app, which hands
     * each on as it does what's typed on it: on the map's page, the keys, `beforeinput` and `input`. Each key waits for
     * what the keyboard app needs to take it: the keyboard on screen (the keyboard app started, and taking the field's
     * text), and the field reading every key before it, so none goes while the field is still answering the last.
     */
    fun typeKeys(words: String) {
        eventually("the keyboard to type \"$words\" on") { keyboardShows() }
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)

        for (typed in 1..words.length) {
            for (key in keys.getEvents(charArrayOf(words[typed - 1]))) {
                automation.injectInputEvent(KeyEvent.changeTimeRepeat(key, SystemClock.uptimeMillis(), 0), true)
            }

            val soFar = words.substring(0, typed)
            shows(By.clazz("android.widget.EditText").focused(true).text(soFar), "the field to read \"$soFar\"")
        }
    }

    /**
     * Stops Orbit's process as Android does to free memory once Orbit is in the background: Home, then the kill
     * Android's own low memory killer makes, which leaves Orbit's task and its saved screens for it to come back to.
     */
    fun stopInTheBackground(): String {
        val before = orbitProcess() ?: throw AssertionError("Orbit isn't running")
        device.pressHome()

        // Android kills only a process in the background: Orbit's is once it's stopped, a moment after Home shows.
        eventually("Orbit's process stopped in the background") {
            shell("am kill $ORBIT")
            orbitProcess() == null
        }

        return before
    }
}
