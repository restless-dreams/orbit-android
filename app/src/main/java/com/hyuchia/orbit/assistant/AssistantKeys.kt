package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.data.writeAtomically
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A key file's format: its version byte, the header's length (two bytes) and the header, the 12-byte IV the cipher made, then the ciphertext and its 16-byte tag. */
private const val FORMAT: Byte = 2
private const val IV_BYTES = 12
private const val TAG_BYTES = 16
private const val KEY_FILE = ".key"
private const val SHOWN_FILE = ".shown"

/** A key sealed for a connection's next address, waiting for the settings to keep that address: [AssistantKeys.stage]. */
private const val STAGED_FILE = ".next"

/** The workspace the staged key goes with, which its header doesn't hold: a change of workspace alone stages a key at the same address. */
private const val STAGED_WORKSPACE_FILE = ".next-workspace"
private const val HEADER_START = "orbit-assistant-key"

/** Connection ids are UUIDs: anything else can't name a file in the keys' folder. */
private val ID = Regex("[A-Za-z0-9-]{1,64}")

/** A Keystore key's generation, from its alias: `orbit-assistant-keys-<n>`, with `-unlocked` for one that works only while the phone is unlocked. */
private val GENERATION = Regex("""-([0-9]{1,9})(?:-unlocked)?$""")

internal fun generationOf(alias: String): Int? = GENERATION.find(alias)?.groupValues?.get(1)?.toIntOrNull()

/** What sealing gives: the IV the cipher made, and the ciphertext with its tag. */
class Sealed(val iv: ByteArray, val ciphertext: ByteArray)

/**
 * The Keystore's keys, by generation ([AndroidKeyCipher]): AES-256-GCM,
 * with the IV the cipher makes for each seal and the associated data bound
 * to the ciphertext. Its operations fail with [KeyGoneException] or
 * [PhoneLockedException], and with nothing else but a key that can't be
 * made. The tests' cipher is the same AES-GCM with keys in memory.
 */
interface KeyCipher {
    /** The aliases of the keys there are, this cipher's own. */
    suspend fun aliases(): Set<String>

    /** Makes a key of generation `generation`, with every protection this phone gives one, and says its alias; refuses while the phone is locked. */
    suspend fun make(generation: Int): String

    suspend fun seal(alias: String, plain: ByteArray, associated: ByteArray): Sealed

    /** Decrypts what [seal] made with the same alias and `associated` data, never giving back anything else. */
    suspend fun open(alias: String, iv: ByteArray, ciphertext: ByteArray, associated: ByteArray): ByteArray

    /** Deletes the key under `alias`, after which nothing it sealed opens. */
    suspend fun forget(alias: String)

    /** Whether the key under `alias` lacks a protection this phone now gives: made before an upgrade to Android 15, without `setUnlockedDeviceRequired`. */
    fun outdated(alias: String): Boolean

    fun locked(): Boolean
}

/** The key can't be opened, and won't be: the Keystore's key is gone or broken, or the file isn't for this connection. */
class KeyGoneException(cause: Throwable? = null) : Exception("The key is gone", cause)

/** The Keystore refused because the phone is locked: keys open only while it's unlocked, and nothing is lost. */
class PhoneLockedException(cause: Throwable? = null) : Exception("The phone is locked", cause)

/** A key file as it's read: the header it's bound to, and what the cipher made. */
private class KeyFile(val header: String, val alias: String, val id: String, val makerId: String, val baseUrl: String, val iv: ByteArray, val ciphertext: ByteArray)

/**
 * The connections' API keys, each in a file of its own in
 * `noBackupFilesDir/assistant/keys/`, which no backup, export, share or
 * sync takes. Each file names the Keystore key that sealed it, and its
 * header (the format, that key's alias, and the connection's id, maker and
 * address) is the associated data: a file moved to another connection, or
 * one whose address changed, doesn't open. Beside each, its shown form
 * (`sk-…a1b2`), so showing it opens nothing.
 *
 * One lock, for every instance, covers every step that touches the files
 * or the Keystore's keys: sealing and writing a key, opening one, deciding
 * that a Keystore key is no longer needed and deleting it, and renewing.
 * A Keystore key is deleted only once no file names it. A key comes out
 * only for the turn or check that needs it ([use]), which nothing else
 * keeps.
 */
class AssistantKeys(
    private val folder: File,
    private val cipher: KeyCipher,

    /** Renames a staged key over a connection's own, at once: the tests' can fail. */
    private val move: (File, File) -> Unit = { from, to -> Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) },

    private val write: (File, ByteArray) -> Unit = { file, bytes -> writeAtomically(file, bytes) },
) {
    /**
     * Encrypts `key` for `connection`, in place of any it had, under the
     * newest Keystore key, or a new one when that one is outdated or
     * broken (a key typed in again after the Keystore lost its own is then
     * kept). Fails with [AssistantError.CantKeepKey] or
     * [AssistantError.PhoneLocked].
     */
    suspend fun save(connection: Connection, key: Secret) {
        val file = fileOf(connection, KEY_FILE) ?: throw AssistantFailure(AssistantError.CantKeepKey)

        lock.withLock {
            seal(connection, key, file)

            // The old key's ending goes first: shown beside the new key, it would name a key that isn't there.
            fileOf(connection, SHOWN_FILE)?.delete()
            keepShown(connection, key)
        }
    }

    /**
     * Seals `key` for `connection` as it will be, at its next address and
     * workspace, beside the key it has now, which stays as it was: [promote]
     * puts it in the old one's place once the settings keep them, [discard]
     * drops it when they couldn't. Fails as [save], changing nothing.
     */
    suspend fun stage(connection: Connection, key: Secret) {
        val file = fileOf(connection, STAGED_FILE) ?: throw AssistantFailure(AssistantError.CantKeepKey)
        val workspace = fileOf(connection, STAGED_WORKSPACE_FILE) ?: throw AssistantFailure(AssistantError.CantKeepKey)

        lock.withLock {
            // The workspace first: a staged key without one is never promoted.
            try {
                folder.mkdirs()
                write(workspace, connection.workspace.toByteArray(Charsets.UTF_8))
            } catch (failed: Exception) {
                workspace.delete()
                throw AssistantFailure(AssistantError.CantKeepKey)
            }

            try {
                seal(connection, key, file)
            } catch (failure: AssistantFailure) {
                workspace.delete()
                throw failure
            }
        }
    }

    /** Puts the key [stage] sealed for `connection` in place of the one it had, with `key`'s ending shown; false when it couldn't, and then neither is left. */
    suspend fun promote(connection: Connection, key: Secret): Boolean = lock.withLock {
        val promoted = promoteLocked(connection)
        fileOf(connection, STAGED_WORKSPACE_FILE)?.delete()

        if (promoted) {
            keepShown(connection, key)
        }

        // The Keystore key only the old file named goes with it.
        deleteUnnamed()
        promoted
    }

    /** Drops the key [stage] sealed for `connection`, whose address the settings didn't keep: the one it had stays. */
    suspend fun discard(connection: Connection) {
        lock.withLock {
            fileOf(connection, STAGED_FILE)?.delete()
            fileOf(connection, STAGED_WORKSPACE_FILE)?.delete()
            deleteUnnamed()
        }
    }

    /**
     * Finishes a change of address or workspace that a process death cut
     * short, by `connection` as the settings keep it now: a key staged for
     * its address and workspace takes the old one's place, one staged for
     * another goes, and a key sealed for an address or maker it no longer
     * has goes too, as changing them forgets it.
     */
    suspend fun settle(connection: Connection) {
        lock.withLock {
            val staged = fileOf(connection, STAGED_FILE)?.takeIf { it.isFile }
            val kept = fileOf(connection, KEY_FILE)?.takeIf { it.isFile }
            val stagedWorkspace = fileOf(connection, STAGED_WORKSPACE_FILE)
            val forWorkspace = stagedWorkspace?.let { runCatching { it.readText() }.getOrNull() } == connection.workspace

            if (staged != null && forWorkspace && read(staged)?.takeIf { belongs(it, connection) } != null) {
                promoteLocked(connection)
            } else if (staged != null) {
                staged.delete()
            }

            stagedWorkspace?.delete()

            // A file this version can't read is left as it is: a newer version's, say.
            if (staged == null && kept != null && read(kept)?.let { !belongs(it, connection) } == true) {
                kept.delete()
                fileOf(connection, SHOWN_FILE)?.delete()
            }

            deleteUnnamed()
        }
    }

    /** Whether `connection` has a key file: a restored phone's connections don't. */
    fun has(connection: Connection): Boolean = fileOf(connection, KEY_FILE)?.isFile == true

    /** The key as it may be shown (`sk-…a1b2`), read from beside its file without opening it; null without a key. */
    fun shown(connection: Connection): String? =
        if (has(connection)) fileOf(connection, SHOWN_FILE)?.let { runCatching { it.readText() }.getOrNull() } ?: "…" else null

    /**
     * Runs `block` with `connection`'s key, held to the connection's address
     * ([Secret.forAddress]), which nothing keeps once it ends: a turn's
     * flow must be collected inside `block`. Fails, before `block` runs,
     * with [AssistantError.KeyMissing] when there's no key file,
     * [AssistantError.PhoneLocked] while the phone is locked, and
     * [AssistantError.KeyGone] when it can't be opened and won't be.
     * Nothing is deleted on a failure, and nothing falls back to anything
     * less safe.
     */
    suspend fun <T> use(connection: Connection, block: suspend (Secret) -> T): T = block(lock.withLock { open(connection) }.forAddress(connection.baseUrl))

    /**
     * After an upgrade to Android 15, seals every key sealed by a Keystore
     * key without `setUnlockedDeviceRequired` again, under a new one with
     * it, file by file: each is opened with the old key, sealed with the
     * new, opened again to check, and written whole. A file that fails
     * stays as it was, and the failure is logged (never the key). The old
     * key is deleted only once no file names it; after a process death the
     * next call carries on. Nothing is renewed while the phone is locked,
     * when the new key couldn't be used.
     */
    suspend fun renewIfOutdated() {
        lock.withLock {
            val outdated = keyFiles().mapNotNull { file -> read(file)?.takeIf { cipher.outdated(it.alias) }?.let { file to it } }

            if (cipher.locked()) {
                return
            }

            // Nothing to renew: but a renewal that died in its clean-up may have left the old Keystore key, which no file names.
            if (outdated.isEmpty()) {
                deleteUnnamed()
                return
            }

            val target = try {
                current()
            } catch (failed: Exception) {
                Logs.error(TAG, "Couldn't make a key to renew the assistant's keys under: ${failed.javaClass.simpleName}")
                return
            }

            outdated.forEach { (file, old) -> renew(file, old, target) }
            deleteUnnamed()
        }
    }

    /** Deletes `connection`'s key, and every Keystore key no file names any more (the last one's, with the last connection); false when its file couldn't be deleted. */
    suspend fun forget(connection: Connection): Boolean = lock.withLock {
        fileOf(connection, SHOWN_FILE)?.delete()
        fileOf(connection, STAGED_FILE)?.delete()
        fileOf(connection, STAGED_WORKSPACE_FILE)?.delete()
        val file = fileOf(connection, KEY_FILE)
        val deleted = file == null || !file.exists() || file.delete()
        deleteUnnamed()
        deleted
    }

    /** Deletes every key, and every Keystore key. */
    suspend fun forgetAll() {
        lock.withLock {
            folder.listFiles()?.forEach { it.delete() }
            runCatching { cipher.aliases() }.getOrDefault(emptySet()).forEach { runCatching { cipher.forget(it) } }
        }
    }

    /** Seals `key` for `connection` into `file`, written whole; fails with [AssistantError.CantKeepKey] or [AssistantError.PhoneLocked]. */
    private suspend fun seal(connection: Connection, key: Secret, file: File) {
        val plain = key.reveal().toByteArray(Charsets.UTF_8)

        try {
            val (alias, sealed) = sealUnderCurrent(connection, plain)
            folder.mkdirs()
            write(file, bytesOf(header(alias, connection.id, connection.makerId, connection.baseUrl), sealed))
        } catch (locked: PhoneLockedException) {
            throw AssistantFailure(AssistantError.PhoneLocked)
        } catch (failed: Exception) {
            throw AssistantFailure(AssistantError.CantKeepKey)
        } finally {
            plain.fill(0)
            // A Keystore key this made for a key it couldn't keep goes, as does one the key's old file named.
            deleteUnnamed()
        }
    }

    /** Writes `key`'s ending beside its file; a write that fails leaves none, so the generic "…" shows rather than another key's. */
    private fun keepShown(connection: Connection, key: Secret) {
        val shown = fileOf(connection, SHOWN_FILE) ?: return

        if (runCatching { write(shown, key.shown().toByteArray()) }.isFailure) {
            shown.delete()
        }
    }

    /** Renames the staged key over `connection`'s own; when that fails, neither stays, as the old one belongs to an address it no longer has. */
    private fun promoteLocked(connection: Connection): Boolean {
        val staged = fileOf(connection, STAGED_FILE) ?: return false
        val kept = fileOf(connection, KEY_FILE) ?: return false
        fileOf(connection, SHOWN_FILE)?.delete()

        val moved = runCatching { move(staged, kept) }.isSuccess

        if (!moved) {
            staged.delete()
            kept.delete()
        }

        return moved
    }

    /** Whether `file` was sealed for `connection` as it is: its id, maker and address. */
    private fun belongs(file: KeyFile, connection: Connection): Boolean = file.header == header(file.alias, connection.id, connection.makerId, connection.baseUrl)

    /** `connection`'s key; once more after a short wait when it reads as gone, since a failure in the moment of unlocking can. */
    private suspend fun open(connection: Connection): Secret = try {
        openOnce(connection)
    } catch (failure: AssistantFailure) {
        if (failure.error != AssistantError.KeyGone || !has(connection)) {
            throw failure
        }

        delay(RETRY_MILLIS)
        openOnce(connection)
    }

    private suspend fun openOnce(connection: Connection): Secret {
        val file = fileOf(connection, KEY_FILE)?.takeIf { it.isFile } ?: throw AssistantFailure(AssistantError.KeyMissing)
        val sealed = read(file) ?: throw AssistantFailure(AssistantError.KeyGone)

        // The file must be this connection's, at this address, before anything is decrypted.
        if (sealed.header != header(sealed.alias, connection.id, connection.makerId, connection.baseUrl)) {
            throw AssistantFailure(AssistantError.KeyGone)
        }

        val plain = try {
            cipher.open(sealed.alias, sealed.iv, sealed.ciphertext, sealed.header.toByteArray(Charsets.UTF_8))
        } catch (locked: PhoneLockedException) {
            throw AssistantFailure(AssistantError.PhoneLocked)
        } catch (failed: Exception) {
            throw AssistantFailure(AssistantError.KeyGone)
        }

        try {
            return Secret.of(String(plain, Charsets.UTF_8)) ?: throw AssistantFailure(AssistantError.KeyGone)
        } finally {
            plain.fill(0)
        }
    }

    /** Seals `plain` under the current Keystore key; when it's broken, under a new one, leaving the broken one to whatever files still name it. */
    private suspend fun sealUnderCurrent(connection: Connection, plain: ByteArray): Pair<String, Sealed> {
        val alias = current()

        return try {
            alias to cipher.seal(alias, plain, header(alias, connection.id, connection.makerId, connection.baseUrl).toByteArray(Charsets.UTF_8))
        } catch (gone: KeyGoneException) {
            if (cipher.locked()) {
                throw PhoneLockedException(gone)
            }

            val fresh = cipher.make(nextGeneration())
            fresh to cipher.seal(fresh, plain, header(fresh, connection.id, connection.makerId, connection.baseUrl).toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * The Keystore key new keys go under: the newest there is, unless it's
     * outdated and the phone is unlocked, or there's none: then a new one.
     * While the phone is locked an outdated one serves, since a new one
     * couldn't be used; with none at all, it's [PhoneLockedException].
     */
    private suspend fun current(): String {
        val newest = cipher.aliases().maxByOrNull { generationOf(it) ?: -1 }

        if (newest != null && (!cipher.outdated(newest) || cipher.locked())) {
            return newest
        }

        return cipher.make(nextGeneration())
    }

    private suspend fun nextGeneration(): Int =
        ((cipher.aliases().mapNotNull(::generationOf)) + keyFiles().mapNotNull { file -> read(file)?.alias?.let(::generationOf) }).maxOrNull()?.plus(1) ?: 1

    /** Seals `old`'s key again under `target`, checking it opens before writing it; a failure leaves the file as it was, and is logged. */
    private suspend fun renew(file: File, old: KeyFile, target: String) {
        var plain: ByteArray? = null

        try {
            plain = cipher.open(old.alias, old.iv, old.ciphertext, old.header.toByteArray(Charsets.UTF_8))
            val header = header(target, old.id, old.makerId, old.baseUrl)
            val sealed = cipher.seal(target, plain, header.toByteArray(Charsets.UTF_8))
            val again = cipher.open(target, sealed.iv, sealed.ciphertext, header.toByteArray(Charsets.UTF_8))

            try {
                check(again.contentEquals(plain)) { "Sealed again, it doesn't open as it was" }
            } finally {
                again.fill(0)
            }

            write(file, bytesOf(header, sealed))
        } catch (failed: Exception) {
            Logs.error(TAG, "Couldn't renew one of the assistant's keys; it stays as it was: ${failed.javaClass.simpleName}")
        } finally {
            plain?.fill(0)
        }
    }

    /** Deletes the Keystore keys no file names: only they can't open anything that's here. */
    private suspend fun deleteUnnamed() {
        val named = keyFiles().mapNotNull { read(it)?.alias }.toSet()

        // A file that can't be read names nothing: but its Keystore key might be one of these, so then none is deleted.
        if (keyFiles().any { read(it) == null }) {
            return
        }

        runCatching { cipher.aliases() }.getOrDefault(emptySet()).filter { it !in named }.forEach { alias ->
            try {
                cipher.forget(alias)
            } catch (failed: Exception) {
                Logs.error(TAG, "Couldn't delete a Keystore key no key needs: ${failed.javaClass.simpleName}")
            }
        }
    }

    /** The keys' files, those staged for a next address too: each names the Keystore key that sealed it. */
    private fun keyFiles(): List<File> = folder.listFiles { each -> (each.name.endsWith(KEY_FILE) || each.name.endsWith(STAGED_FILE)) && !each.name.startsWith(".") }.orEmpty().toList()

    private fun fileOf(connection: Connection, ending: String): File? = connection.id.takeIf { ID.matches(it) }?.let { File(folder, "$it$ending") }

    /** The file's parts, or null when it isn't a key file this version reads (a damaged one, or a newer format's, left as it is). */
    private fun read(file: File): KeyFile? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null

        if (bytes.size < 3 || bytes[0] != FORMAT) {
            return null
        }

        val length = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)

        if (bytes.size < 3 + length + IV_BYTES + TAG_BYTES) {
            return null
        }

        val header = String(bytes, 3, length, Charsets.UTF_8)
        val lines = header.split('\n')

        if (lines.size != 6 || lines[0] != HEADER_START || lines[1] != FORMAT.toString() || generationOf(lines[2]) == null) {
            return null
        }

        val start = 3 + length
        return KeyFile(header, lines[2], lines[3], lines[4], lines[5], bytes.copyOfRange(start, start + IV_BYTES), bytes.copyOfRange(start + IV_BYTES, bytes.size))
    }

    private fun bytesOf(header: String, sealed: Sealed): ByteArray {
        val headerBytes = header.toByteArray(Charsets.UTF_8)
        return byteArrayOf(FORMAT, (headerBytes.size shr 8).toByte(), headerBytes.size.toByte()) + headerBytes + sealed.iv + sealed.ciphertext
    }

    internal companion object {
        private const val TAG = "Assistant"
        private const val RETRY_MILLIS = 250L

        /** One for every instance: the files and the Keystore's keys are one, whoever asks. */
        private val lock = Mutex()

        /**
         * A key's header, and its associated data: the format, the alias of
         * the Keystore key that sealed it, and the connection's id, maker
         * and address, each on a line of its own (none can hold a line
         * break: ids are UUIDs, addresses are checked, makers are ids).
         */
        fun header(alias: String, id: String, makerId: String, baseUrl: String): String = "$HEADER_START\n$FORMAT\n$alias\n$id\n$makerId\n$baseUrl"
    }
}
