// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.usecase.importer

import app.SupportedSingBoxEndpointTypes
import app.isManagedSingBoxTag
import engine.singbox.config.hasUnsupportedTailscaleSshServer
import engine.singbox.config.hasUnsupportedTlsMode
import engine.singbox.config.importedDialOptions
import engine.singbox.config.SingBoxDeprecatedConfigValidator
import engine.singbox.config.SingBoxJson
import features.endpoint.editor.EndpointEditorDocument
import features.endpoint.editor.validate
import features.endpoint.model.EndpointImportFormat
import features.endpoint.model.ImportedSingBoxEndpoint
import features.importing.ImportIssue
import features.importing.ImportIssueReason
import features.importing.ImportIssueSeverity
import features.importing.ImportLimitException
import features.importing.ImportMutation
import features.importing.ImportMutationCode
import features.importing.ImportOutcome
import features.importing.ImportStage
import features.importing.importParseError
import features.importing.requireImportCandidateCount
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import utils.stringOrNull

internal object SingBoxEndpointImporter {
    fun parseImportOutcome(content: String): ImportOutcome<ImportedSingBoxEndpoint> {
        require(content.isNotBlank()) { "Endpoint import content is empty" }
        val element = SingBoxJson.parseToJsonElement(content)
        val mutations = mutableListOf<ImportMutation>()
        val endpoints = when (element) {
            is JsonArray -> element
            is JsonObject -> if ("endpoints" in element) {
                element.keys.filterNot { it == "endpoints" }.forEach {
                    mutations += ImportMutation(
                        code = ImportMutationCode.IGNORED_SECTION,
                        message = "Ignored a top-level sing-box section",
                    )
                }
                element["endpoints"] as? JsonArray
                    ?: throw IllegalArgumentException(
                        "sing-box configuration must contain an endpoints array",
                    )
            } else {
                JsonArray(listOf(element))
            }
            else -> throw IllegalArgumentException("Endpoint import must be a JSON object or array")
        }
        try {
            requireImportCandidateCount(endpoints.size)
        } catch (error: ImportLimitException) {
            return ImportOutcome(
                format = EndpointImportFormat.JSON,
                detectedCount = endpoints.size,
                accepted = emptyList(),
                issues = listOf(
                    ImportIssue(
                        reason = error.reason,
                        severity = ImportIssueSeverity.ERROR,
                        stage = ImportStage.PARSE,
                        message = error.message ?: "Endpoint import contains too many candidates",
                    ),
                ),
                mutations = mutations,
            )
        }
        val issues = mutableListOf<ImportIssue>()
        val imported = endpoints.mapIndexedNotNull { index, item ->
            val endpoint = (item as? JsonObject)?.importedDialOptions()
            if (endpoint == null) {
                issues += importParseError(
                    reason = ImportIssueReason.INVALID_ENTRY,
                    sourceIndex = index,
                    message = "Endpoint entry must be a JSON object",
                )
                return@mapIndexedNotNull null
            }
            val type = endpoint.stringOrNull("type")
            if (type.isNullOrBlank()) {
                issues += importParseError(
                    reason = ImportIssueReason.INVALID_FIELD,
                    sourceIndex = index,
                    message = "Endpoint entry has no type",
                )
                return@mapIndexedNotNull null
            }
            if (type !in SupportedSingBoxEndpointTypes) {
                issues += importParseError(
                    reason = ImportIssueReason.UNSUPPORTED_TYPE,
                    sourceIndex = index,
                    message = "Endpoint type is not supported",
                    detectedType = type,
                )
                return@mapIndexedNotNull null
            }
            val validation = runCatching {
                SingBoxDeprecatedConfigValidator.validate(
                    buildJsonObject { put("endpoints", JsonArray(listOf(endpoint))) },
                )
            }
            if (validation.isFailure) {
                issues += importParseError(
                    reason = ImportIssueReason.UNSUPPORTED_OPTION,
                    sourceIndex = index,
                    message = "Endpoint entry uses deprecated or unsupported options",
                    detectedType = type,
                )
                return@mapIndexedNotNull null
            }
            val document = EndpointEditorDocument(endpoint)
            val unsafe = type == "openconnect" && listOf("csd", "hip", "tncc").any { document.text("$it.wrapper_path").isNotEmpty() }
            val validationErrors = document.validate()
            val unsupportedTls = endpoint.hasUnsupportedTlsMode()
            val unsupportedSsh = endpoint.hasUnsupportedTailscaleSshServer()
            val unsupported = unsupportedTls || unsupportedSsh
            if (unsafe || validationErrors.isNotEmpty()) {
                issues += importParseError(
                    reason = when {
                        unsafe -> ImportIssueReason.UNSAFE_EXTERNAL_REFERENCE
                        unsupported -> ImportIssueReason.UNSUPPORTED_OPTION
                        else -> ImportIssueReason.INVALID_FIELD
                    },
                    sourceIndex = index,
                    message = when {
                        unsafe -> "External OpenConnect wrappers are unsupported"
                        unsupportedTls -> "TLS mode is not supported"
                        unsupportedSsh -> "Tailscale SSH server is not supported"
                        else -> "Invalid endpoint fields"
                    },
                    detectedType = type,
                )
                return@mapIndexedNotNull null
            }
            val sourceTag = endpoint.stringOrNull("tag")?.trim().orEmpty()
            val remarks = sourceTag
                .takeUnless { element is JsonObject && "endpoints" !in element && isManagedSingBoxTag(it) }
                ?.takeIf(String::isNotBlank)
                ?: "$type-${index + 1}"
            ImportedSingBoxEndpoint(
                sourceIndex = index,
                sourceTag = sourceTag,
                remarks = remarks,
                type = type,
                json = SingBoxJson.encodeToString(JsonElement.serializer(), endpoint),
            ).withIdentity()
        }
        if (endpoints.isEmpty()) {
            issues += ImportIssue(
                reason = ImportIssueReason.NO_SUPPORTED_ITEMS,
                severity = ImportIssueSeverity.ERROR,
                stage = ImportStage.PARSE,
                message = "No endpoints were found in the JSON document",
            )
        }
        return ImportOutcome(
            format = EndpointImportFormat.JSON,
            detectedCount = endpoints.size,
            accepted = imported,
            issues = issues,
            mutations = mutations,
        )
    }
}
