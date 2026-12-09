// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.outbound.usecase.importer

// SIP003 treats tls as a flag and mux as an integer, not as YAML booleans.
internal fun Map<*, *>.shadowsocksPluginOptions(plugin: String): String {
    val mode = stringOrEmpty("mode")
    val host = stringOrEmpty("host").ifBlank { "bing.com" }.escapeSip003()
    if (plugin == "obfs-local") {
        require(mode in setOf("http", "tls"))
        return "obfs=$mode;obfs-host=$host"
    }
    require(mode == "websocket")
    require(map("headers").isEmpty())
    val tls = bool("tls")
    if (tls) {
        require(!bool("skip-cert-verify") && clientFingerprint(reality = false).isBlank())
        require(listOf("fingerprint", "certificate", "private-key").none { stringOrEmpty(it).isNotBlank() })
    }
    return buildList {
        add("mode=websocket")
        add("host=$host")
        stringOrEmpty("path").takeIf(String::isNotBlank)?.let { add("path=" + it.escapeSip003()) }
        if (tls) add("tls")
        if ("mux" in this@shadowsocksPluginOptions) add(if (bool("mux")) "mux=1" else "mux=0")
    }.joinToString(";")
}

private fun String.escapeSip003(): String = replace("\\", "\\\\").replace(";", "\\;")
