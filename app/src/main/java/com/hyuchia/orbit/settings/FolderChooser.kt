package com.hyuchia.orbit.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.R
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.DocumentFolder
import com.hyuchia.orbit.data.SettingsRepository
import com.hyuchia.orbit.privacy.rememberUnlockedForEveryMap
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.rememberDefaultButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Keeps the maps in the folder at `next` from now on, or in none with null,
 * where they were kept in the one at `previous`. Only once the settings say
 * so does the folder they leave get its access back, by `release`: settings
 * that couldn't be written (the storage full, say) keep the maps where they
 * were, with the access they need there, and the folder chosen gets its
 * access back instead. True when the settings hold the change.
 */
internal suspend fun changeFolder(settings: SettingsRepository, previous: String?, next: String?, release: (String) -> Unit): Boolean {
    val kept = settings.update { it.copy(syncFolder = next) }
    val unused = if (kept) previous else next

    if (unused != null && previous != next) {
        release(unused)
    }

    return kept
}

/** A folder just chosen that has markdown files already, waiting for a yes before they become maps. */
private class FolderOffer(val tree: Uri, val name: String, val files: Int)

/**
 * Choosing the folder the maps are kept in, from Settings or Home's card:
 * Android's folder picker, then, for a folder with markdown files in it
 * already, a yes before they become maps. Returns what opens the picker;
 * `onProblem` hears why a folder couldn't be used, and null as the next
 * one is picked.
 */
@Composable
internal fun rememberFolderChooser(onProblem: (String?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val container = context.container
    val folderSync = container.folderSync
    val sync by folderSync.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val problem by rememberUpdatedState(onProblem)
    var offer by remember { mutableStateOf<FolderOffer?>(null) }
    val unlockedForEveryMap = rememberUnlockedForEveryMap { reason -> problem(reason) }

    fun keepNow(tree: Uri) {
        val resolver = context.contentResolver

        if (runCatching { DocumentFolder.keepAccess(resolver, tree) }.isFailure) {
            problem(resources.getString(R.string.settings_folder_access_refused))
            return
        }

        val previous = sync.folder

        // However soon Settings closes after it.
        container.applicationScope.launch(Dispatchers.Main) {
            if (!changeFolder(container.settings, previous, tree.toString()) { DocumentFolder.releaseAccess(resolver, it) }) {
                problem(resources.getString(R.string.data_could_not_save_change))
            }
        }
    }

    // The folder gets every map, private ones as plain text: while one is locked as it's kept, the phone's owner says so
    // first, as the lock is then: the folder is chosen in another app, and the question about its files can wait a while.
    fun keep(tree: Uri) {
        unlockedForEveryMap.run { keepNow(tree) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        problem(null)

        when {
            tree == null -> Unit
            tree.toString() == sync.folder -> unlockedForEveryMap.run {
                // Chosen again, as after a restore or a revoked permission: its access is kept again too, so it lasts past a restart.
                runCatching { DocumentFolder.keepAccess(context.contentResolver, tree) }
                folderSync.request()
            }
            else -> scope.launch {
                val inspected = runCatching { folderSync.inspect(tree.toString()) }.getOrNull()

                when {
                    inspected == null -> problem(resources.getString(R.string.settings_folder_could_not_open))
                    inspected.second == 0 -> keep(tree)
                    else -> offer = FolderOffer(tree, inspected.first, inspected.second)
                }
            }
        }
    }

    offer?.let { chosen ->
        AlertDialog(
            onDismissRequest = { offer = null },
            title = {
                EscapeCloses { offer = null }
                Text(stringResource(R.string.settings_keep_maps_in_named_folder, chosen.name))
            },
            text = {
                Text(pluralStringResource(R.plurals.settings_folder_has_markdown_files, chosen.files, chosen.files))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        keep(chosen.tree)
                        offer = null
                    },
                    modifier = Modifier.focusRequester(rememberDefaultButton()),
                ) { Text(stringResource(R.string.settings_keep_maps_here)) }
            },
            dismissButton = { TextButton(onClick = { offer = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    return { picker.launch(null) }
}
