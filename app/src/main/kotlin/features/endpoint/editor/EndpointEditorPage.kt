// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalIsWideScreen
import app.LocalNavigator
import app.R
import app.SingBoxEndpointState
import app.SupportedSingBoxEndpointTypes
import app.collectAppState
import app.currentManagedTagsByIdentity
import app.managedTagIdentityOrNull
import app.selectableDetourOutbounds
import engine.proxy.DiagnosticRedaction
import engine.singbox.config.validateSingBoxRuntimeConfiguration
import features.dns.dnsServerTypeLabel
import features.endpoint.list.endpointTypeTitle
import features.endpoint.share.copyEndpointText
import features.endpoint.share.endpointShareJson
import features.importing.sanitizeImportErrorPreview
import features.logs.FailureLogContext
import features.logs.reportFailure
import features.outbound.editor.EditorSectionCard
import features.singbox.JsonCodeEditor
import features.singbox.SingBoxCodeEditorState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.withContext
import ui.components.AsteriskAlertDialog
import ui.components.AsteriskCodeActionButton
import ui.components.AsteriskCodeSearchHost
import ui.components.EditorPageScaffold
import ui.components.TrackTopBarScroll
import ui.components.localizedLabel
import ui.components.rememberAsteriskCodeSearchState
import ui.layout.CodeEditorFocusLayout
import ui.layout.EditorListItem
import ui.layout.EditorListPane
import ui.layout.codeEditorFocusFade
import ui.layout.pageReadableWidth
import ui.layout.rememberCodeEditorFocusState
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun EndpointEditorPage(
    padding: PaddingValues,
    endpointId: Int,
    initialType: String,
    draftRemarks: String,
) {
    val stateStore = LocalAppStateStore.current
    val appState = stateStore.collectAppState().value
    val navigator = LocalNavigator.current
    val services = LocalAppServices.current
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val isWideScreen = LocalIsWideScreen.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var activeEndpointId by rememberSaveable(endpointId) { mutableIntStateOf(endpointId) }
    val stored = appState.endpoints.firstOrNull { it.id == activeEndpointId }
    var editing by remember(activeEndpointId) { mutableStateOf(stored) }
    var revisionConflict by remember(activeEndpointId) { mutableStateOf(false) }
    val type = editing?.type ?: initialType.takeIf { it in SupportedSingBoxEndpointTypes }
        ?: SupportedSingBoxEndpointTypes.first()
    val typeTitle = endpointTypeTitle(type)
    val initialRemarks = editing?.remarks ?: draftRemarks
    var remarks by remember(activeEndpointId, editing, initialRemarks) {
        mutableStateOf(initialRemarks)
    }
    val detourChoices = selectableDetourOutbounds(
        state = appState,
        excludedTag = editing?.tag.orEmpty(),
        includeGlobalSelector = true,
    )
    val detourValues = listOf("") + detourChoices.map { choice -> choice.tag }
    val detourLabels = listOf(stringResource(R.string.common_not_specified)) +
        detourChoices.map { choice -> choice.localizedLabel() }
    val dnsResolverValues = listOf("") + appState.dnsServers.map { server -> server.tag }
    val dnsResolverLabels = listOf(stringResource(R.string.common_not_specified)) +
        appState.dnsServers.map { server ->
            server.remarks.ifBlank { dnsServerTypeLabel(server.type) }
        }
    val initialDocument = remember(activeEndpointId, editing) {
        runCatching { EndpointEditorDocument.parse(editing?.json ?: newEndpointJson(type)) }
            .getOrNull()?.takeIf { it.type == type }
    }
    val initialJson = remember(activeEndpointId, editing) {
        initialDocument?.json() ?: editing?.json.orEmpty()
    }
    var document by remember(activeEndpointId, editing) { mutableStateOf(initialDocument) }
    var jsonMode by remember(activeEndpointId, editing) { mutableStateOf(initialDocument == null) }
    var saveAttempt by remember(activeEndpointId, editing) { mutableIntStateOf(0) }
    var pendingSwitchId by remember { mutableStateOf<Int?>(null) }
    val editorState = remember(activeEndpointId, editing) { SingBoxCodeEditorState(initialJson) }
    var formRevision by remember(activeEndpointId, editing) { mutableIntStateOf(0) }
    val currentJson = if (jsonMode) remember(editorState, editorState.documentVersion) {
        editorState.snapshotText()
    } else null
    val dirty = remarks != initialRemarks ||
        if (jsonMode) currentJson != initialJson else document?.root != initialDocument?.root
    LaunchedEffect(stored, dirty) {
        if (!dirty) editing = stored
    }
    val parsedJson = remember(currentJson, jsonMode, type) {
        if (currentJson != null) runCatching { EndpointEditorDocument.parse(currentJson, keepTag = true) }.getOrNull()?.takeIf { it.type == type }
        else null
    }
    val activeDocument = if (jsonMode) parsedJson else document
    val candidate = remember(activeDocument, detourValues, dnsResolverValues) {
        activeDocument?.let { draft ->
            val tags = appState.currentManagedTagsByIdentity()
            var updated = draft
            for (field in listOf("detour", "domain_resolver", "inner_domain_resolver")) {
                val path = if (draft[field] is JsonObject) "$field.server" else field
                val tag = draft.text(path)
                val current = managedTagIdentityOrNull(tag)?.let(tags::get)
                if (current != null && current != tag) updated = updated.set(path, JsonPrimitive(current))
            }
            updated
        }
    }
    val errors = if (saveAttempt > 0 && candidate != null) {
        remember(candidate, detourValues, dnsResolverValues) {
            candidate.validate(detourValues, dnsResolverValues)
        }
    } else emptyMap()
    var saving by remember(activeEndpointId) { mutableStateOf(false) }
    val missing = activeEndpointId != 0 && stored == null
    val invalidJsonMessage = stringResource(R.string.endpoint_editor_json_invalid)
    val formatJsonContentDescription = stringResource(R.string.endpoint_editor_format_json)
    val codeSearch = rememberAsteriskCodeSearchState()
    val editorFocus = rememberCodeEditorFocusState(
        editorFocused = editorState.isFocused,
        clearEditorFocus = editorState::clearFocus,
        searchActive = codeSearch.active,
        backEnabled = !saving,
    )
    val showProperties = !editorFocus.expanded

    fun formatCurrentJson() {
        runCatching {
            formatEndpointJson(editorState.snapshotText())
        }.onSuccess { formatted ->
            editorState.replaceText(formatted)
        }.onFailure {
            scope.launch { services.tipNotifier.show(invalidJsonMessage) }
        }
    }

    fun switchTo(targetId: Int) {
        pendingSwitchId = null
        focusManager.clearFocus(force = true)
        activeEndpointId = targetId
    }

    fun save(switchTargetId: Int? = null, keepMine: Boolean = false) {
        if (saving) return
        if (!keepMine && stored != editing) {
            revisionConflict = true
            return
        }
        pendingSwitchId = null
        if (candidate == null) {
            scope.launch { services.tipNotifier.show(invalidJsonMessage) }
            return
        }
        saveAttempt++
        val validation = candidate.validate(detourValues, dnsResolverValues)
        if (validation.isNotEmpty()) {
            val (path, error) = validation.entries.first()
            scope.launch { services.tipNotifier.show(error.localized(context, type, path)) }
            return
        }
        val savedRemarks = remarks.trim()
        saving = true
        scope.launch {
            try {
                val id = stored?.id ?: appState.nextEndpointId
                val saved = SingBoxEndpointState(
                    id = id,
                    type = type,
                    remarks = savedRemarks,
                    json = endpointJsonForStorage(id, type, savedRemarks, candidate.json()),
                )
                val candidateState = if (stored == null) {
                    appState.copy(endpoints = appState.endpoints + saved, nextEndpointId = id + 1)
                } else {
                    appState.copy(endpoints = appState.endpoints.map { if (it.id == id) saved else it })
                }
                withContext(Dispatchers.IO) {
                    validateSingBoxRuntimeConfiguration(context, candidateState)
                }
                if (stateStore.compareAndSet(appState, candidateState)) {
                    if (switchTargetId == null) navigator.pop() else switchTo(switchTargetId)
                } else {
                    reportFailure(
                        FailureLogContext(
                            operation = "endpoint_save",
                            stage = "commit",
                        ),
                    )
                    services.tipNotifier.show(context.getString(R.string.endpoint_state_changed))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                services.tipNotifier.showError(
                    error,
                    context.getString(
                        R.string.config_import_validation_failed,
                        sanitizeImportErrorPreview(DiagnosticRedaction.startFailureMessage(error)),
                    ),
                    FailureLogContext(operation = "endpoint_save"),
                )
            } finally {
                saving = false
            }
        }
    }

    val identity: @Composable () -> Unit = {
        EditorSectionCard(
            title = stringResource(R.string.outbound_editor_section_identity),
            description = stringResource(R.string.endpoint_editor_identity_summary),
        ) {
            OutlinedTextField(
                value = remarks,
                onValueChange = { remarks = it },
                enabled = !saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                label = { Text(stringResource(R.string.common_remarks)) },
                singleLine = true,
                shape = AsteriskShapeTokens.InnerContainer,
            )
            val draft = activeDocument ?: EndpointEditorDocument(JsonObject(emptyMap()))
            val resolver = if (draft["domain_resolver"] is JsonObject) "domain_resolver.server" else "domain_resolver"
            endpointSections(type).flatMap { it.fields }.filter { it.path == "detour" || it.path == resolver }.forEach { field ->
                EndpointEditorField(
                    field, draft, saveAttempt, null, errors,
                    if (field.path == "detour") EndpointChoices(detourValues, detourLabels)
                    else EndpointChoices(dnsResolverValues, dnsResolverLabels),
                    !saving && activeDocument != null,
                ) { updated ->
                    if (jsonMode) editorState.replaceText(updated.json()) else document = updated
                }
            }
        }
    }

    AsteriskCodeSearchHost(
        state = codeSearch,
        modifier = Modifier.fillMaxSize(),
        enabled = jsonMode && !missing && !saving,
        editorTools = { searchButton ->
            searchButton()
            AsteriskCodeActionButton(
                icon = Icons.Rounded.AutoFixHigh,
                label = formatJsonContentDescription,
                onClick = ::formatCurrentJson,
            )
        },
    ) { _, editorModifier ->
        EditorPageScaffold(
            outerPadding = padding,
            isWideScreen = isWideScreen,
            topExtra = 0.dp,
            title = {
                Column {
                    Text(
                        stringResource(
                            if (editing == null) {
                                R.string.endpoint_editor_add
                            } else {
                                R.string.endpoint_editor_edit
                            },
                        ),
                    )
                    Text(
                        typeTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            saving = saving,
            saveEnabled = !missing,
            onBack = {
                when {
                    codeSearch.active -> codeSearch.close()
                    editorFocus.expanded -> editorFocus.exit()
                    else -> navigator.pop()
                }
            },
            onSave = { save() },
            actions = {
                AsteriskCodeActionButton(
                    icon = Icons.Rounded.ContentCopy,
                    label = stringResource(R.string.common_copy),
                    onClick = {
                        scope.launch {
                            val payload = runCatching {
                                endpointShareJson(currentJson ?: requireNotNull(document).json())
                            }.getOrElse {
                                services.tipNotifier.show(invalidJsonMessage)
                                return@launch
                            }
                            clipboard.copyEndpointText(payload, context, services.tipNotifier)
                        }
                    },
                    enabled = !missing && !saving,
                )
                AsteriskCodeActionButton(
                    icon = if (jsonMode) Icons.Rounded.Tune else Icons.Rounded.DataObject,
                    label = stringResource(if (jsonMode) R.string.endpoint_edit_form else R.string.endpoint_edit_json),
                    enabled = !missing && !saving && (!jsonMode || parsedJson != null),
                    onClick = {
                        if (jsonMode) {
                            parsedJson?.let {
                                document = it
                                formRevision++
                                codeSearch.close()
                                editorFocus.exit()
                                jsonMode = false
                            }
                        } else {
                            focusManager.clearFocus(force = true)
                            editorState.replaceText(requireNotNull(document).json())
                            jsonMode = true
                        }
                    },
                )
            },
        ) { contentPadding ->
            EditorListPane(
                padding = contentPadding,
                title = stringResource(R.string.endpoint_management),
                entries = appState.endpoints.map { endpoint ->
                    EditorListItem(endpoint.id, endpoint.remarks.ifBlank {
                        endpointTypeTitle(endpoint.type)
                    })
                },
                selectedId = activeEndpointId,
                selectionEnabled = !missing && !saving,
                onSelect = { selectedId ->
                    if (selectedId != activeEndpointId) {
                        if (dirty) pendingSwitchId = selectedId
                        else switchTo(selectedId)
                    }
                },
                show = showProperties && (!jsonMode || LocalDensity.current.fontScale <= 1.3f),
                animateFocusLayout = true,
            ) {
                key(activeEndpointId) {
                    val formScrollState = rememberScrollState()
                    TrackTopBarScroll { !jsonMode && formScrollState.canScrollBackward }
                    if (missing) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(contentPadding),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.endpoint_editor_missing),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Crossfade(jsonMode, animationSpec = AsteriskMotion.contentFade(), label = "endpoint-mode") { code ->
                            if (!code && document != null) key(initialDocument, formRevision) {
                                Column(
                                    modifier = Modifier
                                        .pageReadableWidth(maxWidth = 800.dp)
                                        .verticalScroll(formScrollState)
                                        .padding(contentPadding)
                                        .consumeWindowInsets(contentPadding),
                                ) {
                                    identity()
                                    EndpointForm(
                                        document = requireNotNull(document),
                                        saveAttempt = saveAttempt,
                                        errors = errors,
                                        resolvers = EndpointChoices(dnsResolverValues, dnsResolverLabels),
                                        enabled = !saving,
                                        revealInsets = contentPadding,
                                        onChange = { document = it },
                                    )
                                }
                            } else {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(contentPadding)
                                        .consumeWindowInsets(contentPadding),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    val focusProgress by animateFloatAsState(
                                        targetValue = if (editorFocus.expanded) 1f else 0f,
                                        animationSpec = codeEditorFocusFade(),
                                        label = "endpoint-editor-width",
                                    )
                                    val normalWidth = minOf(maxWidth, 800.dp)
                                    val editorWidth = normalWidth + (maxWidth - normalWidth) * focusProgress
                                    CodeEditorFocusLayout(
                                        expanded = editorFocus.expanded,
                                        modifier = Modifier.width(editorWidth).fillMaxHeight(),
                                        supportingContent = {
                                            identity()
                                            if (jsonMode && parsedJson == null) {
                                                Text(
                                                    invalidJsonMessage,
                                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                            Spacer(Modifier.height(14.dp))
                                            Text(
                                                stringResource(R.string.endpoint_editor_json),
                                                style = MaterialTheme.typography.titleMedium,
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            )
                                            Text(
                                                stringResource(R.string.endpoint_editor_json_summary),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                                            )
                                        },
                                    ) { modifier ->
                                        JsonCodeEditor(
                                            state = editorState,
                                            readOnly = saving,
                                            modifier = modifier.then(editorModifier),
                                            searchState = codeSearch,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (revisionConflict && !missing) {
        AlertDialog(
            onDismissRequest = { revisionConflict = false },
            title = { Text(stringResource(R.string.endpoint_revision_title)) },
            text = { Text(stringResource(R.string.endpoint_revision_message)) },
            confirmButton = {
                TextButton(onClick = {
                    revisionConflict = false
                    editing = stored
                    pendingSwitchId = null
                }) { Text(stringResource(R.string.endpoint_reload)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    revisionConflict = false
                    save(pendingSwitchId, keepMine = true)
                }) { Text(stringResource(R.string.endpoint_keep_mine)) }
            },
        )
    } else pendingSwitchId?.let { targetId ->
        AsteriskAlertDialog(
            onDismissRequest = { if (!saving) pendingSwitchId = null },
            dismissible = !saving,
            title = stringResource(R.string.editor_switch_unsaved_title),
            text = { Text(stringResource(R.string.editor_switch_unsaved_message)) },
            confirmButton = {
                TextButton(onClick = { save(targetId) }, enabled = !saving) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSwitchId = null }, enabled = !saving) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            alternativeButton = {
                TextButton(
                    onClick = {
                        switchTo(targetId)
                    },
                    enabled = !saving,
                ) {
                    Text(
                        stringResource(R.string.editor_switch_discard),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
    }
}
