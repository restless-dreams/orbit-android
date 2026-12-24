package com.hyuchia.orbit.assistant

import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.hyuchia.orbit.CapturesFailures
import com.hyuchia.orbit.OnDevice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/** What a check found, reported to `am instrument` (and the notes kept on what each phone did). */
private fun report(name: String, value: Any?) {
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("keystore.$name", value.toString()) })
}

private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

/** A key as Android 14 and earlier made it, without `setUnlockedDeviceRequired`, under `alias`. */
private fun makeOld(alias: String) {
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generateKey()
    }
}

/** The assistant's keys' cipher on the phone's own Keystore, under a base of the tests' own, so the app's keys are never touched. */
class AndroidKeyCipherTest {
    // A base of its own, which the app's (orbit-assistant-keys) can never take for one of its generations.
    private val base = "orbit-device-test-keys"
    private val cipher = AndroidKeyCipher(context, base)
    private val associated = "orbit-assistant-key\n2\nalias\nid\nanthropic\nhttps://api.anthropic.com/v1".toByteArray()

    @After
    fun forget() = runBlocking { cipher.aliases().forEach { cipher.forget(it) } }

    @Test
    fun aKeySealsAndOpensWithItsAssociatedDataAloneEachTimeWithANewIv() = runBlocking<Unit> {
        val alias = cipher.make(1)
        val plain = "sk-test-device-0123456789".toByteArray()
        val first = cipher.seal(alias, plain, associated)
        val second = cipher.seal(alias, plain, associated)

        assertEquals(12, first.iv.size)
        assertFalse(first.iv.contentEquals(second.iv))
        assertArrayEquals(plain, cipher.open(alias, first.iv, first.ciphertext, associated))

        try {
            cipher.open(alias, first.iv, first.ciphertext, "another connection".toByteArray())
            fail("It opened with another connection's data")
        } catch (gone: KeyGoneException) {
            // As it should.
        }
    }

    @Test
    fun keysAreMadeByGenerationNeverExportableAndSayWhereTheyLive() = runBlocking<Unit> {
        val alias = cipher.make(1)
        val info = cipher.keyInfo(alias)

        assertEquals(if (Build.VERSION.SDK_INT >= 35) "$base-1-unlocked" else "$base-1", alias)
        assertEquals(setOf(alias), cipher.aliases())
        assertNull(keyStore().getKey(alias, null).encoded)
        assertEquals(KeyProperties.ORIGIN_GENERATED, info.origin)
        assertEquals(256, info.keySize)
        assertFalse(info.isUserAuthenticationRequired)
        assertFalse(cipher.outdated(alias))
        // Making the same generation again keeps the key there: never one in place of another.
        cipher.seal(alias, "probe".toByteArray(), associated).let { sealed -> assertEquals(alias, cipher.make(1)); cipher.open(alias, sealed.iv, sealed.ciphertext, associated) }
        report("api", Build.VERSION.SDK_INT)
        report("strongBoxFeature", context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))
        report("securityLevel", if (Build.VERSION.SDK_INT >= 31) info.securityLevel else "insideSecureHardware=${info.isInsideSecureHardware}")
        report("secureLockScreen", context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
    }

    @Test
    fun aForgottenKeyIsGoneAndWhatItSealedNeverOpensAgain() = runBlocking<Unit> {
        val alias = cipher.make(1)
        val sealed = cipher.seal(alias, "sk-test-device".toByteArray(), associated)
        cipher.forget(alias)

        try {
            cipher.open(alias, sealed.iv, sealed.ciphertext, associated)
            fail("It opened after the key was forgotten")
        } catch (gone: KeyGoneException) {
            // As it should.
        }

        assertFalse(keyStore().containsAlias(alias))
    }

    @Test
    fun aKeyMadeBeforeAnUpgradeToAndroid15IsRenewedThereAndTheOldOneGoes() = runBlocking<Unit> {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        val folder = File(context.noBackupFilesDir, "device-test-keys").apply { deleteRecursively() }
        val connection = Connection("2f9c4a5e-0000-4000-8000-0000000000d1", Makers.anthropic.id, "m", "https://api.anthropic.com/v1")
        makeOld("$base-1")
        // Saved as Android 14 would have: under the old key, which it then took for current.
        AssistantKeys(folder, object : KeyCipher by cipher { override fun outdated(alias: String) = false }).save(connection, Secret.of("sk-test-device-renewal")!!)
        val keys = AssistantKeys(folder, cipher)

        assertTrue(cipher.outdated("$base-1"))
        keys.renewIfOutdated()

        assertEquals(setOf("$base-2-unlocked"), cipher.aliases())
        assertEquals("sk-test-device-renewal", keys.use(connection) { it.reveal() })
        folder.deleteRecursively()
    }
}

/**
 * The phone's screen lock, a PIN the tests set and take off again, locked and unlocked as its owner does: the
 * screen turned off, and the PIN typed on the lock screen.
 */
private object ScreenLock {
    private const val PIN = "1234"

    /** Android's own screens, the lock screen among them. */
    private const val SYSTEM_UI = "com.android.systemui"

    /**
     * A key that works only while the phone is unlocked, from Android 15 on: the Keystore can take the phone for locked,
     * or unlocked, a moment after Android says so, and the tests wait for it.
     */
    private const val PROBE = "orbit-screen-lock-probe"

    private val keyguard: KeyguardManager get() = context.getSystemService(KeyguardManager::class.java)

    private fun shell(command: String): String = OnDevice.screen.executeShellCommand(command)

    /**
     * Sets the PIN once the phone is awake and past its lock screen, which has no PIN to ask for yet: each test starts
     * unlocked, and the PIN locks the phone when it next sleeps. Set while the lock screen is up, it would lock the
     * phone only once the lock screen next comes.
     */
    fun set() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        OnDevice.eventually("the lock screen to go") { !keyguard.isKeyguardLocked }
        shell("locksettings set-pin $PIN")
        OnDevice.eventually("the phone to have a screen lock") { keyguard.isDeviceSecure }

        if (Build.VERSION.SDK_INT >= 35) {
            makeProbe()
            OnDevice.eventually("the probe key to work while the phone is unlocked") { probeWorks() }
        }
    }

    /** The screen turned off, and the phone locked, as Android and the Keystore both take it. */
    fun lock() {
        shell("input keyevent KEYCODE_SLEEP")
        OnDevice.eventually("the phone to lock") { keyguard.isDeviceLocked }

        if (Build.VERSION.SDK_INT >= 35) {
            OnDevice.eventually("the Keystore to take the phone for locked") { !probeWorks() }
        }
    }

    /** The screen woken, the lock screen's PIN asked for, and the PIN typed once its field takes it. */
    fun unlock() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        OnDevice.waitFor("the lock screen's PIN field") { OnDevice.screen.findObject(By.res(SYSTEM_UI, "pinEntry").focused(true)) }
        shell("input text $PIN")
        shell("input keyevent KEYCODE_ENTER")
        OnDevice.eventually("the phone to unlock") { !keyguard.isDeviceLocked }

        if (Build.VERSION.SDK_INT >= 35) {
            OnDevice.eventually("the Keystore to take the phone for unlocked") { probeWorks() }
        }
    }

    /**
     * No screen lock again, the phone unlocked and its screen on, as the other tests and the journeys expect it,
     * however the test ended: the PIN goes first, locked or not, so a lock screen that won't open never leaves it.
     */
    fun clear() {
        try {
            shell("locksettings clear --old $PIN")
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            keyStore().deleteEntry(PROBE)
        }

        OnDevice.eventually("the lock screen to go") { !keyguard.isDeviceSecure && !keyguard.isKeyguardLocked }
    }

    private fun makeProbe() {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(PROBE, KeyProperties.PURPOSE_ENCRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setUnlockedDeviceRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    /** Whether the probe key seals something now: the Keystore refuses it while it takes the phone for locked. */
    private fun probeWorks(): Boolean = try {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, keyStore().getKey(PROBE, null))
            doFinal(ByteArray(1))
        }

        true
    } catch (refused: GeneralSecurityException) {
        false
    } catch (refused: ProviderException) {
        false
    }
}

/**
 * The assistant's keys as the phone locks and unlocks, on its own Keystore, under bases of the tests' own: from
 * Android 15 on, a key opens only while the phone is unlocked (`setUnlockedDeviceRequired`), and a key made before
 * an upgrade to it is renewed into one that does once the phone is unlocked, never while it's locked; before
 * Android 15 a key opens either way. No key is made while it's locked, on any version.
 */
class KeystoreLockTest {
    @get:Rule
    val captures = CapturesFailures()

    private val base = "orbit-keystore-lock-check"
    private val folder = File(context.noBackupFilesDir, "keystore-lock-check-keys")
    private val cipher = AndroidKeyCipher(context, base)
    private val associated = "lock check".toByteArray()
    private val connections = listOf(1, 2).map { Connection("2f9c4a5e-0000-4000-8000-00000000000$it", Makers.anthropic.id, "m", "https://api.anthropic.com/v1") }

    /** What `block` threw, or null when it didn't. */
    private suspend fun thrown(block: suspend () -> Unit): Exception? = try {
        block()
        null
    } catch (failed: Exception) {
        failed
    }

    private fun keyOf(connection: Connection): String = "sk-test-lock-check-${connection.id.last()}"

    @Before
    fun lockScreen() {
        ScreenLock.set()
        report("api", Build.VERSION.SDK_INT)
    }

    @After
    fun forget() {
        try {
            runBlocking { cipher.aliases().forEach { cipher.forget(it) } }
            folder.deleteRecursively()
        } finally {
            ScreenLock.clear()
        }
    }

    @Test
    fun aKeyOpensWhileThePhoneIsLockedOnlyBeforeAndroid15AndNoneIsMadeThen() = runBlocking<Unit> {
        val alias = cipher.make(1)
        val plain = "sk-test-lock-check".toByteArray()
        val sealed = cipher.seal(alias, plain, associated)

        ScreenLock.lock()
        val whileLocked = thrown { assertArrayEquals(plain, cipher.open(alias, sealed.iv, sealed.ciphertext, associated)) }
        report("openedWhileLocked", whileLocked?.let { "${it.javaClass.simpleName} (${it.cause})" } ?: "opened")

        if (Build.VERSION.SDK_INT >= 35) {
            assertTrue("It opened while the phone was locked, or failed otherwise: $whileLocked", whileLocked is PhoneLockedException)
        } else {
            assertNull(whileLocked)
        }

        assertTrue(thrown { cipher.make(2) } is PhoneLockedException)
        assertEquals(setOf(alias), cipher.aliases())

        ScreenLock.unlock()
        assertArrayEquals(plain, cipher.open(alias, sealed.iv, sealed.ciphertext, associated))
        val again = cipher.seal(alias, plain, associated)
        assertArrayEquals(plain, cipher.open(alias, again.iv, again.ciphertext, associated))
    }

    @Test
    fun keysMadeBeforeAnUpgradeToAndroid15AreRenewedOnlyOnceThePhoneIsUnlocked() = runBlocking<Unit> {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        folder.deleteRecursively()
        makeOld("$base-1")
        // Saved as Android 14 would have: under the old key, which it then took for current.
        val asOnAndroid14 = AssistantKeys(folder, object : KeyCipher by cipher { override fun outdated(alias: String) = false })
        connections.forEach { asOnAndroid14.save(it, Secret.of(keyOf(it))!!) }
        val keys = AssistantKeys(folder, cipher)

        // Locked, nothing is renewed, and the old key, made without the lock's rule, still opens the keys.
        ScreenLock.lock()
        keys.renewIfOutdated()
        assertEquals(setOf("$base-1"), cipher.aliases())
        connections.forEach { connection -> assertEquals(keyOf(connection), keys.use(connection) { it.reveal() }) }

        ScreenLock.unlock()
        keys.renewIfOutdated()
        assertEquals(setOf("$base-2-unlocked"), cipher.aliases())
        connections.forEach { connection -> assertEquals(keyOf(connection), keys.use(connection) { it.reveal() }) }

        // Renewed, the keys open only while the phone is unlocked.
        ScreenLock.lock()
        connections.forEach { connection -> assertEquals(AssistantError.PhoneLocked, (thrown { keys.use(connection) { it.reveal() } } as? AssistantFailure)?.error) }

        ScreenLock.unlock()
        connections.forEach { connection -> assertEquals(keyOf(connection), keys.use(connection) { it.reveal() }) }
    }
}
