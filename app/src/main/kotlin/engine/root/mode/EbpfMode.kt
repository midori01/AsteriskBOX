// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import engine.proxy.toLocalProxyOptions
import engine.root.daemon.config.AsteriskdMode
import engine.root.daemon.config.AsteriskdModeOptions
import engine.root.config.RootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.config.buildAsteriskdConfig
import engine.singbox.singBoxControlConfig

internal fun RootConfigBuildContext.buildEbpfStartConfig(): RootModeStartConfig {
    val appState = appState
    val rootStartConfig = buildRootStartConfig()
    return RootModeStartConfig(
        root = rootStartConfig,
        localProxyOptions = appState.toLocalProxyOptions(),
        asteriskdConfig = rootStartConfig.buildAsteriskdConfig(
            mode = AsteriskdMode.Ebpf,
            modeOptions = AsteriskdModeOptions(
                tunnelName = null,
                commandApiPort = appState.singBoxControlConfig().port,
            ),
        ),
    )
}
