// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.daemon.config

import features.settings.servicecontrol.ServiceCronParseResult
import features.settings.servicecontrol.isValidServiceSsid
import features.settings.servicecontrol.normalizeBssidOrNull
import features.settings.servicecontrol.parseServiceCron

internal object AsteriskdConfigValidator {
    private val RuntimeEventReceiverPattern = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$")

    fun validate(config: AsteriskdConfig) = with(config) {
        require(owner == AsteriskdOwner.AsteriskBox && coreType == AsteriskdCoreType.SingBox)
        require((mode == AsteriskdMode.Ebpf) == (modeOptions.commandApiPort != null))
        modeOptions.commandApiPort?.let { require(it in 1..65535) }
        require(!(network.enableIpv6 && network.disableSystemIpv6))
        require(network.enableFakeDns == (network.fakeDnsIpv4Pool != null))
        require(network.appPolicy.uids == network.appPolicy.uids.distinct().sorted())
        require(network.appPolicy.bypassUids == network.appPolicy.bypassUids.distinct().sorted())
        require((network.appPolicy.directCidrPathV4 == null) == (network.appPolicy.directCidrPathV6 == null))
        validateServiceControl(serviceControl)
        validateRuntimeEventReceiver(runtimeEventReceiver)
        when (mode) {
            AsteriskdMode.Tun -> require(!modeOptions.tunnelName.isNullOrBlank())
            AsteriskdMode.Ebpf -> require(modeOptions.tunnelName == null)
            AsteriskdMode.Tproxy, AsteriskdMode.Tun2Socks, AsteriskdMode.Bpf2Socks -> {
                error("Unsupported mode: $mode")
            }
        }
        require(!network.enableLocalDns && !network.enableFakeDns && network.fakeDnsIpv4Pool == null)
        require(network.virtualInterfaces.isEmpty())
        if (mode == AsteriskdMode.Ebpf) require(network.hotspotInterfaces.isEmpty())
        require(network.proxyPrivateCidrs.isEmpty() && network.bypassPrivateCidrs.isEmpty())
        require(network.appPolicy == AsteriskdAppPolicy(
            mode = AsteriskdAppPolicyMode.Global,
            uids = emptyList(),
            bypassUids = emptyList(),
            directCidrPathV4 = null,
            directCidrPathV6 = null,
        ))
    }

    // Matches the asteriskd check: the value is the only argument of `cmd activity broadcast -n`.
    private fun validateRuntimeEventReceiver(value: String?) {
        if (value == null) return
        require(value.length in 1..255 && RuntimeEventReceiverPattern.matches(value))
    }

    private fun validateServiceControl(value: AsteriskdServiceControlConfig) {
        require(!(value.keyguard.lockStart && value.keyguard.lockStop))
        require(!(value.keyguard.unlockStart && value.keyguard.unlockStop))
        require(!(value.wifi.connectStart.enabled && value.wifi.connectStop.enabled))
        require(!(value.wifi.disconnectStart.enabled && value.wifi.disconnectStop.enabled))
        if (value.enabled && value.schedule.enabled) {
            require(parseServiceCron(value.schedule.startCron) is ServiceCronParseResult.Valid)
            require(parseServiceCron(value.schedule.stopCron) is ServiceCronParseResult.Valid)
        }
        listOf(
            value.wifi.connectStart,
            value.wifi.connectStop,
            value.wifi.disconnectStart,
            value.wifi.disconnectStop,
        ).forEach(::validateWifiRule)
    }

    private fun validateWifiRule(value: AsteriskdWifiRule) {
        require(value.ssids.size <= 64 && value.ssids == value.ssids.distinct())
        require(value.ssids.all(::isValidServiceSsid))
        require(value.bssids.size <= 64 && value.bssids == value.bssids.distinct())
        require(value.bssids.all { bssid -> normalizeBssidOrNull(bssid) == bssid })
    }
}
