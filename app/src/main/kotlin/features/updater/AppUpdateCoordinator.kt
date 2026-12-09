// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.updater

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import app.ProjectInfo
import app.R
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object AppUpdateCoordinator {
    var isChecking by mutableStateOf(false)
        private set

    var isSheetVisible by mutableStateOf(false)

    var updateInfo by mutableStateOf<AppUpdateInfo?>(null)
        private set

    var downloadState by mutableStateOf<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
        private set

    // Application-scoped supervisor scope ensures active downloads survive screen navigation and tab switches
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null

    // Version already presented in this process; automatic checks don't re-open it after a dismiss.
    private var presentedVersion = ""
    private var nextAutoCheckMillis = 0L

    fun checkForUpdate(
        context: Context,
        manual: Boolean = true,
    ) {
        // Work outlives the caller's screen; never hold an Activity.
        val context = context.applicationContext
        if (isChecking || downloadState is AppUpdateDownloadState.Downloading) return
        if (!manual && SystemClock.elapsedRealtime() < nextAutoCheckMillis) return
        isChecking = true
        if (manual) {
            isSheetVisible = false
            Toast.makeText(context, context.getString(R.string.update_checking), Toast.LENGTH_SHORT).show()
        }
        scope.launch {
            val result = AppUpdateRepository.checkForUpdate(
                context = context,
                forceRefresh = manual,
            )
            isChecking = false
            result.onSuccess { info ->
                nextAutoCheckMillis = SystemClock.elapsedRealtime() + info.checkIntervalMillis()
                val current = updateInfo
                if (!manual && current != null && isSheetVisible &&
                    (info == null || info.remoteVersionCode < current.remoteVersionCode ||
                        (info.remoteVersionCode == current.remoteVersionCode &&
                            info.remoteCommit == current.remoteCommit && info.sha256 == current.sha256))
                ) return@onSuccess
                if (info != updateInfo || downloadState !is AppUpdateDownloadState.Downloaded) {
                    downloadState = AppUpdateDownloadState.Idle
                }
                updateInfo = info
                if (info != null) {
                    val version = "${info.remoteVersionCode}:${info.remoteCommit}:${info.sha256}"
                    if (manual || version != presentedVersion) {
                        presentedVersion = version
                        isSheetVisible = true
                    }
                } else if (manual) {
                    val buildLabel = formatBuildLabel(ProjectInfo.VERSION_CODE, ProjectInfo.COMMIT_HASH)
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.update_already_latest,
                            "v${ProjectInfo.VERSION_NAME} ($buildLabel)",
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }.onFailure { error ->
                nextAutoCheckMillis = SystemClock.elapsedRealtime() + 60_000L
                if (manual) {
                    val msg = error.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: error::class.simpleName
                        ?: "Network error"
                    Toast.makeText(
                        context,
                        context.getString(R.string.update_check_failed, msg),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    fun startDownload(context: Context) {
        val context = context.applicationContext
        val info = updateInfo ?: return
        if (isChecking || downloadState is AppUpdateDownloadState.Downloading) return

        downloadState = AppUpdateDownloadState.Downloading(0f, 0L, info.fileSize)
        downloadJob?.cancel()
        downloadJob = scope.launch {
            val result = AppUpdateRepository.downloadUpdate(context, info) { progress, bytes, total ->
                downloadState = AppUpdateDownloadState.Downloading(progress, bytes, total)
            }
            result.onSuccess { file ->
                downloadState = AppUpdateDownloadState.Downloaded(file)
                install(context, file)
            }.onFailure { error ->
                downloadState = AppUpdateDownloadState.Failed(error.localizedMessage ?: "Download failed")
            }
        }
    }

    fun install(context: Context, file: File? = null) {
        val target = file ?: (downloadState as? AppUpdateDownloadState.Downloaded)?.apkFile ?: return
        AppUpdateRepository.installApk(context, target)
    }

    fun dismiss() {
        isSheetVisible = false
    }

    fun show() {
        if (updateInfo != null) {
            isSheetVisible = true
        }
    }
}

/**
 * Global update bottom sheet host mounted at app content level.
 * Automatically displays the update sheet whenever [AppUpdateCoordinator.isSheetVisible] is true.
 */
@Composable
fun AppUpdateHost() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    AppUpdateBottomSheet(
        show = AppUpdateCoordinator.isSheetVisible,
        updateInfo = AppUpdateCoordinator.updateInfo,
        downloadState = AppUpdateCoordinator.downloadState,
        onDismissRequest = { AppUpdateCoordinator.dismiss() },
        onStartDownload = { AppUpdateCoordinator.startDownload(context) },
        onInstall = { file -> AppUpdateCoordinator.install(context, file) },
        onOpenInBrowser = { url -> uriHandler.openUri(url) },
    )
}
