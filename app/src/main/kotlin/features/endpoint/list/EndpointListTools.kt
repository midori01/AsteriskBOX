// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import app.SingBoxEndpointState
import app.SupportedSingBoxEndpointTypes
import engine.singbox.config.SingBoxImportJson
import engine.singbox.config.SingBoxJson
import features.endpoint.editor.EndpointEditorDocument
import features.endpoint.editor.validate
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class EndpointBatchDeleteAction {
    DUPLICATES,
    INVALID,
    ALL,
}

internal fun duplicateEndpointReplacements(
    endpoints: List<SingBoxEndpointState>,
    selectedTags: Set<String>,
): Map<SingBoxEndpointState, String> {
    val groups = endpoints.mapNotNull { endpoint ->
        val root = runCatching { SingBoxJson.parseToJsonElement(endpoint.json) as? JsonObject }.getOrNull()
            ?: return@mapNotNull null
        (endpoint.type to JsonObject(root - "tag")) to endpoint
    }.groupBy({ it.first }, { it.second })
    return buildMap {
        groups.values.forEach { group ->
            val survivor = group.firstOrNull { it.tag in selectedTags } ?: group.first()
            group.filter { it != survivor && it.tag !in selectedTags }.forEach { put(it, survivor.tag) }
        }
    }
}

internal fun isInvalidEndpoint(endpoint: SingBoxEndpointState): Boolean {
    return try {
        val parsed = try {
            SingBoxImportJson.parseToJsonElement(endpoint.json) as? JsonObject ?: return true
        } catch (_: SerializationException) {
            return true
        }
        if (endpoint.type !in SupportedSingBoxEndpointTypes) return true
        val root = JsonObject(parsed + mapOf("type" to JsonPrimitive(endpoint.type), "tag" to JsonPrimitive(endpoint.tag)))
        EndpointEditorDocument(root).validate().isNotEmpty()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
}
