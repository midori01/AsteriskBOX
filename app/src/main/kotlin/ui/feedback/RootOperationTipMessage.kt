// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.feedback

import android.content.Context
import app.R
import engine.root.runtime.RootOperationBlockedException
import engine.root.runtime.RootOperationResult
import engine.root.runtime.RootRuntimeBusyException
import engine.root.runtime.RootRuntimeConflictException
import engine.root.runtime.model.RootRuntimeOwner

internal fun RootRuntimeOwner.productName(): String = when (this) {
    RootRuntimeOwner.AsteriskNg -> "AsteriskNG"
    RootRuntimeOwner.AsteriskMeta -> "AsteriskMETA"
    RootRuntimeOwner.AsteriskBox -> "AsteriskBOX"
}

internal fun Throwable.rootOperationTipMessageOrNull(context: Context): String? {
    val result = (this as? RootOperationBlockedException)?.result
    if (result is RootOperationResult.Busy || this is RootRuntimeBusyException) {
        return context.getString(R.string.root_runtime_busy)
    }
    val owner = when {
        result is RootOperationResult.ForeignOwnerConflict -> result.owner
        this is RootRuntimeConflictException -> RootRuntimeOwner.entries.find { it.wireValue == snapshot.owner.wireValue }
        else -> null
    } ?: return null
    return context.getString(R.string.root_foreign_owner_conflict, owner.productName())
}
