// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.updater

import java.io.File

data class AppUpdateInfo(
    val remoteVersionCode: Int,
    val remoteVersionName: String,
    val commitTitle: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val downloadUrl: String,
    val fileSize: Long = 0L,
    /** Lowercase hex SHA-256 from the release asset `digest`, or empty when GitHub did not provide one. */
    val sha256: String = "",
    val remoteCommit: String = "",
)

internal fun formatBuildLabel(code: Int, commit: String): String =
    if (commit.isEmpty()) "$code" else "$code · ${commit.take(7)}"

sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState
    data class Downloading(val progress: Float, val bytesDownloaded: Long, val totalBytes: Long) : AppUpdateDownloadState
    data class Downloaded(val apkFile: File) : AppUpdateDownloadState
    data class Failed(val error: String) : AppUpdateDownloadState
}
