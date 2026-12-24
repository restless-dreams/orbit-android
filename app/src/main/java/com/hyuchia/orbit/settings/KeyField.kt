package com.hyuchia.orbit.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.keyInWorkspace
import com.hyuchia.orbit.privacy.KeyOnScreen
import com.hyuchia.orbit.privacy.KeyboardsDontLearn
import com.hyuchia.orbit.ui.Hint

/** What a hidden key's characters read as, to accessibility: the dot the field shows. */
private const val DOT = "\u2022"

/**
 * The field an AI's key is typed or pasted in, kept as safe as Android lets
 * it be: masked, with a toggle that shows it while the keyboard stays a
 * password keyboard (a text one would learn it and correct it), keyboards
 * asked not to learn it, autofill kept out (the field says it holds no data
 * to fill or save, and its window doesn't take part), accessibility given
 * dots while it's hidden, no copy or cut, and its window kept out of
 * screenshots and Recents ([KeyOnScreen]). Its text
 * is the [KeyEntry]'s, never saved state; whether it shows isn't saved
 * either. `onTyped` hears how many characters each change put in, which
 * tells a paste from typing, a paste over what was there included.
 */
@Composable
internal fun KeyField(
    entry: KeyEntry,
    label: String,
    onPaste: () -> Unit,
    onTyped: (changed: Int) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    KeyOnScreen()
    var shown by remember(entry) { mutableStateOf(false) }

    LaunchedEffect(entry) {
        var before = entry.key.text.toString()

        snapshotFlow { entry.key.text.toString() }.collect { now ->
            if (now != before) {
                onTyped(changedCharacters(before, now))
                before = now
            }
        }
    }

    KeyboardsDontLearn(enabled = true) {
        OutlinedSecureTextField(
            state = entry.key,
            label = { Text(label) },
            enabled = enabled,
            supportingText = supporting?.let { { Text(it) } },
            // Shown or not, it's typed on a password keyboard.
            textObfuscationMode = if (shown) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            onKeyboardAction = { onDone() },
            trailingIcon = {
                Row {
                    val paste = stringResource(R.string.assistant_key_paste)

                    Hint(paste) {
                        IconButton(onClick = onPaste, enabled = enabled) { Icon(Icons.Outlined.ContentPaste, contentDescription = paste) }
                    }

                    val toggle = stringResource(if (shown) R.string.assistant_key_hide else R.string.assistant_key_show)

                    Hint(toggle) {
                        IconButton(onClick = { shown = !shown }, enabled = enabled) {
                            Icon(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = toggle)
                        }
                    }
                }
            },
            // Outermost, so what it says wins over the field's own: autofill hears there's nothing to fill or offer to save,
            // and while the key is hidden, accessibility services (and autofill's and assist's view of the window) get
            // dots as Android's own password fields give them, where Compose's would give them the key.
            modifier = modifier
                .fillMaxWidth()
                .semantics {
                    contentDataType = ContentDataType.None

                    if (!shown) {
                        val dots = AnnotatedString(DOT.repeat(entry.key.text.length))
                        editableText = dots
                        inputText = dots
                    }
                },
        )
    }
}

/**
 * Anthropic's workspace id, beside the key's field, where a key lands by
 * mistake (review S14), guarded as [KeyGuardedField] guards: never any part
 * of a key in it. A workspace's id isn't secret, so it isn't masked.
 */
@Composable
internal fun WorkspaceField(entry: KeyEntry, isError: Boolean, enabled: Boolean, onDone: () -> Unit, modifier: Modifier = Modifier) {
    KeyGuardedField(
        state = entry.workspace,
        label = stringResource(R.string.assistant_workspace),
        refuses = ::keyInWorkspace,
        hadAKey = entry.workspaceHadAKey,
        onHadAKey = { entry.workspaceHadAKey = it },
        supporting = stringResource(R.string.assistant_workspace_description),
        placeholder = "wrkspc_…",
        isError = isError,
        enabled = enabled,
        onDone = onDone,
        modifier = modifier,
    )
}

/**
 * A plain field a key could land in by mistake, as a workspace's or a
 * model's: keyboards are asked not to learn what's typed in it, autofill
 * keeps out, and no part of a key ever stays in it. As soon as its text is
 * shaped like a key, or starts like one (`refuses`, the engine's own check),
 * it's emptied, its undo history with it, and says why; until it's focused
 * again, nothing more goes in, so a key typed on by hand leaves nothing
 * behind either.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun KeyGuardedField(
    state: TextFieldState,
    label: String,
    refuses: (CharSequence) -> Boolean,
    hadAKey: Boolean,
    onHadAKey: (Boolean) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    placeholder: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,

    /** The keyboard it asks for: ASCII for an id, text for a name, which has accents and emoji. */
    keyboardType: KeyboardType = KeyboardType.Ascii,
) {
    val refused by rememberUpdatedState(hadAKey)
    var focused by remember(state) { mutableStateOf(false) }

    // What was typed before the key's start, kept by the undo history, goes too.
    LaunchedEffect(state, hadAKey) {
        if (hadAKey) {
            state.undoState.clearHistory()
        }
    }

    KeyboardsDontLearn(enabled = true) {
        OutlinedTextField(
            state = state,
            label = { Text(label) },
            placeholder = placeholder?.let { { Text(it) } },
            supportingText = (if (hadAKey) stringResource(R.string.assistant_key_cleared_from_field) else supporting)?.let { { Text(it) } },
            isError = isError || hadAKey,
            enabled = enabled,
            inputTransformation = {
                when {
                    // Once a key was turned away, the rest of it, typed on, finds the field closed.
                    refused && length > originalText.length -> revertAllChanges()
                    refuses(asCharSequence()) -> {
                        replace(0, length, "")
                        onHadAKey(true)
                    }
                }
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboardType, imeAction = ImeAction.Done),
            onKeyboardAction = { onDone() },
            modifier = modifier
                .fillMaxWidth()
                .onFocusChanged { focus ->
                    // Come back to, it takes text again.
                    if (focus.isFocused && !focused && refused) {
                        onHadAKey(false)
                    }

                    focused = focus.isFocused
                }
                .semantics { contentDataType = ContentDataType.None },
        )
    }
}

/** How many characters went in when `before` became `after`: what's new between what they start and end with alike. */
internal fun changedCharacters(before: String, after: String): Int {
    val start = before.commonPrefixWith(after).length
    val end = before.substring(start).commonSuffixWith(after.substring(start)).length
    return after.length - start - end
}
