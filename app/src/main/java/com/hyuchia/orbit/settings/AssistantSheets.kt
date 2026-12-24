package com.hyuchia.orbit.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.DataUse
import com.hyuchia.orbit.assistant.Maker
import com.hyuchia.orbit.assistant.Makers
import com.hyuchia.orbit.assistant.ModelChoice
import com.hyuchia.orbit.assistant.keyInModel
import com.hyuchia.orbit.assistant.keyInName
import com.hyuchia.orbit.assistant.modelName
import com.hyuchia.orbit.privacy.KeyboardsDontLearn
import com.hyuchia.orbit.privacy.keySheetProperties
import com.hyuchia.orbit.ui.ChoiceChips
import com.hyuchia.orbit.ui.EscapeCloses
import com.hyuchia.orbit.ui.ListRow
import com.hyuchia.orbit.ui.SheetPage
import com.hyuchia.orbit.ui.WhatGoes
import com.hyuchia.orbit.ui.isShort
import com.hyuchia.orbit.ui.openLink

/** How many models show before "more models" when a maker's own aren't among them, as on an OpenAI-compatible server. */
private const val MODELS_FIRST = 6

/** How many models past those first ones get a field to find one among them. */
private const val MODELS_TO_FIND = 12

/** The connect sheet's pages, in order. */
private enum class ConnectPage { Makers, Key, Models }

/** A page of the connect sheet, with what it shows, kept as it leaves while the next one slides in. */
private data class ConnectView(val page: ConnectPage, val entry: KeyEntry?, val offer: ModelOffer?)

/**
 * Connecting an AI: its maker, then its key (and where it answers, for
 * some), checked by listing its models, then the model. Its window is
 * secure all the time it's open, the key's field keeps the key safe
 * ([KeyField]), and Back goes back a page.
 */
@Composable
internal fun ConnectSheet(model: AssistantModel, flow: ConnectFlow) {
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val entry = flow.entry
    val offer = flow.offer

    val page = when {
        entry == null -> ConnectPage.Makers
        offer == null -> ConnectPage.Key
        else -> ConnectPage.Models
    }

    fun back() {
        when (page) {
            ConnectPage.Makers -> model.dismissConnecting()
            ConnectPage.Key -> model.backToMakers()
            ConnectPage.Models -> model.backToKey()
        }
    }

    ModalBottomSheet(onDismissRequest = model::dismissConnecting, sheetState = state, properties = keySheetProperties(), dragHandle = sheetHandle()) {
        EscapeCloses(::back)
        BackHandler(enabled = page != ConnectPage.Makers, onBack = ::back)

        AnimatedContent(
            targetState = ConnectView(page, entry, offer),
            contentKey = { it.page },
            transitionSpec = {
                val side = if (targetState.page > initialState.page) forward else -forward

                (slideInHorizontally { width -> side * width / 4 } + fadeIn()) togetherWith (slideOutHorizontally { width -> -side * width / 4 } + fadeOut())
            },
            label = "connect page",
        ) { view ->
            when (view.page) {
                ConnectPage.Makers -> MakersPage(onPick = model::pick)
                ConnectPage.Key -> view.entry?.let { KeyPage(model, it) }
                ConnectPage.Models -> if (view.entry != null && view.offer != null) ModelsPage(model, flow, view.entry, view.offer)
            }
        }
    }
}

/** The makers to connect, each with who makes it and where its key comes from. */
@Composable
private fun MakersPage(onPick: (Maker) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 16.dp)
            .selectableGroup(),
    ) {
        Text(stringResource(R.string.assistant_connect_an_ai), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            stringResource(R.string.assistant_makers_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp),
        )

        Makers.all.forEach { maker ->
            ListRow(
                headline = { Text(makerTitle(maker)) },
                supporting = { Text(makerLine(maker)) },
                leading = { MakerMark(maker) },
                trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                modifier = Modifier
                    .clickable { onPick(maker) }
                    .semantics { role = Role.Button }
                    .padding(horizontal = 8.dp),
            )
        }
    }
}

/** The key's page of connecting: the key, where it answers, a workspace, and what goes to its maker. */
@Composable
private fun KeyPage(model: AssistantModel, entry: KeyEntry) {
    SheetPage(
        title = if (entry.maker.customAddress) stringResource(R.string.assistant_connect_a_server) else stringResource(R.string.assistant_connect_maker, entry.maker.product),
        onBack = model::backToMakers,
        buttons = {
            TextButton(onClick = model::dismissConnecting) { Text(stringResource(R.string.common_cancel)) }
            Button(onClick = model::check, enabled = entry.ready && !entry.checking) { Text(stringResource(R.string.assistant_check_the_key)) }
        },
    ) {
        KeyForm(model, entry, onDone = model::check)
    }
}

/**
 * What's typed for a key, to connect or to replace one: an OpenAI-compatible
 * server's address, or where a maker answers; the key, with "Get a key" and
 * what a plan's credits come to; an Anthropic workspace; what goes to the
 * maker, and Gemini's free tier said plainly; and what went wrong, with
 * the way to put it right.
 */
@Composable
private fun ColumnScope.KeyForm(model: AssistantModel, entry: KeyEntry, onDone: () -> Unit) {
    val context = LocalContext.current
    val maker = entry.maker
    val problem = entry.problem
    val addressProblem = problem == AssistantError.NotHttps || problem == AssistantError.NotTheApi || problem == AssistantError.Untrusted || problem is AssistantError.Redirected

    // The address holds nothing secret, but no autofill session starts in a window with a key in it, and keyboards
    // don't learn a home server's address either.
    if (maker.customAddress) {
        KeyboardsDontLearn(enabled = true) {
            OutlinedTextField(
                state = entry.typedAddress,
                label = { Text(stringResource(R.string.assistant_address)) },
                placeholder = { Text("https://api.example.com/v1") },
                supportingText = { Text(stringResource(R.string.assistant_address_description)) },
                isError = addressProblem,
                enabled = !entry.checking,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().semantics { contentDataType = ContentDataType.None },
            )
        }
    } else if (maker.baseUrls.size > 1) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.assistant_where_it_answers), style = MaterialTheme.typography.labelLarge)
            ChoiceChips(choices = maker.baseUrls, selected = entry.region, onPick = { entry.region = it }, label = { hostOf(it) })
        }
    }

    val thatServer = stringResource(R.string.assistant_that_server)
    val goesTo = if (maker.customAddress) hostOf(entry.address).ifEmpty { thatServer } else maker.company

    KeyField(
        entry = entry,
        label = stringResource(if (maker.customAddress) R.string.assistant_key_if_it_takes_one else R.string.assistant_key),
        onPaste = { model.paste(entry) },
        onTyped = { changed -> model.typed(entry, changed) },
        onDone = onDone,
        supporting = stringResource(R.string.assistant_key_description, goesTo),
        enabled = !entry.checking,
    )

    // Right under the field it's about, and brought into view, as on a phone on its side, where the field fills the sheet.
    when {
        entry.checking -> Checking(stringResource(R.string.assistant_checking_the_key))
        entry.malformed -> Problem(stringResource(R.string.assistant_error_malformed), null)
        problem != null -> Problem(problemText(problem, maker, entry.address), problem.makersWords?.let { stringResource(R.string.assistant_maker_said, if (maker.customAddress) hostOf(entry.address) else maker.product, it) })
    }

    val keyPage = maker.keyPage

    if (keyPage != null) {
        OutlinedButton(onClick = { openLink(context, keyPage) }, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.assistant_get_a_key), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }

    maker.credits.line?.let { line -> Line(Icons.Outlined.Savings, stringResource(line)) }

    if (maker.id == Makers.anthropic.id) {
        if (entry.workspaceShown) {
            WorkspaceField(
                entry = entry,
                isError = problem is AssistantError.WorkspaceNeeded || problem == AssistantError.NotAWorkspace || problem == AssistantError.LooksLikeAKey,
                enabled = !entry.checking,
                onDone = onDone,
            )
        } else {
            TextButton(onClick = { entry.workspaceShown = true }) { Text(stringResource(R.string.assistant_use_a_workspace)) }
        }
    }

    if (maker.customAddress) {
        Line(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.assistant_data_use_server))
    } else {
        Line(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.assistant_data_use, maker.company))
    }

    if (maker.dataUse == DataUse.FreeTierReviewed) {
        Notice(Icons.Outlined.WarningAmber, stringResource(R.string.assistant_data_use_free_tier))
    }
}

/** The models the key can use, the recommended one chosen; or, when the server lists none, its id typed. */
@Composable
private fun ModelsPage(model: AssistantModel, flow: ConnectFlow, entry: KeyEntry, offer: ModelOffer) {
    val ready = if (offer.listed) offer.chosen != null else flow.typedModel.text.isNotBlank()

    SheetPage(
        title = stringResource(R.string.assistant_choose_a_model),
        onBack = model::backToKey,
        buttons = {
            TextButton(onClick = model::dismissConnecting) { Text(stringResource(R.string.common_cancel)) }
            Button(onClick = model::connect, enabled = ready && !flow.connecting) { Text(stringResource(R.string.assistant_connect)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            // A server that lists no models proved nothing about the key, or may take none; an empty list did.
            if (offer.keyWorks) {
                WhatGoes(stringResource(R.string.assistant_the_key_works), Icons.Outlined.CheckCircle, goes = true, style = MaterialTheme.typography.bodyMedium)
            }

            if (offer.clipboardCleared) {
                WhatGoes(stringResource(R.string.assistant_cleared_the_clipboard), Icons.Outlined.ContentPaste, goes = false, style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (offer.listed) {
            ModelChoices(entry.maker, offer.models, offer.chosen, onChoose = model::choose, enabled = !flow.connecting)
        } else {
            Text(stringResource(if (offer.keyWorks) R.string.assistant_no_models_listed else R.string.assistant_type_a_model), style = MaterialTheme.typography.bodyMedium)
            KeyGuardedField(
                state = flow.typedModel,
                label = stringResource(R.string.assistant_model),
                refuses = ::keyInModel,
                hadAKey = flow.modelHadAKey,
                onHadAKey = { flow.modelHadAKey = it },
                onDone = model::connect,
                enabled = !flow.connecting,
            )
        }

        val problem = flow.problem

        when {
            flow.connecting -> Checking(stringResource(R.string.assistant_connecting))
            problem != null -> Problem(problemText(problem, entry.maker, entry.address), null)
        }
    }
}

/**
 * Models to choose one of, as radio buttons, each with its line: the
 * maker's own first, then the rest behind "more models", with a field to
 * find one when there are many (OpenRouter lists hundreds).
 */
@Composable
private fun ModelChoices(maker: Maker, models: List<ModelChoice>, chosen: String?, onChoose: (String) -> Unit, enabled: Boolean = true) {
    val known = models.filter { model -> maker.recommended.any { it.id == model.id } }.ifEmpty { models.take(MODELS_FIRST) }
    val first = models.filter { it.id == chosen && it !in known } + known
    val rest = models - first.toSet()
    var all by remember(models) { mutableStateOf(false) }
    val finding = remember(models) { TextFieldState() }

    Column(Modifier.selectableGroup()) {
        first.forEach { choice -> ModelRow(maker, choice, choice.id == chosen, enabled) { onChoose(choice.id) } }

        if (rest.isNotEmpty() && !all) {
            TextButton(onClick = { all = true }) { Text(pluralStringResource(R.plurals.assistant_more_models, rest.size, rest.size)) }
        }

        if (all) {
            if (rest.size > MODELS_TO_FIND) {
                OutlinedTextField(
                    state = finding,
                    label = { Text(stringResource(R.string.assistant_find_a_model)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }

            val found = finding.text.toString().trim()

            rest.filter { found.isEmpty() || it.id.contains(found, ignoreCase = true) || it.name.contains(found, ignoreCase = true) }.forEach { choice ->
                ModelRow(maker, choice, choice.id == chosen, enabled) { onChoose(choice.id) }
            }
        }
    }
}

/**
 * A model to choose: one its maker recommends by Orbit's name for it
 * ("Kimi K3.1 Pro"), whatever the maker lists it as, with its line; any
 * other by the name the maker gives it, else its id.
 */
@Composable
private fun ModelRow(maker: Maker, choice: ModelChoice, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val line = modelLine(maker, choice.id)
    val name = maker.recommended.firstOrNull { it.id == choice.id }?.name ?: choice.name.ifBlank { choice.id }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)

        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)

            // A name the maker gives isn't always its id: the id shows too, as servers list it.
            if (name != choice.id || line != null) {
                Text(
                    listOfNotNull(line, choice.id.takeIf { it != name }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A connection's sheet: its model, its key as it may be shown (replaced,
 * or added again when this phone has none), its name, making it the
 * default, and disconnecting it. Secure all the time it's open, since its
 * key can be typed in it.
 */
@Composable
internal fun ConnectionSheet(model: AssistantModel, flow: ConnectionFlow, ai: ConnectedAi) {
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1

    fun back() {
        if (flow.step == ConnectionStep.Main) {
            model.closeConnection()
        } else {
            model.backToConnection()
        }
    }

    ModalBottomSheet(onDismissRequest = model::closeConnection, sheetState = state, properties = keySheetProperties(), dragHandle = sheetHandle()) {
        EscapeCloses(::back)
        BackHandler(enabled = flow.step != ConnectionStep.Main, onBack = ::back)

        AnimatedContent(
            targetState = flow.step to flow.entry,
            contentKey = { it.first },
            transitionSpec = {
                val side = if (targetState.first != ConnectionStep.Main) forward else -forward

                (slideInHorizontally { width -> side * width / 4 } + fadeIn()) togetherWith (slideOutHorizontally { width -> -side * width / 4 } + fadeOut())
            },
            label = "connection step",
        ) { (step, entry) ->
            when (step) {
                ConnectionStep.Main -> ConnectionMain(model, flow, ai)
                ConnectionStep.Model -> ConnectionModels(model, flow, ai)
                ConnectionStep.Rename -> ConnectionRename(model, flow, ai)
                ConnectionStep.Key -> entry?.let { ConnectionKey(model, ai, it) }
            }
        }
    }

    if (flow.disconnecting) {
        val dismiss = { model.askToDisconnect(false) }

        AlertDialog(
            onDismissRequest = dismiss,
            icon = { Icon(Icons.Outlined.LinkOff, contentDescription = null) },
            title = {
                EscapeCloses(dismiss)
                Text(stringResource(R.string.assistant_disconnect_question, connectionName(ai.connection)))
            },
            text = { Text(stringResource(R.string.assistant_disconnect_description)) },
            confirmButton = { TextButton(onClick = model::disconnect) { Text(stringResource(R.string.assistant_disconnect)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun ConnectionMain(model: AssistantModel, flow: ConnectionFlow, ai: ConnectedAi) {
    val connection = ai.connection
    val maker = connection.maker

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        ) {
            MakerMark(maker)

            Column(Modifier.weight(1f)) {
                Text(connectionName(connection), style = MaterialTheme.typography.titleLarge)
                Text(connectionMaker(connection), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (ai.isDefault) {
                DefaultBadge()
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            flow.replaced?.let { cleared ->
                WhatGoes(stringResource(if (flow.adding) R.string.assistant_added_the_key else R.string.assistant_replaced_the_key), Icons.Outlined.CheckCircle, goes = true, style = MaterialTheme.typography.bodyMedium)

                if (cleared) {
                    WhatGoes(stringResource(R.string.assistant_cleared_the_clipboard), Icons.Outlined.ContentPaste, goes = false, style = MaterialTheme.typography.bodyMedium)
                }
            }

            flow.problem?.let { problem ->
                if (maker != null) {
                    Text(problemText(problem, maker, connection.baseUrl), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        // A newer Orbit's maker: it shows, and can be disconnected, but this version can't use it.
        if (maker == null) {
            DisconnectButton(model)
            return@Column
        }

        // A model an earlier version kept was a key, and went: one is chosen again.
        SheetRow(
            Icons.Outlined.Memory,
            stringResource(R.string.assistant_model),
            connection.modelName().ifBlank { stringResource(R.string.assistant_choose_a_model) },
            onClick = model::showModels,
            problem = connection.model.isBlank(),
        )

        SheetRow(
            Icons.Outlined.Key,
            stringResource(R.string.assistant_key),
            if (ai.hasKey) shownKey(ai) else stringResource(R.string.assistant_no_key_here),
            onClick = model::startReplacingKey,
            action = stringResource(if (ai.hasKey) R.string.assistant_replace_the_key else R.string.assistant_add_the_key_again),
            problem = !ai.hasKey,
        )

        if (maker.customAddress || maker.baseUrls.size > 1 || connection.workspace.isNotEmpty()) {
            SheetRow(
                Icons.Outlined.Dns,
                stringResource(R.string.assistant_address),
                listOfNotNull(connection.baseUrl, connection.workspace.ifEmpty { null }).joinToString(" · "),
                onClick = model::startReplacingKey,
            )
        }

        SheetRow(
            Icons.Outlined.Edit,
            stringResource(R.string.assistant_name),
            connection.name.ifBlank { stringResource(if (connection.maker?.customAddress == false) R.string.assistant_name_from_maker else R.string.assistant_name_from_model) },
            onClick = model::startRenaming,
        )

        if (!ai.isDefault) {
            SheetRow(
                Icons.Outlined.StarOutline,
                stringResource(R.string.assistant_make_it_the_default),
                stringResource(R.string.assistant_default_description),
                onClick = model::makeDefault,
            )
        }

        DisconnectButton(model)
    }
}

@Composable
private fun DisconnectButton(model: AssistantModel) {
    TextButton(
        onClick = { model.askToDisconnect(true) },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.assistant_disconnect), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
}

/** A row of a connection's sheet: what it is, as it is now, and what tapping it does when that isn't plain. */
@Composable
private fun SheetRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit, action: String? = null, problem: Boolean = false) {
    ListRow(
        headline = { Text(title) },
        supporting = { Text(value, color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
        leading = { Icon(icon, contentDescription = null) },
        trailing = {
            if (action != null) {
                Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            } else {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
        },
        modifier = Modifier
            .clickable(onClickLabel = action, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 8.dp),
    )
}

/** The models of a connection's maker: its own straight away, those its key lists once read, and the one it has. */
@Composable
private fun ConnectionModels(model: AssistantModel, flow: ConnectionFlow, ai: ConnectedAi) {
    val connection = ai.connection
    val maker = connection.maker ?: return
    val listed = flow.models

    val models = (listed ?: maker.recommended.map { ModelChoice(it.id, it.name) }).let { choices ->
        // One it has besides them shows first; none, when it has none.
        if (connection.model.isBlank() || choices.any { it.id == connection.model }) choices else listOf(ModelChoice(connection.model, connection.modelName())) + choices
    }

    val problem = flow.modelsProblem
    // A server that lists no models, or listed none: its model is typed, as when it was connected.
    val empty = listed?.isEmpty() == true
    val typing = problem == AssistantError.NoModelList || empty

    SheetPage(
        title = stringResource(R.string.assistant_model),
        onBack = model::backToConnection,
        buttons = {
            TextButton(onClick = model::backToConnection) { Text(stringResource(R.string.common_cancel)) }

            if (typing) {
                Button(onClick = model::chooseTypedModel, enabled = flow.typedModel.text.isNotBlank()) { Text(stringResource(R.string.settings_save)) }
            }
        },
    ) {
        if (typing) {
            Text(stringResource(if (empty) R.string.assistant_no_models_listed else R.string.assistant_type_a_model), style = MaterialTheme.typography.bodyMedium)
            KeyGuardedField(
                state = flow.typedModel,
                label = stringResource(R.string.assistant_model),
                refuses = ::keyInModel,
                hadAKey = flow.modelHadAKey,
                onHadAKey = { flow.modelHadAKey = it },
                onDone = model::chooseTypedModel,
            )
        } else {
            ModelChoices(maker, models, connection.model, onChoose = model::chooseModel)

            when {
                flow.modelsLoading -> Checking(stringResource(R.string.assistant_listing_models))
                problem != null -> Problem(problemText(problem, maker, connection.baseUrl), null)
            }
        }
    }
}

@Composable
private fun ConnectionRename(model: AssistantModel, flow: ConnectionFlow, ai: ConnectedAi) {
    val connection = ai.connection

    SheetPage(
        title = stringResource(R.string.common_rename),
        onBack = model::backToConnection,
        buttons = {
            TextButton(onClick = model::backToConnection) { Text(stringResource(R.string.common_cancel)) }
            Button(onClick = model::rename) { Text(stringResource(R.string.settings_save)) }
        },
    ) {
        // A key pasted here by mistake is cleared, as it would be kept, and backed up, as a name.
        KeyGuardedField(
            state = flow.name,
            label = stringResource(R.string.assistant_name),
            refuses = ::keyInName,
            hadAKey = flow.nameHadAKey,
            onHadAKey = { flow.nameHadAKey = it },
            onDone = model::rename,
            placeholder = namedByOrbit(connection),
            supporting = stringResource(if (connection.maker?.customAddress == false) R.string.assistant_name_description_maker else R.string.assistant_name_description),
            keyboardType = KeyboardType.Text,
        )
    }
}

/** Its key again, to replace it or for a phone that has none: checked, then kept in place of the old one. */
@Composable
private fun ConnectionKey(model: AssistantModel, ai: ConnectedAi, entry: KeyEntry) {
    SheetPage(
        title = stringResource(if (ai.hasKey) R.string.assistant_replace_the_key else R.string.assistant_add_the_key_again),
        onBack = model::backToConnection,
        buttons = {
            TextButton(onClick = model::backToConnection) { Text(stringResource(R.string.common_cancel)) }
            Button(onClick = model::replaceKey, enabled = entry.ready && !entry.checking) { Text(stringResource(R.string.assistant_check_and_save)) }
        },
    ) {
        if (entry.maker.customAddress || entry.maker.baseUrls.size > 1) {
            Line(Icons.Outlined.Dns, stringResource(R.string.assistant_new_address_new_key))
        }

        KeyForm(model, entry, onDone = model::replaceKey)
    }
}

/**
 * The sheets' drag handle, but none while typing on a short screen (a phone
 * on its side): above the keyboard, its room goes to the field and its page's
 * title.
 */
@Composable
private fun sheetHandle(): (@Composable () -> Unit)? {
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return if (isShort(height) && WindowInsets.isImeVisible) null else ({ BottomSheetDefaults.DragHandle() })
}

/** A line of what goes where, under a field. */
@Composable
private fun Line(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Something to know before going on, on a tonal card. */
@Composable
private fun Notice(icon: ImageVector, text: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top, modifier = Modifier.padding(16.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}

/** A check or a save under way, said as it goes. */
@Composable
private fun Checking(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        LoadingIndicator(Modifier.size(32.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * What went wrong and how to put it right, in the error colors, with the
 * maker's own words where it gave any, scrolled into view as it comes.
 */
@Composable
private fun Problem(text: String, said: String?) {
    val view = remember { BringIntoViewRequester() }

    LaunchedEffect(text, said) { view.bringIntoView() }

    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(view)
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top, modifier = Modifier.padding(16.dp)) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(20.dp))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)

                if (said != null) {
                    Text(said, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}
