package com.hyuchia.orbit.journeys

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import com.hyuchia.orbit.journeys.Orbit.MORE_TOOLS
import com.hyuchia.orbit.journeys.Orbit.WELCOME
import com.hyuchia.orbit.journeys.Orbit.WELCOME_CARD
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.closeWithBack
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.drawn
import com.hyuchia.orbit.journeys.Orbit.focusedField
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.mapText
import com.hyuchia.orbit.journeys.Orbit.onTheMap
import com.hyuchia.orbit.journeys.Orbit.openMap
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Orbit.type
import com.hyuchia.orbit.journeys.Phone.context
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.forgetWhatWasSeen
import com.hyuchia.orbit.journeys.Phone.gone
import com.hyuchia.orbit.journeys.Phone.keyboardShows
import com.hyuchia.orbit.journeys.Phone.orbitProcess
import com.hyuchia.orbit.journeys.Phone.scrollDownTo
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The assistant's turn as Android stops Orbit's process in the middle of it, on the debug build, from a fresh install:
 * the assistant connected in Settings to an AI of the journeys' own ([FakeAi]), the question asked on the welcome map,
 * and the AI's answer adding an idea to it, then holding the rest; once the idea is on the map, Android stops Orbit in
 * the background. Opened again, the map has the idea once and its file is whole, the conversation shows the question
 * and the turn stopped with the step it made, nothing runs, and the next question goes to the AI with the first turn's
 * call and its result, once each, so the AI knows the idea is there: nothing of the first turn is made again.
 *
 * Only a debug build reaches the fake, over plain HTTP: scripts/device-tests.sh runs this journey, and
 * scripts/smoke-test.sh, which runs the others on the release builds, leaves it out.
 */
@RunWith(AndroidJUnit4::class)
class AssistantProcessDeathJourney {
    private val ai = FakeAi()

    /** The fake closed, with every connection Orbit made to it, once a journey that failed has its screenshot. */
    @get:Rule
    val captures = CapturesFailures { ai.close() }

    @Before
    fun startFresh() {
        val flags = context.packageManager.getApplicationInfo(ORBIT, 0).flags
        check(flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) { "Only Orbit's debug build talks to an AI over plain HTTP, as this journey's does: run it with that build, as scripts/device-tests.sh does" }
        clear()
        start()
        home()
    }

    @Test
    fun aTurnAndroidStopsLeavesItsChangeOnceAndTheNextQuestionGoesOnFromIt() {
        connectTheFake()
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        val before = mapText()
        ask(QUESTION)

        // The question goes with the key, and the AI adds an idea under the one in focus, by the id Orbit says it has.
        val first = ai.next()
        assertEquals("Bearer $KEY", first.headers["authorization"])
        assertTrue("The question wasn't sent: ${first.question}", first.question.endsWith(QUESTION))
        val focus = checkNotNull(FOCUS.find(first.question)) { "Orbit didn't say which idea is in focus: ${first.question}" }.groupValues[1]
        first.say(WORDS)
        first.call(CALL, "add_nodes", JSONObject().put("parent_id", focus).put("outline", "- $IDEA"))
        first.finish("tool_calls")

        // The call's step shows it done, and what it did goes back to the AI, which holds the rest of its answer: the turn runs.
        label(STEP)
        val held = ai.next()
        val result = held.results(CALL).single()
        assertTrue("The call's result doesn't name the idea it added: $result", IDEA in result)
        described("Stop")

        // With the panel closed, the idea is on the map (a phone's sheet keeps the map from TalkBack); then Android stops
        // Orbit in the background, in the middle of the turn, and it's opened again from the launcher.
        closeWithBack(PANEL, "the assistant's panel")
        onTheMap(IDEA)
        val process = stopInTheBackground()
        held.close()
        start()
        drawn(WELCOME)
        assertNotEquals(process, orbitProcess())
        onTheMap(IDEA)

        // The conversation is there, with the turn stopped: the question, what the AI said, the step it made and the change, once each.
        openTheMapsAssistant()

        for (shown in listOf(QUESTION, WORDS, STEP, STOPPED, CHANGED)) {
            label(shown)
            assertEquals("Times \"$shown\" is in the conversation", 1, device.findObjects(By.text(shown).pkg(ORBIT)).size)
        }

        gone(By.desc("Stop").pkg(ORBIT), "a turn still running")

        // The next question goes on from it: the first turn's call goes with the result it had, once, and the AI answers.
        ask(NEXT_QUESTION)
        val next = ai.next()
        assertEquals("Bearer $KEY", next.headers["authorization"])
        assertTrue("The next question wasn't sent: ${next.question}", next.question.endsWith(NEXT_QUESTION))
        assertEquals("Times the first question was sent with the next", 1, next.questions.count { it.endsWith(QUESTION) })
        assertEquals("Times the next question was sent", 1, next.questions.count { it.endsWith(NEXT_QUESTION) })
        assertEquals("The calls sent with the next question", listOf(CALL), next.calls)
        assertEquals("The first turn's call's result, sent with the next question", listOf(result), next.results(CALL))
        next.say(ANSWER)
        next.finish("stop")
        label(ANSWER)
        gone(By.desc("Stop").pkg(ORBIT), "the second turn")

        // The map has the idea once, its file whole: the welcome map, with the idea after its last idea under the center.
        closeWithBack(PANEL, "the assistant's panel")
        val after = mapText()
        assertEquals("Times the idea is in the map", 1, Regex(IDEA).findAll(after).count())
        assertEquals("The map's text", before.trimEnd() + "\n\n## $IDEA", after.trimEnd())

        // Last, once both turns have long ended: Orbit asked the AI nothing more, whole or still on its way.
        assertFalse("Orbit asked the AI more than the turns needed", ai.asked())
    }

    /**
     * Connects the fake in Settings as a server of a person's own: Assistant, Connect an AI, "Another,
     * OpenAI-compatible", its address and a key, Check the key, its one model, chosen, and Connect; then Home again.
     */
    private fun connectTheFake() {
        described("Settings").click()
        label("Settings")
        val settings = shows(By.scrollable(true).pkg(ORBIT), "Settings' list")
        scrollDownTo(settings, By.textStartsWith("Connect your own AI").pkg(ORBIT), "Settings' Connect your own AI").click()
        tapWhenStill(By.text("Connect an AI").pkg(ORBIT), "the Assistant's Connect an AI")
        val makers = shows(By.scrollable(true).hasDescendant(By.text("Claude")).pkg(ORBIT), "the AIs to connect")
        scrollDownTo(makers, By.text(COMPATIBLE).pkg(ORBIT), "\"$COMPATIBLE\" among the AIs").click()
        label("Connect an OpenAI-compatible server")
        putIn(fieldWith("Address"), ai.address, ai.address, "the fake's address")
        putIn(fieldWith("Key, if it takes one"), KEY, "•".repeat(KEY.length), "the key, hidden as dots")
        tapWhenStill(By.text("Check the key").pkg(ORBIT), "Check the key")
        shows(By.checked(true).hasDescendant(By.text(FAKE_MODEL)).pkg(ORBIT), "the fake's model, chosen")
        tapWhenStill(By.text("Connect").pkg(ORBIT), "Connect")
        label("Your AIs")
        label(FAKE_MODEL)
        described("Back").click()
        label("Settings")
        described("Back").click()
        home()
    }

    /** A field of Orbit's with this label. */
    private fun fieldWith(name: String): BySelector = By.clazz("android.widget.EditText").hasDescendant(By.text(name)).pkg(ORBIT)

    /**
     * Puts `words` in `field` at once, as [Orbit.type] does, and waits for it to read `reads`: a field Orbit made again
     * since it was found is found again, and nothing was put in it.
     */
    private fun putIn(field: BySelector, words: String, reads: String, what: String) {
        eventually("the field to take $what") {
            try {
                shows(field, what).text = words
                true
            } catch (_: StaleObjectException) {
                forgetWhatWasSeen()
                false
            }
        }

        shows(By.clazz("android.widget.EditText").text(reads).pkg(ORBIT), what)
    }

    /** Opens the map's assistant, unless it's open, and sends `question` from its field. */
    private fun ask(question: String) {
        if (!device.hasObject(MAP_FIELD)) {
            openTheMapsAssistant()
        }

        shows(MAP_FIELD, "the assistant's field").click()
        focusedField()

        // Typed once the keyboard is up, as people type on it: Send puts away a keyboard that's up (a hardware
        // keyboard's field keeps the focus), and one that came up after it would leave the sheet room for its field
        // alone, over the turn's steps. On an emulator just started, the keyboard app can take seconds to show.
        eventually("the keyboard to ask on") { keyboardShows() }
        type(question)
        described("Send").click()
        label(question)
    }

    /**
     * Opens the map's assistant with its sparkle, as people do: in the toolbar, or, where the toolbar has no room for
     * it, in its More tools menu (⋮), which lists it by the same name. On a tablet, Home has a sparkle too, in the list
     * it keeps beside the map, as wide as its search.
     */
    private fun openTheMapsAssistant() {
        var sparkle: UiObject2? = null

        eventually("the map's \"$ASK\", or the toolbar's \"$MORE_TOOLS\"") {
            val home = device.findObject(By.desc("Search your maps").pkg(ORBIT))?.visibleBounds
            sparkle = device.findObjects(By.desc(ASK).pkg(ORBIT)).firstOrNull { home == null || it.visibleCenter.x !in home.left..home.right }
            sparkle != null || device.hasObject(By.desc(MORE_TOOLS).pkg(ORBIT))
        }

        val found = sparkle

        if (found != null) {
            found.click()
        } else {
            described(MORE_TOOLS).click()
            label(ASK).click()
        }
    }

    private companion object {
        /** The sparkle's name, in the toolbar and in its menu. */
        const val ASK = "Ask the assistant"

        /** A key for the fake, made up. */
        const val KEY = "made-up-key-for-the-journeys-0000"

        /** The AI to connect for a server of one's own, last among them. */
        const val COMPATIBLE = "Another, OpenAI-compatible"

        const val QUESTION = "Add pasteis de nata"

        /** What the AI says before its call. */
        const val WORDS = "Adding them under Welcome to Orbit."

        /** The idea its call adds. */
        const val IDEA = "Pasteis de nata"

        /** Its call's id. */
        const val CALL = "call_journey_add"

        /** The step the call shows. */
        const val STEP = "Added 1 idea under “Welcome to Orbit”"

        /** What a turn that stopped says under it. */
        const val STOPPED = "Stopped"

        /** What a turn that changed the map says under it, beside its Undo. */
        const val CHANGED = "Changed 1 idea"

        const val NEXT_QUESTION = "What goes well with them?"

        const val ANSWER = "Coffee, and a sunny window."

        /** The assistant's panel, by its title. */
        val PANEL: BySelector = By.clazz("android.widget.TextView").text("Assistant").pkg(ORBIT)

        /** The map's field for the assistant while it's empty: Home's, on a tablet, asks about all the maps. */
        val MAP_FIELD: BySelector = By.clazz("android.widget.EditText").hasDescendant(By.text("Ask about this map…")).pkg(ORBIT)

        /** Where Orbit tells the AI which idea is in focus, and its id. */
        val FOCUS = Regex("""The idea in focus: .*\(id: ([^)]+)\)""")
    }
}
