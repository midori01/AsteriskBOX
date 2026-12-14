// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.usecase

import app.AppState
import app.EndpointResolverFields
import app.SingBoxEndpointState
import app.managedEndpointTag
import app.rewriteEndpointResolvers
import app.selectableDetourOutbounds
import engine.singbox.config.APP_DIRECT_OUTBOUND
import engine.singbox.config.SingBoxJson
import features.endpoint.model.ImportedSingBoxEndpoint
import features.importing.ImportFingerprint
import features.importing.ImportIssue
import features.importing.ImportIssueReason
import features.importing.ImportMutation
import features.importing.ImportOutcome
import features.importing.IndexedImportCandidate
import features.importing.deduplicateImportCandidates
import features.importing.importFingerprint
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import utils.hasNonBlankString
import utils.stringOrNull

private fun tailscaleStateDirectory(id: Int): String = "tailscale-$id"

internal fun AppState.withImportedEndpoints(
    imported: List<ImportedSingBoxEndpoint>,
    importedTagMap: Map<String, String>,
): AppState {
    val assigned = imported.mapIndexed { index, endpoint ->
        endpoint to (nextEndpointId + index)
    }
    val detourReferences = selectableDetourOutbounds(this, "").mapTo(mutableSetOf()) { it.tag }
    detourReferences.remove(APP_DIRECT_OUTBOUND)
    detourReferences.addAll(importedTagMap.values)
    val dnsServerReferences = dnsServers.mapTo(mutableSetOf()) { it.tag }
    // Persist separate identities when adding peers. Reordering or deleting another
    // endpoint must never change which Tailscale login this endpoint uses.
    val hasMultipleTailscaleEndpoints = endpoints.any { it.type == "tailscale" } ||
        imported.count { it.type == "tailscale" } > 1
    val added = assigned.map { (endpoint, endpointId) ->
        val source = SingBoxJson.parseToJsonElement(endpoint.json) as? JsonObject
            ?: throw IllegalArgumentException("Endpoint must be a JSON object")
        val normalized = source.toMutableMap().apply {
            put("type", JsonPrimitive(endpoint.type))
            put("tag", JsonPrimitive(managedEndpointTag(endpointId, endpoint.remarks)))
            if (hasMultipleTailscaleEndpoints && endpoint.type == "tailscale" && "state_directory" !in source) {
                put("state_directory", JsonPrimitive(tailscaleStateDirectory(endpointId)))
            }
            val detour = (get("detour") as? JsonPrimitive)?.contentOrNull
            val target = importedTagMap[detour] ?: detour
            if (target in detourReferences) put("detour", JsonPrimitive(target)) else remove("detour")
            rewriteEndpointResolvers { it.takeIf(dnsServerReferences::contains) }
        }
        SingBoxEndpointState(
            id = endpointId,
            remarks = endpoint.remarks.trim(),
            type = endpoint.type,
            json = SingBoxJson.encodeToString(
                JsonElement.serializer(),
                JsonObject(normalized),
            ),
        )
    }
    return copy(
        endpoints = endpoints + added,
        nextEndpointId = nextEndpointId + assigned.size,
    )
}

internal data class EndpointImportPlan(
    val state: AppState,
    val outcome: ImportOutcome<ImportedSingBoxEndpoint>,
    val committed: Boolean,
)

internal fun AppState.planEndpointImport(
    parsed: ImportOutcome<ImportedSingBoxEndpoint>,
): EndpointImportPlan {
    val identities = mutableMapOf<ImportFingerprint, Int>()
    val localTags = mutableMapOf<String, Int>()
    val selectable = selectableDetourOutbounds(this, "").mapTo(mutableSetOf()) { it.tag }
    selectable.remove(APP_DIRECT_OUTBOUND)
    val dns = dnsServers.mapTo(mutableSetOf()) { it.tag }
    val rejected = mutableSetOf<ImportedSingBoxEndpoint>()
    fun fingerprints(
        rows: List<ImportedSingBoxEndpoint>,
        aliases: Map<String, ImportedSingBoxEndpoint>,
        ambiguous: Set<String> = emptySet(),
    ): Map<ImportedSingBoxEndpoint, ImportFingerprint> {
        val roots = rows.associateWith { SingBoxJson.parseToJsonElement(it.json) as JsonObject }
        val result = mutableMapOf<ImportedSingBoxEndpoint, ImportFingerprint>()
        // Walk forward references first, then intern each target by content rather than its local tag.
        rows.forEach { start ->
            val chain = linkedSetOf<ImportedSingBoxEndpoint>()
            var row = start
            while (row !in result) {
                val target = roots.getValue(row).stringOrNull("detour")
                if (!chain.add(row) || row in rejected || row.sourceTag in ambiguous || target in ambiguous) {
                    rejected.addAll(chain)
                    break
                }
                row = aliases[target] ?: break
            }
            if (start in rejected) return@forEach
            chain.reversed().forEach { current ->
                val root = roots.getValue(current)
                val detour = root.stringOrNull("detour")
                val target = aliases[detour]
                val identity = if (target == null) localTags[detour] else result[target]?.let(identities::get)
                val normalized = JsonObject(root.toMutableMap().apply {
                    if (identity != null) put("detour", JsonPrimitive(identity))
                    else if (detour !in selectable) remove("detour")
                    rewriteEndpointResolvers { it.takeIf(dns::contains) }
                })
                val fingerprint = importFingerprint(current.type, current.remarks, normalized.toString())
                identities.putIfAbsent(fingerprint, identities.size)
                result[current] = fingerprint
            }
        }
        return result
    }
    val storedRows = endpoints.map {
        ImportedSingBoxEndpoint(sourceTag = it.tag, remarks = it.remarks, type = it.type, json = it.json)
    }
    val existing = fingerprints(storedRows, storedRows.associateBy { it.sourceTag }).entries.associateTo(mutableMapOf()) { (row, fingerprint) ->
        localTags[row.sourceTag] = identities.getValue(fingerprint)
        fingerprint to row.sourceTag
    }
    // A repeat import can omit the directory we assigned on the first import.
    val storedAliases = storedRows.associateBy { it.sourceTag }
    endpoints.forEach { endpoint ->
        if (endpoint.type != "tailscale") return@forEach
        val json = SingBoxJson.parseToJsonElement(endpoint.json) as? JsonObject ?: return@forEach
        if (json.stringOrNull("state_directory") != tailscaleStateDirectory(endpoint.id)) return@forEach
        val aliasRow = ImportedSingBoxEndpoint(
            sourceTag = endpoint.tag,
            remarks = endpoint.remarks,
            type = endpoint.type,
            json = JsonObject(json - "state_directory").toString(),
        )
        fingerprints(listOf(aliasRow), storedAliases)[aliasRow]?.let { fingerprint ->
            existing.putIfAbsent(fingerprint, endpoint.tag)
        }
    }
    val grouped = parsed.accepted.filter { it.sourceTag.isNotBlank() }.groupBy { it.sourceTag }
    val aliases = grouped.filterValues { it.size == 1 }.mapValues { it.value.single() }
    val candidates = fingerprints(parsed.accepted, aliases, grouped.keys - aliases.keys)
    val issues = parsed.issues + parsed.accepted.filter { it in rejected }.map {
        ImportIssue(ImportIssueReason.INVALID_FIELD, it.sourceIndex, "Ambiguous or cyclic endpoint reference")
    }
    val deduplicated = deduplicateImportCandidates(
        candidates = parsed.accepted.filterNot { it in rejected }.map { IndexedImportCandidate(it.sourceIndex, it) },
        existingFingerprints = existing.keys,
        fingerprint = candidates::getValue,
    )
    val outcome = parsed.copy(
        accepted = deduplicated.accepted,
        duplicateCount = parsed.duplicateCount + deduplicated.duplicateCount,
        issues = issues,
        mutations = parsed.mutations + deduplicated.mutations,
    )
    if (outcome.accepted.isEmpty()) {
        return EndpointImportPlan(this, outcome, committed = false)
    }
    val targets = existing.toMutableMap()
    outcome.accepted.forEachIndexed { index, row ->
        targets[candidates.getValue(row)] = managedEndpointTag(nextEndpointId + index, row.remarks)
    }
    val importedTags = aliases.filterValues { it in candidates }.mapValues { (_, row) ->
        targets.getValue(candidates.getValue(row))
    }
    val applied = withImportedEndpoints(outcome.accepted, importedTags)
    val stored = applied.endpoints.takeLast(outcome.accepted.size)
    val referenceMutations = outcome.accepted.zip(stored).flatMap { (source, target) ->
        val sourceJson = SingBoxJson.parseToJsonElement(source.json) as? JsonObject
            ?: return@flatMap emptyList()
        val targetJson = SingBoxJson.parseToJsonElement(target.json) as? JsonObject
            ?: return@flatMap emptyList()
        buildList {
            if (sourceJson.hasNonBlankString("detour") && !targetJson.hasNonBlankString("detour")) {
                add(
                    ImportMutation(
                        sourceIndex = source.sourceIndex,
                        message = "Removed an unresolved endpoint detour",
                    ),
                )
            }
            EndpointResolverFields.forEach { field ->
                if (field in sourceJson && field !in targetJson) {
                    add(
                        ImportMutation(
                            sourceIndex = source.sourceIndex,
                            message = "Removed an unresolved endpoint $field",
                        ),
                    )
                }
            }
        }
    }
    return EndpointImportPlan(
        state = applied,
        outcome = outcome.copy(
            mutations = outcome.mutations + referenceMutations,
        ),
        committed = true,
    )
}
