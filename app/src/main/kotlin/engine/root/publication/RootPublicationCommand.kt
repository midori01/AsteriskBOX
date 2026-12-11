// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.publication

import utils.shellQuote

internal object RootPublicationCommand {
    fun buildPreparation(layout: RootRuntimeLayout, clearServiceLogs: Boolean): String = buildString {
        appendLine("set -eu")
        appendLine("[ -x ${layout.boxdPath.shellQuote()} ] || exit 70")
        if (clearServiceLogs) {
            appendLine(
                "for service_log in ${layout.logDirectoryPath.shellQuote()}/* " +
                    "${layout.logDirectoryPath.shellQuote()}/.[!.]* ${layout.logDirectoryPath.shellQuote()}/..?*; do",
            )
            appendLine("  case \"\${service_log##*/}\" in logcat.log|boxd.log|boxd.log.1) continue ;; esac")
            appendLine("  [ -f \"\$service_log\" ] && [ ! -L \"\$service_log\" ] || continue")
            appendLine("  rm -f -- \"\$service_log\" >/dev/null 2>&1 || { printf '%s\\n' \"$RootServiceLogCleanupWarningPrefix\$service_log\" >&2 || :; }")
            appendLine("done")
        }
    }.trimEnd()

    fun buildLaunch(layout: RootRuntimeLayout, idle: Boolean): String = buildString {
        appendLine("set -eu")
        appendLine("command -v nohup >/dev/null 2>&1 || { printf '%s\\n' 'root_start missing_tool=nohup' >&2; exit 70; }")
        appendLine(
            "nohup ${layout.boxdPath.shellQuote()} run --config ${layout.boxdConfigPath.shellQuote()}" +
                (if (idle) " --idle" else "") +
                " </dev/null >/dev/null 2>>${layout.boxdLogPath.shellQuote()} &",
        )
        appendLine("printf '%s\\n' \"\$!\"")
    }.trimEnd()
}

internal const val RootServiceLogCleanupWarningPrefix = "Failed to clear service log: "
