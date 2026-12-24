package com.hyuchia.orbit.journeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.hyuchia.orbit.journeys.Orbit.WELCOME
import com.hyuchia.orbit.journeys.Orbit.WELCOME_CARD
import com.hyuchia.orbit.journeys.Orbit.addIdea
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.drawn
import com.hyuchia.orbit.journeys.Orbit.focusedField
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.inTheMiddle
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.mapText
import com.hyuchia.orbit.journeys.Orbit.onTheMap
import com.hyuchia.orbit.journeys.Orbit.openMap
import com.hyuchia.orbit.journeys.Orbit.search
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Orbit.type
import com.hyuchia.orbit.journeys.Phone.gone
import com.hyuchia.orbit.journeys.Phone.onThePage
import com.hyuchia.orbit.journeys.Phone.orbitProcess
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * A map's screen as Android brings it back after it stopped Orbit's process in the background, as it does to free
 * memory: the map opens again where it was, in a new process, its page drawn anew, with an idea added the moment
 * before, and text typed in Edit as text and a study card answered the moment before, each there once; and a study
 * session's answer given before is kept, the map whole again, none of its ideas left hidden.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathJourney {
    @get:Rule
    val captures = CapturesFailures()

    @Before
    fun startFresh() {
        clear()
        start()
        home()
    }

    @Test
    fun aMapComesBackWhereItWasAfterAndroidStoppedOrbit() {
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        // Somewhere in the map, found with its search.
        search("Saturn")

        val before = stopInTheBackground()
        start()

        drawn("Saturn")
        shows(By.text(WELCOME).pkg(ORBIT), "the map's title")
        assertNotEquals(before, orbitProcess())
    }

    @Test
    fun anIdeaAddedRightBeforeAndroidStopsOrbitIsThereWhenItComesBack() {
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        // Added, and Orbit out of sight and stopped at once: nothing waits for it to be written.
        addIdea(WELCOME, "Pasteis de nata")

        val before = stopInTheBackground()
        start()

        drawn(WELCOME)
        onTheMap("Pasteis de nata")
        assertNotEquals(before, orbitProcess())
    }

    @Test
    fun textTypedInEditAsTextRightBeforeAndroidStopsOrbitIsThereOnceWhenItComesBack() {
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        described("More").click()
        label("Edit as text").click()

        // A line typed at the end of the map's text, drawn on the map above a moment later; then Orbit out of sight
        // and stopped at once: nothing waits for it to be written.
        val editor = shows(By.clazz("android.widget.EditText").textStartsWith("# ").pkg(ORBIT), "the map's text")
        editor.text = editor.text + "\n- Pasteis de nata"
        onTheMap("Pasteis de nata")

        val before = stopInTheBackground()
        start()

        drawn(WELCOME)
        onTheMap("Pasteis de nata")
        assertNotEquals(before, orbitProcess())
        assertEquals("Times the line is in the map", 1, Regex("Pasteis de nata").findAll(mapText()).count())
    }

    @Test
    fun aCardAnsweredRightBeforeAndroidStopsOrbitStaysAnswered() {
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        // Found with the map's search: its planet goes by its name alone, its emoji its icon.
        described("Search the map").click()
        focusedField()
        type("Study")
        tapWhenStill(By.clazz("android.widget.TextView").text(STUDY).pkg(ORBIT), "the search's result \"$STUDY\"")
        drawn("Study")
        described("More").click()
        label("Study").click()

        // The first card known, and Orbit out of sight and stopped as soon as the next one shows: its Show, below the
        // map or beside it, comes at once, the card in the middle of what it leaves of the map once its page has flown
        // there, its ideas hidden. Nothing waits for where the map is to be written.
        tapWhenStill(By.desc("Show what’s under The red planet").pkg(ORBIT), "the first card's Show")
        tapWhenStill(By.descStartsWith("Knew it").pkg(ORBIT), "Knew it")
        shows(By.desc("Show what’s under The biggest planet").pkg(ORBIT), "the next card")
        inTheMiddle("The biggest planet, 1 hidden idea")
        val before = stopInTheBackground()
        start()

        // The map comes back on the card that was showing; studied again from the cards' idea, the card answered doesn't
        // come back today: the next one does, first of the two left.
        assertNotEquals(before, orbitProcess())
        drawn("The biggest planet")
        tapWhenStill(By.desc(STUDY).pkg(ORBIT), "the breadcrumb of $STUDY")
        drawn("Study")
        described("More").click()
        label("Study").click()
        shows(By.desc("Show what’s under The biggest planet").pkg(ORBIT), "the card after the one answered, first")
        label("1 of 2")
    }

    @Test
    fun aStudySessionAndroidStopsKeepsItsAnswerAndLeavesTheMapWhole() {
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        // The welcome map's flashcards, the three planets under Study, studied from the map's menu: the first known.
        search("Study", result = "🧠 Study")
        studyFromTheMenu()
        shows(By.descStartsWith("Card 1 of 3").pkg(ORBIT), "the session's first card")
        shows(By.descStartsWith("Show what’s under").pkg(ORBIT), "the card's Show").click()
        shows(By.descStartsWith("Knew it,").pkg(ORBIT), "the card's Knew it").click()
        shows(By.descStartsWith("Card 2 of 3").pkg(ORBIT), "the session's second card")

        // The ideas under the cards still to come wait hidden, out of the page's outline too.
        assertNull("Jupiter was on the page before its card was shown", onThePage("Jupiter"))
        assertNull("Saturn was on the page before its card came", onThePage("Saturn"))

        val before = stopInTheBackground()
        start()

        // The session went with the process, and the map is whole again: the ideas the cards hid are on it.
        onTheMap("Mars")
        onTheMap("Jupiter")
        onTheMap("Saturn")
        gone(By.desc(Pattern.compile("Card \\d+ of \\d+.*")).pkg(ORBIT), "the session")
        assertNotEquals(before, orbitProcess())

        // The answer was kept: Study again, from the same idea, has the two cards left, the one known done for today.
        search("Study", result = "🧠 Study")
        studyFromTheMenu()
        shows(By.descStartsWith("Card 1 of 2").pkg(ORBIT), "a session of the two cards left")
    }

    /** Study, in the map's menu, which begins at the idea in focus. */
    private fun studyFromTheMenu() {
        described("More").click()
        label("Study").click()
    }

    private companion object {
        /** The welcome map's idea its flashcards are under. */
        const val STUDY = "🧠 Study"
    }
}
