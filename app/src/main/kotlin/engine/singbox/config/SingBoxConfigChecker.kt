// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox.config

import android.content.Context
import app.AppState
import engine.root.boxd.BoxdClient
import engine.root.boxd.BoxdToken
import features.resources.runtime.singBoxResourceFilesDir
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

internal object SingBoxConfigChecker {
    fun check(content: String) = check(parseSingBoxJson(content))

    fun check(root: JsonObject) {
        SingBoxDeprecatedConfigValidator.validate(root)
    }

    fun format(content: String): String {
        val source = parseSingBoxJson(content)
        SingBoxDeprecatedConfigValidator.validate(source)
        return encodeSingBoxJson(source)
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
    SingBoxConfigChecker.check(generated)

    val candidate = try {
        Files.createTempFile(
            context.singBoxResourceFilesDir().toPath(),
            "config-check-",
            ".json",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
        ).toFile()
    } catch (_: IOException) {
        return
    }
    try {
        candidate.writeText(encodeSingBoxJson(generated))
        BoxdClient { BoxdToken.readOrCreate(context) }.check(candidate.absolutePath)?.let { error(it) }
    } finally {
        candidate.delete()
    }
}
