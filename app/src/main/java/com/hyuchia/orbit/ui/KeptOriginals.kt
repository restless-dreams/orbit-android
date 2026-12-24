package com.hyuchia.orbit.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.R
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.KeptOriginal
import com.hyuchia.orbit.data.MapSummary
import com.hyuchia.orbit.data.TrashedMap
import com.hyuchia.orbit.data.deleteIfEmpty
import com.hyuchia.orbit.data.saveIntoDocument
import com.hyuchia.orbit.privacy.PrivateView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a document held before a save over it failed and couldn't put it
 * back, which Orbit kept: offered one at a time, over whatever shows, to
 * save somewhere or let go, which deletes it. It stays until one of the two.
 * One with a private map in it isn't offered while private maps are locked
 * ([offersKept]).
 */
@Composable
fun KeptOriginalOffer() {
    val context = LocalContext.current
    val container = context.container
    val kept = container.keptCopies
    val originals by kept.originalsKept.collectAsStateWithLifecycle()
    val privacy by container.privateMaps.view.collectAsStateWithLifecycle()
    val maps by container.maps.maps.collectAsStateWithLifecycle()
    val trash by container.maps.trash.collectAsStateWithLifecycle()

    // The one being saved somewhere, by its folder: it's not offered meanwhile.
    var saving by rememberSaveable { mutableStateOf<String?>(null) }

    val saver = rememberLauncherForActivityResult(SaveOriginal()) { uri ->
        val folder = saving

        if (uri == null || folder == null) {
            saving = null
            return@rememberLauncherForActivityResult
        }

        val application = context.applicationContext

        container.applicationScope.launch {
            // Android may have closed Orbit while the save screen showed: the originals are read back first.
            val original = kept.originalsRead().firstOrNull { it.folder.path == folder }

            val saved = when (original) {
                // Let go meanwhile: the document the save screen made for it goes, as empty as it was made.
                null -> {
                    withContext(Dispatchers.IO) { deleteIfEmpty(application.contentResolver, uri) }
                    null
                }

                else -> try {
                    saveIntoDocument(application.contentResolver, uri, kept, original.map, original.private) { output -> original.file.inputStream().use { it.copyTo(output) } }
                    kept.letGo(original)
                    true
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failed: Exception) {
                    Logs.warn("OrbitSaving", "Couldn't save a kept original", failed)
                    false
                }
            }

            withContext(Dispatchers.Main) {
                saving = null

                if (saved != null) {
                    Toast.makeText(application, if (saved) R.string.export_saved else R.string.export_could_not_save, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun offered(original: KeptOriginal): Boolean = original.folder.path != saving && offersKept(original, privacy, maps, trash)

    val original = originals.firstOrNull(::offered) ?: return

    AlertDialog(
        // Only its buttons close it: it's the last copy of what the file held.
        onDismissRequest = {},
        title = { Text(stringResource(R.string.export_kept_title)) },
        text = {
            Text(
                if (original.name.isEmpty()) {
                    stringResource(R.string.export_kept_text_unnamed)
                } else {
                    stringResource(R.string.export_kept_text, original.name)
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saving = original.folder.path

                    try {
                        saver.launch(original)
                    } catch (missing: ActivityNotFoundException) {
                        Logs.warn("OrbitSaving", "No save screen to save a kept original with", missing)
                        saving = null
                        Toast.makeText(context, R.string.export_could_not_save, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.focusRequester(rememberDefaultButton()),
            ) {
                Text(stringResource(R.string.export_kept_save))
            }
        },
        dismissButton = { TextButton(onClick = { kept.letGo(original) }) { Text(stringResource(R.string.export_kept_let_go)) } },
    )
}

/** The system's save screen for a kept original, named and typed as the document it came from. */
private class SaveOriginal : ActivityResultContract<KeptOriginal, Uri?>() {
    override fun createIntent(context: Context, input: KeptOriginal): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(input.type)
        .putExtra(Intent.EXTRA_TITLE, input.name.ifEmpty { context.getString(R.string.export_kept_file_name) })

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

/**
 * Whether `original` may be offered as private maps show now (`privacy`),
 * among `maps` (null while they're being read) and the `trash`. Always
 * while they're unlocked, or when none is private, in the trash either.
 * Else a map's as that map shows now
 * (locked, or not private any more), and one whose map is gone, or a zip
 * of every map, by whether it held a private map ([KeptOriginal.private]).
 */
internal fun offersKept(original: KeptOriginal, privacy: PrivateView, maps: List<MapSummary>?, trash: List<TrashedMap>): Boolean {
    if (!privacy.locked) {
        return true
    }

    // Until the maps are read, there's no telling whose it is.
    val known = maps ?: return false

    if (known.none { it.metadata.isPrivate } && trash.none { it.isPrivate }) {
        return true
    }

    val map = original.map?.let { id -> known.firstOrNull { it.id == id } }
    return if (map != null) !privacy.hides(map) else !original.private
}
