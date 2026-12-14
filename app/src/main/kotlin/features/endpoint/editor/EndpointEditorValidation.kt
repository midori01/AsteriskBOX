// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import engine.singbox.config.hasUnsupportedTailscaleSshServer
import engine.singbox.config.hasUnsupportedTlsMode
import app.R
import engine.network.isIpAddress
import engine.network.isIpv4Address
import engine.network.isIpv6Address
import engine.network.parseCidrAddressOrNull
import engine.singbox.config.SingBoxTunDevice
import engine.singbox.singBoxDurationNanosOrNull
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import utils.decodeBase64OrNull

private val PeerFingerprint = Regex("[0-9a-f]{64}")

internal data class EndpointFieldError(val message: Int, val argument: String = "")

internal fun EndpointEditorDocument.validate(
    detours: List<String>? = null,
    resolvers: List<String>? = null,
): Map<String, EndpointFieldError> {
    val errors = mutableMapOf<String, EndpointFieldError>()
    if (root.hasUnsupportedTlsMode()) errors["tls"] = EndpointFieldError(R.string.unsupported_by_core, "REALITY")
    if (root.hasUnsupportedTailscaleSshServer()) errors["ssh_server"] = EndpointFieldError(R.string.unsupported_by_core, "Tailscale SSH")
    fun invalid(path: String) {
        errors[path] = EndpointFieldError(R.string.outbound_editor_field_invalid, path)
    }
    fun required(path: String, other: String = "") {
        if (!has(path)) {
            errors[path] = if (other.isEmpty()) EndpointFieldError(R.string.common_error_required)
                else EndpointFieldError(R.string.endpoint_required_with, other)
        }
    }
    fun conflict(path: String, other: String) {
        errors[path] = EndpointFieldError(R.string.endpoint_conflict, other)
    }
    fun excludes(path: String, vararg others: String) {
        if (has(path)) others.firstOrNull(::has)?.let { conflict(path, it) }
    }
    fun enabled(path: String) = text(path) == "true"
    fun source(path: String) = has(path) || has("${path}_path")
    fun isStringList(value: JsonElement): Boolean =
        (value as? JsonArray ?: listOf(value)).all { it is JsonPrimitive && it.isString }
    if (root.keys.any { it in listOf("endpoints", "outbounds", "inbounds", "services", "dns", "route") }) invalid("type")
    if (get("type") != JsonPrimitive(type)) invalid("type")
    fun check(field: EndpointFieldSpec) {
        val path = field.path
        val value = get(path)
        if (field.required) required(path)
        if (value == null) return
        if (field.arrayOnly && value !is JsonArray) return invalid(path)
        if (field.kind in listOf(EndpointFieldKind.TEXT_LIST, EndpointFieldKind.MULTILINE, EndpointFieldKind.MULTI_SELECT) &&
            !path.endsWith(".reserved") && path !in hashPaths
        ) {
            if (!isStringList(value)) return invalid(path)
        }
        val input = text(path)
        if (path in hashPaths && value.hashEntries().any { it.hashBytes() == null }) invalid(path)
        if (path.endsWith(".reserved") && value !is JsonArray &&
            (value !is JsonPrimitive || !value.isString || value.content.decodeBase64OrNull()?.size != 3)
        ) invalid(path)
        when (path) {
            "inet4_bind_address" -> if (!isIpv4Address(input)) invalid(path)
            "inet6_bind_address" -> if (!isIpv6Address(input)) invalid(path)
            "route_gateway" -> if (!isIpAddress(input)) invalid(path)
            "domain_resolver.client_subnet", "inner_domain_resolver.client_subnet" ->
                if (!isIpAddress(input) && parseCidrAddressOrNull(input) == null) invalid(path)
            "routes", "advertise_routes" -> {
                if ((value as? JsonArray)?.isEmpty() != true && input.lines().any { parseCidrAddressOrNull(it) == null }) {
                    invalid(path)
                }
            }
            "relay_server_static_endpoints" -> if ((value as? JsonArray)?.isEmpty() != true) input.lines().forEach {
                val host = it.substringBeforeLast(':')
                val port = it.substringAfterLast(':')
                if ((!isIpv4Address(host) && !(host.startsWith('[') && host.endsWith(']') &&
                        isIpv6Address(host.drop(1).dropLast(1)))) || port.toUShortOrNull() == null
                ) invalid(path)
            }
            "routing_mark" -> {
                val mark = input.lowercase().replace(Regex("(?<=[0-9a-fxob])_(?=[0-9a-f])"), "")
                val number = when {
                    mark.startsWith("0x") -> mark.drop(2).toUIntOrNull(16)
                    mark.startsWith("0b") -> mark.drop(2).toUIntOrNull(2)
                    mark.startsWith("0o") -> mark.drop(2).toUIntOrNull(8)
                    mark.startsWith('0') -> mark.toUIntOrNull(8)
                    else -> mark.toUIntOrNull()
                }
                if (number == null || '+' in mark) invalid(path)
            }
        }
        if (type == "wireguard" && has(path)) {
            when {
                path == "private_key" || path.endsWith(".public_key") || path.endsWith(".pre_shared_key") ->
                    if (input.decodeBase64OrNull()?.size != 32) invalid(path)
                path == "address" || path.endsWith(".allowed_ips") -> {
                    if (input.lines().any { parseCidrAddressOrNull(it) == null }) invalid(path)
                }
            }
        }
        when (field.kind) {
            EndpointFieldKind.INTEGER -> {
                if ((value as? JsonPrimitive)?.isString != false) {
                    invalid(path)
                } else if (field.signed) {
                    if (input.toLongOrNull() == null) invalid(path)
                } else {
                    val number = input.toULongOrNull()
                    val unusedPort = type == "openvpn-client" && path == "server_port" && has("servers")
                    if (number == null || number > field.maximum ||
                        (number == 0uL && path.substringAfterLast('.') == "server_port" && !unusedPort && type != "ikev2-client")
                    ) {
                        invalid(path)
                    }
                }
            }
            EndpointFieldKind.DURATION -> {
                val seconds = path == "udp_timeout" && type in listOf("tailscale", "openvpn-client") &&
                    (value as? JsonPrimitive)?.isString == false && input.toUIntOrNull() != null
                if (!seconds) {
                    val nanos = singBoxDurationNanosOrNull(input)?.toLong()
                    val wholeSeconds = path in listOf("replay_window_time", "ping_interval", "ping_restart")
                    if (value !is JsonPrimitive || !value.isString || nanos == null || nanos < 0 ||
                        (path == "replay_window_time" && nanos > 600_000_000_000L) ||
                        (wholeSeconds && nanos % 1_000_000_000 != 0L)
                    ) invalid(path)
                }
            }
            EndpointFieldKind.BOOLEAN ->
                if (value !is JsonPrimitive || value.isString || value.booleanOrNull == null) invalid(path)
            EndpointFieldKind.SELECT -> {
                if (value !is JsonPrimitive || value.isString == (path == "version") ||
                    (input !in field.options && (input.isNotEmpty() ||
                        path in listOf("tcp_congestion_control", "h3_congestion_control")))
                ) invalid(path)
            }
            EndpointFieldKind.MULTI_SELECT -> input.lines().filter(String::isNotBlank).forEach { item ->
                if (path == "redirect_gateway_flags" && item.lowercase() in listOf("bypass-dhcp", "bypass-dns")) return@forEach
                if (field.options.none { field.matchesOption(item, it) }) invalid(path)
            }
            EndpointFieldKind.REFERENCE -> {
                if (value is JsonObject && path.endsWith("domain_resolver")) {
                    required("$path.server", path)
                } else {
                    val choices = if (path == "detour") detours else resolvers
                    if (value !is JsonPrimitive || !value.isString || (choices != null && input !in choices)) invalid(path)
                }
            }
            EndpointFieldKind.OBJECT_LIST -> {
                if (value !is JsonArray) {
                    invalid(path)
                    return
                }
                value.forEachIndexed { index, item ->
                    val prefix = "$path.$index."
                    if (item !is JsonObject) invalid(path)
                    field.children.forEach { check(it.copy(path = prefix + it.path)) }
                    when (path) {
                        "form_entries" -> {
                            if (!has(prefix + "submission_key")) {
                                required(prefix + "form_id")
                                required(prefix + "name")
                            }
                            if (enabled(prefix + "promote")) excludes(prefix + "promote", prefix + "value")
                        }
                        "tncc.certificates" -> if (activeFlavor(path) && !source(prefix + "certificate")) required(prefix + "certificate")
                        "servers" -> if (text(prefix + "network").ifEmpty { text("network") }.startsWith("tcp") && text("fragment") != "0") {
                            excludes("fragment", prefix + "network")
                        }
                    }
                }
            }
            EndpointFieldKind.KEY_VALUE ->
                if (value !is JsonObject || !value.values.all(::isStringList)) invalid(path)
            EndpointFieldKind.MULTILINE -> excludes(path, "${path}_path")
            EndpointFieldKind.TEXT_LIST -> when {
                path.endsWith(".reserved") && value is JsonArray && value.isNotEmpty() -> {
                    val bytes = value.all { it is JsonPrimitive && !it.isString && it.content.toUByteOrNull() != null }
                    if (value.size != 3 || !bytes) invalid(path)
                }
                type == "openvpn-client" && path == "tls.peer_fingerprint" -> {
                    val entries = value as? JsonArray ?: listOf(value)
                    if (entries.any { it !is JsonPrimitive || !it.isString || !PeerFingerprint.matches(it.content) }) {
                        invalid(path)
                    }
                }
            }
            EndpointFieldKind.TEXT -> {
                val numeric = path in listOf("routing_mark", "stream_receive_window", "connection_receive_window")
                if (value !is JsonPrimitive || (!value.isString && !(numeric && input.toULongOrNull() != null))) {
                    invalid(path)
                }
            }
        }
    }
    listOf("domain_strategy", "tls.ech.pq_signature_schemes_enabled", "tls.ech.dynamic_record_sizing_disabled")
        .filter { get(it) != null }
        .forEach { errors[it] = EndpointFieldError(R.string.endpoint_remove_deprecated) }
    endpointSections(type).flatMap { it.fields }.forEach { field ->
        var parent = field.path.substringBeforeLast('.', "")
        while (parent.isNotEmpty()) {
            val container = get(parent)
            if (container != null && container !is JsonObject &&
                !(parent.endsWith("domain_resolver") && container is JsonPrimitive && container.isString)
            ) invalid(parent)
            parent = parent.substringBeforeLast('.', "")
        }
        check(field)
    }
    val interfaceName = if (type == "tailscale") "system_interface_name" else "name"
    if (text(interfaceName) == SingBoxTunDevice) invalid(interfaceName)
    fun addresses(): List<String> {
        if (get("address") == null || (get("address") as? JsonArray)?.isEmpty() == true) return emptyList()
        return text("address").lines().mapNotNull {
            val prefix = parseCidrAddressOrNull(it)
            if (prefix == null) invalid("address")
            prefix?.address
        }
    }
    fun pair(prefix: String) {
        val cert = prefix + "certificate"
        val key = prefix + "key"
        if (source(cert) && !source(key)) required(key, cert)
        if (source(key) && !source(cert)) required(cert, key)
    }
    pair("tls.client_")
    when (type) {
        "wireguard" -> if (viaDetour && text("listen_port").toIntOrNull() != 0) excludes("listen_port", "detour")
        "tailscale" -> {
            if (enabled("advertise_exit_node")) excludes("advertise_exit_node", "exit_node")
            text("advertise_routes").lines().mapNotNull(::parseCidrAddressOrNull).forEach { route ->
                if (route.prefixLength == 0 && InetAddress.getByName(route.address).isAnyLocalAddress) {
                    invalid("advertise_routes")
                }
            }
        }
        "ikev2-client" -> {
            val methods = listOf("pre_shared_key", "username", "client_certificate", "eap_tls")
            if (methods.count { source(it) } != 1) {
                errors["pre_shared_key"] = EndpointFieldError(R.string.endpoint_auth_choice)
            }
            pair("client_")
            if (has("username")) required("password", "username")
            if (text("username").encodeToByteArray().size > 256) invalid("username")
            if (has("password")) required("username", "password")
            if (has("eap_tls")) {
                if (!source("eap_tls.client_certificate")) required("eap_tls.client_certificate", "eap_tls")
                if (!source("eap_tls.client_key")) required("eap_tls.client_key", "eap_tls")
            }
            excludes("post_quantum", "ike_proposals")
            if (text("nat_traversal_port") != "0" && text("transport") !in listOf("", "udp")) excludes("nat_traversal_port", "transport")
            if (text("transport") == "tcp" && enabled("tcp_fallback")) conflict("tcp_fallback", "transport")
            if (!enabled("tcp_fallback") && has("tcp_fallback_port") && text("tcp_fallback_port") != "0") invalid("tcp_fallback_port")
        }
        "openconnect" -> {
            pair("tls.mca_")
            if (has("mobile")) {
                required("mobile.platform_version", "mobile")
                required("mobile.device_type", "mobile")
                required("mobile.device_unique_id", "mobile")
            }
            if (has("token")) {
                required("token.mode", "token")
                if (!source("token.secret")) required("token.secret", "token")
                excludes("token.secret", "token.secret_path")
                if (text("token.mode") != "stoken") {
                    excludes("token.mode", "token.pin", "token.password", "token.device_id")
                }
                if (text("token.mode") != "hotp") excludes("token.mode", "token.counter")
            }
            if (activeFlavor("tncc")) {
                excludes("tncc.wrapper_path", "tncc.device_id", "tncc.user_agent", "tncc.certificates")
                if (enabled("tncc.machine_identification_enabled")) {
                    excludes("tncc.wrapper_path", "tncc.machine_identification_enabled")
                } else if (has("tncc.certificates")) {
                    invalid("tncc.machine_identification_enabled")
                }
            }
            if (enabled("compression_disabled") && text("compression_mode") == "all") {
                conflict("compression_mode", "compression_disabled")
            }
            if (!viaDetour && enabled("disable_tcp_keep_alive")) {
                if (enabled("tcp_keep_alive_enabled")) conflict("tcp_keep_alive_enabled", "disable_tcp_keep_alive")
                listOf("tcp_keep_alive", "tcp_keep_alive_interval").forEach {
                    if (singBoxDurationNanosOrNull(text(it))?.signum() == 1) conflict(it, "disable_tcp_keep_alive")
                }
            }
        }
        "openvpn-client" -> {
            if (has("servers")) {
                excludes("servers", "server")
            } else {
                required("server")
                if (has("server")) required("server_port", "server")
            }
            val local = addresses()
            if (has("peer_address") && !isIpv4Address(text("peer_address"))) invalid("peer_address")
            if (has("peer_address_ipv6") && !isIpv6Address(text("peer_address_ipv6"))) invalid("peer_address_ipv6")
            if (text("mode") == "static_key") {
                if (!source("static_key")) required("static_key", "mode")
                required("address", "mode")
                listOf("peer_address", "peer_address_ipv6").forEach { peer ->
                    if (local.any { (':' in it) == (peer == "peer_address_ipv6") }) required(peer, "address")
                    else if (has(peer)) invalid(peer)
                }
                listOf(
                    "tls", "username", "password", "static_challenge", "pull_filters", "data_ciphers",
                    "data_ciphers_fallback",
                ).filter(::has).forEach { conflict(it, "mode") }
                if (text("auth_retry") !in listOf("", "none")) conflict("auth_retry", "mode")
                listOf("static_challenge_echo", "route_no_pull", "renegotiate_disabled")
                    .filter(::enabled).forEach { conflict(it, "mode") }
                listOf("renegotiate_bytes", "renegotiate_packets").forEach {
                    if (has(it) && text(it) != "0") conflict(it, "mode")
                }
                listOf("renegotiate_interval", "tls_timeout", "handshake_window").forEach {
                    if (singBoxDurationNanosOrNull(text(it))?.signum() == 1) conflict(it, "mode")
                }
            } else {
                if (!source("tls.certificate") && !has("tls.peer_fingerprint")) required("tls.certificate")
                listOf("static_key", "static_key_path", "key_direction", "cipher").filter(::has).forEach {
                    conflict(it, "tls")
                }
            }
            if (has("tls.control_wrap")) {
                required("tls.control_wrap.type")
                if (!source("tls.control_wrap.key")) required("tls.control_wrap.key")
                if (text("tls.control_wrap.type") != "tls_auth") {
                    excludes("tls.control_wrap.direction", "tls.control_wrap.type")
                }
            }
            if (text("allow_compression") == "no") {
                val effective = if (has("compression_lzo")) "compression_lzo" else "compression"
                if (text(effective) in listOf("lzo", "lz4", "lz4-v2", "yes", "adaptive", "asym")) {
                    conflict(effective, "allow_compression")
                }
            }
            excludes("tls.remote_certificate_eku", "tls.remote_certificate_tls")
            if (has("tls.version_max") && text("tls.version_min") > text("tls.version_max")) invalid("tls.version_max")
            if (enabled("mss_fix_disabled")) excludes("mss_fix_disabled", "mss_fix", "mss_fix_mode")
            if (has("mss_fix_mode")) required("mss_fix", "mss_fix_mode")
            if (enabled("ping_restart_disabled")) excludes("ping_restart_disabled", "ping_restart")
            if (enabled("renegotiate_disabled")) excludes("renegotiate_disabled", "renegotiate_interval")
            if ((text("fragment").toLongOrNull() ?: 0) in 1L..67L) invalid("fragment")
            if (!has("servers") && text("network").startsWith("tcp") && text("fragment") != "0") excludes("fragment", "network")
        }
        "masque-client" -> {
            val http3 = text("version") !in listOf("1", "2")
            if (!http3) {
                excludes("version", "h3_congestion_control", "disable_path_mtu_discovery", "initial_packet_size")
            }
            if (text("version") == "1") {
                excludes(
                    "version", "idle_timeout", "keep_alive_period", "stream_receive_window",
                    "connection_receive_window", "max_concurrent_streams",
                )
            }
            if (has("tls.max_version") && text("tls.min_version") > text("tls.max_version")) invalid("tls.max_version")
            if (has("address_mode")) required("address", "address_mode")
            val addresses = addresses()
            val local = addresses.map { InetAddress.getByName(it) }
            if (local.any { it.isAnyLocalAddress }) invalid("address")
            if (text("address_mode") == "request" && !enabled("warp.enabled")) {
                if (local.indices.any { ':' in addresses[it] && local[it] is Inet4Address }) invalid("address")
                val ipv4 = local.count { it is Inet4Address }
                if (ipv4 > 1 || local.size - ipv4 > 1) invalid("address")
            }
            if (has("password")) required("username", "password")
            if (text("path").isNotEmpty() && !text("path").startsWith('/')) invalid("path")
            if (enabled("tls.enabled") || enabled("warp.enabled")) {
                val pins = hashPaths + "tls.certificate_pin_sha256"
                pins.forEach { excludes(it, "tls.certificate", "tls.certificate_path") }
                excludes("tls.certificate_pin_sha256", *hashPaths.toTypedArray())
                if (has("tls.certificate_pin_sha256") &&
                    !PeerFingerprint.matches(text("tls.certificate_pin_sha256").replace(":", "").trim().lowercase())
                ) invalid("tls.certificate_pin_sha256")
                if (has("tls.spoof_method")) required("tls.spoof", "tls.spoof_method")
                if (has("tls.spoof")) {
                    val name = text("tls.server_name").ifEmpty { text("server") }
                    if (enabled("tls.disable_sni") || isIpAddress(name) || name.equals(text("tls.spoof"), true)) {
                        invalid("tls.spoof")
                    }
                }
            }
            if (enabled("warp.enabled")) {
                required("address", "warp.enabled")
                required("warp.private_key", "warp.enabled")
                if (text("version") == "1") invalid("version")
                if (text("version") == "2") excludes("warp.enabled", "advertise_routes")
                excludes(
                    "warp.enabled", "username", "password", "protocol", "http2_connect_mode",
                    "capsule_include_context_id", "address_mode", "tls.client_certificate", "tls.client_certificate_path",
                    "tls.client_key", "tls.client_key_path",
                )
                if (text("tls.engine") !in listOf("", "go")) conflict("tls.engine", "warp.enabled")
                if (!enabled("tls.insecure") && hashPaths.none(::has)) required("warp.peer_public_key", "warp.enabled")
                excludes("warp.peer_public_key", "tls.certificate", "tls.certificate_path", "tls.certificate_pin_sha256")
                excludes("warp.peer_public_key", *hashPaths.toTypedArray())
            } else if ((http3 || (text("version") == "2" && enabled("disable_version_fallback"))) && !enabled("tls.enabled")) {
                invalid("tls.enabled")
            }
        }
    }
    return errors
}
