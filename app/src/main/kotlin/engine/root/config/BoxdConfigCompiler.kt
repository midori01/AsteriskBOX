// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.config

import engine.root.boxd.BoxdConfig
import engine.root.boxd.BoxdMode
import engine.root.boxd.toBoxdAutomation
import engine.root.mode.ipv6LeakGuard
import engine.root.mode.ipv6LeakGuardCommands
import engine.root.mode.tunVpnYieldCommands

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
    ).let { config ->
        val tunApply = if (mode == BoxdMode.Tun) tunVpnYieldCommands(enabled = true) else emptyList()
        val tunRevert = if (mode == BoxdMode.Tun) tunVpnYieldCommands(enabled = false) else emptyList()
        config.copy(
            rules = BoxdConfig.Rules(
                apply = tunApply + ipv6LeakGuardCommands(ipv6LeakGuard(singBoxConfigBytes, config)),
                revert = tunRevert + ipv6LeakGuardCommands(null),
            ),
        )
    }
