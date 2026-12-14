// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.AppState
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalIsWideScreen
import app.LocalNavigator
import app.LocalUpdateAppState
import app.R
import app.SingBoxEndpointState
import app.SupportedSingBoxEndpointTypes
import app.collectAppState
import app.jsonObject
import app.modes.OutboundListSortDefault
import app.navigation.Route
import app.withRemovedManagedOutboundTags
import app.withReplacedManagedTag
import engine.proxy.DiagnosticRedaction
import engine.singbox.config.validateSingBoxRuntimeConfiguration
import features.endpoint.share.DefaultEndpointExportFileName
import features.endpoint.share.EndpointShareAction
import features.endpoint.share.copyEndpointText
import features.endpoint.share.endpointShareJson
import features.endpoint.share.endpointsExportDocument
import features.endpoint.share.writeEndpointShareDocument
import features.endpoint.usecase.importer.EndpointImportPipeline
import features.endpoint.usecase.planEndpointImport
import features.importing.ImportLimitException
import features.importing.ImportOperation
import features.importing.ImportResultDialog
import features.importing.ImportResultPresentation
import features.importing.ImportSource
import features.importing.ImportStage
import features.importing.MaxImportBytes
import features.importing.MaxImportCandidates
import features.importing.importFailureContext
import features.importing.importFailureResultPresentation
import features.importing.readImportUtf8WithinLimit
import features.importing.reportImportFailure
import features.importing.requireImportTextWithinLimit
import features.importing.sanitizeImportErrorPreview
import features.importing.toImportResultPresentation
import features.logs.FailureLogContext
import features.logs.reportFailure
import features.outbound.display.OutboundQrCodeDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.clipboard.getPlainText
import ui.components.AsteriskPinnedConfigApplyLayout
import ui.components.AsteriskScaffold
import ui.components.AsteriskSearchTopAppBar
import ui.components.WarningConfirmDialog
import ui.components.rememberReorderPreview
import ui.components.reorderByIds
import ui.components.singBoxOptionLabel
import ui.layout.pageContentPaddingWithCutout
import ui.layout.pageListPadding
import ui.layout.pageReadableWidth
import ui.theme.AsteriskMotion
import ui.icons.AsteriskIcons as Icons

private enum class EndpointImportMenuLevel {
    MAIN,
    MANUAL,
}

private data class EndpointBatchDeletion(
    val action: EndpointBatchDeleteAction,
    val snapshot: AppState,
    val endpoints: List<SingBoxEndpointState>,
    val replacements: Map<SingBoxEndpointState, String>,
)

internal val EndpointBatchDeleteAction.titleResource: Int
    get() = when (this) {
        EndpointBatchDeleteAction.DUPLICATES -> R.string.endpoint_delete_duplicates
        EndpointBatchDeleteAction.INVALID -> R.string.endpoint_delete_invalid
        EndpointBatchDeleteAction.ALL -> R.string.endpoint_delete_all
    }

private val EndpointBatchDeleteAction.emptyResource: Int
    get() = when (this) {
        EndpointBatchDeleteAction.DUPLICATES -> R.string.endpoint_no_duplicates
        EndpointBatchDeleteAction.INVALID -> R.string.endpoint_no_invalid
        EndpointBatchDeleteAction.ALL -> R.string.endpoint_no_endpoints_to_delete
    }

@Composable
internal fun EndpointListPage(padding: PaddingValues) {
    val stateStore = LocalAppStateStore.current
    val appState by stateStore.collectAppState()
    val updateAppState = LocalUpdateAppState.current
    val navigator = LocalNavigator.current
    val services = LocalAppServices.current
    val isWideScreen = LocalIsWideScreen.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val pingState by services.endpointPingRuntime.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var addMenuExpanded by remember { mutableStateOf(false) }
    var addMenuLevel by remember { mutableStateOf(EndpointImportMenuLevel.MAIN) }
    val manualImportMenuScrollState = rememberScrollState()
    val manualImportMenuHeight = with(LocalDensity.current) {
        endpointImportManualMenuHeightDp(
            windowHeightDp = LocalWindowInfo.current.containerSize.height.toDp().value.toInt(),
        ).dp
    }
    var importing by remember { mutableStateOf(false) }
    var importResultPresentation by remember {
        mutableStateOf<ImportResultPresentation?>(null)
    }
    var qr by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingDelete by remember { mutableStateOf<SingBoxEndpointState?>(null) }
    var pendingBatchDelete by remember { mutableStateOf<EndpointBatchDeletion?>(null) }
    var deletingBatch by remember { mutableStateOf(false) }
    val typeSearchLabels = SupportedSingBoxEndpointTypes.associateWith { type ->
        endpointTypeTitle(type)
    }
    val endpointIndex = remember(appState.endpoints, typeSearchLabels) {
        services.endpointListProjectionCache.build(appState.endpoints, typeSearchLabels)
    }
    val visibleItems = remember(endpointIndex, query, appState.endpointListSort, pingState) {
        endpointIndex.visible(
            query = query,
            sort = appState.endpointListSort,
            pingState = pingState,
        )
    }
    val columns = resolveEndpointListColumns(appState.endpointListLayout, isWideScreen)
    val importFailedMessage = stringResource(R.string.endpoint_import_failed)
    val stateChangedMessage = stringResource(R.string.endpoint_import_state_changed)
    val emptyClipboardMessage = stringResource(R.string.common_clipboard_empty)
    val shareFailedMessage = stringResource(R.string.endpoint_share_failed)
    val noPingTargetsMessage = stringResource(R.string.endpoint_ping_no_targets)
    val exportSuccessMessage = stringResource(R.string.endpoint_export_success)
    val exportFailedMessage = stringResource(R.string.endpoint_export_failed)
    val countEffectsMotion = AsteriskMotion.fastEffects<Float>()

    LaunchedEffect(appState.endpoints) {
        services.endpointPingRuntime.reconcile(appState.endpoints)
    }

    suspend fun importContent(
        content: String,
        source: ImportSource,
        fileName: String? = null,
    ) {
        if (importing) return
        importing = true
        var stage = ImportStage.PARSE
        try {
            val snapshot = stateStore.state.value
            val plan = withContext(Dispatchers.Default) {
                val parsed = if (fileName == null) {
                    EndpointImportPipeline.parseOutcome(content)
                } else {
                    EndpointImportPipeline.parseFileOutcome(content, fileName)
                }
                snapshot.planEndpointImport(parsed)
            }
            if (!plan.committed) {
                importResultPresentation =
                    plan.outcome.toImportResultPresentation(committed = false)
                return
            }
            stage = ImportStage.VALIDATE
            withContext(Dispatchers.IO) {
                validateSingBoxRuntimeConfiguration(
                    context = context,
                    state = plan.state,
                )
            }
            stage = ImportStage.COMMIT
            val committed = stateStore.compareAndSet(snapshot, plan.state)
            if (committed) {
                val presentation =
                    plan.outcome.toImportResultPresentation(committed = true)
                if (presentation.showDialog) {
                    importResultPresentation = presentation
                } else {
                    services.tipNotifier.show(
                        resources.getQuantityString(
                            R.plurals.endpoint_import_success,
                            plan.outcome.accepted.size,
                            plan.outcome.accepted.size,
                        ),
                    )
                }
            } else {
                reportImportFailure(
                    operation = ImportOperation.ENDPOINT,
                    source = source,
                    stage = ImportStage.COMMIT,
                )
                importResultPresentation =
                    importFailureResultPresentation(stateChangedMessage)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            reportImportFailure(
                operation = ImportOperation.ENDPOINT,
                source = source,
                stage = stage,
                error = error,
            )
            val message = if (stage == ImportStage.VALIDATE) {
                resources.getString(
                    R.string.config_import_validation_failed,
                    sanitizeImportErrorPreview(DiagnosticRedaction.startFailureMessage(error)),
                )
            } else importFailedMessage
            importResultPresentation = importFailureResultPresentation(message)
        } finally {
            importing = false
        }
    }

    fun importQrCode() {
        scope.launch {
            try {
                services.qrCodeScanner()
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?.let { importContent(it, ImportSource.QR_CODE) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                services.tipNotifier.showError(
                    error,
                    importFailedMessage,
                    importFailureContext(
                        ImportOperation.ENDPOINT,
                        ImportSource.QR_CODE,
                        ImportStage.READ,
                    ),
                )
            }
        }
    }

    fun importClipboard() {
        scope.launch {
            val content = try {
                clipboard.getPlainText().orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                services.tipNotifier.show(resources.getString(R.string.endpoint_clipboard_read_failed))
                return@launch
            }
            if (content.isBlank()) {
                services.tipNotifier.show(emptyClipboardMessage)
            } else {
                importContent(content, ImportSource.CLIPBOARD)
            }
        }
    }

    fun importFile() {
        scope.launch {
            try {
                val uri = services.importFilePicker() ?: return@launch
                val file = withContext(Dispatchers.IO) { context.readEndpointImportFile(uri) }
                importContent(file.content, ImportSource.FILE, file.displayName)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                services.tipNotifier.showError(
                    error,
                    importFailedMessage,
                    importFailureContext(
                        ImportOperation.ENDPOINT,
                        ImportSource.FILE,
                        ImportStage.READ,
                    ),
                )
            }
        }
    }

    fun pingEndpoints(targets: List<SingBoxEndpointState>) {
        val testable = targets.filter { endpoint ->
            endpointIndex.item(endpoint.id)?.pingHost != null
        }
        if (testable.isEmpty()) {
            scope.launch { services.tipNotifier.show(noPingTargetsMessage) }
            return
        }
        services.endpointPingRuntime.start(testable)
    }

    suspend fun exportPayload(endpoints: List<SingBoxEndpointState>): String? {
        if (endpoints.isEmpty()) {
            services.tipNotifier.show(resources.getString(R.string.endpoint_no_endpoints_to_export))
            return null
        }
        if (endpoints.size > MaxImportCandidates) {
            services.tipNotifier.show(resources.getString(R.string.endpoint_export_limit, MaxImportCandidates))
            return null
        }
        val entries = withContext(Dispatchers.Default) { endpoints.mapNotNull { it.jsonObject() } }
        val skipped = endpoints.size - entries.size
        if (skipped > 0) {
            services.tipNotifier.show(resources.getString(R.string.endpoint_export_skipped, skipped))
            return null
        }
        return try {
            withContext(Dispatchers.Default) {
                requireImportTextWithinLimit(endpointsExportDocument(endpoints, entries))
            }
        } catch (_: ImportLimitException) {
            services.tipNotifier.show(resources.getString(R.string.endpoint_export_size, MaxImportBytes / 1024 / 1024))
            null
        }
    }

    fun copyAllEndpoints() {
        val endpoints = stateStore.state.value.endpoints
        scope.launch {
            val payload = exportPayload(endpoints) ?: return@launch
            clipboard.copyEndpointText(payload, context, services.tipNotifier)
        }
    }

    fun exportAllEndpoints() {
        val endpoints = stateStore.state.value.endpoints
        scope.launch {
            val payload = exportPayload(endpoints) ?: return@launch
            val uri = try {
                services.endpointShareFileCreator(DefaultEndpointExportFileName)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                services.tipNotifier.showError(error, exportFailedMessage)
                return@launch
            } ?: return@launch
            try {
                context.writeEndpointShareDocument(uri, payload)
                services.tipNotifier.show(exportSuccessMessage)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                services.tipNotifier.showError(error, exportFailedMessage)
            }
        }
    }

    AsteriskScaffold(
        topBar = {
            Column {
                AsteriskSearchTopAppBar(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.endpoint_search),
                    title = {
                        Column {
                            Text(stringResource(R.string.endpoint_management))
                            AnimatedContent(
                                targetState = visibleItems.size,
                                transitionSpec = AsteriskMotion.fadeThrough(countEffectsMotion),
                                label = "endpoint-count",
                            ) { count ->
                                Text(
                                    pluralStringResource(R.plurals.endpoint_count, count, count),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = navigator::pop) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                stringResource(R.string.common_back),
                            )
                        }
                    },
                    actions = {
                        Box {
                            IconButton(
                                onClick = {
                                    addMenuLevel = EndpointImportMenuLevel.MAIN
                                    addMenuExpanded = true
                                },
                                enabled = !importing,
                            ) {
                                AnimatedContent(
                                    targetState = importing,
                                    transitionSpec = AsteriskMotion.fadeThrough(countEffectsMotion),
                                    label = "endpoint-import-progress",
                                ) { inProgress ->
                                    if (inProgress) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            Icons.Rounded.Add,
                                            stringResource(R.string.endpoint_add),
                                        )
                                    }
                                }
                            }
                            val menuSpatialMotion = AsteriskMotion.fastSpatial<IntOffset>()
                            val menuSizeMotion = AsteriskMotion.fastSpatial<IntSize>()
                            val menuEffectsMotion = AsteriskMotion.fastEffects<Float>()
                            DropdownMenu(
                                expanded = addMenuExpanded,
                                onDismissRequest = { addMenuExpanded = false },
                                modifier = Modifier.width(EndpointImportMenuWidth),
                            ) {
                                AnimatedContent(
                                    targetState = addMenuLevel,
                                    modifier = Modifier.fillMaxWidth(),
                                    transitionSpec = AsteriskMotion.horizontalSlideFade(
                                        spatialSpec = menuSpatialMotion,
                                        effectsSpec = menuEffectsMotion,
                                        sizeSpec = menuSizeMotion,
                                    ) {
                                        if (targetState == EndpointImportMenuLevel.MAIN) -1 else 1
                                    },
                                    contentAlignment = Alignment.TopStart,
                                    label = "endpoint-import-level",
                                ) { level ->
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        when (level) {
                                            EndpointImportMenuLevel.MAIN -> {
                                                EndpointMenuItem(
                                                    text = stringResource(R.string.outbound_import_qr),
                                                    icon = Icons.Rounded.QrCodeScanner,
                                                    onClick = {
                                                        addMenuExpanded = false
                                                        importQrCode()
                                                    },
                                                )
                                                EndpointMenuItem(
                                                    text = stringResource(R.string.common_import_from_clipboard),
                                                    icon = Icons.Rounded.ContentPaste,
                                                    onClick = {
                                                        addMenuExpanded = false
                                                        importClipboard()
                                                    },
                                                )
                                                EndpointMenuItem(
                                                    text = stringResource(R.string.endpoint_import_file),
                                                    icon = Icons.Rounded.FileDownload,
                                                    onClick = {
                                                        addMenuExpanded = false
                                                        importFile()
                                                    },
                                                )
                                                HorizontalDivider()
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(stringResource(R.string.outbound_import_manual))
                                                    },
                                                    leadingIcon = {
                                                        Icon(Icons.Rounded.EditNote, contentDescription = null)
                                                    },
                                                    trailingIcon = {
                                                        Icon(
                                                            Icons.Rounded.ChevronRight,
                                                            contentDescription = null,
                                                        )
                                                    },
                                                    onClick = {
                                                        scope.launch {
                                                            manualImportMenuScrollState.scrollTo(0)
                                                            addMenuLevel = EndpointImportMenuLevel.MANUAL
                                                        }
                                                    },
                                                )
                                            }

                                            EndpointImportMenuLevel.MANUAL -> {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(max = manualImportMenuHeight),
                                                ) {
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(stringResource(R.string.outbound_import_manual))
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                Icons.Rounded.ChevronLeft,
                                                                contentDescription = null,
                                                            )
                                                        },
                                                        onClick = {
                                                            addMenuLevel = EndpointImportMenuLevel.MAIN
                                                        },
                                                    )
                                                    HorizontalDivider()
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .weight(1f, fill = false)
                                                            .verticalScroll(manualImportMenuScrollState),
                                                    ) {
                                                        SupportedSingBoxEndpointTypes.forEach { type ->
                                                            EndpointMenuItem(
                                                                text = singBoxOptionLabel(
                                                                    endpointTypeTitle(type),
                                                                    type,
                                                                ),
                                                                icon = endpointTypeIcon(type),
                                                                onClick = {
                                                                    addMenuExpanded = false
                                                                    navigator.push(
                                                                        Route.EndpointEdit(type = type),
                                                                    )
                                                                },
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
                        EndpointOptionsMenu(
                            layout = appState.endpointListLayout,
                            sort = appState.endpointListSort,
                            pingRunning = visibleItems.any { item ->
                                item.id in pingState.runningIds
                            },
                            onPing = {
                                pingEndpoints(visibleItems.map(EndpointListItem::endpoint))
                            },
                            onLayoutChange = { layout ->
                                updateAppState { state -> state.copy(endpointListLayout = layout) }
                            },
                            onSortChange = { sort ->
                                updateAppState { state -> state.copy(endpointListSort = sort) }
                            },
                            toolsEnabled = appState.endpoints.isNotEmpty() && !importing && !deletingBatch,
                            onCopyAll = ::copyAllEndpoints,
                            onExportFile = ::exportAllEndpoints,
                            onDeleteEndpoints = { action ->
                                val snapshot = stateStore.state.value
                                val targets = snapshot.endpoints
                                val selectedTags = snapshot.selectorSelections.values.toSet() +
                                    services.singBoxRuntime.state.value.proxies.groups.map { it.now }
                                scope.launch {
                                    val deletion = withContext(Dispatchers.Default) {
                                        val replacements = if (action == EndpointBatchDeleteAction.DUPLICATES) {
                                            duplicateEndpointReplacements(targets, selectedTags)
                                        } else emptyMap()
                                        val deletions = when (action) {
                                            EndpointBatchDeleteAction.DUPLICATES -> replacements.keys.toList()
                                            EndpointBatchDeleteAction.INVALID -> targets.filter(::isInvalidEndpoint)
                                            EndpointBatchDeleteAction.ALL -> targets
                                        }
                                        EndpointBatchDeletion(action, snapshot, deletions, replacements)
                                    }
                                    if (deletion.endpoints.isEmpty()) {
                                        services.tipNotifier.show(resources.getString(action.emptyResource))
                                    } else {
                                        pendingBatchDelete = deletion
                                    }
                                }
                            },
                        )
                    },
                )
            }
        },
    ) { innerPadding ->
        val contentPadding = pageContentPaddingWithCutout(
            innerPadding = innerPadding,
            outerPadding = padding,
            isWideScreen = isWideScreen,
        )
        AsteriskPinnedConfigApplyLayout(
            visible = appState.pendingConfigRestart,
            contentPadding = contentPadding,
            modifier = Modifier.pageReadableWidth(),
        ) { adjustedContentPadding ->
            val listContentPadding = pageListPadding(
                contentPadding = adjustedContentPadding,
                bottomExtra = EndpointListBaseBottomExtraDp.dp,
            )
            val reorderEnabled = appState.endpointListSort == OutboundListSortDefault &&
                query.isBlank() &&
                appState.endpoints.size > 1
            val preview = rememberReorderPreview(
                items = visibleItems,
                key = EndpointListItem::id,
                enabled = reorderEnabled,
            ) { ids ->
                updateAppState { state ->
                    state.copy(endpoints = state.endpoints.reorderByIds(ids, SingBoxEndpointState::id))
                }
                true
            }
            EndpointListContent(
                endpoints = preview.items,
                contentPadding = listContentPadding,
                dragScrollThresholdBottomPadding = pageListPadding(adjustedContentPadding).calculateBottomPadding(),
                hasQuery = query.isNotBlank(),
                columns = columns,
                reorderEnabled = reorderEnabled,
                pingState = pingState,
                onMove = preview.onMove,
                onDragStarted = preview.onDragStarted,
                onDragStopped = preview.onDragStopped,
                onEdit = { endpoint ->
                    navigator.push(Route.EndpointEdit(endpointId = endpoint.id))
                },
                onShare = { endpoint, action, shareUrl ->
                    val title = endpoint.remarks.ifBlank { typeSearchLabels[endpoint.type] ?: endpoint.type }
                    when (action) {
                        EndpointShareAction.QR_CODE -> {
                            shareUrl?.let { qr = title to it }
                        }

                        EndpointShareAction.URL -> {
                            shareUrl?.let { url ->
                                scope.launch {
                                    clipboard.copyEndpointText(url, context, services.tipNotifier)
                                }
                            }
                        }

                        EndpointShareAction.QR_JSON -> {
                            runCatching { endpointShareJson(endpoint.json, compact = true) }
                                .onSuccess { payload -> qr = title to payload }
                                .onFailure { error ->
                                    scope.launch {
                                        services.tipNotifier.showError(
                                            error,
                                            shareFailedMessage,
                                            FailureLogContext(operation = "endpoint_share_qr_json"),
                                        )
                                    }
                                }
                        }

                        EndpointShareAction.JSON -> {
                            scope.launch {
                                runCatching { endpointShareJson(endpoint.json) }
                                    .onSuccess { payload ->
                                        clipboard.copyEndpointText(payload, context, services.tipNotifier)
                                    }
                                    .onFailure { error ->
                                        services.tipNotifier.showError(
                                            error,
                                            shareFailedMessage,
                                            FailureLogContext(operation = "endpoint_share_json"),
                                        )
                                    }
                            }
                        }
                    }
                },
                onPing = { endpoint -> pingEndpoints(listOf(endpoint)) },
                onDelete = { pendingDelete = it },
            )
        }
    }

    qr?.let { (title, url) ->
        OutboundQrCodeDialog(title, url) { qr = null }
    }

    WarningConfirmDialog(
        show = pendingDelete != null,
        title = stringResource(R.string.endpoint_delete_title),
        summary = stringResource(
            R.string.endpoint_delete_message,
            pendingDelete?.remarks?.ifBlank {
                pendingDelete?.type?.let(typeSearchLabels::get).orEmpty()
            }.orEmpty(),
        ),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_delete),
        onDismissRequest = { pendingDelete = null },
        onConfirm = {
            val endpointId = pendingDelete?.id
            if (endpointId != null) {
                updateAppState { state ->
                    val removed = state.endpoints.firstOrNull { endpoint -> endpoint.id == endpointId }
                    state.copy(
                        endpoints = state.endpoints.filterNot { endpoint -> endpoint.id == endpointId },
                    ).withRemovedManagedOutboundTags(setOfNotNull(removed?.tag))
                }
            }
            pendingDelete = null
        },
    )

    pendingBatchDelete?.let { deletion ->
        WarningConfirmDialog(
            show = true,
            title = stringResource(deletion.action.titleResource),
            summary = pluralStringResource(
                R.plurals.endpoint_batch_delete_message,
                deletion.endpoints.size,
                deletion.endpoints.size,
            ),
            dismissText = stringResource(R.string.common_cancel),
            confirmText = stringResource(R.string.common_delete),
            onDismissRequest = { if (!deletingBatch) pendingBatchDelete = null },
            onConfirm = {
                if (!deletingBatch) {
                    deletingBatch = true
                    scope.launch {
                        try {
                            val candidateState = withContext(Dispatchers.Default) {
                                val remapped = deletion.replacements.entries.fold(deletion.snapshot) { state, (row, tag) ->
                                    state.withReplacedManagedTag(row.tag, tag)
                                }
                                val removedTags = deletion.endpoints.mapTo(mutableSetOf()) { it.tag }
                                remapped.copy(
                                    endpoints = remapped.endpoints.filterNot { it.tag in removedTags },
                                ).withRemovedManagedOutboundTags(removedTags)
                            }
                            val committed = stateStore.compareAndSet(deletion.snapshot, candidateState)
                            if (committed) {
                                services.tipNotifier.show(
                                    resources.getQuantityString(
                                        R.plurals.endpoint_deleted_count,
                                        deletion.endpoints.size,
                                        deletion.endpoints.size,
                                    ),
                                )
                            } else {
                                reportFailure(
                                    FailureLogContext(
                                        operation = "endpoint_batch_delete",
                                        stage = "commit",
                                    ),
                                )
                                services.tipNotifier.show(resources.getString(R.string.endpoint_state_changed))
                            }
                        } finally {
                            pendingBatchDelete = null
                            deletingBatch = false
                        }
                    }
                }
            },
            busy = deletingBatch,
        )
    }

    importResultPresentation?.let { presentation ->
        ImportResultDialog(
            presentation = presentation,
            onDismissRequest = { importResultPresentation = null },
        )
    }
}

private val EndpointImportMenuWidth = 224.dp

private const val EndpointImportManualMenuMaxHeightDp = 500
private const val EndpointImportMenuVerticalChromeDp = 2 * (48 + 8)

private fun endpointImportManualMenuHeightDp(windowHeightDp: Int): Int =
    minOf(
        EndpointImportManualMenuMaxHeightDp,
        (windowHeightDp - EndpointImportMenuVerticalChromeDp).coerceAtLeast(0),
    )

private data class EndpointImportFile(
    val content: String,
    val displayName: String?,
)

private fun Context.readEndpointImportFile(uri: Uri): EndpointImportFile {
    val displayName = runCatching {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
    }.getOrNull()
        ?.takeIf(String::isNotBlank)
        ?: uri.lastPathSegment
    val content = contentResolver.openInputStream(uri)?.use { input ->
        input.readImportUtf8WithinLimit()
    } ?: throw IllegalArgumentException()
    return EndpointImportFile(content, displayName)
}
