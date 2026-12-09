// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.outbound.usecase.importer

import android.content.Context
import engine.singbox.config.parseSingBoxJson
import features.outbound.model.asOutboundConfig
import features.resources.runtime.skipsBundledCoreConfigCheck
import io.nekohasekai.libbox.formatConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal fun interface SingBoxOutboundConfigFormatter {
    fun format(outbound: JsonObject): JsonObject
}

private object LibboxSingBoxOutboundConfigFormatter : SingBoxOutboundConfigFormatter {
    override fun format(outbound: JsonObject): JsonObject {
        val formatted = formatConfig(outbound.asOutboundConfig().toString())
        val entries = parseSingBoxJson(formatted)["outbounds"] as? JsonArray
        return requireNotNull(entries?.singleOrNull() as? JsonObject) {
            "Expected one formatted sing-box outbound"
        }
    }
}

/** A custom ROOT core may accept fields the bundled core rejects. */
internal object PassthroughSingBoxOutboundConfigFormatter : SingBoxOutboundConfigFormatter {
    override fun format(outbound: JsonObject): JsonObject = outbound
}

internal fun Context.singBoxOutboundConfigFormatter(): SingBoxOutboundConfigFormatter =
    if (skipsBundledCoreConfigCheck()) {
        PassthroughSingBoxOutboundConfigFormatter
    } else {
        LibboxSingBoxOutboundConfigFormatter
    }
