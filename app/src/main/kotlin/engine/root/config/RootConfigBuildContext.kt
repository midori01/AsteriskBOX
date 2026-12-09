// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.config

import android.content.ComponentName
import android.content.Context
import app.AppState
import engine.proxy.ProxyEngineStartRequest
import engine.proxy.flowMetadataOptions
import engine.singbox.config.SingBoxConfigCompiler
import engine.singbox.prepareSingBoxCoreLogPaths
import features.quicksettings.QuickSettingsTileRefreshReceiver
import features.resources.runtime.SingBoxResourceFilePaths
import features.resources.runtime.singBoxResourceFilePaths
import java.io.File

internal class RootConfigBuildContext(
    private val androidContext: Context,
    val appState: AppState,
    val resourceFilePaths: SingBoxResourceFilePaths,
) {
    val bridgeOptions by lazy {
        androidContext.flowMetadataOptions()
    }

    fun buildRootStartConfig(): RootStartConfig {
        val compiled = SingBoxConfigCompiler.compile(androidContext, appState)
        return appState.toRootStartConfig(
            runtimeEventReceiver = ComponentName(androidContext, QuickSettingsTileRefreshReceiver::class.java)
                .flattenToString(),
            singBoxConfigBytes = compiled.toByteArray(Charsets.UTF_8),
            resourceFilePaths = resourceFilePaths,
        )
    }
}

internal fun Context.prepareRootConfigBuildContext(request: ProxyEngineStartRequest): RootConfigBuildContext {
    applicationContext.prepareSingBoxCoreLogPaths()
    return RootConfigBuildContext(
        androidContext = applicationContext,
        appState = request.appState,
        resourceFilePaths = singBoxResourceFilePaths(),
    )
}

private fun AppState.toRootStartConfig(
    runtimeEventReceiver: String,
    singBoxConfigBytes: ByteArray,
    resourceFilePaths: SingBoxResourceFilePaths,
): RootStartConfig {
    val dataDirectory = File(resourceFilePaths.dataDir)
    return RootStartConfig(
        singBoxConfigBytes = singBoxConfigBytes,
        runtimePaths = RootConfigRuntimePaths(
            coreExecutablePath = resourceFilePaths.singBoxCorePath,
            coreConfigPath = File(dataDirectory, "config.json").absolutePath,
            workingDirectory = resourceFilePaths.dataDir,
            statePath = File(dataDirectory, "asteriskd.state").absolutePath,
            logPath = File(File(dataDirectory, "logs"), "asteriskd.log").absolutePath,
        ),
        enableIpv6 = enableIpv6,
        enableRootIpv6Disabler = enableRootIpv6Disabler,
        enableBoot = enableRootBootScript,
        serviceControl = serviceControl,
        runtimeEventReceiver = runtimeEventReceiver,
    )
}
