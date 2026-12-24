package com.hyuchia.orbit.map

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.FolderApp
import com.hyuchia.orbit.data.KeptCopies
import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.StreamOpener
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** Export's Save: the export goes into the document the person chose, exactly, whatever closes meanwhile, and whatever its app does it says so. */
@RunWith(AndroidJUnit4::class)
class ExportSaveTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var kept: KeptCopies

    @Before
    fun start() {
        Robolectric.setupContentProvider(FolderApp::class.java, FolderApp.AUTHORITY)
        FolderApp.reset(disk.newFolder("app"))
        kept = KeptCopies(disk.newFolder("kept"), disk.newFolder("originals"), TestScope(UnconfinedTestDispatcher()), io = UnconfinedTestDispatcher())
    }

    private fun export(text: String) = File(disk.newFolder(), "Map.md").apply { writeText(text) }

    @Test
    fun `a shorter export saved over a longer file leaves exactly the export`() = runTest {
        val target = File(FolderApp.folder, "Map.md").apply { writeText("ORIGINAL-LONG-DATA") }

        // As the app on the device's own storage may since Android 10, "w" keeps what's past what's written.
        FolderApp.beforeOpening = { _, mode -> require(mode != "wt") { "Bad mode: $mode" } }

        assertNull(save(context.contentResolver, FolderApp.document("Map.md"), export("new"), kept, "trip", private = false))
        assertEquals("new", target.readText())
    }

    @Test
    fun `an unexpected error from the storage app says Save failed, and the file is as it was`() = runTest {
        val target = File(FolderApp.folder, "Map.md").apply { writeText("ORIGINAL") }

        FolderApp.beforeOpening = { _, mode ->
            if (mode != "r") {
                throw IllegalStateException("Fake provider stopped")
            }
        }

        assertEquals(R.string.export_could_not_save, save(context.contentResolver, FolderApp.document("Map.md"), export("map"), kept, "trip", private = false))
        assertEquals("ORIGINAL", target.readText())
    }

    @Test
    fun `a save whose app stops partway puts the file back and says so`() = runTest {
        val target = File(FolderApp.folder, "Map.md").apply { writeText("ORIGINAL-LONG-DATA") }
        val uri = FolderApp.document("Map.md")
        var opened = 0

        shadowOf(context.contentResolver).registerOutputStreamSupplier(uri) {
            if (opened++ > 0) {
                FileOutputStream(target)
            } else {
                object : OutputStream() {
                    private val output = FileOutputStream(target)

                    override fun write(byte: Int) = throw IllegalStateException("Fake provider stopped")

                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        output.write(bytes, offset, 3)
                        output.close()
                        throw IllegalStateException("Fake provider stopped")
                    }
                }
            }
        }

        assertEquals(R.string.export_could_not_save, save(context.contentResolver, uri, export("new map"), kept, "trip", private = false, opener = StreamOpener))
        assertEquals("ORIGINAL-LONG-DATA", target.readText())
    }

    @Test
    fun `a private map that locked while the save screen was open saves nothing, and the new file made for it goes`() = runTest {
        // The save screen made a new, empty document as the person chose a place, after private maps locked behind it.
        val made = File(FolderApp.folder, "Diary.md").apply { createNewFile() }
        var asked = 0

        val locked = {
            asked += 1
            true
        }

        assertEquals(R.string.export_locked_before_saving, save(context.contentResolver, FolderApp.document("Diary.md"), export("# Diary"), kept, "diary", private = true, hides = locked))
        assertEquals(1, asked)
        assertFalse(made.exists())
        assertEquals(emptyList<String>(), FolderApp.folder.list().orEmpty().toList())

        // A file chosen to save over stays as it was.
        val target = File(FolderApp.folder, "Map.md").apply { writeText("ORIGINAL") }
        assertEquals(R.string.export_locked_before_saving, save(context.contentResolver, FolderApp.document("Map.md"), export("# Diary"), kept, "diary", private = true, hides = locked))
        assertEquals("ORIGINAL", target.readText())

        // Unlocked, or not private, it's saved.
        assertNull(save(context.contentResolver, FolderApp.document("Map.md"), export("# Diary"), kept, "diary", private = true, hides = { false }))
        assertEquals("# Diary", target.readText())
    }

    @Test
    fun `a map deleted while the save screen was open is said locked only when it was private and the lock is on`() {
        val locked = PrivateView(locked = true)
        val unlocked = PrivateView(locked = false)
        val diary = MapSummary("diary", MapOutline("Diary", branches = 0, ideas = 0), 0, MapMetadata(isPrivate = true), "", "")
        val trip = diary.copy(id = "trip", metadata = MapMetadata())

        // As it is now, while it's there.
        assertTrue(hidesAsItSaves(diary, locked, "diary", private = true))
        assertFalse(hidesAsItSaves(diary, unlocked, "diary", private = true))
        assertFalse(hidesAsItSaves(trip, locked, "trip", private = false))

        // Deleted meanwhile, a public map saves, as the person chose: no private map locked.
        assertFalse(hidesAsItSaves(null, locked, "trip", private = false))

        // A private one saves nothing only while the lock is really on.
        assertTrue(hidesAsItSaves(null, locked, "diary", private = true))
        assertFalse(hidesAsItSaves(null, unlocked, "diary", private = true))
        assertFalse(hidesAsItSaves(null, PrivateView(locked = true, keptOpen = setOf("diary")), "diary", private = true))
    }

    @Test
    fun `closing Export doesn't stop a save, which ends over the map, or in a message of its own once the map is gone`() = runTest {
        val target = File(FolderApp.folder, "Map.md").apply { writeText("ORIGINAL-LONG-DATA") }
        val main = UnconfinedTestDispatcher(testScheduler)
        val said = mutableListOf<Int>()
        val saves = ExportSaves(backgroundScope, say = { said += it }, main = main)
        val overTheMap = mutableListOf<ExportSaves.Ended>()
        val inTheRow = mutableListOf<ExportSaves.Ended>()
        val stopMap = saves.listen("trip") { overTheMap += it }
        val closePanel = saves.listen("trip") { inTheRow += it }
        val opened = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()

        // A save that waits, once it's under way, while Export closes.
        val started = saves.start(ExportSaves.Saving("trip", Format.Markdown)) {
            opened.complete(Unit)
            goOn.await()
            save(context.contentResolver, FolderApp.document("Map.md"), export("new"), kept, "trip", private = false)
        }

        assertTrue(started)
        opened.await()

        // Another can't start meanwhile, here or on another map.
        assertFalse(saves.start(ExportSaves.Saving("trip", Format.Yaml)) { null })
        assertFalse(saves.start(ExportSaves.Saving("diary", Format.Zip)) { null })

        closePanel()
        goOn.complete(Unit)
        saves.saving.first { it == null }

        assertEquals("new", target.readText())
        assertEquals(emptyList<ExportSaves.Ended>(), inTheRow)
        assertEquals(listOf(ExportSaves.Ended(Format.Markdown, problem = null)), overTheMap)
        assertEquals(emptyList<Int>(), said)

        // The map closed too: the next one says how it ended in a message of its own, which names no map.
        stopMap()
        assertTrue(saves.start(ExportSaves.Saving("trip", Format.Markdown)) { R.string.export_could_not_save })
        saves.saving.first { it == null }
        assertEquals(listOf(R.string.export_could_not_save), said)
        assertTrue(saves.start(ExportSaves.Saving("trip", Format.Markdown)) { null })
        saves.saving.first { it == null }
        assertEquals(listOf(R.string.export_could_not_save, R.string.export_saved), said)
    }
}
