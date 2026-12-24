package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.privacy.PrivateLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The assistant's conversations about private maps as the phone gains a
 * screen lock ([PrivateLock.screenLockIs]): without one, every private map
 * showed, so each locks as the phone gets one, and its conversations go,
 * their turns stopped, as they do when private maps lock. A map made
 * private once the phone has one stays open, its conversation too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenLockConversationsTest {
    private val root: File = Files.createTempDirectory("orbit-screen-lock-conversations").toFile()
    private val scopes = mutableListOf<CoroutineScope>()
    private val maker = ScriptedMaker()
    private val private = mutableSetOf("secret")

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
        root.deleteRecursively()
    }

    private fun TestScope.session(lock: PrivateLock): AssistantSession {
        val dispatcher = StandardTestDispatcher(testScheduler)

        val seen = object : PrivateMapsSeen {
            override fun isPrivate(mapId: String): Boolean = mapId in private

            override fun hidden(mapId: String): Boolean = mapId in private && lock.view.value.hides(mapId)

            override val newlyLocked: Flow<Unit> = lock.newlyLocked
        }

        return AssistantSession(
            scope = CoroutineScope(SupervisorJob() + dispatcher).also(scopes::add),
            makers = FakeMakers(client = maker),
            tools = ToolSet { _, _ -> emptyList() },
            instructions = ToolInstructions { _, _ -> "" },
            keepVersion = { error("No turn changes a map") },
            allowances = { everything.copy(privateMaps = true) },
            store = ConversationStore(File(root, "assistant"), dispatcher),
            privateMaps = seen,
        )
    }

    @Test
    fun `gaining a screen lock stops a private map's turn and lets its conversation go, as private maps lock`() = runTest {
        val lock = PrivateLock(clock = { 0L }, screenLock = false)
        val session = session(lock)
        val answering = CompletableDeferred<Unit>()
        maker.hangs("Reading your secret plans", answering)
        advanceUntilIdle()

        val id = session.begin("secret")
        assertTrue(session.send(id, "Read the secret plans", where = Where(TurnPlace("secret", null, null), "Secret plans")))
        answering.await()
        assertTrue(session.state.value.conversations.getValue(id).private)
        assertTrue(id in session.state.value.running)

        // The phone gets a screen lock while Orbit is away: the private map locks, and its conversation goes with what showed of it.
        lock.screenLockIs(true)
        advanceUntilIdle()

        assertTrue(lock.view.value.hides("secret"))
        assertNull(session.state.value.conversations[id])
        assertFalse(id in session.state.value.running)
        assertTrue(session.state.value.list("secret").isEmpty())
    }

    @Test
    fun `a map made private once the phone has a screen lock stays open, and so does its conversation`() = runTest {
        val lock = PrivateLock(clock = { 0L }, screenLock = false)
        val session = session(lock)
        maker.answers("Booked for Friday.")
        advanceUntilIdle()
        val id = session.begin("trip")
        assertTrue(session.send(id, "When do I fly?", where = Where(TurnPlace("trip", null, null), "Trip")))
        advanceUntilIdle()

        // Back from setting the screen lock Orbit asked for, the map that waited for one becomes private, and stays open.
        lock.screenLockIs(true)
        advanceUntilIdle()
        lock.keepOpen("trip")
        private += "trip"
        session.madePrivate(setOf("trip"))
        advanceUntilIdle()

        assertFalse(lock.view.value.hides("trip"))
        assertNotNull(session.state.value.conversations[id])
        assertTrue(session.state.value.conversations.getValue(id).private)
        assertEquals(TurnEnd.Answered, session.state.value.conversations.getValue(id).turns.single().end)

        // It locks with the others the next time they lock.
        lock.lock()
        advanceUntilIdle()
        assertNull(session.state.value.conversations[id])
    }
}
