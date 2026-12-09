// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.feedback

import android.content.Context
import app.R
import engine.root.runtime.RootOperationBlockedException
import engine.root.runtime.RootOperationResult
import engine.root.runtime.model.RootRuntimeOwner

internal fun RootRuntimeOwner.productName(): String = when (this) {
    RootRuntimeOwner.AsteriskNg -> "AsteriskNG"
    RootRuntimeOwner.AsteriskMeta -> "AsteriskMETA"
    RootRuntimeOwner.AsteriskBox -> "AsteriskBOX"
}

internal fun Throwable.rootOperationTipMessageOrNull(context: Context): String? {
    val result = (this as? RootOperationBlockedException)?.result
    return if (result is RootOperationResult.ForeignOwnerConflict) {
        context.getString(R.string.root_foreign_owner_conflict, result.owner.productName())
    } else {
        null
    }
}
