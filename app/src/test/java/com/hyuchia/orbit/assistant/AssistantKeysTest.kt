package com.hyuchia.orbit.assistant

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Keystore as the tests have it: the same AES-256-GCM, with the IV the
 * cipher makes, its keys in memory under generations' aliases, and every
 * way the real one fails: a key that works only while the phone is
 * unlocked (`-unlocked`, as Android 15 makes them) refuses while it's
 * locked, an older one doesn't; a broken key can't be loaded; and sealing
 * can fail, or pause while it holds the cipher's own lock, as the
 * Keystore's does.
 */
class MemoryCipher(var android15: Boolean = true) : KeyCipher {
    val keys = linkedMapOf<String, SecretKey>()
    val broken = mutableSetOf<String>()
    val forgotten = mutableListOf<String>()
    var locked = false
    var sealFails: (String) -> Exception? = { null }
    var gate: CompletableDeferred<Unit>? = null
    private val lock = Mutex()

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** A key as Android 14 made it, without the flag. */
    fun makeOld(generation: Int): String = "orbit-assistant-keys-$generation".also { keys[it] = newKey() }

    override suspend fun aliases(): Set<String> = keys.keys.toSet()

    override suspend fun make(generation: Int): String {
        if (locked) {
            throw PhoneLockedException()
        }

        return ("orbit-assistant-keys-$generation" + if (android15) "-unlocked" else "").also { keys.getOrPut(it, ::newKey) }
    }

    private fun usable(alias: String): SecretKey {
        val key = keys[alias] ?: throw KeyGoneException()

        if (alias in broken) {
            throw KeyGoneException(UnrecoverableKeyException("Keystore can't load it"))
        }

        if (locked && alias.endsWith("-unlocked")) {
            throw PhoneLockedException()
        }

        return key
    }

    override suspend fun seal(alias: String, plain: ByteArray, associated: ByteArray): Sealed = lock.withLock {
        val key = usable(alias)
        sealFails(alias)?.let { throw it }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(associated)
        val sealed = Sealed(cipher.iv, cipher.doFinal(plain))
        // The Keystore's work takes a while: StrongBox's, tens to hundreds of milliseconds.
        gate?.await()
        sealed
    }

    override suspend fun open(alias: String, iv: ByteArray, ciphertext: ByteArray, associated: ByteArray): ByteArray = lock.withLock {
        val key = usable(alias)

        try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                updateAAD(associated)
                doFinal(ciphertext)
            }
        } catch (failed: AEADBadTagException) {
            throw KeyGoneException(failed)
        }
    }

    override suspend fun forget(alias: String) {
        keys.remove(alias)
        forgotten += alias
    }

    override fun outdated(alias: String): Boolean = android15 && !alias.endsWith("-unlocked")

    override fun locked(): Boolean = locked
}

/** The process dying in the middle of something: nothing catches it, as nothing would. */
class ProcessDeath : Error("The process died")

class AssistantKeysTest {
    private val folder: File = Files.createTempDirectory("orbit-keys").toFile()
    private val cipher = MemoryCipher()
    private var writes = 0
    private var writeFails: (Int) -> Throwable? = { null }
    private val keys = keysOn(cipher)
    private val trip = Connection("2f9c4a5e-0000-4000-8000-000000000001", Makers.anthropic.id, "claude-opus-5-5", "https://api.anthropic.com/v1")
    private val other = Connection("2f9c4a5e-0000-4000-8000-000000000002", Makers.openAi.id, "gpt-6.2-sol", "https://api.openai.com/v1")
    private val key = Secret.of(FAKE_KEY)!!
    private val otherKey = Secret.of("sk-other-0123456789abcdef")!!

    /** The keys as a process sees them, writing through a step that can fail. */
    private fun keysOn(cipher: KeyCipher) = AssistantKeys(folder, cipher) { file, bytes ->
        writes += 1
        writeFails(writes)?.let { throw it }
        com.hyuchia.orbit.data.writeAtomically(file, bytes)
    }

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun failure(block: suspend () -> Unit): AssistantError = runBlocking {
        try {
            block()
        } catch (failure: AssistantFailure) {
            return@runBlocking failure.error
        }

        fail("It didn't fail")
        error("")
    }

    private fun opened(connection: Connection, on: AssistantKeys = keys): Secret = runBlocking { on.use(connection) { it } }

    private fun file(connection: Connection) = File(folder, "${connection.id}.key")

    /** The alias of the Keystore key the file says sealed it. */
    private fun aliasOf(connection: Connection): String = String(file(connection).readBytes(), Charsets.UTF_8).split('\n')[2]

    @Test
    fun `a key comes back as it went in, held to its connection's address, and its file names the Keystore key that sealed it`() = runBlocking {
        keys.save(trip, key)
        val bytes = file(trip).readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)

        assertEquals(key, opened(trip))
        assertEquals("https://api.anthropic.com/v1", opened(trip).address.toString().trimEnd('/'))
        assertEquals(2.toByte(), bytes[0])
        assertTrue(text.contains("orbit-assistant-key\n2\norbit-assistant-keys-1-unlocked\n${trip.id}\nanthropic\nhttps://api.anthropic.com/v1"))
        assertFalse(text.contains(FAKE_KEY))
        assertFalse(text.contains(FAKE_KEY.takeLast(8)))
    }

    @Test
    fun `the header is the associated data, so a changed header doesn't open`() = runBlocking {
        keys.save(trip, key)
        val bytes = file(trip).readBytes()
        // The same length, another address: the file says it's for elsewhere, which its tag doesn't allow.
        file(trip).writeBytes(String(bytes, Charsets.ISO_8859_1).replace("api.anthropic.com", "api.anthropic.org").toByteArray(Charsets.ISO_8859_1))

        assertEquals(AssistantError.KeyGone, failure { keys.use(trip.copy(baseUrl = "https://api.anthropic.org/v1")) { } })
        assertEquals(AssistantError.KeyGone, failure { keys.use(trip) { } })
    }

    @Test
    fun `each seal has a new IV`() = runBlocking {
        keys.save(trip, key)
        val first = file(trip).readBytes().takeLast(FAKE_KEY.length + 16 + 12).take(12)
        keys.save(trip, key)
        val second = file(trip).readBytes().takeLast(FAKE_KEY.length + 16 + 12).take(12)

        assertFalse(first == second)
    }

    @Test
    fun `its shown form is beside it, so showing it opens nothing`() = runBlocking {
        keys.save(trip, key)
        cipher.locked = true

        assertEquals("sk-…mnop", keys.shown(trip))
        assertEquals("sk-…mnop", File(folder, "${trip.id}.shown").readText())
        assertNull(keys.shown(other))
    }

    @Test
    fun `a file moved to another connection, or a connection pointed elsewhere, doesn't open`() = runBlocking {
        keys.save(trip, key)
        file(trip).copyTo(file(other))

        assertEquals(AssistantError.KeyGone, failure { keys.use(other) { } })
        assertEquals(AssistantError.KeyGone, failure { keys.use(trip.copy(baseUrl = "https://elsewhere.example/v1")) { } })
        assertEquals(AssistantError.KeyGone, failure { keys.use(trip.copy(makerId = Makers.openAi.id)) { } })
        assertEquals(key, opened(trip))
    }

    @Test
    fun `a connection without its key file says so, as on a restored phone`() {
        assertFalse(keys.has(trip))
        assertEquals(AssistantError.KeyMissing, failure { keys.use(trip) { } })
    }

    @Test
    fun `a locked phone says to unlock it, deletes nothing, and the key opens once it's unlocked`() = runBlocking {
        keys.save(trip, key)
        cipher.locked = true

        assertEquals(AssistantError.PhoneLocked, failure { keys.use(trip) { } })
        assertEquals(AssistantError.PhoneLocked, failure { keys.save(other, key) })
        assertTrue(keys.has(trip))
        assertEquals(emptyList<String>(), cipher.forgotten)

        cipher.locked = false
        assertEquals(key, opened(trip))
    }

    @Test
    fun `a broken Keystore key is gone, and a key added again goes under a new one, the broken one deleted once no file names it`() = runBlocking {
        keys.save(trip, key)
        keys.save(other, otherKey)
        val first = aliasOf(trip)
        cipher.broken += first

        assertEquals(AssistantError.KeyGone, failure { keys.use(trip) { } })
        assertTrue(keys.has(trip))

        keys.save(trip, key)
        assertEquals(key, opened(trip))
        assertFalse(aliasOf(trip) == first)
        // The other's file still names the broken one: it stays, in case the failure passes.
        assertTrue(first in cipher.keys)

        keys.save(other, otherKey)
        assertEquals(otherKey, opened(other))
        assertFalse(first in cipher.keys)
    }

    @Test
    fun `a failure that isn't the Keystore's says the key couldn't be kept, and leaves nothing behind`() = runBlocking {
        cipher.sealFails = { java.security.ProviderException("StrongBox busy") }

        assertEquals(AssistantError.CantKeepKey, failure { keys.save(trip, key) })
        assertFalse(keys.has(trip))

        cipher.sealFails = { null }
        writeFails = { java.io.IOException("No space left on device") }
        assertEquals(AssistantError.CantKeepKey, failure { keys.save(trip, key) })
        assertFalse(keys.has(trip))
        assertTrue(cipher.keys.isEmpty())
    }

    @Test
    fun `a damaged file, or one of a newer format, is gone, left as it is, and keeps its Keystore key`() = runBlocking {
        keys.save(trip, key)
        keys.save(other, otherKey)
        val bytes = file(trip).readBytes()

        file(trip).writeBytes(byteArrayOf(3) + bytes.drop(1))
        assertEquals(AssistantError.KeyGone, failure { keys.use(trip) { } })
        assertEquals(3.toByte(), file(trip).readBytes()[0])

        // Removing the other one decides nothing about a Keystore key a file that can't be read may need.
        keys.forget(other)
        assertEquals(emptyList<String>(), cipher.forgotten)

        file(trip).writeBytes(bytes.copyOf(bytes.size - 1) + (bytes.last() + 1).toByte())
        assertEquals(AssistantError.KeyGone, failure { keys.use(trip) { } })
    }

    @Test
    fun `forgetting deletes the key and its shown form, and the last one takes the Keystore's key with it`() = runBlocking {
        keys.save(trip, key)
        keys.save(other, otherKey)

        assertTrue(keys.forget(trip))
        assertFalse(file(trip).exists())
        assertFalse(File(folder, "${trip.id}.shown").exists())
        assertEquals(emptyList<String>(), cipher.forgotten)

        keys.forget(other)
        assertEquals(listOf("orbit-assistant-keys-1-unlocked"), cipher.forgotten)
        assertTrue(cipher.keys.isEmpty())
    }

    @Test
    fun `the last key is decided by the files, not by the connections the settings list`() = runBlocking {
        keys.save(trip, key)
        // A connection a restore brought back, whose key never came: forgetting it leaves the other's.
        keys.forget(other)

        assertEquals(emptyList<String>(), cipher.forgotten)
        assertEquals(key, opened(trip))
    }

    @Test
    fun `removing the last connection while another is added loses neither the new key nor its Keystore key`() = runBlocking<Unit> {
        // The design review's reproduction: the cipher pauses while it seals, holding its own lock, as the Keystore does.
        keys.save(trip, key)
        cipher.gate = CompletableDeferred()
        val adding = launch { keys.save(other, otherKey) }
        yield()
        val removing = launch { keys.forget(trip) }
        yield()
        cipher.gate!!.complete(Unit)
        adding.join()
        removing.join()

        assertEquals(otherKey, opened(other))
        assertEquals(emptyList<String>(), cipher.forgotten)
    }

    @Test
    fun `a connection id that isn't a UUID never names a file`() {
        val sneaky = trip.copy(id = "../../maps/trip")

        assertEquals(AssistantError.CantKeepKey, failure { keys.save(sneaky, key) })
        assertEquals(AssistantError.KeyMissing, failure { keys.use(sneaky) { } })
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    /** Keys sealed as on Android 14, on a phone now on 15. */
    private fun keysFromAndroid14() = runBlocking {
        cipher.android15 = false
        keys.save(trip, key)
        keys.save(other, otherKey)
        cipher.android15 = true
        assertEquals("orbit-assistant-keys-1", aliasOf(trip))
    }

    private fun everyKeyOpens(on: AssistantKeys = keys) {
        assertEquals(key, opened(trip, on))
        assertEquals(otherKey, opened(other, on))
    }

    @Test
    fun `after an upgrade to Android 15, every key is sealed again under a new Keystore key with the flag, and the old one goes`() = runBlocking {
        keysFromAndroid14()
        keys.renewIfOutdated()

        assertEquals("orbit-assistant-keys-2-unlocked", aliasOf(trip))
        assertEquals("orbit-assistant-keys-2-unlocked", aliasOf(other))
        assertEquals(listOf("orbit-assistant-keys-1"), cipher.forgotten)
        everyKeyOpens()

        // Once is enough.
        keys.renewIfOutdated()
        assertEquals(listOf("orbit-assistant-keys-1"), cipher.forgotten)
    }

    @Test
    fun `nothing is renewed while the phone is locked, when the new key couldn't seal, and nothing is lost`() = runBlocking {
        keysFromAndroid14()
        cipher.locked = true
        keys.renewIfOutdated()
        cipher.locked = false

        assertEquals("orbit-assistant-keys-1", aliasOf(trip))
        assertEquals(emptyList<String>(), cipher.forgotten)
        everyKeyOpens()

        keys.renewIfOutdated()
        assertEquals("orbit-assistant-keys-2-unlocked", aliasOf(trip))
        everyKeyOpens()
    }

    @Test
    fun `a seal that fails in a renewal leaves that key as it was, under the old Keystore key, which stays`() = runBlocking {
        keysFromAndroid14()
        var renewalSeals = 0
        cipher.sealFails = { alias -> if (alias.endsWith("-unlocked") && ++renewalSeals == 2) java.security.ProviderException("StrongBox busy") else null }
        keys.renewIfOutdated()
        cipher.sealFails = { null }

        assertEquals(setOf("orbit-assistant-keys-1", "orbit-assistant-keys-2-unlocked"), setOf(aliasOf(trip), aliasOf(other)))
        assertTrue("orbit-assistant-keys-1" in cipher.keys)
        everyKeyOpens()

        keys.renewIfOutdated()
        assertEquals("orbit-assistant-keys-2-unlocked", aliasOf(trip))
        assertFalse("orbit-assistant-keys-1" in cipher.keys)
        everyKeyOpens()
    }

    @Test
    fun `a write that fails in a renewal, as on a full disk, leaves that key as it was`() = runBlocking {
        keysFromAndroid14()
        writeFails = { count -> if (count == 5) java.io.IOException("No space left on device") else null }
        keys.renewIfOutdated()
        writeFails = { null }

        assertTrue("orbit-assistant-keys-1" in cipher.keys)
        everyKeyOpens()

        keys.renewIfOutdated()
        assertFalse("orbit-assistant-keys-1" in cipher.keys)
        everyKeyOpens()
    }

    @Test
    fun `a process that dies in the middle of a renewal loses nothing, and the next start carries on`() = runBlocking {
        keysFromAndroid14()
        writeFails = { count -> if (count == 5) ProcessDeath() else null }

        try {
            keys.renewIfOutdated()
            fail("The process didn't die")
        } catch (death: ProcessDeath) {
            // As it would.
        }

        writeFails = { null }
        val nextStart = keysOn(cipher)
        assertTrue("orbit-assistant-keys-1" in cipher.keys)
        everyKeyOpens(nextStart)

        nextStart.renewIfOutdated()
        assertEquals(setOf("orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
        everyKeyOpens(nextStart)
    }

    @Test
    fun `a renewal that died in its clean-up leaves the old Keystore key only until the next turn`() = runBlocking {
        keysFromAndroid14()

        // Both files written under the new key, then the process dies before the old one is deleted.
        val dying = object : KeyCipher by cipher {
            override suspend fun forget(alias: String) = throw ProcessDeath()
        }

        try {
            keysOn(dying).renewIfOutdated()
            fail("The process didn't die")
        } catch (death: ProcessDeath) {
            // As it would.
        }

        assertEquals(setOf("orbit-assistant-keys-1", "orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
        everyKeyOpens()

        keysOn(cipher).renewIfOutdated()
        assertEquals(setOf("orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
        everyKeyOpens()
    }

    @Test
    fun `two renewals at once lose nothing`() = runBlocking<Unit> {
        keysFromAndroid14()
        cipher.gate = CompletableDeferred()
        val first = launch { keys.renewIfOutdated() }
        yield()
        val second = launch { keysOn(cipher).renewIfOutdated() }
        yield()
        cipher.gate!!.complete(Unit)
        first.join()
        second.join()
        cipher.gate = null

        assertEquals(setOf("orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
        everyKeyOpens()
    }

    @Test
    fun `a key added while a renewal waits goes under the new Keystore key, which the renewal keeps`() = runBlocking<Unit> {
        keysFromAndroid14()
        val third = Connection("2f9c4a5e-0000-4000-8000-000000000003", Makers.gemini.id, "gemini-4-hydrogen", "https://generativelanguage.googleapis.com/v1beta")
        cipher.gate = CompletableDeferred()
        val renewing = launch { keys.renewIfOutdated() }
        yield()
        val adding = launch { keys.save(third, key) }
        yield()
        cipher.gate!!.complete(Unit)
        renewing.join()
        adding.join()
        cipher.gate = null

        everyKeyOpens()
        assertEquals(key, opened(third))
        assertEquals(setOf("orbit-assistant-keys-2-unlocked"), cipher.keys.keys)
    }

    @Test
    fun `the Keystore's failures are typed by whether the phone is locked, never as anything that deletes`() {
        val locked = listOf(UnrecoverableKeyException(), AEADBadTagException(), java.security.InvalidKeyException("Keystore operation failed"), KeyGoneException())
            .map { AndroidKeyCipher.classify(it, locked = true) }
        val unlocked = listOf(UnrecoverableKeyException(), AEADBadTagException(), java.security.ProviderException("Keystore failed"))
            .map { AndroidKeyCipher.classify(it, locked = false) }

        assertTrue(locked.all { it is PhoneLockedException })
        assertTrue(unlocked.all { it is KeyGoneException })
        val gone = KeyGoneException()
        assertTrue(AndroidKeyCipher.classify(gone, locked = false) === gone)
    }
}
