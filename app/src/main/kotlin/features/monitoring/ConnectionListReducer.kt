// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring

import app.visibleManagedReference
import engine.singbox.runtime.SingBoxConnection
import engine.singbox.runtime.ConnectionRouteKind
import engine.singbox.runtime.connectionCounts
import engine.singbox.runtime.resolvedConnectionRoute
import features.home.destinationGeo
import features.home.extractHostPart
import features.monitoring.connections.ConnectionAppResolver
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class ConnectionSort {
    StartedAt,
    Traffic,
    Download,
    Upload,
    Target,
    ClosedAt,
}

internal fun resolveDisplayedConnections(
    latest: MonitoringConnectionsSummary,
    frozen: MonitoringConnectionsSummary,
    paused: Boolean,
): MonitoringConnectionsSummary = if (paused) frozen else latest

internal fun discardDisplayedConnection(
    summary: MonitoringConnectionsSummary,
    connectionId: String,
): MonitoringConnectionsSummary {
    val remaining = summary.snapshot.connections.filterNot { connection -> connection.id == connectionId }
    val removedCount = summary.snapshot.connections.size - remaining.size
    if (removedCount == 0) return summary
    val counts = remaining.connectionCounts()
    return summary.copy(
        activeCount = summary.activeCount?.let { count -> (count - removedCount).coerceAtLeast(0) },
        directCount = counts.directCount,
        proxyCount = counts.proxyCount,
        snapshot = summary.snapshot.copy(connections = remaining),
    )
}

internal fun clearDisplayedConnections(
    summary: MonitoringConnectionsSummary,
): MonitoringConnectionsSummary = summary.copy(
    activeCount = 0,
    directCount = 0,
    proxyCount = 0,
    snapshot = summary.snapshot.copy(connections = emptyList()),
)

internal fun reduceConnections(
    connections: List<SingBoxConnection>,
    route: ConnectionRouteKind? = null,
    sort: ConnectionSort = ConnectionSort.Traffic,
    descending: Boolean = true,
    closedAt: (String) -> Long? = { null },
): List<SingBoxConnection> {
    val filtered = if (route == null) connections else connections.filter { it.resolvedConnectionRoute() == route }
    return filtered.sortedWith { first, second ->
        val keyComparison = when (sort) {
            ConnectionSort.ClosedAt -> compareValues(closedAt(first.id), closedAt(second.id))
            ConnectionSort.StartedAt -> compareValues(first.startedAtMillis ?: Long.MIN_VALUE, second.startedAtMillis ?: Long.MIN_VALUE)
            ConnectionSort.Traffic -> compareValues(first.sortableRateOrTraffic(), second.sortableRateOrTraffic())
            ConnectionSort.Download -> compareValues(first.sortableDownload(), second.sortableDownload())
            ConnectionSort.Upload -> compareValues(first.sortableUpload(), second.sortableUpload())
            ConnectionSort.Target -> first.destinationAddress.compareTo(second.destinationAddress, ignoreCase = true)
        }
        val directed = if (descending) -keyComparison else keyComparison
        if (directed != 0) directed else first.id.compareTo(second.id)
    }
}

internal fun deriveConnectionRates(
    previous: engine.singbox.runtime.SingBoxConnectionsState?,
    current: engine.singbox.runtime.SingBoxConnectionsState,
): engine.singbox.runtime.SingBoxConnectionsState {
    val elapsedMillis = current.updatedAtMillis - (previous?.updatedAtMillis ?: current.updatedAtMillis)
    if (previous == null || elapsedMillis <= 0L) return current
    val previousById = previous.connections.associateBy(SingBoxConnection::id)
    return current.copy(
        connections = current.connections.map { connection ->
            val old = previousById[connection.id]
            connection.copy(
                uploadBytesPerSecond = old?.let {
                    bytesPerSecond(it.uploadBytes, connection.uploadBytes, elapsedMillis)
                },
                downloadBytesPerSecond = old?.let {
                    bytesPerSecond(it.downloadBytes, connection.downloadBytes, elapsedMillis)
                },
            )
        },
    )
}

internal suspend fun filterConnections(
    connections: List<SingBoxConnection>,
    query: String,
    country: String?,
    city: String?,
    domain: String?,
    locale: Locale,
    labels: Map<String, String>,
    resolver: ConnectionAppResolver,
): List<SingBoxConnection> {
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty)
    val context = currentCoroutineContext()
    val countries = mutableMapOf<String, String>()
    val aliases = mutableMapOf<String, String>()
    fun alias(tag: String) = aliases.getOrPut(tag) { visibleManagedReference(tag, labels, "") }
    return connections.filter { connection ->
        context.ensureActive()
        if (domain != null && !extractHostPart(connection.destinationAddress).trimEnd('.').equals(domain, ignoreCase = true)) {
            return@filter false
        }
        val geo = if (country != null || terms.isNotEmpty()) connection.destinationGeo() else null
        if (country != null && (geo == null || geo.countryCode != country || city != null && geo.city != city)) return@filter false
        if (terms.isEmpty()) return@filter true
        val app = resolver.resolve(connection)
        val text = buildString {
            appendLine(connection.destinationAddress)
            appendLine(connection.destinationIp)
            appendLine(connection.sourceAddress)
            appendLine(connection.process)
            appendLine(connection.processPath)
            appendLine(app.label)
            appendLine(app.packageName.orEmpty())
            appendLine(connection.inboundType)
            appendLine(connection.network)
            appendLine(connection.outbound)
            appendLine(alias(connection.outbound))
            appendLine(connection.outboundType)
            connection.chains.forEach { tag ->
                appendLine(tag)
                appendLine(alias(tag))
            }
            appendLine(connection.protocol)
            if ('-' in connection.protocol) appendLine(connection.protocol.replace('-', ' '))
            appendLine(connection.rule)
            geo?.let {
                appendLine(it.countryCode)
                appendLine(it.city.orEmpty())
                append(countries.getOrPut(it.countryCode) {
                    val region = Locale.forLanguageTag("und-${it.countryCode}")
                    region.getDisplayCountry(locale) + " " + region.getDisplayCountry(Locale.ENGLISH)
                })
            }
        }.lowercase(Locale.ROOT)
        terms.all { it in text }
    }
}

internal fun SingBoxConnection.totalBytes(): Long {
    val upload = uploadBytes.coerceAtLeast(0L)
    val download = downloadBytes.coerceAtLeast(0L)
    return if (Long.MAX_VALUE - upload < download) Long.MAX_VALUE else upload + download
}

private fun SingBoxConnection.sortableRateOrTraffic(): Long = totalRate() ?: totalBytes()

private fun SingBoxConnection.sortableDownload(): Long = downloadBytesPerSecond ?: downloadBytes.coerceAtLeast(0L)

private fun SingBoxConnection.sortableUpload(): Long = uploadBytesPerSecond ?: uploadBytes.coerceAtLeast(0L)

internal fun SingBoxConnection.totalRate(): Long? {
    val upload = uploadBytesPerSecond
    val download = downloadBytesPerSecond
    if (upload == null && download == null) return null
    return saturatedConnectionAdd(upload ?: 0L, download ?: 0L)
}

private fun bytesPerSecond(previous: Long, current: Long, elapsedMillis: Long): Long? {
    if (previous !in 0L..current || elapsedMillis <= 0L) return null
    return ((current - previous).toDouble() * 1_000.0 / elapsedMillis.toDouble())
        .coerceIn(0.0, Long.MAX_VALUE.toDouble())
        .toLong()
}

private fun saturatedConnectionAdd(first: Long, second: Long): Long {
    val safeFirst = first.coerceAtLeast(0L)
    val safeSecond = second.coerceAtLeast(0L)
    return if (Long.MAX_VALUE - safeFirst < safeSecond) Long.MAX_VALUE else safeFirst + safeSecond
}
