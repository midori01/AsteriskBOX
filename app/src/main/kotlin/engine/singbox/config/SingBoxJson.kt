// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import utils.stringOrNull

internal val SingBoxJson = Json {
    ignoreUnknownKeys = false
    isLenient = false
    explicitNulls = false
    prettyPrint = true
    prettyPrintIndent = "  "
}

internal val SingBoxImportJson = Json(SingBoxJson) {
    allowComments = true
}

internal fun parseSingBoxJson(content: String): JsonObject {
    if (content.isBlank()) {
        error("sing-box configuration is empty")
    }
    return SingBoxImportJson.parseToJsonElement(content) as? JsonObject
        ?: error("sing-box configuration root must be a JSON object")
}

internal fun encodeSingBoxJson(root: JsonObject): String =
    SingBoxJson.encodeToString(JsonElement.serializer(), root).trimEnd('\r', '\n') + "\n"

internal fun JsonObject.updated(
    name: String,
    value: JsonElement?,
): JsonObject = JsonObject(
    buildMap {
        putAll(this@updated)
        if (value == null) {
            remove(name)
        } else {
            put(name, value)
        }
    },
)

internal fun jsonPointerToken(value: String): String =
    value.replace("~", "~0").replace("/", "~1")

internal fun JsonObject.hasUnsupportedTlsMode(): Boolean =
    ((get("tls") as? JsonObject)?.get("reality") as? JsonObject)?.get("enabled") == JsonPrimitive(true)

internal fun JsonObject.hasUnsupportedTailscaleSshServer(): Boolean =
    get("type") == JsonPrimitive("tailscale") && when (val ssh = get("ssh_server")) {
        is JsonPrimitive -> !ssh.isString && ssh.booleanOrNull == true
        is JsonObject -> ssh["enabled"] == JsonPrimitive(true)
        else -> false
    }

internal fun JsonObject.withoutClientFingerprint(): JsonObject {
    val tls = get("tls") as? JsonObject ?: return this
    if ("utls" !in tls) return this
    return updated("tls", JsonObject(tls - "utls"))
}

internal fun JsonObject.withSanitizedTransportOptions(): JsonObject {
    val transport = get("transport") as? JsonObject ?: return this
    val sanitized = when (transport.stringOrNull("type")) {
        "httpupgrade" -> JsonObject(transport - "max_early_data" - "early_data_header_name")
        "grpc" -> JsonObject(transport - "permit_without_stream")
        else -> transport
    }
    return if (sanitized === transport) this else updated("transport", sanitized)
}

internal fun JsonObject.importedDialOptions(): JsonObject =
    JsonObject(this - "network_strategy" - "network_type" - "fallback_network_type").withoutClientFingerprint()

internal fun JsonObject.sanitizedStoredNode(type: String): JsonObject {
    val node = withoutClientFingerprint().withSanitizedTransportOptions()
    return if (type == "tailscale" && "ssh_server" in node) JsonObject(node - "ssh_server") else node
}
