package com.hyuchia.orbit.assistant

import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import com.hyuchia.orbit.CapturesFailures
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.OnDevice.addMap
import com.hyuchia.orbit.OnDevice.app
import com.hyuchia.orbit.OnDevice.deleteMap
import com.hyuchia.orbit.OnDevice.eventually
import com.hyuchia.orbit.OnDevice.forgetWhatWasSeen
import com.hyuchia.orbit.OnDevice.mapDrawn
import com.hyuchia.orbit.OnDevice.mapHolds
import com.hyuchia.orbit.OnDevice.mapPage
import com.hyuchia.orbit.OnDevice.mapText
import com.hyuchia.orbit.OnDevice.openMap
import com.hyuchia.orbit.OnDevice.screen
import com.hyuchia.orbit.OnDevice.shows
import com.hyuchia.orbit.OnDevice.waitFor
import com.hyuchia.orbit.ScreenLock
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

private const val TITLE = "Oaxaca"

private const val MAP = "# $TITLE\n\n## Food\n\n- Tlayudas\n\n## Markets\n"

/** Orbit's fields: on the map's screen, the assistant's, and on a tablet Home's search too, beside the map. */
private val FIELDS = By.clazz("android.widget.EditText").pkg("com.hyuchia.orbit")

/** The sparkle that opens the assistant: on a tablet, the map's, and Home's in the list beside it. */
private val SPARKLES = By.desc("Ask the assistant").pkg("com.hyuchia.orbit")

/** What Home's search says to TalkBack. */
private const val HOME_SEARCH = "Search your maps"

/**
 * The assistant on a map as people use it, on the phone's own WebView, against a fake of Anthropic's API on the
 * phone itself ([FakeMaker]), with a made-up key: the sparkle opens its panel, a question goes with Send, and the
 * answer streams in as it comes; the ideas it adds fly out on the map and are saved, and the turn's Undo takes them
 * back. Stop ends a turn mid-answer, hanging up on the AI and keeping what it had said; a private map that locks
 * mid-turn stops it too, and its conversation goes with the lock.
 */
@RunWith(AndroidJUnit4::class)
class AssistantOnDeviceTest {
    @get:Rule
    val captures = CapturesFailures()

    /** A test that waits for something that never comes fails, rather than holding up the rest. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(300)

    private val maker = FakeMaker()
    private lateinit var id: String
    private lateinit var connection: Connection
    private var scenario: ActivityScenario<MainActivity>? = null
    private var screenLocked = false

    @Before
    fun connectTheFake() {
        id = addMap(MAP)
        // The default AI, which a new conversation goes to, whatever else is connected.
        connection = runBlocking { app.assistant.add(Makers.anthropic, FAKE_MODEL, maker.baseUrl, checkNotNull(Secret.of(FAKE_KEY))).also { app.assistant.setDefault(it) } }
    }

    @After
    fun disconnectTheFake() {
        scenario?.close()

        if (screenLocked) {
            ScreenLock.clear()
        }

        runBlocking {
            app.settings.update { it.copy(assistantPrivateMaps = false) }

            if (::connection.isInitialized) {
                app.assistant.remove(connection)
            }
        }

        maker.close()
        deleteMap(id)
        // Its conversations go with it, once Orbit is sure it's gone for good: the next test's map has the same name.
        eventually("the map's conversations gone with it") { id !in runBlocking { app.conversations.mapIds() } }
    }

    @Test
    fun anAnswerStreamsInAndTheIdeasItAddsFlyOutOnTheMapUntilUndoTakesThemBack() {
        val page = mapOnScreen()
        val before = mapText(id)
        ask("Add a market")

        // The question goes to the AI connected, with its key, and the answer's first words show before the rest comes.
        val first = maker.next()
        assertEquals("POST /v1/messages HTTP/1.1", first.line)
        assertEquals("Bearer $FAKE_KEY", first.headers["authorization"])
        assertEquals(FAKE_MODEL, first.body.getString("model"))
        assertTrue("The question wasn't sent", "Add a market" in first.body.getJSONArray("messages").toString())
        first.say("Adding a market")
        shows("Adding a market")
        first.say(" under Markets.")
        first.call("toolu_fake_add", "add_nodes", JSONObject().put("parent_id", "markets").put("outline", "- Benito Juárez"))
        first.finish("tool_use")

        // The tool's call adds the idea on the map on screen, saved to its file, and what it did goes back to the AI.
        eventually("the new idea on the map") { mapHolds(page, "Benito Juárez") }
        eventually("the new idea saved") { "Benito Juárez" in mapText(id) }
        val second = maker.next()
        assertNotNull("What the tool did didn't go back to the AI", second.toolResult("toolu_fake_add"))
        second.say("Benito Juárez is under Markets now.")
        second.finish("end_turn")
        shows("Benito Juárez is under Markets now.")

        // The turn says what it changed, and its Undo takes it back, on the map and in the file, saying so.
        shows("Changed 1 idea")
        shows("Undo").click()
        shows("Took back the assistant’s changes")
        eventually("the idea gone from the map") { !mapHolds(page, "Benito Juárez") }
        eventually("the map's file as it was") { mapText(id) == before }
        shows("Taken back")
        assertFalse("Orbit asked the AI more than the turn needed", maker.asked())
    }

    @Test
    fun stopEndsATurnMidAnswerHangingUpOnTheAiAndKeepingWhatItSaid() {
        mapOnScreen()
        ask("What should I see first")
        val answer = maker.next()
        answer.say("Start with the markets, where")
        shows("Start with the markets, where")

        described("Stop").click()

        assertTrue("Orbit didn't hang up on the AI", answer.hungUp())
        waitFor("the turn's line saying it stopped") { screen.findObject(By.textStartsWith("Stopped")) }
        // What the AI had said stays, drawn again as an answer cut short.
        waitFor("what the AI had said, kept") { screen.findObject(By.textContains("Start with the markets, where")) }
        assertFalse(maker.asked())
    }

    @Test
    fun aPrivateMapThatLocksMidTurnStopsItAndItsConversationGoesWithTheLock() {
        mapOnScreen()
        screenLocked = true
        ScreenLock.set()

        // Made private here, it stays open while Orbit runs; Settings lets the assistant read private maps while they're unlocked.
        runBlocking {
            app.privateMaps.setPrivate(checkNotNull(app.maps.summary(id)), true)
            app.settings.update { it.copy(assistantPrivateMaps = true) }
        }

        openThePanel()
        shows("A private map: this conversation lasts only while it's unlocked, and isn't kept.")
        send("Summarize this map")
        val answer = maker.next()
        answer.say("This private map is about")
        shows("This private map is about")

        // The screen turning off locks private maps at once: the turn stops, and Orbit hangs up on the AI.
        ScreenLock.offAndOn()
        assertTrue("Orbit didn't hang up on the AI as the map locked", answer.hungUp())
        shows("Unlock private maps")
        assertNull("The conversation showed over the locked map", screen.findObject(By.textContains("This private map is about")))
        ScreenLock.unlockPrivateMaps()

        // Unlocked, the map is back, and the conversation isn't: a new one starts.
        val page = checkNotNull(scenario).mapPage()
        mapDrawn(page, TITLE)
        openThePanel()
        shows("What shall we do with “$TITLE”?")
        assertNull("The conversation outlived the lock", screen.findObject(By.textContains("This private map is about")))
        assertFalse(maker.asked())
    }

    /** Opens the map, drawn, with the sparkle that opens the assistant among its buttons: its page. */
    private fun mapOnScreen(): WebView {
        val opened = openMap(id).also { scenario = it }
        val page = opened.mapPage()
        mapDrawn(page, TITLE)
        return page
    }

    /** Opens the assistant's panel with the sparkle, unless it's open. */
    private fun openThePanel() {
        if (assistantField() == null) {
            waitFor("the map's sparkle") { besideHome(SPARKLES) }.click()
        }
    }

    /** Opens the assistant's panel, types `question` in its field as a keyboard does, and sends it. */
    private fun ask(question: String) {
        waitFor("the map's sparkle") { besideHome(SPARKLES) }.click()
        send(question)
    }

    /** Types `question` in the assistant's field as a keyboard does, and sends it. */
    private fun send(question: String) {
        waitFor("the assistant's field") { assistantField() }.click()
        waitFor("the field's focus") { screen.findObject(By.clazz("android.widget.EditText").focused(true)) }
        // The keys go in once the keyboard is up: before, they'd go nowhere.
        eventually("the keyboard up") { keyboardUp() }
        screen.executeShellCommand("input text ${question.replace(" ", "%s")}")
        waitFor("the question in the field") { screen.findObject(By.text(question)) }
        described("Send").click()
    }

    /** The assistant's field, when its panel is open, and not Home's search. */
    private fun assistantField(): UiObject2? = besideHome(FIELDS)

    /**
     * What `selector` finds outside Home's list, which a tablet keeps beside the map, as wide as its search: there,
     * Home has a sparkle and a field of its own. On a phone, the map's screen alone. Found and read in one look: what
     * Orbit draws again between the two (a tablet's panes as the panel opens beside the map) isn't found this look,
     * and the wait around it looks again, at the screen as it is then ([forgetWhatWasSeen]).
     */
    private fun besideHome(selector: BySelector): UiObject2? = try {
        val home = screen.findObject(By.desc(HOME_SEARCH))?.visibleBounds
        screen.findObjects(selector).firstOrNull { home == null || it.visibleBounds.centerX() !in home.left..home.right }
    } catch (_: StaleObjectException) {
        forgetWhatWasSeen()
        null
    }

    /** Whether the keyboard is up over Orbit's screen. */
    private fun keyboardUp(): Boolean {
        var up = false

        checkNotNull(scenario).onActivity { activity ->
            up = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }

        return up
    }

    /** Waits for what Orbit's screen describes exactly as `description` for TalkBack. */
    private fun described(description: String): UiObject2 = waitFor("\"$description\" to show") { screen.findObject(By.desc(description)) }
}
