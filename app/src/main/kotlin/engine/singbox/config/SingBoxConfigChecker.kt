// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox.config

import android.content.Context
import app.AppState
import features.resources.runtime.skipsBundledCoreConfigCheck
import io.nekohasekai.libbox.checkConfig
import kotlinx.serialization.json.JsonObject
import java.io.File

internal object SingBoxConfigChecker {
    fun check(root: JsonObject, encoded: String? = null) {
        SingBoxDeprecatedConfigValidator.validate(root)
        checkConfig(encoded ?: encodeSingBoxJson(root))
    }
}

internal fun validateSingBoxRuntimeConfiguration(
    context: Context,
    state: AppState,
    customResourceFileOverrides: Map<Int, File> = emptyMap(),
) {
    // Check editable settings without the optional group hops. Runtime compilation uses the saved hops.
    val editableState = state.copy(
        outboundGroups = state.outboundGroups.map { group -> group.copy(detour = "", landing = "") },
    )
    val generated = SingBoxConfigCompiler.generate(
        context = context,
        appState = editableState,
        exposePorts = false,
        customResourceFileOverrides = customResourceFileOverrides,
    )
    if (context.skipsBundledCoreConfigCheck()) return
    SingBoxConfigChecker.check(generated)
}
