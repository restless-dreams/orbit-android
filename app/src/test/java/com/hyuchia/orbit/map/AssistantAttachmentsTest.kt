package com.hyuchia.orbit.map

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.assistant.AssistantFiles
import com.hyuchia.orbit.assistant.Attachment
import com.hyuchia.orbit.assistant.testConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The files added to what's about to be asked, as private maps lock while
 * one is still being read or made ready ([AssistantAttachments.clear]): a
 * picture still being drawn again, and the person's own files being made
 * ready again for a question given back unsent, never come back into the
 * draft that went with the lock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AssistantAttachmentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scopes = mutableListOf<CoroutineScope>()

    /** Begins to draw a picture again. */
    private val drawing = CompletableDeferred<Unit>()

    /** Lets the picture being drawn again be done. */
    private val drawn = CompletableDeferred<Unit>()

    /** Draws each picture again only once [drawn] is done, saying it began. */
    private val slowFiles = AssistantFiles { _, _ ->
        drawing.complete(Unit)
        drawn.await()
        Attachment("clean.jpg", "image/jpeg", "clean".toByteArray())
    }

    /** The files that couldn't be added, as the field would say. */
    private val notAdded = mutableListOf<String>()

    @After
    fun cleanUp() {
        scopes.forEach { it.cancel() }
    }

    private fun TestScope.attachments(): AssistantAttachments {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also(scopes::add)
        return AssistantAttachments(scope, slowFiles) { testConnection }
    }

    @Test
    fun `a picture drawn again after private maps locked isn't added, nor asked about`() = runTest {
        val attachments = attachments()
        val adding = scopes.single().launch { attachments.add("secret.png", "image/png", byteArrayOf(1)) { name, _ -> notAdded += name } }
        runCurrent()
        drawing.await()

        // Private maps lock while the picture is still being drawn again: the draft goes, and the picture with it.
        attachments.clear()
        drawn.complete(Unit)
        advanceUntilIdle()

        assertTrue(adding.isCompleted)
        assertTrue(attachments.added.isEmpty())
        assertTrue(attachments.askFirst.isEmpty())
        assertTrue(notAdded.isEmpty())
    }

    @Test
    fun `a file still being read and made ready as private maps lock is let go, and the field stops saying it's adding one`() = runTest {
        val file = File(context.cacheDir, "secret.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val attachments = attachments()

        attachments.add(listOf(Uri.fromFile(file)), context.contentResolver) { name, _ -> notAdded += name }
        assertEquals(1, attachments.adding)
        drawing.await()

        attachments.clear()
        drawn.complete(Unit)
        advanceUntilIdle()

        assertTrue(attachments.added.isEmpty())
        assertTrue(attachments.askFirst.isEmpty())
        assertTrue(notAdded.isEmpty())
        assertEquals(0, attachments.adding)
    }

    @Test
    fun `files made ready again for a question given back unsent don't come back once private maps locked meanwhile`() = runTest {
        val attachments = attachments()
        val again = scopes.single().async { attachments.again(listOf(Attachment("secret.png", "image/png", byteArrayOf(1)))) }
        runCurrent()
        drawing.await()

        attachments.clear()
        drawn.complete(Unit)
        advanceUntilIdle()

        assertNull(again.await())
        assertTrue(attachments.added.isEmpty())
    }

    /** Runs what's queued until every file being added is in, read off the test's thread as Android reads them. */
    private fun TestScope.whileAdding(attachments: AssistantAttachments) {
        val end = System.currentTimeMillis() + 10_000

        while (attachments.adding > 0) {
            check(System.currentTimeMillis() < end) { "Still adding" }
            Thread.sleep(5)
            advanceUntilIdle()
        }
    }

    @Test
    fun `files picked together are read and made ready one at a time, so only one is in memory twice at once`() = runTest {
        val first = File(context.cacheDir, "first.png").apply { writeBytes(byteArrayOf(1)) }
        val second = File(context.cacheDir, "second.png").apply { writeBytes(byteArrayOf(2)) }
        val preparing = AtomicInteger()
        val most = AtomicInteger()
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred())
        val began = listOf(CompletableDeferred<Unit>(), CompletableDeferred())
        val started = AtomicInteger()

        val files = AssistantFiles { name, bytes ->
            val index = started.getAndIncrement()
            most.accumulateAndGet(preparing.incrementAndGet(), ::maxOf)
            began[index].complete(Unit)
            gates[index].await()
            preparing.decrementAndGet()
            Attachment(name, "image/jpeg", bytes)
        }

        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also(scopes::add)
        val attachments = AssistantAttachments(scope, files) { testConnection }
        attachments.add(listOf(Uri.fromFile(first), Uri.fromFile(second)), context.contentResolver) { name, _ -> notAdded += name }
        began[0].await()

        // The second waits its turn while the first is made ready: both show as on their way.
        advanceUntilIdle()
        assertEquals(1, started.get())
        assertEquals(2, attachments.adding)

        gates[0].complete(Unit)
        began[1].await()
        gates[1].complete(Unit)
        advanceUntilIdle()

        assertEquals(1, most.get())
        assertEquals(listOf("first.png", "second.png"), attachments.added.map { it.name })
        assertEquals(0, attachments.adding)
    }

    @Test
    fun `a question's files have a total, for the person's own and for the AI's copies, and what's past it isn't read`() = runTest {
        drawn.complete(Unit)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also(scopes::add)
        val refused = mutableListOf<Pair<String, NotAdded>>()
        val attachments = AssistantAttachments(scope, slowFiles, filesMost = 10, forTheAiMost = 12) { testConnection }

        // The person's own files: 6 bytes, then 4 more fit; a picture past the 10 isn't read whole.
        attachments.add("one.png", "image/png", ByteArray(6)) { name, why -> refused += name to why }
        attachments.add("two.png", "image/png", ByteArray(4)) { name, why -> refused += name to why }
        val third = File(context.cacheDir, "three.png").apply { writeBytes(ByteArray(3)) }
        attachments.add(listOf(Uri.fromFile(third)), context.contentResolver) { name, why -> refused += name to why }
        whileAdding(attachments)
        assertEquals(listOf("one.png", "two.png"), attachments.added.map { it.name })
        assertEquals(listOf("three.png" to NotAdded.TooMuch), refused)

        // The copies for the AI: each picture's is 5 bytes ("clean"), so a third would take them past 12.
        attachments.remove(attachments.added.first())
        attachments.add("four.png", "image/png", ByteArray(1)) { name, why -> refused += name to why }
        attachments.add("five.png", "image/png", ByteArray(1)) { name, why -> refused += name to why }
        assertEquals(listOf("two.png", "four.png"), attachments.added.map { it.name })
        assertEquals("five.png" to NotAdded.TooMuch, refused.last())
    }

    @Test
    fun `a file called off while it's read stops being read at its next chunk`() = runTest {
        val chunks = AtomicInteger()
        val secondReading = CountDownLatch(1)
        val goOn = CountDownLatch(1)

        // A long file read a chunk at a time: the second waits until the test lets it go on.
        val stream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (chunks.incrementAndGet() == 2) {
                    secondReading.countDown()
                    goOn.await(10, TimeUnit.SECONDS)
                }

                return if (chunks.get() > 100) -1 else length
            }
        }

        val uri = Uri.parse("content://orbit.test/long.pdf")
        shadowOf(context.contentResolver).registerInputStream(uri, stream)
        val attachments = attachments()
        attachments.add(listOf(uri), context.contentResolver) { name, _ -> notAdded += name }
        runCurrent()
        assertTrue(secondReading.await(10, TimeUnit.SECONDS))

        // Private maps lock as its second chunk is read: it stops there, and isn't added.
        attachments.clear()
        goOn.countDown()
        whileAdding(attachments)
        assertEquals(2, chunks.get())
        assertTrue(attachments.added.isEmpty())
        assertTrue(notAdded.isEmpty())
    }

    @Test
    fun `without a lock meanwhile, files made ready again come back as they were`() = runTest {
        val attachments = attachments()
        drawn.complete(Unit)

        val again = attachments.again(listOf(Attachment("plan.png", "image/png", byteArrayOf(1))))

        assertEquals(listOf("plan.png"), again?.map { it.name })
        assertTrue(notAdded.isEmpty())
    }
}
