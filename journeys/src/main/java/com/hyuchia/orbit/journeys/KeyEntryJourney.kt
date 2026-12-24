package com.hyuchia.orbit.journeys

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Phone.context
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.everythingOnScreen
import com.hyuchia.orbit.journeys.Phone.forgetWhatWasSeen
import com.hyuchia.orbit.journeys.Phone.scrollDownTo
import com.hyuchia.orbit.journeys.Phone.shell
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.still
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * An AI's key as it's typed in Settings, on the build installed, from a fresh install: while its field is on
 * screen, every window of Orbit's is secure, so no screenshot, recording, casting or Recents picture shows it; the
 * key can't be copied or cut, hidden or shown, and what was on the clipboard before is all a paste brings; it stays
 * as the phone turns, hidden again; and once Android stops Orbit, it's on no screen Android brings back, as a key is
 * never saved state.
 */
@RunWith(AndroidJUnit4::class)
class KeyEntryJourney {
    @get:Rule
    val captures = CapturesFailures {
        device.setOrientationNatural()
        device.unfreezeRotation()
    }

    @Before
    fun startFresh() {
        clear()
        start()
        home()
    }

    /** The key's field, which is the only field on Claude's page until a workspace is asked for. */
    private val keyField: BySelector get() = By.clazz("android.widget.EditText").pkg(ORBIT)

    /** What the field shows TalkBack and autofill for a key that's hidden: a dot for each of its characters. */
    private val dots = "•".repeat(KEY.length)

    /** Settings, Assistant, Connect an AI, Claude: the page where its key is typed. */
    private fun openClaudesKeyPage() {
        described("Settings").click()
        // Settings first, in place of Home, whose list of maps a tablet shows beside the map.
        label("Settings")
        val settings = shows(By.scrollable(true).pkg(ORBIT), "Settings' list")
        scrollDownTo(settings, By.textStartsWith("Connect your own AI").pkg(ORBIT), "Settings' Connect your own AI").click()
        tapWhenStill(By.text("Connect an AI").pkg(ORBIT), "the Assistant's Connect an AI")
        tapWhenStill(By.textStartsWith("Claude").pkg(ORBIT), "Claude among the AIs")
        label("Connect Claude")
    }

    /**
     * Orbit's windows on screen now, Android's own list of them read through the shell (`dumpsys window`): each by its
     * name there, and whether it's secure (`FLAG_SECURE`).
     */
    private fun orbitWindows(): Map<String, Boolean> {
        val windows = mutableMapOf<String, Boolean>()
        var name: String? = null
        var orbits = false
        var secure = false

        fun done() {
            name?.takeIf { orbits }?.let { windows[it] = secure }
        }

        shell("dumpsys window windows").lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("Window #") -> {
                    done()
                    name = line.substringAfter("Window{").substringBeforeLast("}")
                    orbits = false
                    secure = false
                }
                line.startsWith("mOwnerUid=") -> orbits = orbits || " package=$ORBIT " in " $line "
                line.startsWith("fl=") -> secure = " SECURE" in " ${line.removePrefix("fl=")}"
                // A window with nothing on screen, one gone or never drawn, shows nothing to keep out.
                line.startsWith("mHasSurface=false") -> orbits = false
            }
        }

        done()
        return windows
    }

    /** Waits until Orbit's windows on screen, the sheet's among them, are all secure. */
    private fun everyWindowSecure(what: String) {
        eventually("every window of Orbit's to be secure $what: ${orbitWindows()}") {
            val windows = orbitWindows()
            windows.size >= 2 && windows.values.all { it }
        }
    }

    /** The field with the focus, as Android hands it to accessibility services, read afresh. */
    private fun focusedField(): AccessibilityNodeInfo {
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(Configurator.getInstance().uiAutomationFlags)
        var found: AccessibilityNodeInfo? = null

        eventually("a field with the focus") {
            found = automation.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.refresh() && it.packageName == ORBIT }
            found != null
        }

        return found!!
    }

    /**
     * Does `act` to the key's field as it is on screen now: one Orbit made again since it was found (its text
     * changed) is found again on the screen as it is ([forgetWhatWasSeen]), and nothing was done to it.
     */
    private fun onTheKeyField(what: String, act: (UiObject2) -> Unit) {
        eventually(what) {
            try {
                act(shows(keyField, "the key's field"))
                true
            } catch (_: StaleObjectException) {
                forgetWhatWasSeen()
                false
            }
        }
    }

    /** Puts `words` in the key's field, as [Orbit.type] does, and waits for it to read `reads`. */
    private fun putInTheKeyField(words: String, reads: String, what: String) {
        onTheKeyField("the key's field to take $what") { it.text = words }
        shows(By.clazz("android.widget.EditText").text(reads).pkg(ORBIT), what)
    }

    /** Ctrl+A, then Ctrl+C and Ctrl+X, on the field with the focus, as a keyboard copies and cuts. */
    private fun copyAndCutWithTheKeyboard() {
        device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        device.pressKeyCode(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
        device.pressKeyCode(KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON)
    }

    @Test
    fun aKeyIsTypedInSecureWindowsNeverCopiedKeptAsThePhoneTurnsAndNeverSaved() {
        // What was on the clipboard before, which no copy of the key may take the place of.
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("journey", CLIPBOARD))
        openClaudesKeyPage()

        // The sheet opens secure, with Orbit's window under it, before a key is typed.
        everyWindowSecure("as the sheet opens")
        onTheKeyField("the key's field to take a tap") { it.click() }
        putInTheKeyField(KEY, dots, "the key, hidden as dots")

        // Neither copied nor cut, hidden: the field offers neither, and the keyboard's keys do neither.
        val hidden = focusedField()
        assertFalse("The hidden key's field offers Copy", hidden.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_COPY))
        assertFalse("The hidden key's field offers Cut", hidden.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CUT))
        copyAndCutWithTheKeyboard()
        shows(By.clazz("android.widget.EditText").text(dots).pkg(ORBIT), "the key, still there after Cut")

        // Nor shown.
        tapWhenStill(By.desc("Show the key").pkg(ORBIT), "the field's Show the key")
        shows(By.clazz("android.widget.EditText").text(KEY).pkg(ORBIT), "the key, shown")
        val shown = focusedField()
        assertFalse("The shown key's field offers Copy", shown.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_COPY))
        assertFalse("The shown key's field offers Cut", shown.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CUT))
        copyAndCutWithTheKeyboard()
        shows(By.clazz("android.widget.EditText").text(KEY).pkg(ORBIT), "the key, still there after Cut")

        // Held, the field's menu offers Paste alone, never Copy or Cut.
        onTheKeyField("the key's field to be held") { it.longClick() }
        shows(By.text("Paste").pkg(ORBIT), "the field's menu")
        assertFalse("The key's menu offers Copy or Cut", device.hasObject(By.text(Pattern.compile("Copy|Cut")).pkg(ORBIT)))

        // Pasting brings what was on the clipboard before, the keyboard's way and the field's own: nothing of the key
        // went there, and the keyboard's keys reached the field.
        device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        device.pressKeyCode(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON)
        shows(By.clazz("android.widget.EditText").text(CLIPBOARD).pkg(ORBIT), "what was on the clipboard, pasted with the keyboard")
        putInTheKeyField(KEY, KEY, "the key typed again, shown")
        tapWhenStill(By.desc("Paste").pkg(ORBIT), "the field's Paste")
        shows(By.clazz("android.widget.EditText").text(CLIPBOARD).pkg(ORBIT), "what was on the clipboard, pasted")
        putInTheKeyField(KEY, KEY, "the key typed again, shown")

        // Hidden again, and the phone turned on its side and back: the key is still there, hidden, the windows still secure.
        tapWhenStill(By.desc("Hide the key").pkg(ORBIT), "the field's Hide the key")
        shows(By.clazz("android.widget.EditText").text(dots).pkg(ORBIT), "the key, hidden again")
        device.setOrientationLeft()
        shows(By.clazz("android.widget.EditText").text(dots).pkg(ORBIT), "the key, hidden, with the phone on its side")
        everyWindowSecure("with the phone on its side")
        device.setOrientationNatural()
        shows(By.clazz("android.widget.EditText").text(dots).pkg(ORBIT), "the key, hidden, with the phone upright")
        everyWindowSecure("with the phone upright again")

        // Android stops Orbit in the background: the screen it brings back has nothing of the key.
        stopInTheBackground()
        start()
        label("Connect an AI")
        still("the screen Android brought back, every sheet on it")
        val seen = everythingOnScreen().map { it.words }
        assertFalse("The key was on screen again: $seen", seen.any { KEY in it || dots in it })
        assertEquals("A key's field came back", 0, device.findObjects(By.clazz("android.widget.EditText").pkg(ORBIT)).count { it.text?.isNotEmpty() == true })
    }

    private companion object {
        /** A key shaped as Anthropic's are, made up. */
        const val KEY = "sk-ant-api03-journey0123456789abcdefghijklmnopqrstuvwxyz"

        /** What another app put on the clipboard before. */
        const val CLIPBOARD = "Picnic on Saturday"
    }
}
