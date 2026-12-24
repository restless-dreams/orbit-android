package com.hyuchia.orbit.map

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import com.hyuchia.orbit.media.VideoMaker
import com.hyuchia.orbit.media.VoiceRecorder
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.page.PageException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * A voice memo just recorded, kept on its idea: the take is its only copy
 * until the idea has it, so whatever keeps the page from putting it there,
 * the same take stays, to listen to and keep again, and keeping it again
 * puts it on the idea once.
 */
@RunWith(AndroidJUnit4::class)
class VoiceMemoSavingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val words = FileWords(Locale.US)
    private val recorded = "A voice memo, recorded".toByteArray()
    private lateinit var maps: MapRepository
    private lateinit var id: String
    private lateinit var take: File
    private lateinit var recorder: VoiceRecorder
    private lateinit var player: TakePlayer

    /** The memos the page put on the idea, by where the map points at them. */
    private val attached = mutableListOf<String>()

    /** The map as the page last said, its idea's sound included. */
    private val ui = MutableStateFlow(MapUi())

    /** How the page answers the next change. */
    private var answer: suspend (String, String, JsonElement?) -> Boolean = { _, _, _ -> true }

    /** The map screen's, one for the test, as the screen keeps one while it's open. */
    private val adding by lazy {
        MediaAdding(
            scope = scope,
            ui = ui,
            maps = maps,
            id = id,
            bigVideos = BigVideos({ VideoMaker.NONE }, SmallerOffers()),
            maker = { VideoMaker.NONE },
            words = words,
            change = { nodeId, key, value -> answer(nodeId, key, value) },
            giveMotion = { _, _, _ -> true },
            pictures = PictureTurns(),
            addFiles = { _, _ -> true },
            say = {},
            untitled = { "Untitled" },
        )
    }

    private val starters = object : StarterMaps {
        override fun samples(): List<String> = emptyList()

        override fun welcome(): StarterMap? = null
    }

    @Before
    fun recordedATake() = runBlocking {
        maps = MapRepository(folder.newFolder("maps"), folder.newFolder("trash"), starters, words)
        maps.load()
        id = maps.add("# Trip\n- Idea\n")
        take = File(folder.newFolder("recordings"), "take-1.mp4").apply { writeBytes(recorded) }
        recorder = VoiceRecorder(context, take, { Long.MAX_VALUE }, scope).apply { restore(1_000, emptyList(), full = false) }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(take.path), ShadowMediaPlayer.MediaInfo(1_000, 0))
        player = TakePlayer(context, scope).also { it.load(take) }
        assertNotNull(recorder.take)
        assertTrue(player.loaded)
    }

    @After
    fun cleanUp() {
        player.release()
        recorder.release()
        ShadowMediaPlayer.resetStaticState()
        scope.cancel()
    }

    @Test
    fun `a memo whose idea went meanwhile stays to listen to, and keeping it again once the idea is back puts it on once`() = runBlocking {
        assertEquals(ShownText.Resource(R.string.audio_memo_idea_gone), keep { _, _, _ -> false })
        assertTakeStays()
        // Its copy in the map goes: no idea has it.
        assertTrue(memos().isEmpty())

        keptAgain()
    }

    @Test
    fun `a memo the page didn't put on its idea, whatever the reason, stays to listen to, and keeping it again puts it on once`() = runBlocking {
        for (kind in PageException.Kind.entries) {
            attached.clear()
            val before = memos()
            assertEquals(ShownText.Plain("The page couldn't: $kind"), keep { _, _, _ -> throw PageException("The page couldn't: $kind", kind) })
            assertTakeStays()

            // A page that refused it never put it on the idea, and its copy goes; one that didn't say may yet, and it stays.
            if (kind == PageException.Kind.Refused) {
                assertEquals(before, memos())
            } else {
                assertEquals(before.size + 1, memos().size)
            }

            keptAgain()
            take.writeBytes(recorded)
            recorder.restore(1_000, emptyList(), full = false)
            player.load(take)
        }
    }

    @Test
    fun `a memo whose keeping stops once it's copied in stays to listen to, its copy left for a page that may yet put it on`() = runBlocking {
        val asked = CompletableDeferred<Unit>()

        val keeping = scope.async(start = CoroutineStart.UNDISPATCHED) {
            answer = { _, _, _ ->
                asked.complete(Unit)
                CompletableDeferred<Boolean>().await()
            }

            player.keep(take) { file -> adding.saveRecording("idea", file) }
        }

        // Stopped as the page has the change, as the recorder's sheet goes with its screen.
        withTimeout(10_000) { asked.await() }
        keeping.cancelAndJoin()
        assertArrayEquals(recorded, take.readBytes())
        assertNotNull(recorder.take)
        assertArrayEquals(recorded, memos().single().readBytes())

        // The sheet made again has the take back, to listen to and keep.
        player.load(take)
        assertTrue(player.loaded)
        keptAgain()
    }

    @Test
    fun `a memo a page put on its idea after it stopped waiting is kept once, from its one copy, with one step to undo`() = runBlocking {
        var changes = 0

        // The page answers too late, and puts the memo on the idea all the same, as its map then says.
        val late = keep { nodeId, _, value ->
            changes += 1
            val src = value!!.jsonObject.getValue("src").jsonPrimitive.content
            ui.value = MapUi(map = MapState("Trip", listOf(MapNode(nodeId, "Idea", audio = Media(src)))))
            throw PageException("The page didn't answer", PageException.Kind.DidNotAnswer)
        }

        assertEquals(ShownText.Plain("The page didn't answer"), late)
        assertTakeStays()

        // Kept again: the idea has it already, so nothing more is copied or changed, and the take goes.
        assertNull(
            keep { _, _, _ ->
                changes += 1
                true
            },
        )

        assertEquals(1, changes)
        assertArrayEquals(recorded, memos().single().readBytes())
        assertFalse(take.exists())
        assertNull(recorder.take)
    }

    @Test
    fun `a memo kept again after a page that didn't answer goes on its idea from the same copy`() = runBlocking {
        assertEquals(ShownText.Plain("No answer"), keep { _, _, _ -> throw PageException("No answer", PageException.Kind.DidNotAnswer) })
        val copy = memos().single()

        keptAgain()
        assertEquals(listOf(copy), memos())
        assertEquals("media/${copy.name}", attached.single())
    }

    /** Keeps the take with the player, as the recorder's Save does, the page answering the change with `change`. */
    private suspend fun keep(change: suspend (String, String, JsonElement?) -> Boolean): ShownText? = player.keep(take) { file ->
        answer = change

        adding.saveRecording("idea", file).also { refusal ->
            // The phone's player can't open a take that isn't there any more, as it does once it's not kept.
            if (refusal != null && !file.isFile) {
                ShadowMediaPlayer.addException(DataSource.toDataSource(file.path), IOException("No take"))
            }
        }
    }

    /** The same take is still there, to listen to and to keep. */
    private fun assertTakeStays() {
        assertArrayEquals(recorded, take.readBytes())
        assertNotNull(recorder.take)
        assertTrue(player.loaded)
    }

    /** Kept again, the page taking it this time: the idea has the memo once, as it was recorded, and the take goes. */
    private suspend fun keptAgain() {
        assertNull(
            keep { _, key, value ->
                assertEquals("audio", key)
                attached += value!!.jsonObject.getValue("src").jsonPrimitive.content
                true
            },
        )

        assertArrayEquals(recorded, File(maps.folder(id), attached.single()).readBytes())
        assertFalse(take.exists())
        assertNull(recorder.take)
    }

    /** The memos copied into the map's folder. */
    private fun memos(): List<File> = File(maps.folder(id), "media").listFiles().orEmpty().filter { it.isFile && it.name.startsWith("memo-") }.sortedBy { it.name }
}
