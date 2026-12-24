package com.hyuchia.orbit

import android.app.KeyguardManager
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.hyuchia.orbit.OnDevice.app
import com.hyuchia.orbit.OnDevice.context
import com.hyuchia.orbit.OnDevice.eventually
import com.hyuchia.orbit.OnDevice.screen
import com.hyuchia.orbit.OnDevice.shows
import com.hyuchia.orbit.OnDevice.waitFor

/**
 * The phone's screen lock, as the device tests that lock private maps use it: a PIN, without which private maps
 * never lock; the screen turned off, which locks them at once, and on again past the lock screen; and the PIN typed
 * where Android asks for it, as people do. A test that sets the PIN clears it after, however it ends.
 */
internal object ScreenLock {
    private const val PIN = "1234"

    private val keyguard: KeyguardManager get() = context.getSystemService(KeyguardManager::class.java)

    /** Sets the PIN, then has Orbit look at the screen lock again, as it does each time it comes back on screen. */
    fun set() {
        screen.executeShellCommand("locksettings set-pin $PIN")
        eventually("the screen lock set") { keyguard.isDeviceSecure }
        onMainThreadNow { app.privateMaps.refreshScreenLock() }
    }

    /** Clears the PIN, if a test set it, and has Orbit look at the screen lock again. */
    fun clear() {
        screen.executeShellCommand("locksettings clear --old $PIN")
        onMainThreadNow { app.privateMaps.refreshScreenLock() }
    }

    /** Turns the screen off, which locks private maps at once, and on again, past the lock screen with the PIN. */
    fun offAndOn() {
        screen.pressKeyCode(KeyEvent.KEYCODE_SLEEP)
        eventually("the screen off") { !screen.isScreenOn }
        screen.wakeUp()
        eventually("the lock screen") { keyguard.isKeyguardLocked }
        screen.executeShellCommand("wm dismiss-keyguard")
        waitFor("the lock screen's PIN") { screen.findObject(By.res("com.android.systemui", "pinEntry")) }
        typePin()
        eventually("the lock screen gone") { !keyguard.isKeyguardLocked }
    }

    /** Types the PIN where Android asks for it now: its prompt for Orbit's private maps, or the lock screen. */
    fun typePin() {
        screen.executeShellCommand("input text $PIN")
        screen.pressEnter()
    }

    /** Waits for Android's prompt for the screen lock, as Orbit asks to unlock private maps, and types the PIN in it. */
    fun unlockPrivateMaps() {
        shows("Unlock private maps")
        waitFor("the PIN's field") { screen.findObject(By.clazz("android.widget.EditText").focused(true)) }
        typePin()
    }

    /** Runs `block` on the main thread, as Orbit's own lifecycle does, and waits for it. */
    private fun onMainThreadNow(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}
