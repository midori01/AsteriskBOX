// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.config

import features.settings.servicecontrol.ServiceControlSettings
import engine.proxy.LocalProxyOptions
import engine.root.boxd.BoxdConfig

internal data class RootConfigRuntimePaths(
    val coreExecutablePath: String,
    val coreConfigPath: String,
    val workingDirectory: String,
    val logDirectory: String,
)

internal data class RootStartConfig(
    val singBoxConfigBytes: ByteArray,
    val runtimePaths: RootConfigRuntimePaths,
    val enableIpv6: Boolean,
    val enableRootIpv6Disabler: Boolean,
    val enableBoot: Boolean,
    val serviceControl: ServiceControlSettings,
    val notifyReceiver: String,
    val relayInterfaces: List<String>?,
) {
    val configPath: String
        get() = runtimePaths.coreConfigPath

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RootStartConfig) return false
        return singBoxConfigBytes.contentEquals(other.singBoxConfigBytes) &&
            runtimePaths == other.runtimePaths &&
            enableIpv6 == other.enableIpv6 &&
            enableRootIpv6Disabler == other.enableRootIpv6Disabler &&
            enableBoot == other.enableBoot &&
            serviceControl == other.serviceControl &&
            notifyReceiver == other.notifyReceiver &&
            relayInterfaces == other.relayInterfaces
    }

    override fun hashCode(): Int {
        var result = singBoxConfigBytes.contentHashCode()
        result = 31 * result + runtimePaths.hashCode()
        result = 31 * result + enableIpv6.hashCode()
        result = 31 * result + enableRootIpv6Disabler.hashCode()
        result = 31 * result + enableBoot.hashCode()
        result = 31 * result + serviceControl.hashCode()
        result = 31 * result + notifyReceiver.hashCode()
        result = 31 * result + relayInterfaces.hashCode()
        return result
    }
}

internal data class RootModeStartConfig(
    val root: RootStartConfig,
    val localProxyOptions: LocalProxyOptions?,
    val boxdConfig: BoxdConfig,
)
