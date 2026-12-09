// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.outbound.usecase.importer

import android.content.Context
import kotlinx.serialization.json.JsonObject

internal fun interface SingBoxOutboundConfigFormatter {
    fun format(outbound: JsonObject): JsonObject
}

internal object PassthroughSingBoxOutboundConfigFormatter : SingBoxOutboundConfigFormatter {
    override fun format(outbound: JsonObject): JsonObject = outbound
}

internal fun Context.singBoxOutboundConfigFormatter(): SingBoxOutboundConfigFormatter =
    PassthroughSingBoxOutboundConfigFormatter
