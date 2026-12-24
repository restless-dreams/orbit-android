package com.hyuchia.orbit.nearby

import androidx.annotation.PluralsRes
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import kotlin.math.max
import kotlin.math.min

/** Wrong codes one device may type before it has to wait. */
private const val FREE_TRIES = 5
/**
 * Wrong codes every device together may type before new ones all wait: a
 * room of people mistyping never gets near it, while someone taking
 * addresses one after another to guess from each can't go on for long.
 * Devices already in are never kept out by it.
 */
private const val FREE_TRIES_TOGETHER = 100
/** The first wait, which doubles with each wrong code after it. */
private const val FIRST_WAIT_MILLISECONDS = 30_000L
/** The longest wait. */
private const val LONGEST_WAIT_MILLISECONDS = 60 * 60 * 1000L
/** The address the waits of every device together are kept under. */
private const val EVERYONE = "*"

private val random = SecureRandom()

/** A code to type in a browser: six digits, so 900,000 to guess from. */
fun newCode(): String = (100_000 + random.nextInt(900_000)).toString()

/** A PIN to say aloud in the room: four digits, never in an address or a QR code. */
fun newPin(): String = random.nextInt(10_000).toString().padStart(4, '0')

/** Whether a path's first part is shaped like a code, so a wrong one counts as a guess (unlike a browser asking for its icon). */
fun looksLikeCode(part: String?): Boolean = part != null && part.length in 1..12 && part.all { it in '0'..'9' }

/**
 * Keeps guessers away from codes: a device that types wrong codes gets a
 * few tries, then waits before it may try again, twice as long each time;
 * so do all new devices once `together` wrong codes came from them all,
 * when there's such a limit. A code is checked as an [Attempt], which
 * counts against those tries until it's settled: guesses sent all at once
 * get no more tries than guesses sent one after another. The phone can say
 * when someone was kept out.
 */
class CodeGuard(private val clock: () -> Long = System::currentTimeMillis, private val together: Int? = FREE_TRIES_TOGETHER) {
    private class Tries {
        var wrong = 0
        var checking = 0
        var lockedUntil = 0L
    }

    /** Tries by address, and every device's together under [EVERYONE]: read and changed holding this guard. */
    private val tries = HashMap<String, Tries>()

    private val lastLockout = MutableStateFlow(0L)

    /** When a device was last kept out, or 0 when none has been: for the phone to show. */
    val lockedOut: StateFlow<Long> = lastLockout.asStateFlow()

    /** How long `from` has to wait before typing a code again, in milliseconds; 0 when it may. */
    fun waitFor(from: String): Long = synchronized(this) { max(waitOf(from), waitOf(EVERYONE)) }

    private fun waitOf(key: String): Long = tries[key]?.let { max(0L, it.lockedUntil - clock()) } ?: 0

    /**
     * A code `from` typed, to be checked now: null when it has to wait
     * first, as [waitFor] says, or while as many of its codes, or everyone's,
     * are being checked as it has tries left. Past its free tries, one code
     * at a time is checked, as each wrong one makes it wait again.
     */
    fun attempt(from: String): Attempt? = synchronized(this) {
        val busy = busy(from, FREE_TRIES) || together?.let { busy(EVERYONE, it) } == true

        if (waitFor(from) > 0 || busy) {
            return null
        }

        tries.getOrPut(from, ::Tries).checking += 1

        if (together != null) {
            tries.getOrPut(EVERYONE, ::Tries).checking += 1
        }

        Attempt(from)
    }

    /** Whether the codes being checked for `key` take all the tries it has left, or the one it has past them. */
    private fun busy(key: String, free: Int): Boolean {
        val entry = tries[key] ?: return false
        return entry.checking > 0 && entry.wrong + entry.checking >= free
    }

    /** A code being checked: it says whether it was [right], [wrong] or no code at all ([drop]), once. */
    inner class Attempt internal constructor(private val from: String) {
        private var settled = false

        /** The right code: `from` starts over. */
        fun right() = settle { startOver(from) }

        /**
         * A wrong code. Returns how long `from` has to wait now, as [waitFor],
         * read as this code is counted: codes settled right after it, as when
         * many come at once, don't make it wait for a limit they reached.
         */
        fun wrong(): Long = synchronized(this@CodeGuard) {
            settle {
                count(from, FREE_TRIES)
                together?.let { count(EVERYONE, it) }
            }

            waitFor(from)
        }

        /** What was typed turned out to be no guess, as a code of a room that ended: it counts for nothing. */
        fun drop() = settle {}

        private fun settle(outcome: () -> Unit) = synchronized(this@CodeGuard) {
            if (settled) {
                return@synchronized
            }

            settled = true
            checked(from)

            if (together != null) {
                checked(EVERYONE)
            }

            outcome()
        }
    }

    private fun checked(key: String) {
        val entry = tries[key] ?: return
        entry.checking -= 1

        if (entry.checking == 0 && entry.wrong == 0) {
            tries.remove(key)
        }
    }

    private fun startOver(key: String) {
        val entry = tries[key] ?: return

        if (entry.checking == 0) {
            tries.remove(key)
        } else {
            entry.wrong = 0
            entry.lockedUntil = 0L
        }
    }

    /** A wrong code from `from`, known at once, rather than checked as an [Attempt]. Returns how long it has to wait now, as [waitFor]. */
    internal fun wrong(from: String): Long = attempt(from)?.wrong() ?: synchronized(this) {
        // Waiting already, it's counted all the same: it waits longer.
        count(from, FREE_TRIES)
        together?.let { count(EVERYONE, it) }
        waitFor(from)
    }

    private fun count(key: String, free: Int) {
        val entry = tries.getOrPut(key, ::Tries)
        entry.wrong += 1

        if (entry.wrong >= free) {
            val doublings = min(entry.wrong - free, 12)
            entry.lockedUntil = clock() + min(LONGEST_WAIT_MILLISECONDS, FIRST_WAIT_MILLISECONDS shl doublings)
            lastLockout.value = clock()
        }
    }

    /** The right code from `from`, known at once, rather than checked as an [Attempt]: it starts over. */
    internal fun right(from: String) = synchronized(this) { startOver(from) }

    /** Everyone starts over, as with a new code. */
    fun reset() {
        synchronized(this) {
            tries.values.forEach {
                it.wrong = 0
                it.lockedUntil = 0L
            }

            tries.values.removeAll { it.checking == 0 }
        }

        lastLockout.value = 0L
    }

    /**
     * What a device turned away reads, in its browser: `message` says what
     * it typed wrong, and what to try again with, and for how long it waits.
     * Turned away only while as many of its tries are being checked, it has
     * nothing to wait out, and is told to try again.
     */
    fun waitingMessage(from: String, words: Words, @PluralsRes message: Int = R.plurals.nearby_too_many_wrong_codes): String {
        val waiting = waitFor(from)

        if (waiting == 0L) {
            return words.string(R.string.nearby_tries_being_checked)
        }

        val minutes = ((waiting + 59_999) / 60_000).toInt().coerceAtLeast(1)
        return words.plural(message, minutes, minutes)
    }
}
