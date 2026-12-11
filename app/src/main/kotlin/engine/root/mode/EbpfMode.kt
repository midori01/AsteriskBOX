// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import engine.proxy.toLocalProxyOptions
import engine.root.boxd.BoxdMode
import engine.root.config.RootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.config.buildBoxdConfig

internal fun RootConfigBuildContext.buildEbpfStartConfig(): RootModeStartConfig {
    val appState = appState
    val rootStartConfig = buildRootStartConfig()
    return RootModeStartConfig(
        root = rootStartConfig,
        localProxyOptions = appState.toLocalProxyOptions(),
        boxdConfig = rootStartConfig.buildBoxdConfig(
            mode = BoxdMode.Ebpf,
        ),
    )
}
