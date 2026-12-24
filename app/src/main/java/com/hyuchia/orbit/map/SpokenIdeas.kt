package com.hyuchia.orbit.map

import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.WriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A talk's ideas, as the map takes them in. What's said before each pause
 * joins the orbit in focus as one change, one change after another, and the
 * talk's changes go back with one undo. Once the talk is over and its last
 * ideas are saved, a message says how many joined, with Undo for them: it
 * comes only then, so it never takes back a change from before the talk, and
 * its Undo takes back the talk alone, while the talk is still the last
 * change. Only ideas whose save was written count: a change the page
 * couldn't make is said, and one made on the map as it was before a change
 * from elsewhere, or written as its file changed elsewhere or went, goes
 * into the history instead, which the map says itself.
 * Nothing said after the talk is over joins the map, however late a speech
 * service says it; and a map behind its lock says nothing of it.
 */
internal class SpokenIdeas(
    private val scope: CoroutineScope,

    /** Adds `ideas` to the orbit of the idea `parent` as one change, and says how many the page added once its save is posted: null when the page couldn't. */
    private val join: suspend (parent: String, ideas: List<String>) -> Int?,

    /** What undo would bring back now: the map before its last change, or null when there's nothing to undo. */
    private val lastChange: () -> String?,

    private val undo: () -> Unit,
    private val say: (MapEvent) -> Unit,

    /** Whether the map is behind its lock, where nothing is said about it and nothing is undone. */
    private val locked: () -> Boolean,
) {
    /** One talk, as the map takes it in. */
    private class Talking {
        /** Over: nothing more said joins the map. */
        var over = false

        /** How many of its changes the page is still making. */
        var adding = 0

        /** How many ideas joined the map. */
        var added = 0

        /** The page couldn't make one of its changes: what was said then joined nothing. */
        var failed = false

        /**
         * What undo brought back right after its first change was saved: the
         * map as it was before the talk, which its Undo brings back while it's
         * still the last change. Null until a change of the talk's is saved.
         */
        var before: String? = null

        /** Its first change is saved, which kept the map as it was before the talk, for its undo. */
        var saved = false

        /** Its message, with Undo, was said. */
        var offered = false
    }

    /** A change of a talk's the page is making. */
    private class Change(val talk: Talking) {
        /** The screen took its save: its ideas are on the map as it is on screen, once the save is written. */
        var taken = false

        /** How its save was written: only then are its ideas the map's, not when the file changed meanwhile, or went. */
        val write = WriteWait()
    }

    /** The talk going on, or the last one. */
    private var talk: Talking? = null

    /** The change the page is making now, until it answers: the save that comes meanwhile is that change's. */
    private var adding: Change? = null

    /** A talk's changes are made one at a time, so each save is known for the change it is. */
    private val turns = Mutex()

    /** A talk begins: what's said from now on joins the map, until it's over. */
    fun start() {
        talk = Talking()
    }

    /** Whether a talk began on this map's screen since it opened, whether or not it's over. */
    val begun: Boolean get() = talk != null

    /**
     * Ideas just said, to join the orbit of `parent`: false when there's no
     * talk going on to take them. `joined` hears how many of them joined the
     * map, once their change is made: none when it couldn't be, or went into
     * the history instead.
     */
    fun add(parent: String, ideas: List<String>, joined: (Int) -> Unit = {}): Boolean {
        val talk = talk?.takeUnless { it.over } ?: return false

        if (ideas.isEmpty()) {
            return false
        }

        talk.adding += 1

        scope.launch {
            val change = Change(talk)

            val added = turns.withLock {
                adding = change

                try {
                    join(parent, ideas)
                } finally {
                    adding = null
                }
            }

            // Counted only once their save is written: one made on the map as it was before a change from elsewhere, or
            // written as the file changed there or went, went into the history, and one the page couldn't make joined nothing.
            val written = added != null && change.taken && change.write.result.await() == WriteResult.Written
            val count = if (written) added else 0

            if (added == null) {
                talk.failed = true
            }

            talk.adding -= 1
            talk.added += count
            joined(count)
            offer(talk)
        }

        return true
    }

    /**
     * A save of this `kind` the map took, as it is now: `keep` keeps the map
     * as it was, for undo, as every save does but a talk's after its first,
     * which go back with it. Gives the talk's change's wait for its write,
     * when it's a talk's save, for the screen to say how it was written.
     */
    fun taken(kind: String, keep: () -> Unit): WriteWait? {
        val change = adding?.takeIf { kind == "add" }

        if (change == null) {
            keep()
            return null
        }

        adding = null
        change.taken = true
        val talk = change.talk

        if (!talk.saved) {
            talk.saved = true
            keep()
            talk.before = lastChange()
        }

        return change.write
    }

    /** The talk is over: nothing said after this joins the map, and once its ideas are saved, a message offers to take them back. */
    fun over() {
        val talk = talk ?: return
        talk.over = true
        offer(talk)
    }

    /**
     * Says how many ideas the talk brought, with Undo, once it's over and the
     * last of them is saved, or that what was said couldn't be added: then or
     * never, so a talk that ended behind the lock, or brought nothing, isn't
     * offered later, long after it's over.
     */
    private fun offer(talk: Talking) {
        if (!talk.over || talk.adding > 0 || talk.offered) {
            return
        }

        talk.offered = true

        if (locked()) {
            return
        }

        if (talk.added == 0) {
            if (talk.failed) {
                say(MapEvent.Snackbar(ShownText.Resource(R.string.map_spoken_ideas_not_added)))
            }

            return
        }

        // The map as it was before the talk: its Undo brings that back while nothing has changed since, so it's offered only
        // while that's still the last change.
        val before = talk.before?.takeIf { lastChange() === it }
        val message = if (talk.failed) R.plurals.map_added_ideas_rest_not else R.plurals.map_added_ideas

        say(
            MapEvent.Snackbar(
                ShownText.Plural(message, talk.added),
                undo = before != null,
                onUndo = {
                    if (before != null && lastChange() === before) {
                        undo()
                    }
                },
            ),
        )
    }
}
