package features.importing.config

import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.LocalAppServices
import app.LocalAppStateStore
import app.R
import engine.singbox.config.parseSingBoxJson
import engine.singbox.config.validateSingBoxRuntimeConfiguration
import features.importing.ImportLimitException
import features.importing.ImportOperation
import features.importing.ImportSource
import features.importing.ImportStage
import features.importing.readImportUtf8WithinLimit
import features.importing.reportImportFailure
import features.importing.requireImportSizeWithinLimit
import features.importing.sanitizeImportErrorPreview
import features.outbound.usecase.importer.singBoxOutboundConfigFormatter
import features.resources.resourceFileUpdateOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import ui.clipboard.ClipboardImportMode
import ui.components.AsteriskActionButton
import ui.components.AsteriskCancelButton
import ui.components.ImportModeDialog
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun rememberSingBoxConfigImport(): () -> Unit {
    val context = LocalContext.current
    val stateStore = LocalAppStateStore.current
    val services = LocalAppServices.current
    val scope = rememberCoroutineScope()
    val fallbackName = stringResource(R.string.config_import_group_name)
    var document by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var plan by remember { mutableStateOf<ConfigImportPlan?>(null) }
    var replace by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun fail(stage: ImportStage, error: Throwable? = null) {
        reportImportFailure(
            ImportOperation.CONFIGURATION, ImportSource.FILE, stage,
            error.takeIf { stage == ImportStage.VALIDATE },
        )
        val detail = error?.message.orEmpty()
        failure = when {
            error is ImportLimitException -> context.getString(R.string.config_import_limit)
            stage == ImportStage.COMMIT && error == null -> context.getString(R.string.config_import_conflict)
            stage == ImportStage.VALIDATE && detail.isNotBlank() -> context.getString(
                R.string.config_import_validation_failed, sanitizeImportErrorPreview(detail),
            )
            else -> context.getString(R.string.config_import_failed)
        }
    }

    fun pick() {
        busy = true
        scope.launch {
            var stage = ImportStage.READ
            try {
                val uri = services.importFilePicker()
                if (uri != null) {
                    val (name, content) = withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                        val displayName = resolver.query(uri, columns, null, null, null)?.use { cursor ->
                            if (!cursor.moveToFirst()) return@use null
                            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (size >= 0 && !cursor.isNull(size)) requireImportSizeWithinLimit(cursor.getLong(size))
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (index >= 0) cursor.getString(index) else null
                        }.orEmpty()
                        val text = resolver.openInputStream(uri)?.use { it.readImportUtf8WithinLimit() }
                            ?: error(context.getString(R.string.config_import_failed))
                        displayName to text
                    }
                    stage = ImportStage.PARSE
                    document = name to withContext(Dispatchers.Default) { parseSingBoxJson(content) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(stage, error)
            } finally {
                busy = false
            }
        }
    }
    ImportModeDialog(
        show = document != null && plan == null && !busy && failure == null,
        title = stringResource(R.string.config_import_title),
        message = stringResource(R.string.config_import_modes),
        onDismissRequest = { document = null },
        onModeSelected = { mode ->
            if (busy) return@ImportModeDialog
            val (name, root) = document ?: return@ImportModeDialog
            replace = mode == ClipboardImportMode.Replace
            busy = true
            scope.launch {
                try {
                    val snapshot = stateStore.state.value
                    val formatter = context.singBoxOutboundConfigFormatter()
                    plan = withContext(Dispatchers.Default) {
                        SingBoxConfigImporter(snapshot, replace).plan(root, name, fallbackName, formatter)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    document = null
                    fail(ImportStage.PARSE, error)
                } finally {
                    busy = false
                }
            }
        },
    )

    plan?.let { preview ->
        ConfigImportPreview(
            plan = preview,
            replace = replace,
            busy = busy,
            failure = failure,
            onDismiss = {
                plan = null
                document = null
                failure = null
            },
            onImport = commit@{
                if (busy) return@commit
                busy = true
                failure = null
                scope.launch {
                    var stage = ImportStage.VALIDATE
                    try {
                        withContext(Dispatchers.IO) {
                            validateSingBoxRuntimeConfiguration(context, preview.state)
                        }
                        stage = ImportStage.COMMIT
                        withContext(NonCancellable) {
                            val committed = stateStore.commitPreparedAndAwaitPersistence(preview.snapshot, preview.state)
                                .getOrThrow()
                            if (!committed) {
                                fail(stage)
                                return@withContext
                            }
                            plan = null
                            document = null
                            services.appScope.launch {
                                services.tipNotifier.show(context.getString(R.string.config_import_success))
                                if (preview.newFiles.isNotEmpty()) {
                                    try {
                                        val current = stateStore.state.value
                                        services.resourceFileUseCase.updateCustomBatch(
                                            preview.newFiles.filter(current.customResourceFiles::contains),
                                            current.resourceFileUpdateOptions(),
                                            current.customResourceFiles,
                                        )
                                        services.tipNotifier.show(context.getString(R.string.config_import_downloaded))
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        reportImportFailure(ImportOperation.CONFIGURATION, ImportSource.FILE, ImportStage.DOWNLOAD)
                                        services.tipNotifier.show(context.getString(R.string.config_import_download_failed))
                                    }
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        fail(stage, error)
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
    failure?.takeIf { plan == null }?.let { message ->
        AlertDialog(
            onDismissRequest = { failure = null },
            title = { Text(stringResource(R.string.config_import_title)) },
            text = { Text(message) },
            confirmButton = { AsteriskCancelButton(onClick = { failure = null }) },
        )
    }
    return {
        if (!busy && document == null && plan == null && failure == null) {
            pick()
        }
    }
}

@Composable
private fun ConfigImportPreview(
    plan: ConfigImportPlan,
    replace: Boolean,
    busy: Boolean,
    failure: String?,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.config_import_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(if (replace) R.string.common_replace_existing else R.string.config_import_append))
                Text(stringResource(R.string.config_import_counts, *plan.counts.toTypedArray()))
                ConfigIssueGroup.entries.forEach { group ->
                    val issues = plan.issues[group].orEmpty()
                    if (issues.isNotEmpty()) {
                        Text(stringResource(group.title), style = MaterialTheme.typography.titleSmall)
                        issues.take(12).forEach { issue ->
                            Text(stringResource(issue.message, *issue.arguments.toTypedArray()))
                        }
                        val remaining = (plan.omitted[group] ?: 0) + (issues.size - 12).coerceAtLeast(0)
                        if (remaining > 0) Text(stringResource(R.string.config_import_more, remaining))
                    }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            AsteriskActionButton(
                text = stringResource(R.string.config_import_confirm),
                icon = Icons.Rounded.FileDownload,
                enabled = plan.state != plan.snapshot && failure == null,
                loading = busy,
                onClick = onImport,
            )
        },
        dismissButton = { AsteriskCancelButton(enabled = !busy, onClick = onDismiss) },
    )
}
