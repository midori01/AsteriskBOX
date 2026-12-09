// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.config

import engine.root.daemon.config.AsteriskdAppPolicy
import engine.root.daemon.config.AsteriskdAppPolicyMode
import engine.root.daemon.config.AsteriskdConfig
import engine.root.daemon.config.AsteriskdCoreConfig
import engine.root.daemon.config.AsteriskdCoreType
import engine.root.daemon.config.AsteriskdMode
import engine.root.daemon.config.AsteriskdModeOptions
import engine.root.daemon.config.AsteriskdNetworkConfig
import engine.root.daemon.config.AsteriskdOwner
import engine.root.daemon.config.toAsteriskdServiceControlConfig

internal val RootStartConfig.disableSystemIpv6: Boolean
    get() = !enableIpv6 && enableRootIpv6Disabler

internal fun RootStartConfig.buildAsteriskdConfig(
    mode: AsteriskdMode,
    hotspotInterfaces: List<String> = emptyList(),
    modeOptions: AsteriskdModeOptions,
): AsteriskdConfig {
    return AsteriskdConfig(
        owner = AsteriskdOwner.AsteriskBox,
        coreType = AsteriskdCoreType.SingBox,
        coreExecutablePath = runtimePaths.coreExecutablePath,
        coreConfigPath = runtimePaths.coreConfigPath,
        statePath = runtimePaths.statePath,
        logPath = runtimePaths.logPath,
        mode = mode,
        core = AsteriskdCoreConfig(
            workingDirectory = runtimePaths.workingDirectory,
            // Cold boot can take the core several seconds just to begin loading its config.
            readinessTimeoutMilliseconds = 15000,
            ageSecretKey = null,
        ),
        network = AsteriskdNetworkConfig(
            enableIpv6 = enableIpv6,
            disableSystemIpv6 = disableSystemIpv6,
            enableLocalDns = false,
            enableFakeDns = false,
            fakeDnsIpv4Pool = null,
            virtualInterfaces = emptyList(),
            // Shared interfaces are used only for Android offload preparation.
            hotspotInterfaces = hotspotInterfaces,
            proxyPrivateCidrs = emptyList(),
            bypassPrivateCidrs = emptyList(),
            appPolicy = AsteriskdAppPolicy(
                mode = AsteriskdAppPolicyMode.Global,
                uids = emptyList(),
                bypassUids = emptyList(),
                directCidrPathV4 = null,
                directCidrPathV6 = null,
            ),
        ),
        modeOptions = modeOptions,
        serviceControl = serviceControl.toAsteriskdServiceControlConfig(),
        runtimeEventReceiver = runtimeEventReceiver,
    )
}
