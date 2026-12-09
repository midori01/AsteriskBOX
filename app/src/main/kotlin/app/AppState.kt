// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import app.modes.ColorModeSystem
import app.modes.LanguageModeSystem
import app.modes.MainSwitchLocationNavigationBar
import app.modes.NavigationBarStyleClassic
import app.modes.NetworkActivityStyleDotted
import app.modes.OutboundListLayoutAuto
import app.modes.OutboundListSortDefault
import app.modes.ProxyAppListModeGlobal
import app.modes.RunModeEbpf
import app.modes.isRootRunMode
import app.modes.SingBoxModeRule
import app.modes.SingBoxProxyGroupLayoutTabs
import app.modes.SingBoxProxyLayoutAuto
import app.modes.SingBoxProxySortDefault
import engine.singbox.DefaultSingBoxControlPort
import engine.singbox.DefaultEbpfLocalDataPlane
import engine.singbox.DefaultEbpfSharedDataPlane
import engine.singbox.DefaultEbpfDnsMode
import engine.singbox.DefaultSingBoxDnsCacheCapacity
import engine.singbox.DefaultSingBoxDnsFinal
import engine.singbox.DefaultSingBoxDnsRules
import engine.singbox.DefaultSingBoxDnsServers
import engine.singbox.DefaultSingBoxDnsTimeout
import engine.singbox.DefaultSingBoxLogLevel
import engine.singbox.DefaultSingBoxRouteDefaultDomainResolver
import engine.singbox.DefaultSingBoxRouteRules
import engine.singbox.DefaultSingBoxSnifferProtocols
import engine.singbox.DefaultSingBoxSnifferTimeout
import engine.vpn.VpnDefaults
import features.resources.ResourceFileSourceDefault
import features.settings.DefaultConnectionTestConcurrent
import features.settings.DefaultConnectionTestIgnoreHandshakeTime
import features.settings.DefaultConnectionTestTimeoutMillis
import features.settings.DefaultConnectionTestUnifiedDelay
import features.settings.DefaultConnectionTestUrl
import features.settings.servicecontrol.ServiceControlSettings
import features.dns.withIpv4FakeIpSettings

data class AppState(
    val colorMode: Int = ColorModeSystem,
    val languageMode: Int = LanguageModeSystem,
    val seedIndex: Int = 0,
    val networkActivityStyle: Int = NetworkActivityStyleDotted,
    val hideRecentTasks: Boolean = false,
    val allowScreenshots: Boolean = true,
    val hideLauncherIcon: Boolean = false,
    val autoHideNavigationBar: Boolean = false,
    val navigationBarStyle: Int = NavigationBarStyleClassic,
    val mainSwitchLocation: Int = MainSwitchLocationNavigationBar,

    val outboundGroups: List<OutboundGroupState> = emptyList(),
    val nextOutboundGroupId: Int = 1,
    val outbounds: List<OutboundState> = emptyList(),
    val nextOutboundId: Int = 1,
    val outboundListLayout: Int = OutboundListLayoutAuto,
    val outboundListSort: Int = OutboundListSortDefault,
    val endpoints: List<SingBoxEndpointState> = emptyList(),
    val nextEndpointId: Int = 1,
    val selectors: List<SingBoxSelectorState> = emptyList(),
    val nextSelectorId: Int = 1,
    val selectorSelections: Map<String, String> = emptyMap(),
    val routeAutoDetectInterface: Boolean = true,
    val routeOverrideAndroidVpn: Boolean = false,
    val routeDefaultNetworkStrategy: String = "",
    val routeDefaultNetworkTypes: List<String> = emptyList(),
    val routeDefaultFallbackNetworkTypes: List<String> = emptyList(),
    val routeDefaultFallbackDelay: String = "",
    val routeFindProcess: Boolean = true,
    val routeFinal: String = "",
    val routeRules: List<SingBoxRouteRuleState> = DefaultSingBoxRouteRules,
    val nextRouteRuleId: Int =
        (DefaultSingBoxRouteRules.maxOfOrNull(SingBoxRouteRuleState::id) ?: 0) + 1,
    val runMode: Int = RunModeEbpf,
    val singBoxMode: Int = SingBoxModeRule,
    val singBoxProxyLayout: Int = SingBoxProxyLayoutAuto,
    val singBoxProxyGroupLayout: Int = SingBoxProxyGroupLayoutTabs,
    val singBoxProxySort: Int = SingBoxProxySortDefault,
    val singBoxControlPort: String = DefaultSingBoxControlPort.toString(),
    val singBoxControlSecret: String = "",
    val enableLocalDns: Boolean = true,

    val localProxyPort: String = "10810",
    val enableDynamicLocalProxyPort: Boolean = false,
    val localProxyListenAllInterfaces: Boolean = false,
    val localProxyUsername: String = "",
    val localProxyPassword: String = "",
    val tunMtu: String = VpnDefaults.MTU.toString(),
    val tunVpnDns: String = VpnDefaults.IPV4_DNS,
    val tunIpv4Cidr: String = VpnDefaults.IPV4_CIDR,
    val tunIpv6Cidr: String = VpnDefaults.IPV6_CIDR,

    val proxyRunning: Boolean = false,

    /**
     * The running core was started from a configuration that no longer matches the
     * persisted outbound data, so the service must be restarted to apply it.
     *
     * This models the same gap META closes with its pending-restart profile: group,
     * outbound and subscription edits are committed to the store immediately, but a
     * live sing-box instance keeps the configuration it was launched with. It is
     * intentionally runtime-only (like [proxyRunning]) because a freshly launched core
     * always compiles the current state, which settles the marker on its own.
     */
    val pendingConfigRestart: Boolean = false,

    val enableConfigOverrideScript: Boolean = false,
    val configOverrideScript: String = "const main = (config) => {\n  return config\n}",
    val coreLogLevel: String = DefaultSingBoxLogLevel,
    val enableTrafficStatsNotification: Boolean = false,
    val enableBroadcastControl: Boolean = false,
    val enableResourceAutoUpdate: Boolean = false,
    val enableResourceCoreAutoUpdate: Boolean = false,
    val resourceAutoUpdateInterval: String = "24",
    val enableAppAutoUpdateCheck: Boolean = true,
    val resourceFileSource: Int = ResourceFileSourceDefault,
    val customResourceFileGeositeGoogleUrl: String = "",
    val customResourceFileGeositeCnUrl: String = "",
    val customResourceFileGeoipCnUrl: String = "",
    val customResourceFiles: List<CustomResourceFileState> = emptyList(),
    val bundledRuleSetsInitialized: Boolean = false,
    val nextCustomResourceFileId: Int = 1,
    val enableSniffer: Boolean = true,
    val snifferProtocols: List<String> = DefaultSingBoxSnifferProtocols,
    val snifferTimeout: String = DefaultSingBoxSnifferTimeout,

    val enableIpv6: Boolean = true,
    val enableIpv6Prefer: Boolean = false,

    val dnsFinal: String = DefaultSingBoxDnsFinal,
    val routeDefaultDomainResolver: String = DefaultSingBoxRouteDefaultDomainResolver,
    val dnsCacheCapacity: String = DefaultSingBoxDnsCacheCapacity,
    val dnsOptimisticCache: Boolean = false,
    val dnsDisableCache: Boolean = false,
    val dnsDisableExpire: Boolean = false,
    val dnsTimeout: String = DefaultSingBoxDnsTimeout,
    val dnsClientSubnet: String = "",
    val enableFakeIp: Boolean = false,
    val dnsFakeIpRange: String = engine.network.DefaultFakeIpIpv4Pool,
    val storeFakeIp: Boolean = true,
    val storeDns: Boolean = false,
    val dnsServers: List<SingBoxDnsServerState> = DefaultSingBoxDnsServers,
    val nextDnsServerId: Int =
        (DefaultSingBoxDnsServers.maxOfOrNull(SingBoxDnsServerState::id) ?: 0) + 1,
    val dnsRules: List<SingBoxDnsRuleState> = DefaultSingBoxDnsRules,
    val nextDnsRuleId: Int =
        (DefaultSingBoxDnsRules.maxOfOrNull(SingBoxDnsRuleState::id) ?: 0) + 1,

    val enableRootBootScript: Boolean = false,
    val enableRootEbpfPrivateAddressBypass: Boolean = false,
    val ebpfLocalDataPlane: String = DefaultEbpfLocalDataPlane,
    val ebpfSharedDataPlane: String = DefaultEbpfSharedDataPlane,
    val ebpfLocalDnsMode: String = DefaultEbpfDnsMode,
    val ebpfSharedDnsMode: String = DefaultEbpfDnsMode,
    val tunBypassRuleSetTags: List<String> = emptyList(),
    val ebpfEndpointConnectedBypassEnabled: Boolean = false,
    val ebpfEndpointConnectedBypassIpCidr: List<String> = emptyList(),
    val ebpfEndpointConnectedBypassPort: List<String> = emptyList(),
    val ebpfLocalBypassIpCidr: List<String> = emptyList(),
    val ebpfLocalBypassPort: List<String> = emptyList(),
    val enableRootIpv6Disabler: Boolean = false,

    val serviceControl: ServiceControlSettings = ServiceControlSettings(),

    val tunSharedNetworkInterfaces: List<String> = emptyList(),
    val dynamicVpnTetheringBypass: Boolean = true,

    // Global connection-test settings used by the delay test.
    val connectionTestUrl: String = DefaultConnectionTestUrl,
    val connectionTestConcurrent: Int = DefaultConnectionTestConcurrent,
    val connectionTestTimeoutMillis: Int = DefaultConnectionTestTimeoutMillis,
    val connectionTestUnifiedDelay: Boolean = DefaultConnectionTestUnifiedDelay,
    val connectionTestIgnoreHandshakeTime: Boolean = DefaultConnectionTestIgnoreHandshakeTime,

    val proxyAppListMode: Int = ProxyAppListModeGlobal,
    val proxyAppListSelectedApps: List<String> = emptyList(),
)

val AppState.effectiveLocalDnsEnabled: Boolean
    get() = enableLocalDns

/**
 * Whether [previous] and this state disagree on any field that feeds the compiled
 * outbound section of the sing-box configuration: the outbound list itself, and each
 * group's identity, name, enablement, detour and landing.
 *
 * Subscription bookkeeping (URL, HWID, user agent, update interval, last-update
 * counters) is deliberately excluded: editing it never changes the running core.
 */
internal fun AppState.outboundConfigChangedFrom(previous: AppState): Boolean {
    if (outbounds.size != previous.outbounds.size) return true
    if (outboundGroups.size != previous.outboundGroups.size) return true
    val outboundsChanged = outbounds.zip(previous.outbounds).any { (current, prior) ->
        if (enableConfigOverrideScript || previous.enableConfigOverrideScript) {
            current != prior
        } else {
            !current.matchesRuntimeConfig(prior)
        }
    }
    if (outboundsChanged) return true
    return outboundGroups.zip(previous.outboundGroups).any { (current, prior) ->
        current.id != prior.id ||
            ((enableConfigOverrideScript || previous.enableConfigOverrideScript) && current.name != prior.name) ||
            current.enabled != prior.enabled ||
            current.exposeSelector != prior.exposeSelector ||
            current.detour != prior.detour ||
            current.landing != prior.landing
    }
}

private fun OutboundState.matchesRuntimeConfig(other: OutboundState): Boolean {
    if (this == other) return true
    if (id != other.id || groupId != other.groupId || type != other.type) return false
    if (json == other.json) return true
    return jsonObjectWithoutTagEquals(jsonObject(), other.jsonObject())
}

private fun SingBoxEndpointState.matchesRuntimeConfig(other: SingBoxEndpointState): Boolean {
    if (this == other) return true
    if (id != other.id || type != other.type) return false
    if (json == other.json) return true
    return jsonObjectWithoutTagEquals(jsonObject(), other.jsonObject())
}

private fun jsonObjectWithoutTagEquals(
    current: kotlinx.serialization.json.JsonObject?,
    previous: kotlinx.serialization.json.JsonObject?,
): Boolean {
    if (current == null || previous == null) return false
    val currentTrimmed = current.toMutableMap().apply { remove("tag") }
    val previousTrimmed = previous.toMutableMap().apply { remove("tag") }
    return currentTrimmed == previousTrimmed
}

internal fun AppState.runtimeConfigChangedFrom(previous: AppState): Boolean {
    if (outboundConfigChangedFrom(previous)) return true
    if (endpoints.size != previous.endpoints.size) return true
    val endpointsChanged = endpoints.zip(previous.endpoints).any { (current, prior) ->
        if (enableConfigOverrideScript || previous.enableConfigOverrideScript) {
            current != prior
        } else {
            !current.matchesRuntimeConfig(prior)
        }
    }
    if (endpointsChanged) return true
    if (runMode.isRootRunMode() &&
        (dynamicVpnTetheringBypass != previous.dynamicVpnTetheringBypass ||
            (dynamicVpnTetheringBypass && tunSharedNetworkInterfaces != previous.tunSharedNetworkInterfaces))
    ) return true
    return selectors != previous.selectors ||
        routeFinal != previous.routeFinal ||
        routeDefaultDomainResolver != previous.routeDefaultDomainResolver ||
        routeAutoDetectInterface != previous.routeAutoDetectInterface ||
        routeOverrideAndroidVpn != previous.routeOverrideAndroidVpn ||
        routeDefaultNetworkStrategy != previous.routeDefaultNetworkStrategy ||
        routeDefaultNetworkTypes != previous.routeDefaultNetworkTypes ||
        routeDefaultFallbackNetworkTypes != previous.routeDefaultFallbackNetworkTypes ||
        routeDefaultFallbackDelay != previous.routeDefaultFallbackDelay ||
        routeFindProcess != previous.routeFindProcess ||
        routeRules != previous.routeRules ||
        dnsFinal != previous.dnsFinal ||
        dnsCacheCapacity != previous.dnsCacheCapacity ||
        dnsOptimisticCache != previous.dnsOptimisticCache ||
        dnsDisableCache != previous.dnsDisableCache ||
        dnsDisableExpire != previous.dnsDisableExpire ||
        dnsTimeout != previous.dnsTimeout ||
        dnsClientSubnet != previous.dnsClientSubnet ||
        enableFakeIp != previous.enableFakeIp ||
        dnsFakeIpRange != previous.dnsFakeIpRange ||
        storeFakeIp != previous.storeFakeIp ||
        storeDns != previous.storeDns ||
        connectionTestUnifiedDelay != previous.connectionTestUnifiedDelay ||
        dnsServers != previous.dnsServers ||
        dnsRules != previous.dnsRules
}

/** Marks the running core as stale after an outbound-side edit. */
internal fun AppState.withConfigRestartPendingFrom(previous: AppState): AppState {
    if (pendingConfigRestart || !proxyRunning) return this
    if (!outboundConfigChangedFrom(previous)) return this
    return copy(pendingConfigRestart = true)
}

/**
 * Settles [pendingConfigRestart] across state transitions: clears it when the core stops or
 * restarts (since a launch always compiles current state), honors an explicit clear, and sets
 * it whenever a runtime-affecting config field changes while the core stays running.
 */
internal fun AppState.withSettledConfigRestart(previous: AppState): AppState {
    if (!proxyRunning || proxyRunning != previous.proxyRunning) {
        return if (pendingConfigRestart) copy(pendingConfigRestart = false) else this
    }
    if (previous.pendingConfigRestart && !pendingConfigRestart) return this
    if (pendingConfigRestart) return this
    return if (runtimeConfigChangedFrom(previous)) copy(pendingConfigRestart = true) else this
}

val AppState.effectiveFakeIpEnabled: Boolean
    get() = effectiveLocalDnsEnabled && enableFakeIp

val AppState.requiresGlobalProxyAppMode: Boolean
    get() = runMode.isRootRunMode() && effectiveFakeIpEnabled

internal fun AppState.withCompatibleProxyAppListMode(): AppState {
    val normalized = withIpv4FakeIpSettings()
    return if (normalized.requiresGlobalProxyAppMode && normalized.proxyAppListMode != ProxyAppListModeGlobal) {
        normalized.copy(proxyAppListMode = ProxyAppListModeGlobal)
    } else {
        normalized
    }
}
