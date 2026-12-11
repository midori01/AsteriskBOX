// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.runtime

enum class RootRequestedAction(val wireValue: String) {
    OrdinaryStart("ordinary_start"),
    Restart("restart"),
    StopOwn("stop_own"),
    Toggle("toggle"),
    BootRefresh("boot_refresh"),
}

enum class RootFailureKind(val wireValue: String) {
    StartFailure("start_failure"),
    InternalFailure("internal_failure"),
}

sealed interface RootOperationResult {
    data class Failure(val kind: RootFailureKind) : RootOperationResult
}

data class RootOperationLogRecord(
    val code: String,
    val action: RootRequestedAction,
) {
    fun asLogMessage(): String =
        "root_result code=$code action=${action.wireValue}"
}

fun RootOperationResult.toSanitizedLogRecord(
    requestedAction: RootRequestedAction,
): RootOperationLogRecord = when (this) {
    is RootOperationResult.Failure -> RootOperationLogRecord(
        code = kind.wireValue,
        action = requestedAction,
    )
}

fun RootOperationResult.toAppLogMessage(
    requestedAction: RootRequestedAction,
): String = toSanitizedLogRecord(requestedAction).asLogMessage()
