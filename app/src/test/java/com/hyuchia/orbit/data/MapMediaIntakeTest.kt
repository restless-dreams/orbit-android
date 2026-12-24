package com.hyuchia.orbit.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Pictures, live photos' movies, videos and sounds another app hands a map
 * through its content provider, as the photo picker and file managers do:
 * each counted once against the map's room, kept within it whatever size
 * the app says it has, and nothing left behind when one can't come.
 */
@RunWith(AndroidJUnit4::class)
class MapMediaIntakeTest {
    /** Another app's files: each with its name, type and bytes, and the size it says they have (none when it says nothing). */
    class Gallery : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            val file = FILES[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(file.name, file.said)) }
        }

        override fun getType(uri: Uri): String? = FILES[uri.lastPathSegment]?.type

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = FILES[uri.lastPathSegment] ?: throw FileNotFoundException(uri.toString())

            if (file.gone) {
                throw FileNotFoundException("$uri went before it was read")
            }

            val copy = File.createTempFile("shared", ".bin").apply {
                deleteOnExit()
                writeBytes(file.bytes)
            }

            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    /** One of the other app's files: `said` is the size it says it has, true or not; `gone` ones can't be read. */
    class Shared(val name: String, val type: String, val bytes: ByteArray, val said: Long? = bytes.size.toLong(), val gone: Boolean = false)

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val locale = Locale.getDefault()
    private val english = FileWords(Locale.US)

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome() = StarterMap("# Welcome\n")
    }

    private lateinit var maps: MapRepository

    private fun address(key: String): Uri = Uri.parse("content://$AUTHORITY/files/$key")

    private fun live(name: String): ByteArray = File("src/test/resources/live/$name").readBytes()

    /** Where pictures and movies coming in are copied to be read whole, beside the maps. */
    private val incoming: File get() = File(folder.root, INCOMING_DIRECTORY)

    /** Makes `file` `size` bytes long without writing them, as a sparse file: a map's room is reached in a moment. */
    private fun sized(file: File, size: Long) {
        RandomAccessFile(file, "rw").use { it.setLength(size) }
    }

    /** A map with these files in its media folder, as many bytes as said, which its text points at. */
    private suspend fun mapWith(vararg files: Pair<String, Long>): String {
        val id = maps.add("# Trip\n" + files.joinToString("") { (name, _) -> "- ${name.substringBefore('.')} ![](media/$name)\n" })
        val media = File(maps.folder(id), MEDIA_DIRECTORY).apply { mkdirs() }
        files.forEach { (name, size) -> sized(File(media, name), size) }
        return id
    }

    private fun media(id: String): List<String> = File(maps.folder(id), MEDIA_DIRECTORY).list().orEmpty().sorted()

    @Before
    fun start() = runBlocking {
        Locale.setDefault(Locale.US)
        Robolectric.setupContentProvider(Gallery::class.java, AUTHORITY)
        FILES.clear()
        maps = MapRepository(folder.newFolder("maps"), folder.newFolder("trash"), starters, english)
        maps.load()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(locale)
    }

    @Test
    fun aPictureGivenItsMotionCountsOnceAgainstTheMapsRoom() = runBlocking {
        // A map holding a 970 MB video and a 10 MB picture, which an iPhone's movie of a few kilobytes makes a live photo of.
        val id = mapWith("video-1.mp4" to 970_000_000, "picture-1.jpg" to 10_000_000)
        FILES["movie"] = Shared("IMG_0911.MOV", "video/quicktime", live("iphone-live.mov"))

        // With it the map comes to 980 MB, within its 1 GB: the picture is counted with its motion, and not again among the map's media.
        val motion = maps.addMotion(id, "media/picture-1.jpg", address("movie"), context.contentResolver)

        assertTrue(motion.src, motion.src.startsWith("media/picture-1-motion."))
        assertTrue(File(maps.folder(id), motion.src).isFile)
    }

    @Test
    fun aMotionPastTheMapsRoomIsRefusedAndNothingOfItKept() = runBlocking {
        // 989.99 MB of video, a 10 MB picture and the movie come to more than the map's 1 GB.
        val id = mapWith("video-1.mp4" to 989_990_000, "picture-1.jpg" to 10_000_000)
        FILES["movie"] = Shared("IMG_0911.MOV", "video/quicktime", live("iphone-live.mov"))

        try {
            maps.addMotion(id, "media/picture-1.jpg", address("movie"), context.contentResolver)
            fail("The motion should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos and sounds come to 990\u00A0MB already."))
        }

        assertEquals(listOf("picture-1.jpg", "video-1.mp4"), media(id))
        assertEquals(emptyList<String>(), incoming.list().orEmpty().toList())
    }

    @Test
    fun aLivePhotosMotionLeftOutSaysWhetherItWasTooBigOrCouldntBeCopied() {
        val root = folder.newFolder("store")
        val store = MapStore(File(root, "maps"), File(root, "trash"), File(root, "history"), File(root, "deletions.json"), english, System::currentTimeMillis, installed = 0, clockTrusted = { true })
        File(store.directory, "trip").mkdirs()
        File(store.directory, "trip/$MAP_FILE").writeText("# Trip\n")
        val intake = MapMediaIntake(store) { Long.MAX_VALUE }
        val still = { ImageDecoder.createSource(ByteBuffer.wrap(live("iphone-still.jpg"))) }

        // A motion the storage stops taking as it's written: the picture comes alone, and not for its size.
        val failing = MotionToKeep(10, null, "mp4") { throw IOException("The storage stopped taking it") }
        val unreadable = intake.addStill("trip", still(), failing)
        assertEquals(MotionLeftOut.Unreadable, unreadable.motionLeftOut)
        assertEquals(null, unreadable.motion)

        // One past what a picture and its motion may come to.
        val big = MotionToKeep(MEDIA_FILE_LIMIT, null, "mp4") { fail("A motion too big isn't copied") }
        assertEquals(MotionLeftOut.TooBig, intake.addStill("trip", still(), big).motionLeftOut)

        // One that fits comes with it, and nothing is said.
        val small = MotionToKeep(10, null, "mp4") { output -> output.write(ByteArray(10)) }
        val live = intake.addStill("trip", still(), small)
        assertEquals(null, live.motionLeftOut)
        assertTrue(File(store.directory, "trip/${live.motion!!.src}").isFile)

        // Nothing of the motion that failed was left: the three pictures, and the one motion that came.
        val media = File(store.directory, "trip/$MEDIA_DIRECTORY").list().orEmpty()
        assertEquals(media.toList().toString(), 4, media.size)
        assertEquals(1, media.count { it.contains("motion") })
    }

    @Test
    fun aLivePhotoWhoseMovieCantBeCopiedLeavesNoCopyOfItsStillBehind() = runBlocking {
        val id = maps.add("# Trip\n")
        FILES["still"] = Shared("IMG_0911.HEIC", "image/heic", live("iphone-live.heic"))
        FILES["movie"] = Shared("IMG_0911.MOV", "video/quicktime", live("iphone-live.mov"), gone = true)

        try {
            maps.addLivePhoto(id, address("still"), address("movie"), context.contentResolver)
            fail("A movie that can't be read can't be copied")
        } catch (unreadable: IOException) {
            // The still was copied in to be read, and goes with the movie's failed copy.
        }

        assertEquals(emptyList<String>(), incoming.list().orEmpty().toList())
        assertEquals(emptyList<String>(), media(id))
    }

    @Test
    fun aSoundBiggerThanItsAppSaysCantTakeTheMapPastItsRoom() = runBlocking {
        // A map one megabyte short of its room, and a sound its app says is a kilobyte that comes to two megabytes.
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 1_000_000)
        FILES["sound"] = Shared("Interview.mp3", "audio/mpeg", TestMedia.mp3() + ByteArray(2_000_000), said = 1_000)

        try {
            maps.addSound(id, address("sound"), context.contentResolver) {}
            fail("The sound should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos and sounds come to 999\u00A0MB already. With this sound"))
        }

        // Nothing of it stays: not the sound, nor a part of it.
        assertEquals(listOf("video-1.mp4"), media(id))
    }

    @Test
    fun aVideoMadeSmallerTakesItsPlaceOnlyOnceItsWhole() = runBlocking {
        val id = maps.add("# Trip\n")
        val made = TestMedia.movie(3_000_000)
        var madeInto: File? = null

        val added = maps.addMadeVideo(id, estimate = 3_000_000) { file ->
            // Made beside its place, hidden, as a write's partial file is.
            assertTrue(file.name, file.name.startsWith(".") && file.name.endsWith(".partial"))
            madeInto = file
            file.writeBytes(made)
        }

        assertTrue(added.src, added.src.startsWith("media/video-") && added.src.endsWith(".mp4"))
        assertTrue(File(maps.folder(id), added.src).readBytes().contentEquals(made))
        assertEquals(made.size.toLong(), added.bytes)
        assertFalse(madeInto!!.exists())
        assertEquals(listOf(added.src.removePrefix("media/")), media(id).filterNot { it.endsWith(".jpg") })
    }

    @Test
    fun aVideoMadeSmallerThatsStoppedOrFailsLeavesNothingBehind() = runBlocking {
        val id = maps.add("# Trip\n")

        // Stopped partway, as its Stop stops it.
        val stopped = runCatching { maps.addMadeVideo(id, estimate = 3_000_000) { file -> file.writeBytes(ByteArray(1_000)); throw CancellationException("Stopped") } }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertEquals(emptyList<String>(), media(id))

        // A phone that couldn't make it after all.
        val failed = runCatching { maps.addMadeVideo(id, estimate = 3_000_000) { file -> file.writeBytes(ByteArray(1_000)); throw IOException("The encoder stopped") } }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(emptyList<String>(), media(id))
    }

    @Test
    fun aVideoMadeSmallerPastTheMapsRoomIsRefusedBeforeItsMadeAndAsItComesOut() = runBlocking {
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 1_000_000)
        var made = false

        // About 2 MB, which the map hasn't room for: refused before anything's made.
        try {
            maps.addMadeVideo(id, estimate = 2_000_000) { made = true }
            fail("The video should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos and sounds come to 999\u00A0MB already. With this video"))
        }

        assertFalse(made)

        // Planned within the room, it came out past it: refused all the same, and nothing of it stays.
        try {
            maps.addMadeVideo(id, estimate = 500_000) { file -> sized(file, 2_000_000) }
            fail("The video should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos and sounds come to 999\u00A0MB already. With this video"))
        }

        assertEquals(listOf("video-1.mp4"), media(id))
    }

    @Test
    fun aVideoThatFillsTheMapsRoomExactlyComesWithoutThePosterThatWouldTakeItPast() = runBlocking {
        // Made at a moment of its own, so the video's name, and the frame the phone reads from it for its poster, are known.
        maps = MapRepository(folder.newFolder("timed-maps"), folder.newFolder("timed-trash"), starters, english, clock = { 1_000L })
        maps.load()
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 1_000)
        val video = File(maps.folder(id), "$MEDIA_DIRECTORY/video-${1_000L.toString(36)}.mp4")
        ShadowMediaMetadataRetriever.addScaledFrame(DataSource.toDataSource(video.path), 0, 1280, 1280, Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888))

        // The last kilobyte of the map's room, which the video alone fills: its poster has no room left.
        val added = maps.addMadeVideo(id, estimate = 1_000) { file -> file.writeBytes(ByteArray(1_000)) }

        assertEquals("$MEDIA_DIRECTORY/${video.name}", added.src)
        assertEquals(null, added.thumbnail)
        assertEquals(listOf("video-1.mp4", video.name), media(id))
        assertEquals(MAP_MEDIA_LIMIT, maps.mediaSizeNow(id))

        // With room for it too, a video brings its poster.
        val roomy = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 1_000_000)
        val second = File(maps.folder(roomy), "$MEDIA_DIRECTORY/video-${1_000L.toString(36)}.mp4")
        ShadowMediaMetadataRetriever.addScaledFrame(DataSource.toDataSource(second.path), 0, 1280, 1280, Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888))
        val withPoster = maps.addMadeVideo(roomy, estimate = 1_000) { file -> file.writeBytes(ByteArray(1_000)) }

        assertEquals("$MEDIA_DIRECTORY/${second.nameWithoutExtension}.jpg", withPoster.thumbnail)
        assertTrue(File(maps.folder(roomy), withPoster.thumbnail!!).length() > 0)
    }

    @Test
    fun aVideoBiggerThanItsAppSaysCantTakeTheMapPastItsRoom() = runBlocking {
        val id = mapWith("picture-1.jpg" to MAP_MEDIA_LIMIT - 1_000_000)
        FILES["video"] = Shared("Waves.mp4", "video/mp4", TestMedia.movie(2_000_000), said = 1_000)

        try {
            maps.addVideo(id, address("video"), context.contentResolver) {}
            fail("The video should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos and sounds come to 999\u00A0MB already. With this video"))
        }

        assertEquals(listOf("picture-1.jpg"), media(id))
    }

    @Test
    fun aSoundThatSaysNoSizeComesInWhileItFitsTheMapsRoom() = runBlocking {
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 1_000_000)
        val sound = TestMedia.mp3()
        FILES["sound"] = Shared("Interview.mp3", "audio/mpeg", sound, said = null)

        val added = maps.addSound(id, address("sound"), context.contentResolver) {}

        assertEquals("Interview", added.caption)
        assertEquals(sound.size.toLong(), File(maps.folder(id), added.src).length())
    }

    @Test
    fun filesCopiedInOneAfterAnotherBeforeTheMapPointsAtAnyNeverComeToMoreThanItsRoom() = runBlocking {
        // A map 3 MB short of its room, and two files of 2 MB chosen together for one idea: each is copied in before the
        // map's text points at either, as a batch is.
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 3_000_000)
        FILES["tickets"] = Shared("Tickets.pdf", "application/pdf", ByteArray(2_000_000))
        FILES["hotel"] = Shared("Hotel.pdf", "application/pdf", ByteArray(2_000_000))
        FILES["map"] = Shared("Map.pdf", "application/pdf", ByteArray(500_000))

        val tickets = maps.addFile(id, address("tickets"), context.contentResolver) {}

        // The first has the room the second would need: it's counted from the moment it's in.
        try {
            maps.addFile(id, address("hotel"), context.contentResolver) {}
            fail("The second file should have been refused")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos, sounds and files come to 999\u00A0MB already."))
        }

        assertEquals(listOf("file-tickets.pdf", "video-1.mp4"), media(id))

        // Once the map points at it, it's counted once, as the map's own: what's left fits what's left.
        val markdown = maps.read(id)
        assertEquals(WriteResult.Written, maps.write(id, "$markdown- Tickets\n${filesAttribute(listOf(tickets))}\n", base = markdown))
        assertEquals(MAP_MEDIA_LIMIT - 1_000_000, maps.mediaSize(id))
        maps.addFile(id, address("map"), context.contentResolver) {}
        assertEquals(MAP_MEDIA_LIMIT - 500_000, maps.mediaSizeNow(id))

        // Taken off the map again, as Undo does, it leaves its room.
        assertEquals(WriteResult.Written, maps.write(id, markdown, base = maps.read(id)))
        assertEquals(MAP_MEDIA_LIMIT - 2_500_000, maps.mediaSize(id))
        val hotel = maps.addFile(id, address("hotel"), context.contentResolver) {}
        assertTrue(File(maps.folder(id), hotel.src).isFile)
    }

    @Test
    fun aCopyUnderWayTakesItsRoomFromOneThatStartsMeanwhile() = runBlocking {
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 3_000_000)
        FILES["tickets"] = Shared("Tickets.pdf", "application/pdf", ByteArray(2_000_000))
        val started = CompletableDeferred<Unit>()
        val making = CompletableDeferred<Unit>()

        // A video of about 2 MB is made smaller on the phone, which takes a while.
        val video = async(Dispatchers.IO) {
            maps.addMadeVideo(id, estimate = 2_000_000) { file ->
                started.complete(Unit)
                making.await()
                file.writeBytes(TestMedia.movie(2_000_000))
            }
        }

        started.await()

        // Meanwhile a file for another idea: the video being made has the room it would need.
        try {
            maps.addFile(id, address("tickets"), context.contentResolver) {}
            fail("The file should have been refused while the video is made")
        } catch (refused: MediaRefusedException) {
            assertTrue(refused.message!!, refused.message!!.startsWith("This map's pictures, videos, sounds and files come to 999\u00A0MB already."))
        }

        making.complete(Unit)
        val made = video.await()
        assertTrue(File(maps.folder(id), made.src).isFile)
        assertFalse(media(id).any { it.startsWith("file-") })
    }

    @Test
    fun whatCameInThatTheMapNeverPointedAtLeavesItsRoomOnceNoScreenShowsTheMap() = runBlocking {
        val id = mapWith("video-1.mp4" to MAP_MEDIA_LIMIT - 3_000_000)
        FILES["tickets"] = Shared("Tickets.pdf", "application/pdf", ByteArray(2_000_000))
        maps.showing(id, shown = true)

        // Copied in for an idea the map's screen then never gave it to, as when its page went.
        maps.addFile(id, address("tickets"), context.contentResolver) {}
        assertEquals(MAP_MEDIA_LIMIT - 1_000_000, maps.mediaSizeNow(id))

        maps.showing(id, shown = false)
        assertEquals(MAP_MEDIA_LIMIT - 3_000_000, maps.mediaSizeNow(id))
    }

    private companion object {
        const val AUTHORITY = "com.example.gallery"

        /** The files the other app shares, by the last part of their address. */
        val FILES = mutableMapOf<String, Shared>()
    }
}
