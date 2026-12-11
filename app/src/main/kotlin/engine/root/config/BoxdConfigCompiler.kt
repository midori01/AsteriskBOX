// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.config

import engine.root.boxd.BoxdConfig
import engine.root.boxd.BoxdMode
import engine.root.boxd.toBoxdAutomation

internal fun RootStartConfig.buildBoxdConfig(mode: BoxdMode, tun: BoxdConfig.Tun? = null): BoxdConfig =
    BoxdConfig(
        mode = mode,
        core = BoxdConfig.Core(
            executable = runtimePaths.coreExecutablePath,
            config = runtimePaths.coreConfigPath,
            workingDirectory = runtimePaths.workingDirectory,
            readinessTimeoutMillis = 15_000,
        ),
        logDirectory = runtimePaths.logDirectory,
        tun = tun,
        network = BoxdConfig.Network(disableSystemIpv6 = !enableIpv6 && enableRootIpv6Disabler),
        automation = serviceControl.toBoxdAutomation(),
        notifyReceiver = notifyReceiver,
    )
