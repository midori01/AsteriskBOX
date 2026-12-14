// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import engine.singbox.config.APP_DIRECT_OUTBOUND
import engine.singbox.config.SingBoxJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import utils.decodeBase64OrNull
import utils.encodeBase64

internal class EndpointEditorDocument(val root: JsonObject) {
    val type = text("type")

    operator fun get(path: String): JsonElement? =
        path.split('.').fold<String, JsonElement?>(root) { current, key ->
            when (current) {
                is JsonObject -> current[key]
                is JsonArray -> key.toIntOrNull()?.let(current::getOrNull)
                else -> null
            }
        }

    fun text(path: String): String {
        val raw = get(path)
        if (path.endsWith(".reserved") && raw is JsonPrimitive) {
            raw.content.decodeBase64OrNull()?.takeIf { it.size == 3 }?.let { bytes ->
                return bytes.joinToString("\n") { it.toUByte().toString() }
            }
        }
        if (path in hashPaths && raw != null) {
            return raw.hashEntries().joinToString("\n") { it.hashBytes()?.encodeBase64() ?: it.toString() }
        }
        return when (val value = raw) {
            is JsonArray -> value.joinToString("\n") { (it as? JsonPrimitive)?.content.orEmpty() }
            is JsonPrimitive -> value.contentOrNull.orEmpty()
            else -> ""
        }
    }

    fun has(path: String): Boolean = when (val value = get(path)) {
        is JsonObject -> true
        is JsonArray -> value.isNotEmpty()
        else -> if (path.isLiteral()) text(path).isNotEmpty() else text(path).isNotBlank()
    }

    val viaDetour get() = has("detour") && text("detour") != APP_DIRECT_OUTBOUND

    fun activeFlavor(path: String): Boolean {
        if (type != "openconnect") return true
        val flavor = text("flavor").ifEmpty { "anyconnect" }
        return when (path.substringBefore('.')) {
            "version", "mobile", "csd", "compression_disabled", "compression_mode",
            "xml_post_disabled", "password_authentication_disabled" -> flavor == "anyconnect"
            "hip" -> flavor == "gp"
            "fortinet_host_check" -> flavor == "fortinet"
            "tncc" -> flavor == "nc"
            else -> true
        }
    }

    fun visible(path: String): Boolean {
        val parent = path.substringBefore('.')
        if (path in listOf("detour", "domain_resolver", "domain_resolver.server")) return false
        if (type == "tailscale" && path == "udp_timeout") return false
        if ('.' in path && !parent.endsWith("domain_resolver")) {
            var container = path.substringBeforeLast('.')
            while (container.isNotEmpty()) {
                val value = get(container)
                if (value != null && value !is JsonObject) return false
                container = container.substringBeforeLast('.', "")
            }
        }
        if (type == "wireguard" && (path.startsWith("tcp_") && path != "tcp_congestion_control" ||
                path == "disable_tcp_keep_alive")
        ) return false
        if (type == "masque-client" && parent == "tls" && path != "tls.enabled") {
            if (text("tls.enabled") != "true" && text("warp.enabled") != "true") return false
            if (path.startsWith("tls.ech.") && path != "tls.ech.enabled") return text("tls.ech.enabled") == "true"
            if (path == "tls.fragment_fallback_delay") return text("tls.fragment") == "segment"
        }
        if (parent == "domain_resolver" || parent == "inner_domain_resolver") {
            return when {
                path == parent -> get(parent) !is JsonObject
                path.endsWith(".server") -> get(parent) is JsonObject
                else -> text(parent).isNotBlank() || has("$parent.server")
            }
        }
        if (has(path)) return true
        if (!activeFlavor(path)) return false
        return when (type) {
            "openvpn-client" -> when (parent) {
                "static_key", "static_key_path", "key_direction", "cipher" -> text("mode") == "static_key"
                "username", "password", "auth_retry", "static_challenge", "static_challenge_echo",
                "data_ciphers", "data_ciphers_fallback", "tls", "route_no_pull", "pull_filters",
                "renegotiate_interval", "renegotiate_disabled",
                "renegotiate_bytes", "renegotiate_packets", "tls_timeout", "handshake_window" ->
                    text("mode") != "static_key" &&
                        (path != "tls.control_wrap.direction" || text("tls.control_wrap.type") == "tls_auth")
                else -> true
            }
            "openconnect" -> when (path) {
                "token.pin", "token.password", "token.device_id" -> text("token.mode") == "stoken"
                "token.counter" -> text("token.mode") == "hotp"
                else -> true
            }
            "ikev2-client" -> when (path) {
                "nat_traversal_port" -> text("transport").ifEmpty { "udp" } == "udp"
                "tcp_fallback" -> text("transport") != "tcp"
                "tcp_fallback_port" -> text("tcp_fallback") == "true"
                else -> true
            }
            "masque-client" -> when (path) {
                "initial_packet_size", "disable_path_mtu_discovery", "h3_congestion_control" ->
                    text("version") !in listOf("1", "2")
                "idle_timeout", "keep_alive_period", "stream_receive_window", "connection_receive_window",
                "max_concurrent_streams" -> text("version") != "1"
                "warp.private_key", "warp.peer_public_key" -> text("warp.enabled") == "true"
                else -> true
            }
            else -> true
        }
    }

    fun set(path: String, value: JsonElement?): EndpointEditorDocument =
        EndpointEditorDocument(root.updated(path, value) as JsonObject)

    fun edit(field: EndpointFieldSpec, input: String): EndpointEditorDocument {
        val path = field.path
        // sing-box 1.15 replaced the fragment/record_fragment booleans with one method.
        val base = if (path == "tls.fragment") {
            val cleared = set("tls.record_fragment", null)
            if (input == "segment") cleared else cleared.set("tls.fragment_fallback_delay", null)
        } else {
            this
        }
        val empty = if (path.isLiteral()) input.isEmpty() else input.isBlank()
        if (empty) {
            return base.set(if (path.endsWith("domain_resolver.server")) path.substringBefore('.') else path, null)
        }
        val value = when (field.kind) {
            EndpointFieldKind.INTEGER -> if (field.signed) {
                input.toLongOrNull()?.let(::JsonPrimitive)
            } else {
                input.toULongOrNull()?.let { SingBoxJson.parseToJsonElement(it.toString()) }
            }
            EndpointFieldKind.BOOLEAN -> JsonPrimitive(input.toBoolean())
            EndpointFieldKind.SELECT -> if (path == "version") JsonPrimitive(input.toInt()) else JsonPrimitive(input)
            EndpointFieldKind.TEXT_LIST, EndpointFieldKind.MULTI_SELECT, EndpointFieldKind.MULTILINE -> {
                val lines = if (field.kind == EndpointFieldKind.MULTILINE) input.lines()
                    else input.lines().map(String::trim).filter(String::isNotEmpty)
                if (path.endsWith(".reserved")) {
                    JsonArray(lines.map { it.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(it) })
                } else {
                    lines.listable(field.arrayOnly)
                }
            }
            else -> JsonPrimitive(input)
        }
        return base.set(path, value ?: JsonPrimitive(input))
    }

    fun headerEntries(): List<Pair<String, String>> =
        (get("headers") as? JsonObject).orEmpty().flatMap { (name, value) ->
            (value as? JsonArray ?: listOf(value)).map { name to (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
        }

    fun setHeaders(entries: List<Pair<String, String>>): EndpointEditorDocument {
        val headers = entries.filter { it.first.isNotBlank() }
            .groupBy({ it.first.trim() }, { it.second })
            .mapValues { it.value.listable() }
        return set("headers", JsonObject(headers).takeIf { it.isNotEmpty() })
    }

    fun json(): String = SingBoxJson.encodeToString(JsonElement.serializer(), root)

    companion object {
        fun parse(json: String, keepTag: Boolean = false): EndpointEditorDocument {
            val root = SingBoxJson.parseToJsonElement(json) as JsonObject
            return EndpointEditorDocument(if (keepTag) root else JsonObject(root - "tag"))
        }
    }
}

private fun List<String>.listable(arrayOnly: Boolean = false): JsonElement =
    if (!arrayOnly && size == 1) JsonPrimitive(first()) else JsonArray(map(::JsonPrimitive))

private fun JsonElement?.updated(path: String, value: JsonElement?): JsonElement? {
    val key = path.substringBefore('.')
    val rest = path.substringAfter('.', "")
    if (this is JsonArray && key.toIntOrNull() != null) {
        val index = key.toInt()
        val updated = get(index).updated(rest, value) ?: JsonObject(emptyMap())
        return JsonArray(toMutableList().apply { this[index] = updated })
    }
    val fields = (this as? JsonObject)?.toMutableMap() ?: mutableMapOf()
    val previous = fields[key]
    val child = if (key in listOf("domain_resolver", "inner_domain_resolver") &&
        previous is JsonPrimitive && previous.isString
    ) JsonObject(mapOf("server" to previous)) else previous
    val next = if (rest.isEmpty()) value else child.updated(rest, value)
    if (next == null) fields.remove(key) else fields[key] = next
    return JsonObject(fields).takeIf { fields.isNotEmpty() }
}

private fun String.isLiteral() = endsWith("password") || endsWith("pre_shared_key") ||
    endsWith(".value") || this in listOf("token.secret", "token.pin", "cookie", "auth_key")

internal val hashPaths = listOf("tls.certificate_sha256", "tls.certificate_public_key_sha256")

internal fun JsonElement.hashEntries(): List<JsonElement> =
    if (this is JsonArray && firstOrNull().let { it !is JsonPrimitive || it.isString }) this else listOf(this)

internal fun JsonElement.hashBytes(): ByteArray? = when {
    this is JsonPrimitive && isString -> content.decodeBase64OrNull()?.takeIf { it.size == 32 }
    this is JsonArray && size == 32 && all { it is JsonPrimitive && !it.isString && it.content.toUByteOrNull() != null } ->
        ByteArray(size) { (get(it) as JsonPrimitive).content.toUByte().toByte() }
    else -> null
}
