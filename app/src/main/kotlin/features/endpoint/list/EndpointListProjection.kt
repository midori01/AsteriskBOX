// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import app.SingBoxEndpointState
import app.modes.OutboundListSortLatency
import app.modes.OutboundListSortName
import app.modes.OutboundListSortType
import features.endpoint.model.EndpointMetadata
import features.endpoint.model.parseEndpointMetadata
import features.endpoint.runtime.EndpointPingIdentity
import features.endpoint.runtime.EndpointPingRuntimeState
import features.endpoint.runtime.EndpointPingStatus
import features.singbox.displaySingBoxProtocolName

internal data class EndpointListItem(
    val endpoint: SingBoxEndpointState,
    val pingHost: String?,
    val endpointSummary: String?,
    val searchText: String,
) {
    val id: Int get() = endpoint.id
}

internal class EndpointListProjectionCache(
    private val parse: (SingBoxEndpointState) -> EndpointMetadata = ::parseEndpointMetadata,
) {
    private val metadataByIdentity = mutableMapOf<EndpointPingIdentity, EndpointMetadata>()

    fun build(
        endpoints: List<SingBoxEndpointState>,
        typeLabels: Map<String, String> = emptyMap(),
    ): EndpointListIndex {
        val identities = endpoints.mapTo(mutableSetOf()) { endpoint ->
            EndpointPingIdentity(endpoint.id, endpoint.json)
        }
        metadataByIdentity.keys.retainAll(identities)
        val items = endpoints.map { endpoint ->
            val identity = EndpointPingIdentity(endpoint.id, endpoint.json)
            val metadata = metadataByIdentity.getOrPut(identity) { parse(endpoint) }
            EndpointListItem(
                endpoint = endpoint,
                pingHost = metadata.pingHost,
                endpointSummary = metadata.endpointSummary,
                searchText = listOfNotNull(
                    endpoint.remarks,
                    endpoint.type,
                    endpoint.type.displaySingBoxProtocolName(),
                    typeLabels[endpoint.type],
                    metadata.endpointSummary,
                    metadata.pingHost,
                ).joinToString(" ").lowercase(),
            )
        }
        return EndpointListIndex(
            items = items,
            byId = items.associateBy(EndpointListItem::id),
        )
    }
}

internal class EndpointListIndex internal constructor(
    private val items: List<EndpointListItem>,
    private val byId: Map<Int, EndpointListItem>,
) {
    fun item(id: Int): EndpointListItem? = byId[id]

    fun visible(
        query: String,
        sort: Int,
        pingState: EndpointPingRuntimeState,
    ): List<EndpointListItem> {
        val normalizedQuery = query.trim().lowercase()
        val visible = items.filter { item ->
            normalizedQuery.isEmpty() || item.searchText.contains(normalizedQuery)
        }
        return when (sort) {
            OutboundListSortName -> visible.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER, EndpointListItem::remarks),
            )

            OutboundListSortLatency -> visible.sortedWith(
                compareBy<EndpointListItem> { item ->
                    item.pingLatencyMillis(pingState).toEndpointPingSortKey()
                }.thenBy(String.CASE_INSENSITIVE_ORDER, EndpointListItem::remarks),
            )

            OutboundListSortType -> visible.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER, EndpointListItem::type)
                    .thenBy(String.CASE_INSENSITIVE_ORDER, EndpointListItem::remarks),
            )

            else -> visible
        }
    }
}

internal fun EndpointListItem.pingLatencyMillis(pingState: EndpointPingRuntimeState): Long? {
    val entry = pingState.entries[id] ?: return null
    if (entry.identity != EndpointPingIdentity(id, endpoint.json)) return null
    return entry.latencyMillis.takeIf { entry.status != EndpointPingStatus.Testing }
}

private val EndpointListItem.remarks: String
    get() = endpoint.remarks

private val EndpointListItem.type: String
    get() = endpoint.type
