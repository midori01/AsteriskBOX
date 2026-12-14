// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.model

import engine.singbox.config.SingBoxJson
import features.importing.ImportFormat
import features.importing.ImportOutcome
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class EndpointImportFormat(
    override val id: String,
) : ImportFormat {
    JSON("json"),
    WIREGUARD_URL("wireguard_url"),
    WIREGUARD_CONFIG("wireguard_config"),
    OPENVPN("openvpn"),
    OPENCONNECT("openconnect"),
}

internal data class RecognizedEndpointImport(
    val outcome: ImportOutcome<ImportedSingBoxEndpoint>,
)

internal data class ImportedSingBoxEndpoint(
    val sourceIndex: Int? = null,
    val sourceTag: String = "",
    val remarks: String,
    val type: String,
    val json: String,
) {
    fun withIdentity(
        type: String = this.type,
        remarks: String = this.remarks,
    ): ImportedSingBoxEndpoint {
        val parsed = SingBoxJson.parseToJsonElement(json) as? JsonObject
            ?: throw IllegalArgumentException("Endpoint must be a JSON object")
        val normalized = JsonObject(
            buildMap {
                putAll(parsed)
                put("type", JsonPrimitive(type))
            },
        )
        return copy(
            type = type,
            remarks = remarks.trim(),
            json = SingBoxJson.encodeToString(JsonElement.serializer(), normalized),
        )
    }
}
