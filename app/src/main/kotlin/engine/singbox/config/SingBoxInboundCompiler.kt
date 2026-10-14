// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox.config

import android.content.Context
import app.AppState
import app.modes.ProxyAppListModeBlacklist
import app.modes.ProxyAppListModeGlobal
import app.modes.ProxyAppListModeWhitelist
import app.modes.RunModeEbpf
import app.modes.RunModeTun
import app.withCompatibleProxyAppListMode
import engine.network.toPortOrNull
import engine.proxy.toLocalProxyOptions
import engine.root.config.resolveRootProxyApplicationUids
import engine.singbox.EbpfLocalDataPlanes
import engine.singbox.EbpfSharedDataPlanes
import engine.root.mode.toTunOptions
import engine.singbox.effectiveEbpfDnsMode
import engine.singbox.normalizedEbpfLocalDataPlane
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import utils.toTrimmedNonEmptyDistinctList

internal const val SingBoxTunDevice = "asterisk0"

// Pinned to the Android defaults of newer sing-tun so every core uses the same marks; traffic
// that must bypass auto_redirect is given the output mark in the raw table.
internal const val SingBoxTunAutoRedirectInputMark = 0x400000
internal const val SingBoxTunAutoRedirectOutputMark = 0x200000

internal data class RootInboundUidPolicy(
    val includeUids: List<Int> = emptyList(),
    val excludeUids: List<Int> = emptyList(),
)

internal object SingBoxInboundCompiler {
    fun compile(
        appState: AppState,
        runMode: Int,
        exposePorts: Boolean,
        rootUidPolicy: RootInboundUidPolicy,
        availableRuleSetTags: Set<String>,
    ): JsonArray {
        if (!exposePorts) return JsonArray(emptyList())

        val inbounds = mutableListOf(compileLocalInbound(appState))
        when (runMode) {
            RunModeTun -> inbounds += compileTunInbound(
                appState,
                uidPolicy = rootUidPolicy,
                availableRuleSetTags = availableRuleSetTags,
            )
            RunModeEbpf -> inbounds += compileEbpfInbound(
                appState = appState,
                uidPolicy = rootUidPolicy,
                availableRuleSetTags = availableRuleSetTags,
            )
        }
        return JsonArray(inbounds)
    }
}

private fun compileLocalInbound(appState: AppState): JsonObject {
    val options = appState.toLocalProxyOptions()
    return buildJsonObject {
        put("type", "mixed")
        put("tag", APP_LOCAL_INBOUND)
        put("listen", options.listenAddress)
        put("listen_port", options.port)
        if (options.username.isNotBlank()) {
            putJsonArray("users") {
                add(
                    buildJsonObject {
                        put("username", options.username)
                        put("password", options.password)
                    },
                )
            }
        }
    }
}

private fun compileTunInbound(
    appState: AppState,
    uidPolicy: RootInboundUidPolicy = RootInboundUidPolicy(),
    availableRuleSetTags: Set<String> = emptySet(),
): JsonObject {
    val options = appState.toTunOptions()
    return buildJsonObject {
        put("type", "tun")
        put("tag", APP_TUN_INBOUND)
        put("interface_name", SingBoxTunDevice)
        put("auto_redirect", true)
        put("auto_redirect_input_mark", SingBoxTunAutoRedirectInputMark)
        put("auto_redirect_output_mark", SingBoxTunAutoRedirectOutputMark)
        val sharedInterfaces = normalizeTunSharedNetworkInterfaces(appState.tunSharedNetworkInterfaces)
            .filterNot { it == "lo" }
        require(sharedInterfaces.all(::isSingBoxSharedNetworkInterface)) {
            "TUN shared interfaces must be exact interface names"
        }
        // lo keeps local OUTPUT enabled; an empty shared list must not capture other ingress.
        putJsonArray("include_interface") {
            (listOf("lo") + sharedInterfaces).forEach(::add)
        }
        if (uidPolicy.includeUids.isNotEmpty()) {
            putJsonArray("include_uid") { uidPolicy.includeUids.forEach(::add) }
        }
        if (uidPolicy.excludeUids.isNotEmpty()) {
            putJsonArray("exclude_uid") { uidPolicy.excludeUids.forEach(::add) }
        }
        val bypassTags = appState.availableTunBypassRuleSetTags(availableRuleSetTags)
        if (bypassTags.isNotEmpty()) {
            putJsonArray("route_exclude_address_set") { bypassTags.forEach(::add) }
        }
        put("auto_route", true)
        put("mtu", options.mtu)
        putJsonArray("address") {
            add("${options.ipv4Address.address}/${options.ipv4Address.prefixLength}")
            // ROOT TUN also captures IPv6 when disabled so the reject rule can handle it.
            add("${options.ipv6Address.address}/${options.ipv6Address.prefixLength}")
        }
        put("dns_mode", if (appState.enableLocalDns) "hijack" else "disabled")
    }
}

private fun compileEbpfInbound(
    appState: AppState,
    uidPolicy: RootInboundUidPolicy,
    availableRuleSetTags: Set<String>,
): JsonObject {
    val sharedInterfaces = normalizeTunSharedNetworkInterfaces(appState.tunSharedNetworkInterfaces)
    require(sharedInterfaces.all(::isSingBoxSharedNetworkInterface)) {
        "eBPF shared interfaces must be exact, non-loopback interface names"
    }
    val localDataPlane = appState.ebpfLocalDataPlane.normalizedEbpfLocalDataPlane()
    require(localDataPlane in EbpfLocalDataPlanes) {
        "eBPF local data_plane must be socket_assign or cgroup"
    }
    require(sharedInterfaces.isEmpty() || appState.ebpfSharedDataPlane in EbpfSharedDataPlanes) {
        "eBPF shared data_plane must be socket_assign or packet_rewrite"
    }
    val bypassRuleSets = appState.availableTunBypassRuleSetTags(availableRuleSetTags)
    return buildJsonObject {
        put("type", "ebpf")
        put("tag", APP_ROOT_INBOUND)
        putJsonObject("local") {
            put("enabled", true)
            put("data_plane", localDataPlane)
            put("dns_mode", appState.ebpfLocalDnsMode.effectiveEbpfDnsMode(appState.enableLocalDns))
            put("ipv6", appState.enableIpv6)
            put("bypass_private_address", appState.enableRootEbpfPrivateAddressBypass)
            if (appState.ebpfLocalBypassIpCidr.isNotEmpty()) {
                putJsonArray("bypass_ip_cidr") {
                    appState.ebpfLocalBypassIpCidr
                        .map(String::trim)
                        .filter(String::isNotEmpty)
                        .map(::toSingBoxIpPrefix)
                        .distinct()
                        .forEach(::add)
                }
            }
            if (appState.ebpfLocalBypassPort.isNotEmpty()) {
                putJsonArray("bypass_port") {
                    appState.ebpfLocalBypassPort.mapNotNull(String::toPortOrNull).distinct().forEach(::add)
                }
            }
            if (bypassRuleSets.isNotEmpty()) {
                putJsonArray("bypass_rule_set") {
                    bypassRuleSets.forEach(::add)
                }
            }
            if (uidPolicy.includeUids.isNotEmpty()) {
                putJsonArray("include_uid") {
                    uidPolicy.includeUids.distinct().sorted().forEach(::add)
                }
            }
            if (uidPolicy.excludeUids.isNotEmpty()) {
                putJsonArray("exclude_uid") {
                    uidPolicy.excludeUids.distinct().sorted().forEach(::add)
                }
            }
            val endpointBypassIpCidr = appState.ebpfEndpointConnectedBypassIpCidr
                .map(String::trim)
                .filter(String::isNotEmpty)
                .map(::toSingBoxIpPrefix)
                .distinct()
            val endpointBypassPort = appState.ebpfEndpointConnectedBypassPort
                .mapNotNull(String::toPortOrNull)
                .distinct()
            // sing-box rejects an enabled bypass without both ip_cidr and port, so omit an incomplete one.
            if (
                localDataPlane == "socket_assign" &&
                appState.ebpfEndpointConnectedBypassEnabled &&
                endpointBypassIpCidr.isNotEmpty() &&
                endpointBypassPort.isNotEmpty()
            ) {
                putJsonObject("endpoint_connected_bypass") {
                    put("enabled", true)
                    putJsonArray("ip_cidr") {
                        endpointBypassIpCidr.forEach(::add)
                    }
                    putJsonArray("port") {
                        endpointBypassPort.forEach(::add)
                    }
                }
            }
        }
        if (sharedInterfaces.isNotEmpty()) {
            putJsonObject("shared") {
                put("enabled", true)
                put("data_plane", appState.ebpfSharedDataPlane)
                put("dns_mode", appState.ebpfSharedDnsMode.effectiveEbpfDnsMode(appState.enableLocalDns))
                putJsonArray("interface") {
                    sharedInterfaces.forEach(::add)
                }
                put("bypass_private_address", appState.enableRootEbpfPrivateAddressBypass)
                put("ipv6", appState.enableIpv6)
                if (bypassRuleSets.isNotEmpty()) {
                    putJsonArray("bypass_rule_set") {
                        bypassRuleSets.forEach(::add)
                    }
                }
            }
        }
    }
}

internal fun AppState.availableTunBypassRuleSetTags(
    availableTags: Set<String>,
): List<String> =
    tunBypassRuleSetTags
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .filter(availableTags::contains)

private fun normalizeTunSharedNetworkInterfaces(values: Iterable<String>): List<String> =
    values.toTrimmedNonEmptyDistinctList()

private fun buildRootInboundUidPolicy(
    mode: Int,
    resolvedUids: List<Int>,
): RootInboundUidPolicy {
    return when (mode.toSupportedProxyAppListMode()) {
        ProxyAppListModeWhitelist -> RootInboundUidPolicy(
            includeUids = (resolvedUids + RootProxyAppWhitelistSystemUids).distinct().sorted(),
        )
        ProxyAppListModeBlacklist -> RootInboundUidPolicy(excludeUids = resolvedUids.distinct().sorted())
        ProxyAppListModeGlobal -> RootInboundUidPolicy()
        else -> RootInboundUidPolicy()
    }
}

internal fun Context.resolveRootInboundUidPolicy(appState: AppState): RootInboundUidPolicy {
    val selectedAppKeys = appState.proxyAppListSelectedApps.toTrimmedNonEmptyDistinctList()
    val mode = appState.withCompatibleProxyAppListMode().proxyAppListMode.toSupportedProxyAppListMode()
    val resolvedUids = if (mode == ProxyAppListModeGlobal) {
        emptyList()
    } else {
        resolveRootProxyApplicationUids(selectedAppKeys)
    }
    return buildRootInboundUidPolicy(mode, resolvedUids)
}

private val RootProxyAppWhitelistSystemUids = listOf(0, 1052)

private fun Int.toSupportedProxyAppListMode(): Int = when (this) {
    ProxyAppListModeBlacklist,
    ProxyAppListModeWhitelist,
    ProxyAppListModeGlobal,
    -> this
    else -> ProxyAppListModeGlobal
}

internal fun isSingBoxSharedNetworkInterface(value: String): Boolean =
    value != "lo" && value != "." && value != ".." && !value.endsWith('+') &&
        value.encodeToByteArray().size in 1..15 &&
        value.none { it <= ' ' || it == '\u007f' || it in "/*\"'\\" }

internal fun JsonObject.withRootInboundSelfBypass(uid: Int): JsonObject {
    val inbounds = this["inbounds"] as? JsonArray ?: return this
    return updated("inbounds", JsonArray(inbounds.map { value ->
        val inbound = value as? JsonObject ?: return@map value
        when ((inbound["type"] as? JsonPrimitive)?.contentOrNull) {
            "tun" -> inbound.withExcludedUid(uid)
            "ebpf" -> inbound.withEbpfLocalSelfBypass(uid)
            else -> inbound
        }
    }))
}

private fun JsonObject.withEbpfLocalSelfBypass(uid: Int): JsonObject {
    val local = this["local"] as? JsonObject ?: JsonObject(emptyMap())
    val shared = this["shared"] as? JsonObject
    val localEnabled = (local["enabled"] as? JsonPrimitive)?.booleanOrNull
    val sharedEnabled = (shared?.get("enabled") as? JsonPrimitive)?.booleanOrNull
    val interceptsLocally = localEnabled ?: (sharedEnabled == null)
    return if (interceptsLocally) updated("local", local.withExcludedUid(uid)) else this
}

private fun JsonObject.withExcludedUid(uid: Int): JsonObject {
    val excludedUids = when (val value = this["exclude_uid"]) {
        null, JsonNull -> emptyList()
        is JsonArray -> value
        else -> listOf(value)
    }
    return updated("exclude_uid", JsonArray((excludedUids + JsonPrimitive(uid)).distinct()))
}

// netip.Prefix requires an explicit prefix length; promote bare addresses to host prefixes.
internal fun toSingBoxIpPrefix(value: String): String = when {
    "/" in value -> value
    ":" in value -> "$value/128"
    else -> "$value/32"
}
