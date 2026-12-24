package com.hyuchia.orbit.settings

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.FolderApp
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Export all and the folder maps are kept in take every map, private ones as they are: the file or folder is chosen
 * first, in another app, and while a private map is locked as it comes back, even to a new run of Orbit that Android
 * made while it was chosen, the phone's owner is asked before anything goes, once.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class PickerResultLockTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val disk = TemporaryFolder()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<ActivityController<MainActivity>>()

    @Before
    fun start() {
        ShadowBiometricPrompt.reset()
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("app"))
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.container.privateMaps.refreshScreenLock()

        runBlocking {
            // Settings outlast a test here: no folder is chosen yet.
            app.container.settings.update { it.copy(syncFolder = null) }
            app.container.maps.load()
            app.container.maps.add("# Secret journal\n- $SECRET\n", isPrivate = true)
        }
    }

    @After
    fun stop() {
        opened.forEach { it.close() }
        ShadowBiometricPrompt.reset()
        // The app's work ends with its test: a folder kept here would otherwise be synced on a while later, into the
        // folder of the test that runs then, which [FolderApp] reaches by the same address.
        app.container.applicationScope.cancel()
    }

    /**
     * Waits for `done`, letting the main thread run what's posted to it meanwhile: what the screen does once the
     * maps and settings are read resumes there.
     */
    private fun until(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000

        while (!done()) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Export all chosen while unlocked asks once its file comes back to a new run of Orbit, and writes the zip once the owner says so`() {
        val zip = emptyDocument("all.zip")
        val (restored, request) = restoredWithPicker("Export all maps", Intent.ACTION_CREATE_DOCUMENT, unlocked = true)

        restored.deliver(request, Intent().setData(zip))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertEquals(0L, File(FolderApp.folder, "all.zip").length())

        compose.runOnUiThread { ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully() }
        until { app.container.backups.work.value == null && File(FolderApp.folder, "all.zip").length() > 0 }
        assertTrue(zipHolds(File(FolderApp.folder, "all.zip"), SECRET))
    }

    @Test
    fun `Export all's file waits through a screen made again while it asks, and is written once the owner says so there`() {
        val zip = emptyDocument("all.zip")
        val (restored, request) = restoredWithPicker("Export all maps", Intent.ACTION_CREATE_DOCUMENT, unlocked = true)

        restored.deliver(request, Intent().setData(zip))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }

        // Android stops Orbit again while it asks: the screen it makes asks again, and the file waits for it.
        val saved = Bundle()
        restored.saveInstanceState(saved)
        restored.pause().stop().destroy()
        ShadowBiometricPrompt.reset()
        Robolectric.buildActivity(MainActivity::class.java, restored.intent).also { opened += it }.setup(saved)

        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertTrue(File(FolderApp.folder, "all.zip").exists())

        compose.runOnUiThread { ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully() }
        until { app.container.backups.work.value == null && File(FolderApp.folder, "all.zip").length() > 0 }
        assertTrue(zipHolds(File(FolderApp.folder, "all.zip"), SECRET))
    }

    @Test
    fun `Export all cancelled at the lock writes nothing, and the empty file the picker made goes`() {
        val zip = emptyDocument("all.zip")
        val (restored, request) = restoredWithPicker("Export all maps", Intent.ACTION_CREATE_DOCUMENT, unlocked = true)

        restored.deliver(request, Intent().setData(zip))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        compose.runOnUiThread { ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Cancelled") }

        until { !File(FolderApp.folder, "all.zip").exists() }
        assertNull(app.container.backups.work.value)
    }

    @Test
    fun `Export all's empty file goes when Orbit's screen is closed for good while it asks`() {
        val zip = emptyDocument("all.zip")
        val (restored, request) = restoredWithPicker("Export all maps", Intent.ACTION_CREATE_DOCUMENT, unlocked = true)

        restored.deliver(request, Intent().setData(zip))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }

        // Closed for good, not to be made again: nothing will ask again, so the file the picker made goes.
        compose.runOnUiThread { restored.get().finish() }
        restored.pause().stop().destroy()

        until { !File(FolderApp.folder, "all.zip").exists() }
        assertNull(app.container.backups.work.value)
    }

    @Test
    fun `a folder chosen while unlocked asks once it comes back to a new run of Orbit, and is kept once the owner says so`() {
        val (restored, request) = restoredWithPicker("Keep maps in a folder", Intent.ACTION_OPEN_DOCUMENT_TREE, unlocked = true)

        restored.deliver(request, Intent().setData(FolderApp.tree))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertNull(syncFolder())

        compose.runOnUiThread { ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully() }
        until { syncFolder() != null }
        assertEquals(FolderApp.tree.toString(), syncFolder())
    }

    @Test
    fun `a folder chosen while locked opens the picker unasked, and cancelled at the lock as it comes back, isn't kept`() {
        val (restored, request) = restoredWithPicker("Keep maps in a folder", Intent.ACTION_OPEN_DOCUMENT_TREE, unlocked = false)

        restored.deliver(request, Intent().setData(FolderApp.tree))
        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        compose.runOnUiThread { ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Cancelled") }
        compose.waitForIdle()

        assertNull(syncFolder())
        assertTrue(app.contentResolver.persistedUriPermissions.none { it.uri == FolderApp.tree })
    }

    @Test
    fun `private maps locking while the folder's question is up asks again before it's kept`() {
        File(FolderApp.folder, "Trip.md").writeText("# Trip\n- Lisbon\n")
        compose.runOnUiThread { app.container.privateMaps.lock.unlock() }
        val activity = Robolectric.buildActivity(MainActivity::class.java).also { opened += it }.setup()
        val request = pickerLaunched(activity, "Keep maps in a folder", Intent.ACTION_OPEN_DOCUMENT_TREE)

        activity.deliver(request, Intent().setData(FolderApp.tree))
        compose.waitUntil(timeoutMillis = 10_000) { shows("Keep maps here") }
        compose.runOnUiThread { app.container.privateMaps.lock.lock() }
        compose.onNodeWithText("Keep maps here").performClick()

        until { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertNull(syncFolder())
    }

    /**
     * Opens `row` in Settings, with private maps unlocked or not (`unlocked`), which opens the picker for `action` at
     * once, asking nothing; then Android stops Orbit while it's chosen and makes a new run of it, which starts locked,
     * from the screen's saved state. Gives the new screen and the picker's request.
     */
    private fun restoredWithPicker(row: String, action: String, unlocked: Boolean): Pair<ActivityController<MainActivity>, Int> {
        compose.runOnUiThread {
            if (unlocked) {
                app.container.privateMaps.lock.unlock()
            } else {
                app.container.privateMaps.lock.lock()
            }
        }

        val first = Robolectric.buildActivity(MainActivity::class.java).also { opened += it }.setup()
        val request = pickerLaunched(first, row, action)
        assertNull("The picker opens without asking: the lock is asked as the choice comes back", ShadowBiometricPrompt.getCurrentPrompt())

        val saved = Bundle()
        first.saveInstanceState(saved)
        first.pause().stop().destroy()
        compose.runOnUiThread { app.container.privateMaps.lock.lock() }

        val restored = Robolectric.buildActivity(MainActivity::class.java, first.intent).also { opened += it }.setup(saved)
        compose.onNodeWithText(row).performScrollTo()
        return restored to request
    }

    /** Taps `row` in Settings, on `activity`, and gives the request of the picker for `action` it opens. */
    private fun pickerLaunched(activity: ActivityController<MainActivity>, row: String, action: String): Int {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText(row).performScrollTo().performClick()
        compose.waitRunningMainUntil(timeoutMillis = 10_000) { shadowOf(activity.get()).peekNextStartedActivityForResult() != null }
        val launched = shadowOf(activity.get()).nextStartedActivityForResult
        assertEquals(action, launched.intent.action)
        return launched.requestCode
    }

    private fun ActivityController<MainActivity>.deliver(request: Int, result: Intent) {
        compose.runOnUiThread { get().activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, result) }
    }

    /** An empty file in the folder's app, as the system's save screen makes it before Orbit hears of it. */
    private fun emptyDocument(name: String): Uri {
        File(FolderApp.folder, name).createNewFile()
        return FolderApp.document(name)
    }

    private fun syncFolder(): String? = runBlocking { app.container.settings.settings.first().syncFolder }

    private fun zipHolds(file: File, text: String): Boolean = ZipInputStream(file.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.any { it.name.endsWith("/map.md") && text in zip.readBytes().decodeToString() }
    }

    private companion object {
        const val SECRET = "Do not export while locked"
    }
}
