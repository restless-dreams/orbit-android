package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.map.KeptStarts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class FollowingMapsTest {
    private val root: File = Files.createTempDirectory("orbit-following").toFile()

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun map(id: String, private: Boolean = false) = MapSummary(id, MapOutline(id, branches = 0, ideas = 0), 0, MapMetadata(isPrivate = private), "", "")

    private fun conversation(id: String, mapId: String, touched: Set<String>) = Conversation(
        id = id,
        mapId = mapId,
        created = 0,
        turns = listOf(Turn("turn", ChatMessage.User("Hi"), "", TurnPlace(mapId, null, null), 0, end = TurnEnd.Answered)),
        touched = touched + mapId,
    )

    @Test
    fun `conversations follow the maps, from the first time they're read`() = runTest {
        val store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler))
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000f1", "trip", setOf("secret")))
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000f2", "other", emptySet()))

        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val trash = MutableStateFlow<List<TrashedMap>>(emptyList())
        val folders = mutableSetOf("trip", "secret", "other")
        val madePrivate = mutableListOf<Set<String>>()
        val deleted = mutableListOf<Set<String>>()
        val following = followMaps(maps, trash, { it in folders }, store, { madePrivate += it }, { deleted += it })

        // Read for the first time: a conversation that touched a map private by then is deleted, as private maps start locked.
        maps.value = listOf(map("trip"), map("secret", private = true), map("other"))
        advanceUntilIdle()
        assertNull(store.read("trip", "2f9c4a5e-0000-4000-8000-0000000000f1"))
        assertEquals(1, store.summaries("other").size)
        assertTrue(madePrivate.isEmpty())

        maps.value = listOf(map("trip"), map("secret", private = true), map("other", private = true))
        advanceUntilIdle()
        assertEquals(listOf(setOf("other")), madePrivate)

        // To the trash, it isn't gone, though it leaves the maps a moment before it's in the trash; out of it and its folder, it is.
        folders -= "trip"
        maps.value = listOf(map("secret", private = true), map("other", private = true))
        testScheduler.runCurrent()
        trash.value = listOf(TrashedMap("trip", "Trip", 0, 0, folder = File(root, "trash/trip")))
        advanceUntilIdle()
        assertTrue(deleted.isEmpty())

        trash.value = emptyList()
        advanceUntilIdle()
        assertEquals(listOf(setOf("trip")), deleted)
        following.cancel()
    }

    @Test
    fun `a map gone while nothing followed the maps takes its conversations as they're first read`() = runTest {
        val store = ConversationStore(File(root, "assistant"), StandardTestDispatcher(testScheduler))
        // A map whose trash expired as Orbit started, before the first list: it's never among them.
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000f3", "expired", emptySet()))
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000f4", "trip", emptySet()))
        store.write(conversation("2f9c4a5e-0000-4000-8000-0000000000f5", "binned", emptySet()))
        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val trash = MutableStateFlow<List<TrashedMap>>(emptyList())
        val deleted = mutableListOf<Set<String>>()
        val following = followMaps(maps, trash, { it == "trip" }, store, {}, { deleted += it })

        // The maps come a moment before the trash, as Orbit reads them.
        maps.value = listOf(map("trip"))
        testScheduler.runCurrent()
        trash.value = listOf(TrashedMap("binned", "Binned", 0, 0, folder = File(root, "trash/binned")))
        advanceUntilIdle()

        assertEquals(setOf("expired"), deleted.flatten().toSet())
        following.cancel()
    }

    @Test
    fun `New map's questions kept for maps deleted for good go with them, never asked`() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val store = ConversationStore(File(root, "assistant"), io)
        val kept = KeptStarts(File(root, "assistant/starts"), io)
        kept.keep("gone", "A map deleted before it was ever opened")
        kept.keep("trip", "A trip to Oaxaca")
        val maps = MutableStateFlow<List<MapSummary>?>(null)
        val trash = MutableStateFlow<List<TrashedMap>>(emptyList())
        val folders = mutableSetOf("trip")

        val following = followMaps(maps, trash, { it in folders }, store, {}, { gone -> kept.forget(gone) }, keptFor = kept::mapIds)

        maps.value = listOf(map("trip"))
        advanceUntilIdle()
        assertEquals(setOf("trip"), kept.mapIds())

        // Its trash emptied, "trip" goes for good, and its question with it.
        folders -= "trip"
        maps.value = emptyList()
        testScheduler.runCurrent()
        trash.value = listOf(TrashedMap("trip", "Trip", 0, 0, folder = File(root, "trash/trip")))
        advanceUntilIdle()
        assertEquals("the trash keeps it", setOf("trip"), kept.mapIds())

        trash.value = emptyList()
        advanceUntilIdle()
        assertNull(kept.read("trip"))
        following.cancel()
    }
}
