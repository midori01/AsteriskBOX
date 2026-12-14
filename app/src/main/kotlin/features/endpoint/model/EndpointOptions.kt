// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.model

import app.SingBoxEndpointState
import engine.singbox.config.SingBoxJson
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import utils.stringOrNull

internal data class EndpointMetadata(
    val pingHost: String? = null,
    val endpointSummary: String? = null,
)

internal fun parseEndpointMetadata(endpoint: SingBoxEndpointState): EndpointMetadata {
    val json = runCatching { SingBoxJson.parseToJsonElement(endpoint.json) as? JsonObject }.getOrNull()
    return when (endpoint.type) {
        "wireguard" -> {
            val peer = (json?.get("peers") as? JsonArray)
                ?.filterIsInstance<JsonObject>()?.firstOrNull { !it.stringOrNull("address").isNullOrBlank() }
            val address = peer?.stringOrNull("address")?.trim()?.takeIf(String::isNotEmpty)
            val port = peer?.stringOrNull("port")?.trim()?.takeIf(String::isNotEmpty)
            if (address == null) {
                EndpointMetadata()
            } else {
                EndpointMetadata(
                    pingHost = address.removeSurrounding("[", "]").takeIf(String::isNotEmpty),
                    endpointSummary = formatHostPort(address, port),
                )
            }
        }

        "openvpn-client" -> {
            val firstServer = (json?.get("servers") as? JsonArray)
                ?.filterIsInstance<JsonObject>()?.firstOrNull { !it.stringOrNull("server").isNullOrBlank() }
            val server = (firstServer?.stringOrNull("server") ?: json?.stringOrNull("server"))
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            val port = (firstServer?.stringOrNull("server_port") ?: json?.stringOrNull("server_port"))
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            if (server == null) {
                EndpointMetadata()
            } else {
                EndpointMetadata(
                    pingHost = server.removeSurrounding("[", "]").takeIf(String::isNotEmpty),
                    endpointSummary = formatHostPort(server, port),
                )
            }
        }

        "openconnect" -> {
            val server = json?.stringOrNull("server")?.trim()?.takeIf(String::isNotEmpty)
                ?: return EndpointMetadata()
            val host = extractHostFromUrlOrHost(server)
            EndpointMetadata(
                pingHost = host,
                endpointSummary = host ?: server,
            )
        }

        "masque-client" -> {
            val server = json?.stringOrNull("server")?.trim()?.takeIf(String::isNotEmpty)
                ?: return EndpointMetadata()
            val port = json.stringOrNull("server_port")?.trim()?.takeIf(String::isNotEmpty)
            EndpointMetadata(
                pingHost = server.removeSurrounding("[", "]").takeIf(String::isNotEmpty),
                endpointSummary = formatHostPort(server, port),
            )
        }

        "ikev2-client" -> {
            val server = json?.stringOrNull("server")?.trim()?.takeIf(String::isNotEmpty)
                ?: return EndpointMetadata()
            val port = json.stringOrNull("server_port")?.trim()?.takeIf(String::isNotEmpty)
            EndpointMetadata(
                pingHost = server.removeSurrounding("[", "]").takeIf(String::isNotEmpty),
                endpointSummary = formatHostPort(server, port),
            )
        }

        "tailscale" -> {
            val controlUrl = json?.stringOrNull("control_url")?.trim()?.takeIf(String::isNotEmpty)
            val summary = controlUrl?.let { url -> extractHostFromUrlOrHost(url) ?: url } ?: "Tailscale"
            EndpointMetadata(
                pingHost = null,
                endpointSummary = summary,
            )
        }

        else -> EndpointMetadata()
    }
}

private fun formatHostPort(host: String, port: String?): String = when {
    port.isNullOrBlank() -> host
    ':' in host && !host.startsWith('[') -> "[$host]:$port"
    else -> "$host:$port"
}

private fun extractHostFromUrlOrHost(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (':' in trimmed && "://" !in trimmed && trimmed.count { it == ':' } > 1) {
        return trimmed.removeSurrounding("[", "]").takeIf(String::isNotEmpty)
    }
    val url = if ("://" in trimmed) trimmed else "https://$trimmed"
    return runCatching {
        URI(url).host?.removeSurrounding("[", "]")?.takeIf(String::isNotEmpty)
    }.getOrNull() ?: trimmed.removeSurrounding("[", "]").takeIf(String::isNotEmpty)
}
