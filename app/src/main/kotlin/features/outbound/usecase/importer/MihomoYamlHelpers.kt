// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.outbound.usecase.importer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import utils.isHttpHeaderName
import utils.isHttpHeaderValue
import utils.putIfNotBlank
import utils.putIfPositive
import utils.putIfTrue
import utils.putStringArrayIfNotEmpty

internal fun canonicalMihomoOutboundType(type: String): String = when (type) {
    "socks5" -> "socks"
    "ss" -> "shadowsocks"
    "hy1" -> "hysteria"
    "hy2" -> "hysteria2"
    else -> type
}

internal fun Map<*, *>.looksLikeMihomoProxy(): Boolean =
    "type" in this && "name" in this && "outbounds" !in this && "server_port" !in this && "server_ports" !in this &&
        ("realm-opts" in this || ("server" in this && ("port" in this || "ports" in this)))

internal fun Any?.rawScalarString(): String? = when (this) {
    is String, is Number, is Boolean -> toString()
    else -> null
}

internal fun Map<*, *>.requiredScalar(name: String): String =
    requireNotNull(get(name).rawScalarString()?.takeIf(String::isNotBlank)) { "Missing or empty Mihomo $name" }

internal fun Map<*, *>.hasUnsupportedSecurityLayers(): Boolean {
    // Mihomo treats these option blocks as inactive when their activation fields are empty.
    fun Map<*, *>.hasValue(vararg keys: String) = keys.any { this[it] != null && this[it] != "" }
    val shadow = map("shadow-tls-opts")
    return shadow.hasValue("password") || (shadow["version"] ?: 0).toString().toIntOrNull() != 0 ||
        map("restls-opts").hasValue("password", "version-hint", "restls-script") ||
        map("jls-opts").hasValue("username", "password") ||
        map("tlsmirror-opts").hasValue("primary-key")
}

internal val MihomoIpPreferences = setOf("dual", "ipv4-prefer", "ipv6-prefer")

private val AlwaysTlsTypes = setOf("trojan", "hysteria", "hysteria2", "tuic", "anytls", "shadowtls")

internal fun Map<*, *>.usesMihomoTls(type: String): Boolean = type in AlwaysTlsTypes || requestsTls()

internal fun Map<*, *>.tlsServerName(): String = stringOrEmpty("servername").ifBlank { stringOrEmpty("sni") }

internal fun Map<*, *>.requestsTls(): Boolean =
    bool("tls") || stringOrEmpty("security").equals("tls", ignoreCase = true)
internal fun Map<*, *>.packetEncoding(type: String): String {
    val encoding = stringOrEmpty("packet-encoding").lowercase()
    require(encoding in setOf("", "none", "packet", "packetaddr", "xudp"))
    val packet = encoding == "packet" || encoding == "packetaddr"
    return when {
        type == "vmess" && (encoding == "xudp" || bool("xudp")) -> "xudp"
        packet || bool("packet-addr") -> "packetaddr"
        else -> encoding
    }
}

internal fun Map<*, *>.stringOrEmpty(name: String): String = get(name)?.toString().orEmpty()

internal fun Map<*, *>.stringOrEmpty(parent: String, name: String): String =
    map(parent).stringOrEmpty(name)

internal fun Map<*, *>.intOrZero(name: String): Int = when (val value = get(name)) {
    is Number -> value.toInt()
    else -> value?.toString()?.toIntOrNull() ?: 0
}

internal fun Map<*, *>.bool(name: String): Boolean = when (val value = get(name)) {
    is Boolean -> value
    is Number -> value.toInt() != 0
    else -> value?.toString()?.let { it == "1" || it.equals("true", true) } == true
}

internal fun Map<*, *>.map(name: String): Map<*, *> = get(name) as? Map<*, *> ?: emptyMap<Any?, Any?>()

internal fun Map<*, *>.stringList(name: String): List<String> = get(name).asStringList()

private fun Any?.asStringList(): List<String> = when (this) {
    is Iterable<*> -> mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
    else -> listOfNotNull(this?.toString()?.takeIf(String::isNotBlank))
}

internal fun Map<*, *>.headerValues(name: String): List<String> =
    map("headers").entries.firstOrNull { entry ->
        entry.key?.toString()?.equals(name, ignoreCase = true) == true
    }?.value.asStringList()

internal fun Any?.checkedHeaderValue(): String =
    requireNotNull(rawScalarString()?.takeIf(String::isHttpHeaderValue)) { "Invalid Mihomo header value" }

internal fun Map<*, *>.headers(excludeHost: Boolean = false): JsonObject? =
    map("headers").toHeaderObject(excludeHost = excludeHost)

private fun Map<*, *>.toHeaderObject(excludeHost: Boolean = false): JsonObject? {
    if (isEmpty()) return null
    return buildJsonObject {
        this@toHeaderObject.forEach { [key, value] ->
            require(key is String && key.isHttpHeaderName()) { "Invalid Mihomo header name" }
            val skip = excludeHost && key.equals("Host", ignoreCase = true)
            if (value is Iterable<*>) {
                val values = value.map { it.checkedHeaderValue() }.filter(String::isNotBlank)
                if (!skip) putStringArrayIfNotEmpty(key, values)
            } else {
                val text = value.checkedHeaderValue()
                if (!skip && text.isNotBlank()) put(key, text)
            }
        }
    }.takeIf(JsonObject::isNotEmpty)
}

internal fun JsonObjectBuilder.putMihomoSnell(proxy: Map<*, *>): Unit = with(proxy) {
    // Mihomo defaults to v1. sing-box needs an explicit version.
    val version = get("version")?.toString()?.toInt()?.takeUnless { it == 0 } ?: 1
    val psk = requiredScalar("psk")
    val userKey = stringOrEmpty("userkey")
    val mode = stringOrEmpty("mode")
    val obfs = stringOrEmpty("obfs-opts", "mode").lowercase()
    require(version in 1..6 && (version >= 3 || !bool("udp")))
    require(version >= 4 || !bool("reuse"))
    require(version == 6 || (userKey.isBlank() && mode.isBlank()))
    require(userKey.encodeToByteArray().size <= 255)
    put("version", version)
    put("psk", psk)
    putIfTrue("reuse", bool("reuse"))
    if (containsKey("udp") && !bool("udp")) put("network", "tcp")
    if (version == 6) {
        require(psk.encodeToByteArray().size in 12..255 && obfs in setOf("", "none"))
        require(mode in setOf("", "default", "unshaped", "unsafe-raw"))
        putIfNotBlank("userkey", userKey)
        putIfNotBlank("mode", mode)
    } else {
        require(obfs in setOf("", "none", "http") || version <= 3 && obfs == "tls")
        putIfNotBlank("obfs_mode", obfs)
        putIfNotBlank("obfs_host", stringOrEmpty("obfs-opts", "host"))
    }
}

internal fun Map<*, *>.hopIntervals(name: String): Pair<String, String> {
    val value = get(name)?.toString()?.trim().orEmpty()
    if (value.isBlank()) return "" to ""
    val range = Regex("""^(\d+(?:\.\d+)?)s?-(\d+(?:\.\d+)?)s?$""")
        .matchEntire(value)
    return if (range != null) {
        "${range.groupValues[1]}s" to "${range.groupValues[2]}s"
    } else {
        value.asSecondsDuration() to ""
    }
}

internal fun Map<*, *>.secondsDuration(name: String): String =
    get(name)?.toString()?.trim().orEmpty().asSecondsDuration()

internal fun Map<*, *>.millisecondsDuration(name: String): String {
    val value = get(name)?.toString()?.trim().orEmpty()
    if (value.isBlank()) return ""
    if (value.any(Char::isLetter)) return value
    val milliseconds = value.toLongOrNull() ?: return ""
    return if (milliseconds % 1_000L == 0L) {
        "${milliseconds / 1_000L}s"
    } else {
        "${milliseconds}ms"
    }
}

private fun String.asSecondsDuration(): String {
    if (isBlank()) return ""
    return if (any(Char::isLetter)) this else "${this}s"
}

internal fun JsonObjectBuilder.putModernQuicFields(proxy: Map<*, *>) {
    val streamWindow = proxy.intOrZero("max-stream-receive-window")
        .takeIf { it > 0 }
        ?: proxy.intOrZero("recv-window-conn")
    val connectionWindow = proxy.intOrZero("max-connection-receive-window")
        .takeIf { it > 0 }
        ?: proxy.intOrZero("recv-window")
    putIfPositive("stream_receive_window", streamWindow)
    putIfPositive("connection_receive_window", connectionWindow)
    if (proxy.bool("disable-mtu-discovery") || proxy.bool("disable_mtu_discovery")) {
        put("disable_path_mtu_discovery", true)
    }
}
