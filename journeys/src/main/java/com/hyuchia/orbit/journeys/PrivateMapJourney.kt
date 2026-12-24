package com.hyuchia.orbit.journeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import com.hyuchia.orbit.journeys.Orbit.WELCOME
import com.hyuchia.orbit.journeys.Orbit.WELCOME_CARD
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.drawn
import com.hyuchia.orbit.journeys.Orbit.fromTheToolbar
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.openMap
import com.hyuchia.orbit.journeys.Orbit.search
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Phone.Seen
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.everythingOnScreen
import com.hyuchia.orbit.journeys.Phone.hasKeysOfItsOwn
import com.hyuchia.orbit.journeys.Phone.hideKeyboard
import com.hyuchia.orbit.journeys.Phone.keyboardShows
import com.hyuchia.orbit.journeys.Phone.shell
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A private map's screen as Android brings it back after it stopped Orbit's process: having been unlocked counts
 * only while Orbit runs, so it comes back behind the lock, nothing of the map on screen, until the phone's owner
 * unlocks it with the screen lock; then it's where it was.
 */
@RunWith(AndroidJUnit4::class)
class PrivateMapJourney {
    @get:Rule
    val captures = CapturesFailures { shell("locksettings clear --old $PIN") }

    @Before
    fun startFresh() {
        // Private maps lock only on a phone with a screen lock.
        shell("locksettings set-pin $PIN")
        clear()
        start()
        home()
    }

    /**
     * Fails if anything of the welcome map is in what was `seen`, in any window, Orbit's native screens and the map's
     * page alike: its title, its ideas, its notes, what its search and its outline showed.
     */
    private fun nothingOfTheMap(seen: List<Seen>, moment: String) {
        seen.firstOrNull { shown -> SECRETS.any { it in shown.words } }?.let { shown ->
            throw AssertionError("$shown was on screen $moment")
        }
    }

    /** Waits until `found` holds of what's on screen, reading all of it each time it looks, and fails as soon as anything of the map shows. */
    private fun showsWithNothingOfTheMap(what: String, found: (List<Seen>) -> Boolean) {
        eventually(what) {
            val seen = everythingOnScreen()
            nothingOfTheMap(seen, "before the map was unlocked, while waiting for $what")
            found(seen)
        }
    }

    @Test
    fun aPrivateMapAndroidBringsBackStaysLockedUntilItsOwnerUnlocksIt() {
        described("More options for $WELCOME_CARD").click()
        label("Private").click()
        shows(By.textContains("is private now").pkg(ORBIT), "the map made private")

        // Made private here, it opens without asking while Orbit runs: found with its search, its outline open over it.
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        search("Saturn")
        fromTheToolbar("Outline")
        label("Outline")

        stopInTheBackground()
        start()

        // From the screen Android brings back on, the phone asks for its screen lock before anything of the map shows,
        // in Orbit's screens or on its page: neither the map's title, nor its ideas, notes, search or outline.
        showsWithNothingOfTheMap("the screen lock's prompt") { device.hasObject(By.text("Unlock private maps")) }
        showsWithNothingOfTheMap("the PIN's field") { device.hasObject(PIN_FIELD) }

        // The prompt covers Orbit's window whole, and Android leaves a covered window out of what can be read. Put away,
        // Back putting the keyboard away first (one comes up for the PIN on a phone without keys of its own), it leaves
        // the map's lock, which waits for Unlock: read in Orbit's own window, with nothing of the map there either.
        if (!hasKeysOfItsOwn()) {
            eventually("the keyboard for the PIN") { keyboardShows() }
        }

        hideKeyboard()
        device.pressBack()

        showsWithNothingOfTheMap("the map's lock, read in Orbit's window") { seen ->
            listOf("This map is private", "Unlock").all { words -> seen.any { it.app == ORBIT && it.words == words } }
        }

        // Unlock asks again, and the PIN opens it.
        tapWhenStill(By.text("Unlock").pkg(ORBIT), "the lock's Unlock")
        showsWithNothingOfTheMap("the PIN's field, asked again") { device.hasObject(PIN_FIELD) }
        shell("input text $PIN")
        device.pressEnter()

        // Unlocked, it's where it was, and its words are read again, as above: in Orbit's own screens and on its page.
        drawn("Saturn")

        eventually("the map's words on screen once it's unlocked, in Orbit's screens and on its page") {
            val shown = everythingOnScreen().filter { seen -> seen.app == ORBIT && SECRETS.any { it in seen.words } }
            shown.any { it.onAPage } && shown.any { !it.onAPage }
        }
    }

    private companion object {
        const val PIN = "1234"

        /** The field the screen lock's prompt takes the PIN in. */
        val PIN_FIELD: BySelector = By.clazz("android.widget.EditText").focused(true)

        /**
         * Words of the welcome map's that show only with the map: its title (and its card's), the ideas around Saturn
         * and the planets beside it in the outline, and notes.
         */
        val SECRETS = listOf(WELCOME, "Saturn", "brightest rings", "Jupiter", "The red planet", "Present and study", "Fly around", "Keep it or share it", "Fly into this idea", "universe of ideas")
    }
}
