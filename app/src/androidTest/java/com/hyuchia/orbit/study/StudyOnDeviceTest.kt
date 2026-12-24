package com.hyuchia.orbit.study

import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import com.hyuchia.orbit.CapturesFailures
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.OnDevice.addMap
import com.hyuchia.orbit.OnDevice.app
import com.hyuchia.orbit.OnDevice.deleteMap
import com.hyuchia.orbit.OnDevice.eventually
import com.hyuchia.orbit.OnDevice.mapDrawn
import com.hyuchia.orbit.OnDevice.mapHolds
import com.hyuchia.orbit.OnDevice.mapPage
import com.hyuchia.orbit.OnDevice.mapText
import com.hyuchia.orbit.OnDevice.onMainThread
import com.hyuchia.orbit.OnDevice.onPage
import com.hyuchia.orbit.OnDevice.openMap
import com.hyuchia.orbit.OnDevice.screen
import com.hyuchia.orbit.OnDevice.shows
import com.hyuchia.orbit.OnDevice.waitFor
import com.hyuchia.orbit.ScreenLock
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONTokener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

private const val TITLE = "Spanish verbs"

private const val MAP = "# $TITLE\n\n## Ser\n\n- soy\n- eres\n\n## Estar\n\n- estoy\n- estás\n"

/**
 * Studying a map on the phone's own WebView, as people do: Study, in the map's menu, hides the ideas under every card
 * on the page itself, and Show reveals one card's alone; an answer is kept in the map's details, never its text or
 * its history, and Undo takes it back. The session outlives what the page and the screen go through: a page whose
 * process Android stops comes back hiding what it hid, Orbit's screen made again keeps the card it was on, and a
 * private map that locks keeps the session behind its lock, where it was once unlocked. Android stopping Orbit's
 * process mid-session, which ends the session but keeps its answers and leaves the map whole, is the journeys'
 * (ProcessDeathJourney), since only another process can see it.
 */
@RunWith(AndroidJUnit4::class)
class StudyOnDeviceTest {
    @get:Rule
    val captures = CapturesFailures()

    /** A test that waits for something that never comes fails, rather than holding up the rest. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(300)

    private lateinit var id: String
    private var scenario: ActivityScenario<MainActivity>? = null
    private var screenLocked = false

    @Before
    fun addTheMap() {
        id = addMap(MAP)
    }

    @After
    fun removeTheMap() {
        scenario?.close()

        if (screenLocked) {
            ScreenLock.clear()
        }

        deleteMap(id)
    }

    @Test
    fun aCardsIdeasHideOnThePageUntilShownAndItsAnswerIsKeptInTheMapsDetailsAlone() {
        val page = studying()
        val versions = runBlocking { app.maps.versions(id) }.size

        // Every card's ideas wait hidden, each card saying how many it hides, until its turn comes.
        assertEquals(listOf("Spanish verbs", "Ser, 2 hidden ideas", "Estar, 2 hidden ideas"), outline(page))
        shows("Recall the 2 ideas under it")

        described("Show what’s under Ser").click()
        eventually("Ser's ideas on the map") { mapHolds(page, "soy") && mapHolds(page, "eres") }
        assertFalse("Showing one card gave away another's", mapHolds(page, "estoy"))

        described("Knew it,").click()
        described("Card 2 of 2")
        eventually("the answer kept in the map's details") { study()?.containsKey("ser") == true }
        assertEquals("The map's text", MAP, mapText(id))
        assertEquals("The versions in the map's history", versions, runBlocking { app.maps.versions(id) }.size)

        // Undo takes the answer back, the card with it, as it was before.
        described("Undo the last answer").click()
        described("Card 1 of 2")
        eventually("the answer taken back from the map's details") { study()?.containsKey("ser") != true }

        // Stopping shows the whole map again.
        described("Stop studying").click()
        eventually("every idea back on the map") { mapHolds(page, "estoy") && mapHolds(page, "estás") }
        assertEquals(MAP, mapText(id))
    }

    @Test
    fun aPageWhoseProcessDiesMidSessionComesBackHidingWhatItHid() {
        val page = studying()
        described("Show what’s under Ser").click()
        eventually("Ser's ideas on the map") { mapHolds(page, "soy") }

        // Android stops the pages' process to free memory, as it may while Orbit is in the background.
        onMainThread { page.loadUrl("chrome://kill") }
        shows("The map stopped")
        shows("Load it again").click()

        val again = opened().mapPage(before = page)
        eventually("the new page drawing the card as it was") { mapHolds(again, "soy") && outline(again).contains("Estar, 2 hidden ideas") }
        assertFalse(mapHolds(again, "estoy"))
        described("Card 1 of 2")

        // It goes on as before.
        described("Knew it,").click()
        described("Card 2 of 2")
        described("Show what’s under Estar").click()
        eventually("Estar's ideas on the new page") { mapHolds(again, "estoy") }
    }

    @Test
    fun orbitsScreenMadeAgainKeepsTheSessionWhereItWas() {
        val page = studying()
        described("Show what’s under Ser").click()
        eventually("Ser's ideas on the map") { mapHolds(page, "soy") }
        described("Knew it,").click()
        described("Card 2 of 2")

        // Android makes Orbit's screen again, as it does when the phone's language or its theme changes.
        opened().recreate()

        described("Card 2 of 2")
        val again = opened().mapPage()
        eventually("the card's ideas hidden on the page") { outline(again).contains("Estar, 2 hidden ideas") }
        assertEquals("The answer before", true, study()?.containsKey("ser"))
    }

    @Test
    fun aPrivateMapThatLocksMidSessionKeepsItBehindTheLockAndBringsItBackWhereItWas() {
        val opened = openMap(id).also { scenario = it }
        mapDrawn(opened.mapPage(), TITLE)
        screenLocked = true
        ScreenLock.set()
        // Made private here, it stays open while Orbit runs.
        runBlocking { app.privateMaps.setPrivate(app.maps.summary(id)!!, true) }
        val page = startStudy(opened)
        described("Show what’s under Ser").click()
        eventually("Ser's ideas on the map") { mapHolds(page, "soy") }

        // The screen turning off locks private maps at once; coming back, Orbit asks for the screen lock.
        ScreenLock.offAndOn()
        shows("Unlock private maps")
        assertNull("The session showed over the locked map", screen.findObject(By.descStartsWith("Card 1 of 2")))
        assertNull("The card's ideas showed over the locked map", screen.findObject(By.textContains("soy")))
        ScreenLock.unlockPrivateMaps()

        described("Card 1 of 2")
        val again = opened.mapPage()
        eventually("the card as it was, its ideas shown and the next card's hidden") { mapHolds(again, "soy") && outline(again).contains("Estar, 2 hidden ideas") }
    }

    /** Opens the map, and starts studying it from its menu, waiting for the first card: the page on screen. */
    private fun studying(): WebView {
        val opened = openMap(id).also { scenario = it }
        mapDrawn(opened.mapPage(), TITLE)
        return startStudy(opened)
    }

    /** Starts studying the map on screen from its menu, as people do, and waits for the first card's ideas to hide. */
    private fun startStudy(opened: ActivityScenario<MainActivity>): WebView {
        // The map's own More: on a tablet, the cards on Home beside the map have "More options for" theirs.
        waitFor("the map's More") { screen.findObject(By.desc("More")) }.click()
        shows("Study").click()
        described("Card 1 of 2")
        val page = opened.mapPage()
        eventually("the cards' ideas hidden on the page") { !mapHolds(page, "soy") && !mapHolds(page, "estoy") }
        return page
    }

    private fun opened(): ActivityScenario<MainActivity> = checkNotNull(scenario)

    /** Waits for what Orbit's screen describes as starting with `description` for TalkBack. */
    private fun described(description: String): UiObject2 = waitFor("\"$description\" to show") { screen.findObject(By.descStartsWith(description)) }

    /** The ideas the page's outline for screen readers lists, as it names them: a card's hidden ideas aren't there. */
    private fun outline(page: WebView): List<String> =
        onPage(page, "JSON.stringify([...document.querySelectorAll('.orbit-outline button')].map((button) => button.textContent.trim()))")
            .let { JSONArray(JSONTokener(it).nextValue() as String) }
            .let { list -> List(list.length()) { list.getString(it) } }

    /** How the map's cards are going, as its details keep it. */
    private fun study(): Map<String, *>? = app.maps.summary(id)?.metadata?.study
}
