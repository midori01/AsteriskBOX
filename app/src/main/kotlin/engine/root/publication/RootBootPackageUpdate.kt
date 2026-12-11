// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.publication

import android.content.Context
import java.io.File
import system.AndroidRootShellGateway
import system.ShellExecOptions

/** Only startup.sh embeds the bundled boxd path. The core stays in the app data directory. */
internal suspend fun Context.refreshRootBootPackagePaths() {
    val layout = rootRuntimeLayout()
    val startupFile = File(layout.startupScriptPath)
    if (!File(layout.boxdConfigPath).isFile || !startupFile.isFile) return
    if (startupFile.readText() == RootBootPublicationCommand.buildStartupScript(layout)) return

    val result = AndroidRootShellGateway().exec(
        RootPublicationCommand.buildPreparation(layout, clearServiceLogs = false) + "\n" +
            RootBootPublicationCommand.buildInstallation(layout),
        ShellExecOptions(logFailure = false),
    )
    check(result.errno == 0) { "Failed to refresh boxd boot script" }
}
