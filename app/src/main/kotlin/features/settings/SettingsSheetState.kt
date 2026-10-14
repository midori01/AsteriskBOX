// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.AppState
import engine.singbox.DefaultEbpfSharedDataPlane
import engine.singbox.DefaultEbpfDnsMode
import features.settings.sheets.sanitizeTunBypassRuleSetTags
import features.settings.sheets.sanitizeTunSharedNetworkInterfaces
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal class SettingsSheetState {
    var showConnectionTestSettings by mutableStateOf(false)
    var connectionTestSettingsDraft by mutableStateOf(ConnectionTestSettingsDraft())

    fun openConnectionTestSettings(appState: AppState) {
        connectionTestSettingsDraft = appState.toConnectionTestSettingsDraft()
        showConnectionTestSettings = true
    }

    var showLocalProxySettings by mutableStateOf(false)
    var localProxySettingsDraft by mutableStateOf(LocalProxySettingsDraft())

    var showTunSettings by mutableStateOf(false)
    var tunSettingsDraft by mutableStateOf(TunSettingsDraft())

    var showSnifferSettings by mutableStateOf(false)
    var snifferSettingsDraft by mutableStateOf(SnifferSettingsDraft())

    var showServiceControl by mutableStateOf(false)
    var serviceControlDraft by mutableStateOf(features.settings.servicecontrol.ServiceControlSettings())

    var showTunSharedNetwork by mutableStateOf(false)
    var tunSharedNetworkInterfacesDraft by mutableStateOf(emptyList<String>())
    var dynamicVpnTetheringBypassDraft by mutableStateOf(true)
    var ebpfSharedDataPlaneDraft by mutableStateOf(DefaultEbpfSharedDataPlane)
    var ebpfSharedDnsModeDraft by mutableStateOf(DefaultEbpfDnsMode)

    var showTunBypassRuleSets by mutableStateOf(false)
    var tunBypassRuleSetTagsDraft by mutableStateOf(emptyList<String>())
    var ebpfLocalBypassPrivateAddressDraft by mutableStateOf(true)
    var ebpfLocalBypassIpCidrDraft by mutableStateOf(emptyList<String>())
    var ebpfLocalBypassPortDraft by mutableStateOf(emptyList<String>())

    var showNetworkQualityTest by mutableStateOf(false)
    var showEbpfEndpointConnectedBypass by mutableStateOf(false)
    var ebpfEndpointConnectedBypassEnabledDraft by mutableStateOf(false)
    var ebpfEndpointConnectedBypassIpCidrDraft by mutableStateOf(emptyList<String>())
    var ebpfEndpointConnectedBypassPortDraft by mutableStateOf(emptyList<String>())

    var showPersonalizationSettings by mutableStateOf(false)

    fun openLocalProxySettings(appState: AppState) {
        localProxySettingsDraft = appState.toLocalProxySettingsDraft()
        showLocalProxySettings = true
    }

    fun openTunSettings(appState: AppState) {
        tunSettingsDraft = appState.toTunSettingsDraft()
        showTunSettings = true
    }

    fun openSnifferSettings(appState: AppState) {
        snifferSettingsDraft = appState.toSnifferSettingsDraft()
        showSnifferSettings = true
    }

    fun openServiceControl(appState: AppState) {
        serviceControlDraft = appState.serviceControl
        showServiceControl = true
    }

    fun openTunSharedNetwork(appState: AppState) {
        ebpfSharedDataPlaneDraft = appState.ebpfSharedDataPlane
        ebpfSharedDnsModeDraft = appState.ebpfSharedDnsMode
        dynamicVpnTetheringBypassDraft = appState.dynamicVpnTetheringBypass
        tunSharedNetworkInterfacesDraft =
            appState.tunSharedNetworkInterfaces.sanitizeTunSharedNetworkInterfaces()
        showTunSharedNetwork = true
    }

    fun openTunBypassRuleSets(appState: AppState) {
        tunBypassRuleSetTagsDraft = sanitizeTunBypassRuleSetTags(appState.tunBypassRuleSetTags)
        ebpfLocalBypassPrivateAddressDraft = appState.enableRootEbpfPrivateAddressBypass
        ebpfLocalBypassIpCidrDraft = appState.ebpfLocalBypassIpCidr
        ebpfLocalBypassPortDraft = appState.ebpfLocalBypassPort
        showTunBypassRuleSets = true
    }

    fun openNetworkQualityTest() {
        showNetworkQualityTest = true
    }

    fun openEbpfEndpointConnectedBypass(appState: AppState) {
        ebpfEndpointConnectedBypassEnabledDraft = appState.ebpfEndpointConnectedBypassEnabled
        ebpfEndpointConnectedBypassIpCidrDraft = appState.ebpfEndpointConnectedBypassIpCidr
        ebpfEndpointConnectedBypassPortDraft = appState.ebpfEndpointConnectedBypassPort
        showEbpfEndpointConnectedBypass = true
    }
}

@Composable
internal fun rememberSettingsSheetState(): SettingsSheetState {
    return remember { SettingsSheetState() }
}
