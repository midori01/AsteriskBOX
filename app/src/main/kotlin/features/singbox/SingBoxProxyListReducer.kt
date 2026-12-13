// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import app.modes.SingBoxProxyLayoutAuto
import app.modes.SingBoxProxyLayoutDouble
import app.AppState
import app.modes.SingBoxProxyLayoutMultiple
import app.modes.SingBoxProxyLayoutSingle
import app.modes.SingBoxProxySortDefault
import app.modes.SingBoxProxySortDelay
import app.modes.SingBoxProxySortName
import app.currentManagedTagsByIdentity
import app.outboundSelectionTag
import app.resolveRuntimeManagedTag
import app.selectableManagedOutbounds
import app.withCanonicalManagedTagReferences
import engine.singbox.config.APP_DIRECT_OUTBOUND
import engine.singbox.config.APP_GLOBAL_SELECTOR
import engine.singbox.config.SingBoxOutboundCompiler
import engine.singbox.runtime.SingBoxProxiesState
import engine.singbox.runtime.SingBoxProxyGroup
import engine.singbox.runtime.SingBoxProxyNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class SingBoxProxyDelayStatus {
    NotTested,
    Testing,
    Measured,
    Failed,
}

internal fun singBoxProxyNodeGridItemKey(name: String, index: Int, delaySortEnabled: Boolean, groupName: String): String =
    if (delaySortEnabled) "delay-slot:${groupName.length}:$groupName:$index" else "node:${groupName.length}:$groupName:$name"

internal fun resolveSingBoxProxyDelayStatus(
    nodeName: String,
    delay: Int?,
    delayUpdatedAtEpochSeconds: Long?,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): SingBoxProxyDelayStatus {
    val testingBaseline = testingBaselines[nodeName]
    val hasFreshMeasuredDelay =
        delay != null &&
            delay >= 0 &&
            delayUpdatedAtEpochSeconds != null &&
            testingBaseline != null &&
            delayUpdatedAtEpochSeconds > testingBaseline
    return when {
        hasFreshMeasuredDelay -> SingBoxProxyDelayStatus.Measured
        testingBaseline != null -> SingBoxProxyDelayStatus.Testing
        nodeName in failedNodes -> SingBoxProxyDelayStatus.Failed
        delay != null && delay >= 0 -> SingBoxProxyDelayStatus.Measured
        delay != null -> SingBoxProxyDelayStatus.Failed
        else -> SingBoxProxyDelayStatus.NotTested
    }
}

/**
 * Resolves any managed tag (node, group, selector, direct) to the name the
 * user sees, so a selector that points at a group still reads as a name.
 */
internal fun managedOutboundAlias(state: AppState, tag: String?): String? {
    if (tag.isNullOrBlank()) return null
    // Direct/global carry their tag as label; callers substitute a localized
    // name for those two, so never return the raw tag here.
    if (tag == APP_DIRECT_OUTBOUND || tag == APP_GLOBAL_SELECTOR) return null
    val outboundTag = state.outboundSelectionTag(tag)
    val choices = selectableManagedOutbounds(state)
    choices.firstOrNull { choice -> choice.tag == outboundTag }
        ?.label
        ?.takeIf { label -> label.isNotBlank() }
        ?.let { return it }
    val resolvedTag = resolveRuntimeManagedTag(outboundTag, state.currentManagedTagsByIdentity())
    if (resolvedTag == outboundTag) return null
    return choices.firstOrNull { choice -> choice.tag == resolvedTag }
        ?.label
        ?.takeIf { label -> label.isNotBlank() }
}

/**
 * Follows the global selector down through nested groups to the node that
 * actually carries traffic. The runtime names nodes by their managed tag.
 */
internal fun activeSingBoxNodeTag(proxies: SingBoxProxiesState): String? {
    val groups = proxies.groups
    val root = groups.firstOrNull { group -> group.name == APP_GLOBAL_SELECTOR } ?: groups.firstOrNull()
    var name = root?.now?.takeIf { it.isNotBlank() } ?: return null
    // Nesting is shallow, so a linear lookup per level beats building a map on every snapshot;
    // the hop limit stops a selector cycle.
    repeat(groups.size) {
        val group = groups.firstOrNull { candidate -> candidate.name == name } ?: return name
        val next = group.now.takeIf { it.isNotBlank() && it != name } ?: return name
        name = next
    }
    return name
}

internal fun prioritizeGlobalSingBoxProxyGroup(
    proxies: SingBoxProxiesState,
): SingBoxProxiesState {
    val [globalSelector, remainingGroups] = proxies.groups.partition { group ->
        group.name == APP_GLOBAL_SELECTOR
    }
    return proxies.copy(groups = globalSelector + remainingGroups)
}

internal fun reduceSingBoxProxyNodeNames(
    group: SingBoxProxyGroup?,
    proxies: SingBoxProxiesState,
    query: String,
    sort: Int,
    displayNames: Map<String, String> = emptyMap(),
    testingBaselines: Map<String, Long> = emptyMap(),
    failedNodes: Set<String> = emptySet(),
    protocolTypes: Map<String, String> = emptyMap(),
): List<String> {
    val keyword = query.trim()
    return group?.all
        ?.filter { nodeName ->
            val node = proxies.node(nodeName)
            val protocolType = protocolTypes[nodeName] ?: node.type
            val displayType = protocolType.displaySingBoxProtocolName()
            keyword.isEmpty() ||
                node.name.contains(keyword, ignoreCase = true) ||
                displayNames[nodeName]?.contains(keyword, ignoreCase = true) == true ||
                protocolType.contains(keyword, ignoreCase = true) ||
                displayType.contains(keyword, ignoreCase = true)
        }
        ?.sortSingBoxProxyNodeNames(
            proxies = proxies,
            sort = resolveSingBoxProxySort(sort),
            displayNames = displayNames,
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
        )
        .orEmpty()
}

internal data class SingBoxProxyGroupSection(
    val group: SingBoxProxyGroup,
    val nodes: List<String>,
)

internal fun reduceSingBoxProxyGroupSections(
    proxies: SingBoxProxiesState,
    query: String,
    sort: Int,
    displayNamesForGroup: (SingBoxProxyGroup) -> Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
    protocolTypes: Map<String, String> = emptyMap(),
): List<SingBoxProxyGroupSection> {
    val keyword = query.trim()
    return proxies.groups.mapNotNull { group ->
        val matchesGroup = group.displayName.contains(keyword, ignoreCase = true) ||
            group.name.contains(keyword, ignoreCase = true) ||
            protocolTypes[group.name]?.contains(keyword, ignoreCase = true) == true
        val nodes = reduceSingBoxProxyNodeNames(
            group = group,
            proxies = proxies,
            query = if (matchesGroup) "" else keyword,
            sort = sort,
            displayNames = displayNamesForGroup(group),
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
            protocolTypes = protocolTypes,
        )
        if (matchesGroup || nodes.isNotEmpty()) SingBoxProxyGroupSection(group, nodes) else null
    }
}

internal fun resolveSingBoxProxyLayout(layout: Int, isWideScreen: Boolean): Int {
    return when (layout) {
        SingBoxProxyLayoutSingle, SingBoxProxyLayoutDouble, SingBoxProxyLayoutMultiple -> layout
        SingBoxProxyLayoutAuto -> if (isWideScreen) SingBoxProxyLayoutMultiple else SingBoxProxyLayoutDouble
        else -> if (isWideScreen) SingBoxProxyLayoutMultiple else SingBoxProxyLayoutDouble
    }
}

internal fun resolveSingBoxProxyColumns(layout: Int): Int {
    return when (layout) {
        SingBoxProxyLayoutSingle -> 1
        SingBoxProxyLayoutMultiple -> 3
        else -> 2
    }
}

internal fun resolveSingBoxProxySort(sort: Int): Int {
    return when (sort) {
        SingBoxProxySortName, SingBoxProxySortDelay -> sort
        else -> SingBoxProxySortDefault
    }
}

internal fun isSingBoxProxyNodeCurrent(
    group: SingBoxProxyGroup,
    nodeName: String,
    pendingSelections: Map<String, String>,
): Boolean {
    return (pendingSelections[group.name] ?: group.now) == nodeName
}

internal data class SingBoxProxySelectionBehavior(
    val canSelect: Boolean,
    val cardEnabled: Boolean,
)

internal fun buildOfflineSingBoxProxiesState(appState: AppState): SingBoxProxiesState {
    val canonicalState = appState.withCanonicalManagedTagReferences()
    val compiledOutbounds = runCatching {
        SingBoxOutboundCompiler.compile(canonicalState).outbounds
    }.getOrNull()
        ?.filterIsInstance<JsonObject>()
        ?: return SingBoxProxiesState()
    val typeByTag = buildMap {
        put(APP_DIRECT_OUTBOUND, "direct")
        compiledOutbounds.forEach { outbound ->
            val tag = (outbound["tag"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            val type = (outbound["type"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            if (tag != null && type != null) put(tag, type)
        }
        canonicalState.endpoints.forEach { endpoint ->
            if (endpoint.tag.isNotBlank() && endpoint.type.isNotBlank()) {
                put(endpoint.tag, endpoint.type)
            }
        }
    }
    val groups = compiledOutbounds.mapNotNull { outbound ->
        val groupType = (outbound["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (groupType != "selector" && groupType != "urltest") return@mapNotNull null
        val groupName = (outbound["tag"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        val members = (outbound["outbounds"] as? JsonArray)
            .orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        val now = if (groupType == "selector") {
            (outbound["default"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        } else {
            ""
        }
        SingBoxProxyGroup(
            name = groupName,
            type = groupType,
            now = now,
            all = members,
        )
    }
    val nodes = groups
        .asSequence()
        .flatMap { group -> group.all.asSequence() }
        .distinct()
        .map { tag -> SingBoxProxyNode(name = tag, type = typeByTag[tag] ?: "Proxy") }
        .toList()
    return SingBoxProxiesState(
        groups = groups,
        nodes = nodes,
        nodeByName = nodes.associateBy(SingBoxProxyNode::name),
    )
}

internal fun resolveSingBoxProxySelectionBehavior(
    group: SingBoxProxyGroup,
    runtimeAvailable: Boolean,
    offlineSelectionAvailable: Boolean = false,
): SingBoxProxySelectionBehavior {
    return when (group.type.normalizedSingBoxGroupType()) {
        "select", "selector" -> SingBoxProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable || offlineSelectionAvailable,
        )
        "fallback" -> SingBoxProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable,
        )
        "urltest" -> SingBoxProxySelectionBehavior(
            canSelect = false,
            cardEnabled = true,
        )
        else -> SingBoxProxySelectionBehavior(
            canSelect = false,
            cardEnabled = false,
        )
    }
}

internal fun isSingBoxProxyGroupSelectable(group: SingBoxProxyGroup): Boolean {
    return resolveSingBoxProxySelectionBehavior(
        group = group,
        runtimeAvailable = true,
    ).canSelect
}

internal fun isSingBoxProxySelectionPersistent(group: SingBoxProxyGroup): Boolean {
    return when (group.type.normalizedSingBoxGroupType()) {
        "select", "selector" -> true
        else -> false
    }
}

private fun List<String>.sortSingBoxProxyNodeNames(
    proxies: SingBoxProxiesState,
    sort: Int,
    displayNames: Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): List<String> {
    return when (sort) {
        SingBoxProxySortName -> sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        SingBoxProxySortDelay -> sortedWith(
            compareBy<String> { nodeName ->
                val node = proxies.node(nodeName)
                // Command snapshots retain old delays while a new test is running.
                // Sort by the same effective result that the node card displays.
                when (resolveSingBoxProxyDelayStatus(
                    nodeName = nodeName,
                    delay = node.delay,
                    delayUpdatedAtEpochSeconds = node.delayUpdatedAtEpochSeconds,
                    testingBaselines = testingBaselines,
                    failedNodes = failedNodes,
                )) {
                    SingBoxProxyDelayStatus.Measured -> node.delay.toSingBoxProxyDelaySortValue()
                    SingBoxProxyDelayStatus.Testing -> {
                        if (node.delay != null && node.delay >= 0) {
                            node.delay.toSingBoxProxyDelaySortValue()
                        } else {
                            Int.MAX_VALUE
                        }
                    }
                    SingBoxProxyDelayStatus.Failed -> Int.MAX_VALUE - 1
                    SingBoxProxyDelayStatus.NotTested -> Int.MAX_VALUE
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        else -> this
    }
}

private fun Int?.toSingBoxProxyDelaySortValue(): Int {
    return when {
        this == null -> Int.MAX_VALUE
        this < 0 -> Int.MAX_VALUE - 1
        else -> this
    }
}

private fun String.normalizedSingBoxGroupType(): String {
    return trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
}
