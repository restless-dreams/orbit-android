package com.hyuchia.orbit.assistant

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

private const val KEYSTORE = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val TAG_BITS = 128

/** The end of the alias of a key made with `setUnlockedDeviceRequired`. */
private const val UNLOCKED_ONLY = "-unlocked"

/**
 * The assistant's keys' cipher: AES-256-GCM keys in the Android Keystore,
 * one generation after another under `base-<n>` (`orbit-assistant-keys-1`,
 * `orbit-assistant-keys-2-unlocked`), never exportable. A key lives in
 * StrongBox where the phone has it and a round trip through it works,
 * otherwise in the TEE. On Android 15 and later it works only while the
 * phone is unlocked (`setUnlockedDeviceRequired`, which Google's
 * documentation says is broken on Android 12 to 14), and its alias says so;
 * one without it is outdated there ([outdated]), and [AssistantKeys]
 * renews it. The Keystore makes the IV for each seal. Nothing here deletes
 * a key on a failure, nor asks for a fingerprint or the screen lock; and
 * nothing is made while the phone is locked, when a StrongBox round trip
 * would fail for the lock rather than for StrongBox.
 */
class AndroidKeyCipher(private val context: Context, private val base: String = "orbit-assistant-keys") : KeyCipher {
    /** This cipher's own aliases alone: `base-<n>`, or `base-<n>-unlocked`, never a longer base's that starts the same. */
    private val own = Regex("${Regex.escape(base)}-[0-9]{1,9}(?:$UNLOCKED_ONLY)?")

    override suspend fun aliases(): Set<String> = lock.withLock {
        keyStore().aliases().toList().filter { own.matches(it) }.toSet()
    }

    override suspend fun make(generation: Int): String = lock.withLock {
        if (locked()) {
            throw PhoneLockedException()
        }

        val unlockedOnly = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        val alias = "$base-$generation" + if (unlockedOnly) UNLOCKED_ONLY else ""

        // Never in place of one: a key that's there is the one its files need.
        if (!keyStore().containsAlias(alias)) {
            makeIn(alias, unlockedOnly)
        }

        alias
    }

    override suspend fun seal(alias: String, plain: ByteArray, associated: ByteArray): Sealed = lock.withLock {
        classified {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key(alias))
            cipher.updateAAD(associated)
            Sealed(cipher.iv, cipher.doFinal(plain))
        }
    }

    override suspend fun open(alias: String, iv: ByteArray, ciphertext: ByteArray, associated: ByteArray): ByteArray = lock.withLock {
        classified {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(associated)
            cipher.doFinal(ciphertext)
        }
    }

    override suspend fun forget(alias: String) {
        lock.withLock { keyStore().deleteEntry(alias) }
    }

    override fun outdated(alias: String): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && !alias.endsWith(UNLOCKED_ONLY)

    override fun locked(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true

    /** Where the key under `alias` lives, for the device tests and the notes on what each phone did. */
    suspend fun keyInfo(alias: String): KeyInfo = lock.withLock {
        val key = key(alias)
        SecretKeyFactory.getInstance(key.algorithm, KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** The key under `alias`: a missing one is gone, and one the Keystore can't load throws as it does (`UnrecoverableKeyException`). */
    private fun key(alias: String): SecretKey = keyStore().takeIf { it.containsAlias(alias) }?.getKey(alias, null) as? SecretKey ?: throw KeyGoneException()

    /** A new key under `alias`: in StrongBox where a round trip through it works, otherwise in the TEE. */
    private fun makeIn(alias: String, unlockedOnly: Boolean) {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
            try {
                if (worksBothWays(generate(alias, strongBox = true, unlockedOnly))) {
                    return
                }
            } catch (refused: StrongBoxUnavailableException) {
                // Below: the TEE.
            } catch (failed: ProviderException) {
                // Some phones' StrongBox fails to make a key this way: the TEE too, as for a round trip that fails.
            }

            keyStore().deleteEntry(alias)
        }

        generate(alias, strongBox = false, unlockedOnly)
    }

    private fun generate(alias: String, strongBox: Boolean, unlockedOnly: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setIsStrongBoxBacked(strongBox)

        // Broken on Android 12 to 14, as Google's documentation says: no key at all without a screen lock, none after a weak face unlock.
        if (unlockedOnly) {
            builder.setUnlockedDeviceRequired(true)
        }

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(builder.build())
            generateKey()
        }
    }

    /** Whether `key` seals and opens: StrongBox has few slots, and some phones' fail. Never tried while locked ([make]). */
    private fun worksBothWays(key: SecretKey): Boolean = runCatching {
        val probe = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val sealing = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
        val sealed = sealing.doFinal(probe)
        val opening = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealing.iv)) }
        opening.doFinal(sealed).contentEquals(probe)
    }.getOrDefault(false)

    private inline fun <T> classified(block: () -> T): T = try {
        block()
    } catch (failed: Exception) {
        throw classify(failed, locked())
    }

    internal companion object {
        /** One for every instance: the Keystore is one, whoever asks. */
        private val lock = Mutex()

        /**
         * A Keystore failure, typed: while the phone is locked, a
         * [PhoneLockedException], whatever the exception (on Android 15 it
         * was an `InvalidKeyException`), since keys open only while it's
         * unlocked; otherwise a [KeyGoneException]: the key was invalidated
         * or lost, can't be loaded, or the file isn't this connection's.
         */
        fun classify(failed: Exception, locked: Boolean): Exception = when {
            locked -> PhoneLockedException(failed)
            failed is KeyGoneException -> failed
            failed is KeyPermanentlyInvalidatedException || failed is UnrecoverableKeyException || failed is AEADBadTagException -> KeyGoneException(failed)
            else -> KeyGoneException(failed)
        }
    }
}
