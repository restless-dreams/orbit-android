package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.data.Checkpoint
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.WriteResult
import com.hyuchia.orbit.page.MapCommand
import com.hyuchia.orbit.page.MapToolAnswer
import com.hyuchia.orbit.page.PageException
import com.hyuchia.orbit.page.PagePool
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** How many times a call is made again on a map that changed while it was being made. */
private const val CALL_TRIES = 3

/**
 * What came of a call of one of Orbit's map tools: its answer, for the AI and
 * for its step; whether Orbit read the map for it, which makes it a map the
 * turn read, whatever the answer ([ToolCallContext.touched]), and whether
 * that's recorded already, as a change is as it lands; the map's text as
 * the change left it, saved, when it changed the map; and, for a call that
 * failed in Orbit rather than in the map's own tools, why ([StepFailure]).
 */
data class MapToolRun(
    val answer: MapToolAnswer,
    val read: Boolean,
    val written: String? = null,
    val touched: Boolean = false,
    val base: String? = null,
    val failure: StepFailure? = null,
)

/**
 * Why a page's failure failed a call: one that didn't answer in time took too long; one that stopped, closed or didn't
 * load interrupted it; and one that ran it and couldn't (its own error, which another try repeats, an answer the app
 * can't read, or a WebView too old for maps) couldn't do it.
 */
internal fun failureOf(failed: PageException): StepFailure = failureOf(failed.kind)

/** Why a page's failure of `kind` failed a call: see [failureOf]. */
internal fun failureOf(kind: PageException.Kind): StepFailure = when (kind) {
    PageException.Kind.DidNotAnswer, PageException.Kind.WentQuiet -> StepFailure.TookTooLong
    PageException.Kind.Stopped, PageException.Kind.DidNotLoad -> StepFailure.Interrupted
    PageException.Kind.Refused, PageException.Kind.JobFailed, PageException.Kind.TooOld -> StepFailure.CouldNotDo
}

/**
 * What `make` makes on a page, tried once more when the page failed but a new one may not: it stopped, stopped
 * answering and was let go, or failed this call ([PageException.Kind.lasting]). The spare page's runner lets a page
 * that failed go ([MapToolRunner.onPages]), so the second try has a new one.
 */
internal suspend fun <T> onPage(make: suspend () -> T): T = try {
    make()
} catch (failed: PageException) {
    if (failed.kind.lasting) {
        throw failed
    }

    make()
}

/**
 * How a page runs one of Orbit's map tools on a map's text: the app's is the
 * spare page's `mapTool` ([onPages]), Orbit's own reading of the map,
 * markdown or YAML (web/map-tools.ts).
 */
fun interface MapToolRunner {
    /** Carries out `name` with `input` on `markdown`; a change that would fetch from addresses elsewhere other than `allowed` is refused, naming them. */
    suspend fun run(markdown: String, name: String, input: JsonObject, allowed: List<String>): MapToolAnswer

    companion object {
        /** The spare page's run. A page that failed it is let go, so another try has a new one. */
        fun onPages(pages: PagePool) = MapToolRunner { markdown, name, input, allowed ->
            pages.work { page ->
                try {
                    page.request(MapToolAnswer.serializer()) { job -> MapCommand.MapTool(job, markdown, name, input, allowed) }
                } catch (failed: PageException) {
                    pages.retire(page)
                    throw failed
                }
            }
        }
    }
}

/**
 * The assistant's map tools on a map no screen shows: [runner] carries a
 * call out on the map's text, as Orbit reads and writes it, and a change is
 * written with [MapRepository.change], only while the map is still the text
 * it was made on: a map that changed meanwhile has the call made again, on
 * the text it has then, so nothing written elsewhere is lost. Before the
 * first change it writes, `beforeChanging` keeps the map as it was in its
 * history ("Before the assistant's changes", once a turn: see
 * [TurnVersions]); its writes after that keep a version only once for every
 * stretch of changes, as edits on its screen do. A turn that has stopped
 * writes nothing more, and makes no call again; a write once begun is
 * finished whatever happens to the turn, and `written` hears of it then, so
 * what landed is recorded. A
 * map Orbit can only show answers reads, and refuses changes (the page says
 * why). Nothing here throws for a call: the answer says what went wrong, in
 * words for the AI.
 */
class MapToolsOnText(private val maps: MapRepository, private val runner: MapToolRunner) {
    suspend fun run(mapId: String, name: String, input: JsonObject, allowed: List<String>, beforeChanging: suspend () -> Unit, written: () -> Unit = {}): MapToolRun {
        repeat(CALL_TRIES) {
            ensureGoing()

            val text = try {
                maps.read(mapId)
            } catch (unreadable: IOException) {
                val gone = maps.summary(mapId) == null
                return MapToolRun(failure(if (gone) missing(mapId) else UNREADABLE), read = false, failure = if (gone) StepFailure.MapNotHere else StepFailure.MapUnreadable)
            }

            val answer = try {
                onPage { runner.run(text, name, input, allowed) }
            } catch (failed: PageException) {
                return MapToolRun(failure(if (failed.kind == PageException.Kind.TooOld) TOO_OLD else PAGE_FAILED), read = false, failure = failureOf(failed))
            }

            val markdown = answer.markdown?.takeIf { answer.changed && it != text } ?: return MapToolRun(answer.copy(changed = false, markdown = null), read = answer.refused == null)

            ensureGoing()
            beforeChanging()
            ensureGoing()

            val result = withContext(NonCancellable) {
                maps.change(mapId, markdown, base = text, renamed = answer.renamed.associate { it.from to it.to }, checkpoint = Checkpoint.Interval).also { result ->
                    if (result == WriteResult.Written) {
                        written()
                    }
                }
            }

            when (result) {
                WriteResult.Written -> return MapToolRun(answer, read = true, written = markdown, touched = true, base = text)
                // Changed meanwhile: the call is made again, on the map as it is now.
                WriteResult.Changed -> Unit
                WriteResult.Refused -> return refused(maps.writable.value)
                WriteResult.Missing -> return MapToolRun(failure(missing(mapId)), read = true, failure = StepFailure.MapNotHere)
                WriteResult.NotWritten -> return MapToolRun(failure(NOT_WRITTEN), read = true, failure = StepFailure.MapNotChanged)
            }
        }

        return MapToolRun(failure(KEPT_CHANGING), read = true, failure = StepFailure.MapNotChanged)
    }

    private fun failure(text: String) = MapToolAnswer(ok = false, text = text)

    /** A change the storage refused: the map's file can't be read, unless a newer Orbit keeps the maps (not `writable`). */
    private fun refused(writable: Boolean) = if (writable) {
        MapToolRun(failure(UNREADABLE), read = true, failure = StepFailure.MapUnreadable)
    } else {
        MapToolRun(failure(NEWER_KEEPS_MAPS), read = true, failure = StepFailure.MapNotChanged)
    }

    private companion object {
        fun missing(mapId: String) = "No map has the id \"$mapId\" now. list_maps gives every map's id."

        const val UNREADABLE = "The map's file can't be read now, so the map can't be read or changed. Nothing changed."

        const val NEWER_KEEPS_MAPS = "A newer version of Orbit keeps the maps on this phone, so this version only shows them. Nothing changed."

        const val NOT_WRITTEN = "The phone's storage didn't take the change, so it wasn't made: it may be full. Nothing changed."

        const val KEPT_CHANGING = "The map kept changing elsewhere while the change was being made, so it wasn't made. Read the map again before you change it."

        const val TOO_OLD = "This phone's WebView is too old for Orbit to read maps, so the call couldn't be made. Nothing changed."

        const val PAGE_FAILED = "Orbit couldn't run the call just now. Nothing changed: try again."
    }
}
