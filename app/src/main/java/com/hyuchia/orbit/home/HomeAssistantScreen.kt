package com.hyuchia.orbit.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyuchia.orbit.container
import com.hyuchia.orbit.map.HomeAssistant
import com.hyuchia.orbit.map.HomeAssistantPlace
import com.hyuchia.orbit.map.assistantChat
import com.hyuchia.orbit.page.IdeaPlace
import com.hyuchia.orbit.ui.orbitViewModel
import kotlinx.coroutines.launch

/**
 * The assistant on Home, with Home's own conversations: a sheet over the
 * list on a phone (`sheet`), or the pane beside the list on a tablet. A map
 * it names opens through `onOpen`, at an idea, with a conversation going on
 * in its panel; `onHistory` opens a map with its version history.
 */
@Composable
fun HomeAssistantScreen(
    sheet: Boolean,
    onDismiss: () -> Unit,
    onOpen: (mapId: String, idea: String?, at: IdeaPlace?, conversation: String?) -> Unit,
    onHistory: (String) -> Unit,
    onSettings: () -> Unit,

    /** Beside the list on a phone on its side, in a panel that keeps its field above the keyboard. */
    beside: Boolean = false,

    /** What it says, over its sheet or in its panel: Home's own, which offers back a map its Undo sent to the trash there. */
    messages: SnackbarHostState = remember { SnackbarHostState() },
) {
    val container = LocalContext.current.container
    val chat = orbitViewModel(key = "assistant-home") { assistantChat(it, mapId = null) }
    val scope = rememberCoroutineScope()
    // The maps as they change, for each turn's Undo to be worked out again.
    val maps by container.maps.maps.collectAsStateWithLifecycle()
    val opening by rememberUpdatedState(onOpen)
    val history by rememberUpdatedState(onHistory)
    val settings by rememberUpdatedState(onSettings)

    val place = remember(chat) {
        HomeAssistantPlace(
            chat = chat,
            onSettings = { settings() },
            onOpen = { map, idea, at, conversation -> opening(map, idea, at, conversation) },
            onHistory = { map -> history(map) },
            mapTitle = { id -> container.maps.summary(id)?.title },
            resolve = { url -> container.links.resolve(url) },
            say = { text ->
                scope.launch {
                    messages.currentSnackbarData?.dismiss()
                    messages.showSnackbar(text)
                }
            },
        )
    }

    if (sheet) {
        HomeAssistant(place, sheet = true, onDismiss = onDismiss, revision = maps, messages = messages)
    } else if (beside) {
        HomeAssistant(place, sheet = false, onDismiss = onDismiss, revision = maps, messages = messages, keptAboveKeyboard = true)
    } else {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.End))) {
                HomeAssistant(place, sheet = false, onDismiss = onDismiss, revision = maps, messages = messages)
            }
        }
    }
}
