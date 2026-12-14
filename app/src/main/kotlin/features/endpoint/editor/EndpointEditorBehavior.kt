// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import engine.singbox.config.withoutClientFingerprint
import app.SupportedSingBoxEndpointTypes
import app.managedEndpointTag
import engine.singbox.config.APP_DIRECT_OUTBOUND
import engine.singbox.config.SingBoxJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun formatEndpointJson(json: String): String {
    val endpoint = SingBoxJson.parseToJsonElement(json.trim()) as? JsonObject
        ?: throw IllegalArgumentException("Endpoint must be a JSON object")
    return SingBoxJson.encodeToString(JsonElement.serializer(), endpoint)
}

internal fun newEndpointJson(type: String): String {
    require(type in SupportedSingBoxEndpointTypes)
    return SingBoxJson.encodeToString(
        JsonElement.serializer(),
        buildJsonObject {
            put("type", type)
            when (type) {
                "wireguard" -> {
                    put("address", JsonArray(emptyList()))
                    put("private_key", "")
                }
                "masque-client" -> {
                    put("server", "")
                    put("server_port", 0)
                    put("tls", JsonObject(emptyMap()))
                }
                "openconnect", "ikev2-client" -> put("server", "")
            }
        },
    )
}

internal fun endpointJsonForStorage(
    endpointId: Int,
    type: String,
    remarks: String,
    json: String,
): String {
    val endpoint = (SingBoxJson.parseToJsonElement(json) as JsonObject).withoutClientFingerprint()
    return SingBoxJson.encodeToString(
        JsonElement.serializer(),
        JsonObject(
            endpoint.toMutableMap().apply {
                if (get("detour") == JsonPrimitive(APP_DIRECT_OUTBOUND)) remove("detour")
                put("type", JsonPrimitive(type))
                put("tag", JsonPrimitive(managedEndpointTag(endpointId, remarks)))
            },
        ),
    )
}
