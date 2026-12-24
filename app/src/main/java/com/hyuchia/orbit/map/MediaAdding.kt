package com.hyuchia.orbit.map

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.StringRes
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.Words
import com.hyuchia.orbit.data.AddedPicture
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.MediaRefusedException
import com.hyuchia.orbit.data.MotionLeftOut
import com.hyuchia.orbit.data.nameAndSize
import com.hyuchia.orbit.media.VideoMaker
import com.hyuchia.orbit.page.MapFile
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.ui.MediaWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/** What's said of a picture whose live photo's motion was left out, saying why; null for one that wasn't. */
internal fun motionLeftOutNote(picture: AddedPicture): ShownText? = when (picture.motionLeftOut) {
    MotionLeftOut.TooBig -> ShownText.Resource(R.string.map_live_photo_motion_left_out)
    MotionLeftOut.Unreadable -> ShownText.Resource(R.string.map_live_photo_motion_unreadable)
    null -> null
}

/**
 * Pictures, live photos' movies, videos, sounds and voice memos from the
 * phone, joining map `id`'s ideas: each is copied into the map's folder and
 * put on its idea. A big video is offered smaller first (`bigVideos`), and
 * made so by `maker`. A video's or a sound's copy says how far along it is,
 * and one that didn't join says why, in its idea's editor while that's open.
 * The copies and problems live in `ui`; sizes are said in `words`. Each
 * follows its idea as new text gives it a new id (`ideas`), and is said to
 * have joined only once the page says the idea took it: one whose idea was
 * deleted meanwhile says so instead, and its copy goes.
 */
class MediaAdding(
    private val scope: CoroutineScope,
    private val ui: MutableStateFlow<MapUi>,
    private val maps: MapRepository,
    private val id: String,
    private val bigVideos: BigVideos,
    private val maker: () -> VideoMaker,
    private val words: Words,

    /**
     * Sets an attribute of an idea, null removing it, and waits for the page
     * to say what came of it: true once the idea has it; false when the idea
     * isn't on the map now. It throws [PageException] when Orbit declined it,
     * or the page didn't say (see [MapViewModel.change]).
     */
    private val change: suspend (nodeId: String, key: String, value: JsonElement?) -> Boolean,

    /** Gives idea `nodeId`'s picture a live photo's motion (`change`), only while the picture is still `picture` (its `src`), as [change] does. */
    private val giveMotion: suspend (nodeId: String, picture: String, change: JsonObject) -> Boolean,

    /** Which copy is each idea's latest picture: one a newer picture took the place of meanwhile stays out. */
    private val pictures: PictureTurns,

    /**
     * Gives idea `nodeId` the picture `image` as [change] does, only while
     * its picture is still `picture` (its `src`; null for none): a copy that
     * lands late never goes over a newer one, from elsewhere say. False too
     * when it isn't.
     */
    private val changePicture: suspend (nodeId: String, picture: String?, image: JsonObject) -> Boolean = { nodeId, _, image -> change(nodeId, "image", image) },

    /** Adds files copied into the map to an idea's, as [change] does, and says so once they're there, with Undo. */
    private val addFiles: suspend (nodeId: String, files: List<MapFile>) -> Boolean,

    /** Says something on the screen. */
    private val say: (MapEvent) -> Unit,

    /** What an idea without text is called, in the app's language. */
    private val untitled: () -> String,

    /** The ideas the copies are for, each followed as new text gives it a new id. */
    private val ideas: FollowedIdeas = FollowedIdeas(),

    /**
     * What a copy asks right before it lands, made as the copy starts:
     * whether the map still takes it, as a private map that locked
     * meanwhile, however quickly it was unlocked again, doesn't. One that
     * doesn't stays out, and its copy goes, quietly.
     */
    private val stillTakes: () -> () -> Boolean = { { true } },
) {
    /** The video being copied in from the phone, and how many copies have started, so one replaced doesn't clear the next one's progress. */
    private var videoJob: Job? = null

    private var videoCopies = 0

    /** The sound being copied in from the phone, as for videos. */
    private var soundJob: Job? = null

    private var soundCopies = 0

    /** The files being copied in from the phone, the batch chosen last: files chosen while others copy follow them. */
    private var fileJob: Job? = null

    /** The batch of files whose copy shows, which Cancel stops: the ones chosen after it wait their turn, and show then. */
    private var filesShowing: Job? = null

    /** The ideas whose live photo's movie is being copied in, one for each movie: one chosen later for the same idea takes the place of the one before. */
    private val movies = mutableListOf<FollowedIdeas.Idea>()

    /**
     * Gives an idea a picture from the phone; `pasted` says so once it's
     * there, with Undo. One whose copy finishes after a newer picture went on
     * the idea, or the picture came off it, stays out, and so does its copy,
     * as does one the map no longer `takes` once it's copied, asked right
     * before it lands ([stillTakes], unless a paste asks more): a private map
     * that locked meanwhile, say.
     */
    fun addPicture(nodeId: String, uri: Uri, resolver: ContentResolver, pasted: Boolean = false, takes: () -> Boolean = stillTakes()) {
        ui.update { it.copy(mediaProblem = null) }
        val turn = pictures.take(nodeId)

        // The picture it goes over, and only that one: another put there meanwhile, from elsewhere say, keeps its place.
        val over = ui.value.nodes[nodeId]?.image?.src
        val idea = ideas.follow(nodeId)

        scope.launch {
            val added = adding({ MediaProblem(idea.id, video = false, it) }, "Couldn't read the picture", R.string.map_picture_unreadable) {
                maps.addPicture(id, uri, resolver)
            } ?: return@launch

            val files = listOfNotNull(added.src, added.motion?.src)

            // A map that no longer takes it says so, rather than anything of its idea, unless it was pasted: a paste into a map
            // that locked meanwhile goes quietly, as pasted ideas do. From here until the page has it, nothing waits: what the
            // map takes now is what it takes as it lands.
            if (!takes()) {
                maps.takeBack(id, files)

                if (!pasted) {
                    say(MapEvent.Snackbar(ShownText.Resource(R.string.map_picture_not_added_now)))
                }

                return@launch
            }

            // Its idea removed meanwhile, which also ended its turn: that's said, rather than taken for a newer picture.
            if (idea.gone) {
                maps.takeBack(id, files)
                say(MapEvent.Snackbar(ShownText.Resource(R.string.map_picture_idea_gone)))
                return@launch
            }

            if (!pictures.current(turn) || newerThan(idea, over)) {
                maps.takeBack(id, files)
                return@launch
            }

            if (!landed(files, ShownText.Resource(R.string.map_picture_idea_gone), newer = { newerThan(idea, over) }) { changePicture(idea.id, over, pictureAttribute(added)) }) {
                return@launch
            }

            ui.update { it.copy(iphoneStill = idea.id.takeIf { added.fromIphone }) }

            motionLeftOutNote(added)?.let { say(MapEvent.Snackbar(it)) }

            if (pasted) {
                say(MapEvent.Snackbar(ShownText.Resource(R.string.map_pasted_the_picture), undo = true))
            }
        }
    }

    /**
     * Makes an idea's picture a live photo with the movie an iPhone took with
     * it: the movie is kept beside the picture as its motion, the picture's
     * own fields as they were. Only that picture gets it: one that took its
     * place while the movie was copied in doesn't, and the copy goes. So does
     * the copy of a movie another chosen after it for the same idea took the
     * place of, however long it takes: the idea keeps the last one chosen.
     */
    fun addMotion(nodeId: String, movie: Uri, resolver: ContentResolver) {
        val image = ui.value.nodes[nodeId]?.image ?: return
        ui.update { it.copy(mediaProblem = null) }
        // Noted, not taken: a picture copy under way goes on, and if it lands, this movie isn't its.
        val turn = pictures.now(nodeId)
        val idea = ideas.follow(nodeId)
        val takes = stillTakes()

        synchronized(movies) {
            movies.removeAll { it.id == nodeId }
            movies += idea
        }

        scope.launch {
            try {
                val motion = adding({ MediaProblem(idea.id, video = true, it) }, "Couldn't read the live photo's movie", R.string.map_video_unreadable) {
                    maps.addMotion(id, image.src, movie, resolver)
                } ?: return@launch

                // The page gives it only to that picture too, whatever changed it meanwhile, and only while it's the last movie chosen.
                if (!pictures.current(turn) || ui.value.nodes[idea.id]?.image?.src != image.src || synchronized(movies) { idea !in movies }) {
                    maps.takeBack(id, listOf(motion.src))
                    return@launch
                }

                if (!takes()) {
                    maps.takeBack(id, listOf(motion.src))
                    say(MapEvent.Snackbar(ShownText.Resource(R.string.map_video_not_added_now)))
                    return@launch
                }

                ui.update { it.copy(iphoneStill = null) }

                // A picture that went meanwhile, or another in its place, takes no movie: nothing is said, as above.
                if (!landed(listOf(motion.src), gone = null) { giveMotion(idea.id, image.src, motionChange(motion)) }) {
                    return@launch
                }

                say(MapEvent.Snackbar(ShownText.Resource(R.string.map_made_a_live_photo), undo = true))
            } finally {
                synchronized(movies) { movies.remove(idea) }
            }
        }
    }

    /**
     * What `add` brought in, or null when it didn't: refused, the copy's own
     * reason is said (the map's room for media, say); failed, it's logged as
     * `failure` and `unreadable` is said. A copy stopped on the way says
     * nothing.
     */
    private suspend fun <Added> adding(problem: (ShownText) -> MediaProblem, failure: String, @StringRes unreadable: Int, add: suspend () -> Added): Added? = try {
        add()
    } catch (refused: MediaRefusedException) {
        mediaProblem(problem(ShownText.Plain(refused.message.orEmpty())))
        null
    } catch (stopped: CancellationException) {
        throw stopped
    } catch (failed: Exception) {
        Logs.warn("OrbitMap", failure, failed)
        mediaProblem(problem(ShownText.Resource(unreadable)))
        null
    }

    /** Whether idea `idea` is on the map with another picture than `over` (its `src`; null for none), put there since. */
    private fun newerThan(idea: FollowedIdeas.Idea, over: String?): Boolean = ui.value.nodes[idea.id]?.let { it.image?.src != over } == true

    /**
     * Puts what was copied in, `sources`, on its idea (`put`), and says
     * whether it's there: false when the page says the idea isn't on the map
     * now, as one deleted meanwhile, or can't be changed now, when `gone` is
     * said and the copy goes, or that the idea has a `newer` picture than the
     * copy's, which the page said before its answer, when the copy goes
     * quietly; or when the page didn't say, when its reason is said, the
     * copy is left for the tidying up, since a page that answers late may yet
     * have put it there, and `pageLost` hears it; so it is too when the copy
     * is stopped before the page answers. Left so, it takes none of the map's
     * room as coming in.
     */
    private suspend fun landed(
        sources: List<String>,
        gone: ShownText?,
        newer: () -> Boolean = { false },
        pageLost: () -> Unit = {},
        put: suspend () -> Boolean,
    ): Boolean {
        val taken = try {
            put()
        } catch (stopped: CancellationException) {
            // Stopped as the page has the change, which it may yet make: the copy stays for the tidying up, taking none of the
            // map's room as coming in.
            maps.letGo(id, sources)
            throw stopped
        } catch (unanswered: PageException) {
            Logs.warn("OrbitMap", "The page didn't take what was copied in", unanswered)

            if (unanswered.kind == PageException.Kind.Refused) {
                maps.takeBack(id, sources)
            } else {
                maps.letGo(id, sources)
                pageLost()
            }

            say(MapEvent.Snackbar(ShownText.Plain(unanswered.message.orEmpty())))
            return false
        }

        if (!taken) {
            maps.takeBack(id, sources)
            gone?.takeUnless { newer() }?.let { say(MapEvent.Snackbar(it)) }
        }

        return taken
    }

    /** Says what came of a big video joining its idea, made smaller or kept as it is: in its editor while that's open, as a message otherwise. */
    private fun videoNote(nodeId: String, message: ShownText) {
        if (ui.value.panel.let { it is Panel.Editor && it.id == nodeId }) {
            ui.update { it.copy(videoNote = VideoNote(nodeId, message)) }
        } else {
            say(MapEvent.Snackbar(message))
        }
    }

    /** Says why a picture or video didn't join its idea: in its editor while that's open, as a message otherwise. */
    private fun mediaProblem(problem: MediaProblem) {
        val editing = ui.value.panel.let { it is Panel.Editor && it.id == problem.nodeId }

        if (editing) {
            ui.update { it.copy(mediaProblem = problem) }
        } else {
            say(MapEvent.Snackbar(problem.message))
        }
    }

    /**
     * Copies a video from the phone into the map's folder, with a frame from
     * it as its poster, and puts it on the node, keeping the caption a video
     * there had. A big one is offered smaller first, and made so on the phone
     * when the person says; one this phone can't make smaller comes as it is,
     * which is said. The editor shows how far along the copy, or the making,
     * is, with a way to stop it.
     */
    fun addVideo(nodeId: String, uri: Uri, resolver: ContentResolver) {
        videoJob?.cancel()
        val copy = ++videoCopies
        val idea = ideas.follow(nodeId)
        val takes = stillTakes()
        ui.update { it.copy(videoCopy = VideoCopy(nodeId), mediaProblem = null, videoNote = null) }

        fun copying(progress: Float?, smaller: SmallerSizes? = null) {
            ui.update { state -> if (copy == videoCopies) state.copy(videoCopy = VideoCopy(idea.id, progress, smaller)) else state }
        }

        videoJob = scope.launch {
            try {
                adding({ MediaProblem(idea.id, video = true, it) }, "Couldn't copy the video", R.string.map_video_unreadable) {
                    // While the person is asked, the editor shows the video as it was: nothing is being copied yet.
                    val way = bigVideos.way(uri, maps.sizeOf(uri, resolver), maps.mediaSizeNow(id)) {
                        ui.update { state -> if (copy == videoCopies) state.copy(videoCopy = null) else state }
                    }

                    val added = when (way) {
                        VideoWay.Neither -> return@adding
                        is VideoWay.Smaller -> {
                            val sizes = SmallerSizes(way.size, way.plan.estimate)
                            copying(0f, sizes)
                            maps.addMadeVideo(id, way.plan.estimate) { made -> maker().make(uri, way.plan, made) { progress -> copying(progress, sizes) } }
                        }
                        else -> {
                            copying(null)
                            maps.addVideo(id, uri, resolver) { progress -> copying(progress) }
                        }
                    }

                    val caption = ui.value.nodes[idea.id]?.video?.caption
                    val video = videoAttribute(added.src, added.thumbnail, caption)

                    if (!takes()) {
                        maps.takeBack(id, filesIn(video))
                        say(MapEvent.Snackbar(ShownText.Resource(R.string.map_video_not_added_now)))
                        return@adding
                    }

                    if (!landed(filesIn(video), ShownText.Resource(R.string.map_video_idea_gone)) { change(idea.id, "video", video) }) {
                        return@adding
                    }

                    when (way) {
                        is VideoWay.Smaller -> videoNote(idea.id, ShownText.Resource(R.string.map_made_the_video_smaller, listOf(MediaWords.size(added.bytes, words), MediaWords.size(way.size, words))))
                        VideoWay.AsItIsHere -> videoNote(idea.id, ShownText.Resource(R.string.map_cannot_make_videos_smaller))
                        else -> Unit
                    }
                }
            } finally {
                if (copy == videoCopies) {
                    ui.update { it.copy(videoCopy = null) }
                }
            }
        }
    }

    /** Stops the video being copied in: nothing of it stays. */
    fun cancelVideo() {
        videoJob?.cancel()
    }

    /**
     * Copies a sound from the phone into the map's folder and puts it on the
     * idea, its caption from the file's name when the idea's sound had none.
     * The editor shows how far along the copy is.
     */
    fun addSound(nodeId: String, uri: Uri, resolver: ContentResolver) {
        soundJob?.cancel()
        val copy = ++soundCopies
        val idea = ideas.follow(nodeId)
        val takes = stillTakes()
        ui.update { it.copy(soundCopy = SoundCopy(nodeId), mediaProblem = null) }

        soundJob = scope.launch {
            try {
                adding({ MediaProblem(idea.id, video = false, it, sound = true) }, "Couldn't copy the sound", R.string.audio_sound_unreadable) {
                    val added = maps.addSound(id, uri, resolver) { progress ->
                        ui.update { state -> if (copy == soundCopies) state.copy(soundCopy = SoundCopy(idea.id, progress)) else state }
                    }

                    val sound = soundAttribute(added.src, ui.value.nodes[idea.id]?.audio?.caption ?: added.caption)

                    if (!takes()) {
                        maps.takeBack(id, listOf(added.src))
                        say(MapEvent.Snackbar(ShownText.Resource(R.string.map_sound_not_added_now)))
                        return@adding
                    }

                    landed(listOf(added.src), ShownText.Resource(R.string.map_sound_idea_gone)) { change(idea.id, "audio", sound) }
                }
            } finally {
                if (copy == soundCopies) {
                    ui.update { it.copy(soundCopy = null) }
                }
            }
        }
    }

    /** Stops the sound being copied in: nothing of it stays. */
    fun cancelSound() {
        soundJob?.cancel()
    }

    /**
     * The copy in the map of the last voice memo the page didn't say it put
     * on its idea, as one that answered too late, or was stopped as it had
     * it: keeping that same take again uses this copy rather than another,
     * and keeps nothing more when the idea has it already.
     */
    private var memoCopy: MemoCopy? = null

    /**
     * Keeps a voice memo, `recording`, on `nodeId`, keeping the caption its
     * sound had, with Undo. Returns why it couldn't, as an idea deleted
     * meanwhile, or null once the page says it's on. The recording is the
     * take's only copy until then: it goes once the idea has the memo, and
     * stays, to listen to and keep again, whenever it doesn't, the copy in
     * the map going then as [landed] has it. Kept again after a page that
     * didn't say, the memo goes on the idea once, from the same copy.
     */
    suspend fun saveRecording(nodeId: String, recording: File): ShownText? {
        val take = TakeStamp.of(recording)
        val earlier = memoCopy?.takeIf { it.take == take }?.src
        memoCopy = null
        val node = ui.value.nodes[nodeId]

        // The page put it on the idea after all, late: that's the memo, and its one step to undo.
        if (earlier != null && node?.audio?.src == earlier) {
            recording.delete()
            say(MapEvent.Snackbar(ShownText.Resource(R.string.audio_memo_saved, listOf(node.label(untitled())))))
            ui.update { it.copy(recording = null) }
            return null
        }

        // The earlier copy, while it's still there, which the tidying up may have taken since.
        val src = earlier?.takeIf { withContext(Dispatchers.IO) { File(maps.folder(id), it).isFile } } ?: try {
            maps.addRecording(id, recording)
        } catch (refused: MediaRefusedException) {
            return ShownText.Plain(refused.message.orEmpty())
        } catch (failed: IOException) {
            Logs.warn("OrbitMap", "Couldn't keep the voice memo", failed)
            return ShownText.Resource(R.string.audio_recording_failed)
        }

        val taken = try {
            change(nodeId, "audio", soundAttribute(src, node?.audio?.caption))
        } catch (stopped: CancellationException) {
            // Stopped as the page has the change, which it may yet make: the copy stays for the tidying up, as the take does.
            maps.letGo(id, listOf(src))
            memoCopy = MemoCopy(take, src)
            throw stopped
        } catch (unanswered: PageException) {
            Logs.warn("OrbitMap", "The page didn't take the voice memo", unanswered)

            // A page that refused it never put it on the idea; one that didn't answer may yet have.
            if (unanswered.kind == PageException.Kind.Refused) {
                maps.takeBack(id, listOf(src))
            } else {
                maps.letGo(id, listOf(src))
                memoCopy = MemoCopy(take, src)
            }

            return ShownText.Plain(unanswered.message.orEmpty())
        }

        if (!taken) {
            maps.takeBack(id, listOf(src))
            return ShownText.Resource(R.string.audio_memo_idea_gone)
        }

        recording.delete()
        say(MapEvent.Snackbar(ShownText.Resource(R.string.audio_memo_saved, listOf(node?.label(untitled()) ?: untitled())), undo = true))
        ui.update { it.copy(recording = null) }
        return null
    }

    /**
     * Copies files from the phone into the map's folder, one after another,
     * as they are, and adds them to idea `nodeId`'s files together: one
     * change, one Undo, which a message offers. One refused or unreadable
     * says why, in its editor or a message, and the rest go on. Stopped
     * partway, the ones copied so far join it. Files chosen while others
     * copy follow them. Ones the map no longer takes once they're in
     * ([stillTakes]) go, which is said, as for a drop when they were
     * `shared` to Orbit, and `notTaken` hears it. Gives the copy's job, which
     * ends once they joined; `pageLost` hears when the page stopped before it
     * said they had.
     */
    fun addFiles(nodeId: String, uris: List<Uri>, resolver: ContentResolver, shared: Boolean = false, notTaken: () -> Unit = {}, pageLost: () -> Unit = {}): Job? {
        if (uris.isEmpty()) {
            return null
        }

        val before = fileJob
        val idea = ideas.follow(nodeId)
        val takes = stillTakes()

        val job = scope.launch {
            before?.join()
            val batch = coroutineContext.job
            filesShowing = batch
            ui.update { it.copy(mediaProblem = null) }
            val added = mutableListOf<MapFile>()

            try {
                uris.forEachIndexed { index, uri ->
                    val name = runCatching { nameAndSize(uri, resolver).first }.getOrNull() ?: words.string(R.string.files_kind_other)
                    ui.update { it.copy(fileCopy = FileCopy(idea.id, name, left = uris.size - index - 1)) }

                    adding({ MediaProblem(idea.id, video = false, it, file = true) }, "Couldn't copy a file", R.string.files_unreadable) {
                        maps.addFile(id, uri, resolver) { progress ->
                            ui.update { state -> state.fileCopy?.let { copy -> state.copy(fileCopy = copy.copy(progress = progress)) } ?: state }
                        }
                    }?.let { file -> added += MapFile(file.src, file.name, file.type, file.size) }
                }
            } finally {
                ui.update { it.copy(fileCopy = null) }

                if (filesShowing == batch) {
                    filesShowing = null
                }

                // What came in joins the idea, stopped partway or not: nothing copied stays without its idea knowing it, and
                // what its idea, deleted meanwhile, can't take goes.
                if (added.isNotEmpty()) {
                    val files = added.toList()
                    val gone = ShownText.Plural(R.plurals.files_idea_gone, files.size, listOf(files.size))

                    withContext(NonCancellable) {
                        if (takes()) {
                            landed(files.map { it.src }, gone, pageLost = pageLost) { addFiles(idea.id, files) }
                        } else {
                            maps.takeBack(id, files.map { it.src })
                            say(MapEvent.Snackbar(if (shared) ShownText.Resource(R.string.drop_not_added_now) else ShownText.Plural(R.plurals.files_not_added_now, files.size, listOf(files.size))))
                            notTaken()
                        }
                    }
                }
            }
        }

        fileJob = job
        return job
    }

    /** Stops the files being copied in, the batch that shows: the ones copied so far join their idea, and a batch chosen after it comes next. */
    fun cancelFiles() {
        filesShowing?.cancel()
    }
}

/** A take as it was when it was kept: recorded over, it's another take. */
private data class TakeStamp(val path: String, val length: Long, val modified: Long) {
    companion object {
        fun of(file: File) = TakeStamp(file.absolutePath, file.length(), file.lastModified())
    }
}

/** A take's copy in the map (`src`, as the map points at it), which the page may yet have put on its idea. */
private class MemoCopy(val take: TakeStamp, val src: String)
