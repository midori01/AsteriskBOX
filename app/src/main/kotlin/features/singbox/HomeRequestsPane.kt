// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.AppState
import app.LocalAppServices
import app.R
import app.managedReferenceRemarks
import app.visibleManagedReference
import coil3.compose.AsyncImage
import engine.singbox.runtime.ConnectionRouteKind
import engine.singbox.runtime.SingBoxConnection
import engine.singbox.runtime.resolvedConnectionRoute
import features.home.HomeUnavailableValue
import features.home.destinationGeo
import features.home.formatHomeCompactBytes
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.ConnectionSort
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringValueRow
import features.monitoring.ObserveMonitoring
import features.monitoring.discardDisplayedConnection
import features.monitoring.formatMonitoringRatePair
import features.monitoring.reduceConnections
import features.monitoring.resolveDisplayedConnections
import features.monitoring.connections.ConnectionAppGroup
import features.monitoring.connections.ConnectionAppIdentity
import features.monitoring.connections.ConnectionAppResolver
import features.monitoring.connections.DnsMonitorContent
import features.monitoring.connections.ConnectionAppRow
import features.monitoring.connections.buildConnectionAppRows
import features.monitoring.connections.connectionPolicyChainReferenceLabels
import features.monitoring.connections.groupConnectionsByApp
import features.proxy.app.model.ProxyAppIconRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.components.AsteriskActionButton
import ui.components.AsteriskExpansionIndicator
import ui.icons.AsteriskIcons as Icons
import ui.isInDarkTheme
import ui.theme.AsteriskShapeTokens
import utils.toReadableBytes

private val HomeRequestAppLookupDispatcher = Dispatchers.IO.limitedParallelism(1)
private val HomeRequestAppIconSize = 36.dp

private enum class HomeRequestFilter(val route: ConnectionRouteKind?) {
    All(null),
    Proxy(ConnectionRouteKind.Proxy),
    Direct(ConnectionRouteKind.Direct),
    App(null),
    Dns(null),
}

@Composable
internal fun HomeRequestsPane(
    appState: AppState,
    onOpenFullMonitor: () -> Unit,
    destination: RadarDestination?,
    onClearDestination: () -> Unit,
    modifier: Modifier = Modifier,
    endpointBypassActive: Boolean = false,
) {
    val services = LocalAppServices.current
    val connections by remember(services.monitoring) {
        services.monitoring.state.map { it.connections }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(services.monitoring.state.value.connections)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iconSizePx = with(LocalDensity.current) { HomeRequestAppIconSize.roundToPx() }
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()

    var filter by rememberSaveable { mutableStateOf(HomeRequestFilter.All) }
    val showDns = destination == null && filter == HomeRequestFilter.Dns && appState.proxyRunning
    if (!showDns) ObserveMonitoring(MonitoringIntent.Connections)
    var sort by rememberSaveable { mutableStateOf(ConnectionSort.StartedAt) }
    var paused by remember { mutableStateOf(false) }
    var frozenConnections by remember { mutableStateOf(connections) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var closingConnection by remember { mutableStateOf(false) }
    var expandedAppKeys by remember { mutableStateOf(emptySet<String>()) }
    val listState = key(destination) { rememberLazyListState() }

    LaunchedEffect(appState.proxyRunning) {
        if (!appState.proxyRunning) {
            if (filter == HomeRequestFilter.Dns) filter = HomeRequestFilter.All
            paused = false
            selectedId = null
            frozenConnections = connections
        }
    }

    val displayed = resolveDisplayedConnections(
        latest = connections,
        frozen = frozenConnections,
        paused = paused,
    )
    val connectionRefreshMillis = displayed.snapshot.updatedAtMillis
    val allActive = if (appState.proxyRunning) displayed.snapshot.connections else emptyList()
    val result = if (showDns || allActive.isEmpty()) emptyList() else key(filter, sort, destination) {
        produceState<List<SingBoxConnection>?>(null, allActive, connectionRefreshMillis) {
            value = withContext(Dispatchers.Default) {
                if (destination == null) {
                    reduceConnections(allActive, route = filter.route, sort = sort)
                } else {
                    reduceConnections(allActive, route = ConnectionRouteKind.Proxy, sort = sort).filter { connection ->
                        val geo = connection.destinationGeo() ?: return@filter false
                        geo.countryCode == destination.country && (destination.city == null || geo.city == destination.city)
                    }
                }
            }
        }.value
    }
    val visibleRequests = result.orEmpty()

    val appResolver = remember(context) { ConnectionAppResolver(context) }
    val appRows = if (destination == null && filter == HomeRequestFilter.App) {
        val groups by produceState(emptyList<ConnectionAppGroup>(), visibleRequests, appResolver) {
            value = withContext(HomeRequestAppLookupDispatcher) {
                groupConnectionsByApp(visibleRequests, appResolver::resolve)
            }
        }
        remember(groups, expandedAppKeys) { buildConnectionAppRows(groups, expandedAppKeys) }
    } else emptyList()
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val globalSelectorLabel = stringResource(R.string.routing_global)
    val directLabel = stringResource(R.string.routing_direct)
    val closeFailed = stringResource(R.string.monitor_connections_close_failed)
    val referenceLabels = remember(appState, globalSelectorLabel, directLabel) {
        connectionPolicyChainReferenceLabels(
            managedLabels = appState.managedReferenceRemarks(),
            globalSelectorLabel = globalSelectorLabel,
            directLabel = directLabel,
        )
    }

    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()
    val badgeColor = if (darkTheme) Color(0xFF6BA2F2) else Color(0xFF2F7CF6)
    val titleColor = if (!darkTheme) lerp(badgeColor, Color.Black, 0.32f) else badgeColor

    Surface(
        modifier = modifier
            .border(width = 1.dp, brush = glass.border, shape = shape),
        shape = shape,
        color = glass.container,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header: title, active count, sort toggle, pause/resume, open full monitor.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(22.dp),
                    shape = RoundedCornerShape(7.dp),
                    color = badgeColor,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.AltRoute,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = Color.White,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_requests_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                    maxLines = 1,
                )
                if (!showDns) {
                    Spacer(Modifier.width(8.dp))
                    val countText = if (destination != null) {
                        result?.size?.toString() ?: HomeUnavailableValue
                    } else if (appState.proxyRunning) {
                        (displayed.activeCount ?: allActive.size).toString()
                    } else {
                        HomeUnavailableValue
                    }
                    Text(
                        text = countText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(colorScheme.surfaceContainerHighest.copy(alpha = 0.7f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (!showDns) {
                    val nextSort = if (sort == ConnectionSort.StartedAt) ConnectionSort.Traffic else ConnectionSort.StartedAt
                    Surface(
                        onClick = { sort = nextSort },
                        shape = CircleShape,
                        color = colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(
                                    if (sort == ConnectionSort.StartedAt) {
                                        R.string.home_requests_sort_newest
                                    } else {
                                        R.string.home_requests_sort_rate
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            if (!paused) {
                                frozenConnections = connections
                                paused = true
                            } else {
                                paused = false
                            }
                        },
                        enabled = appState.proxyRunning,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(
                                if (paused) R.string.monitor_connections_resume else R.string.monitor_connections_pause,
                            ),
                            modifier = Modifier.size(18.dp),
                            tint = if (paused) colorScheme.primary else colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = onOpenFullMonitor,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = stringResource(R.string.home_requests_open_full),
                        modifier = Modifier.size(18.dp),
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (destination != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = destination.city?.let { "$it, ${destination.country}" } ?: destination.country,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    TextButton(onClick = onClearDestination) { Text(stringResource(R.string.common_clear)) }
                }
            } else Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val totalCount = allActive.size
                val proxyCount = displayed.proxyCount ?: allActive.count { it.resolvedConnectionRoute() == ConnectionRouteKind.Proxy }
                val directCount = displayed.directCount ?: allActive.count { it.resolvedConnectionRoute() == ConnectionRouteKind.Direct }
                HomeRequestFilterPill(
                    label = if (appState.proxyRunning) "${stringResource(R.string.common_all)} $totalCount" else stringResource(R.string.common_all),
                    selected = filter == HomeRequestFilter.All,
                    onClick = { filter = HomeRequestFilter.All },
                )
                HomeRequestFilterPill(
                    label = if (appState.proxyRunning) "${stringResource(R.string.monitor_filter_proxy)} $proxyCount" else stringResource(R.string.monitor_filter_proxy),
                    selected = filter == HomeRequestFilter.Proxy,
                    onClick = { filter = HomeRequestFilter.Proxy },
                )
                HomeRequestFilterPill(
                    label = if (appState.proxyRunning) "${stringResource(R.string.monitor_filter_direct)} $directCount" else stringResource(R.string.monitor_filter_direct),
                    selected = filter == HomeRequestFilter.Direct,
                    onClick = { filter = HomeRequestFilter.Direct },
                )
                HomeRequestFilterPill(
                    label = stringResource(R.string.monitor_filter_app),
                    selected = filter == HomeRequestFilter.App,
                    onClick = { filter = HomeRequestFilter.App },
                )
                if (appState.proxyRunning) {
                    HomeRequestFilterPill(
                        label = stringResource(R.string.monitor_filter_dns),
                        selected = showDns,
                        onClick = {
                            filter = HomeRequestFilter.Dns
                            selectedId = null
                        },
                    )
                }
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.25f),
            )

            when {
                showDns -> {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        DnsMonitorContent(contentPadding = PaddingValues(0.dp))
                    }
                }

                !appState.proxyRunning -> {
                    HomeRequestsEmptyState(
                        message = stringResource(R.string.monitor_service_not_enabled),
                        modifier = Modifier.weight(1f),
                    )
                }

                result == null || (displayed.status == ConnectionMonitorStatus.Loading && visibleRequests.isEmpty()) -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.4.dp,
                            )
                            Text(
                                text = stringResource(R.string.monitor_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                visibleRequests.isEmpty() -> {
                    HomeRequestsEmptyState(
                        message = stringResource(
                            when {
                                destination != null -> R.string.monitor_connections_no_match
                                filter.route == null && endpointBypassActive ->
                                    R.string.home_requests_endpoint_bypass_empty
                                filter.route == null ->
                                    R.string.monitor_connections_empty
                                else ->
                                    R.string.monitor_connections_no_match
                            },
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        if (destination == null && filter == HomeRequestFilter.App) {
                            items(appRows, key = ConnectionAppRow::key) { row ->
                                when (row) {
                                    is ConnectionAppRow.Group -> HomeRequestAppGroupRow(
                                        group = row.group,
                                        expanded = row.group.key in expandedAppKeys,
                                        iconSizePx = iconSizePx,
                                        showDivider = row != appRows.first(),
                                        onToggle = {
                                            val key = row.group.key
                                            expandedAppKeys = if (key in expandedAppKeys) expandedAppKeys - key else expandedAppKeys + key
                                        },
                                    )
                                    is ConnectionAppRow.Link -> HomeRequestRow(
                                        connection = row.connection,
                                        connectionRefreshMillis = connectionRefreshMillis,
                                        app = null,
                                        iconSizePx = iconSizePx,
                                        referenceLabels = referenceLabels,
                                        unavailableLabel = unavailableLabel,
                                        nested = true,
                                        onClick = { selectedId = row.connection.id },
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = visibleRequests,
                                key = { _, item -> item.id },
                            ) { index, connection ->
                                val app = key(connection.uid, connection.process, connection.processPath) {
                                    val identity by produceState<ConnectionAppIdentity?>(null, appResolver) {
                                        value = withContext(HomeRequestAppLookupDispatcher) {
                                            appResolver.resolve(connection)
                                        }
                                    }
                                    identity
                                }
                                HomeRequestRow(
                                    connection = connection,
                                    connectionRefreshMillis = connectionRefreshMillis,
                                    app = app,
                                    iconSizePx = iconSizePx,
                                    referenceLabels = referenceLabels,
                                    unavailableLabel = unavailableLabel,
                                    onClick = { selectedId = connection.id },
                                )
                                if (index < visibleRequests.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 64.dp, end = 16.dp),
                                        thickness = 0.5.dp,
                                        color = colorScheme.outlineVariant.copy(alpha = 0.22f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val selectedConnection = remember(selectedId, allActive) {
        selectedId?.let { id -> allActive.firstOrNull { it.id == id } }
    }
    if (selectedConnection != null) {
        val policyChain = remember(selectedConnection, referenceLabels, unavailableLabel) {
            homeConnectionPolicyChain(selectedConnection, referenceLabels, unavailableLabel)
        }
        val geo = remember(selectedConnection.id, selectedConnection.destinationIp, selectedConnection.destinationAddress, connectionRefreshMillis) {
            selectedConnection.destinationGeo()
        }
        AlertDialog(
            onDismissRequest = { selectedId = null },
            title = {
                Text(
                    text = stringResource(R.string.monitor_connections_details),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_target), selectedConnection.destinationAddress)
                    geo?.let {
                        HomeRequestDetailRow(
                            stringResource(R.string.monitor_connections_location),
                            it.label(),
                        )
                    }
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_source), selectedConnection.sourceAddress)
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_inbound), selectedConnection.inboundType)
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_process), selectedConnection.process)
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_network), selectedConnection.network.uppercase())
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_rule), selectedConnection.rule)
                    HomeRequestDetailRow(stringResource(R.string.monitor_connections_chain), policyChain)
                    HomeRequestDetailRow(
                        stringResource(R.string.monitor_connections_download),
                        selectedConnection.downloadBytes.toReadableBytes(),
                    )
                    HomeRequestDetailRow(
                        stringResource(R.string.monitor_connections_upload),
                        selectedConnection.uploadBytes.toReadableBytes(),
                    )
                }
            },
            confirmButton = {
                AsteriskActionButton(
                    text = stringResource(R.string.monitor_connections_close_one),
                    icon = Icons.Rounded.LinkOff,
                    enabled = appState.proxyRunning && !closingConnection,
                    onClick = {
                        val targetId = selectedConnection.id
                        selectedId = null
                        closingConnection = true
                        scope.launch {
                            services.monitoring.closeConnection(targetId)
                                .onSuccess {
                                    frozenConnections = discardDisplayedConnection(frozenConnections, targetId)
                                }
                                .onFailure { error ->
                                    services.tipNotifier.showError(error, closeFailed)
                                }
                            closingConnection = false
                        }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { selectedId = null }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }
}

@Composable
private fun HomeRequestFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) {
            colorScheme.primaryContainer
        } else {
            colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
        },
        modifier = Modifier.semantics { role = Role.Tab },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun HomeRequestsEmptyState(
    message: String,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lan,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HomeRequestRow(
    connection: SingBoxConnection,
    connectionRefreshMillis: Long,
    app: ConnectionAppIdentity?,
    iconSizePx: Int,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
    onClick: () -> Unit,
    nested: Boolean = false,
) {
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val policyChain = remember(connection.chains, referenceLabels, unavailableLabel) {
        homeConnectionPolicyChain(connection, referenceLabels, unavailableLabel)
    }
    val routeKind = connection.resolvedConnectionRoute()
    val routeTint = when (routeKind) {
        ConnectionRouteKind.Proxy -> colorScheme.primary
        ConnectionRouteKind.Direct -> if (darkTheme) Color(0xFF4BB870) else Color(0xFF2FA55A)
        null -> colorScheme.onSurfaceVariant
    }
    val hasActiveRate = (connection.uploadBytesPerSecond ?: 0L) > 0L || (connection.downloadBytesPerSecond ?: 0L) > 0L
    val trafficText = if (hasActiveRate) {
        formatMonitoringRatePair(connection.uploadBytesPerSecond, connection.downloadBytesPerSecond)
    } else {
        formatHomeCompactBytes(connection.uploadBytes + connection.downloadBytes)
            ?.let { "${it.number} ${it.unit}" }
            ?: HomeUnavailableValue
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (nested) 64.dp else 16.dp, top = 10.dp, end = 16.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!nested) {
            HomeRequestAppBadge(
                packageName = app?.packageName,
                label = app?.label.orEmpty(),
                iconSizePx = iconSizePx,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = connection.destinationAddress.ifBlank { stringResource(R.string.common_unknown) },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
                app?.label?.takeIf { it.isNotBlank() },
                connection.inboundType.takeIf { it.isNotBlank() },
                connection.network.uppercase().takeIf { it.isNotBlank() },
                formatHomeRequestDuration(connection.startedAtMillis),
            ).joinToString(" · ")
            val location = geo?.label()
            if (meta.isNotBlank() || location != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = meta,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (location != null) {
                        Text(
                            text = location,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = policyChain.ifBlank { connection.rule },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = routeTint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = trafficText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = if (hasActiveRate) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (hasActiveRate) colorScheme.primary else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun HomeRequestAppGroupRow(
    group: ConnectionAppGroup,
    expanded: Boolean,
    iconSizePx: Int,
    showDivider: Boolean,
    onToggle: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val label = group.label.ifBlank { stringResource(R.string.monitor_connections_unknown_source) }
    val packageName = group.packageName
    Column {
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                thickness = 0.5.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.22f),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(start = 16.dp, top = 10.dp, end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeRequestAppBadge(packageName = packageName, label = label, iconSizePx = iconSizePx)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (packageName != null && packageName != label) {
                    Text(
                        text = packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = group.connectionCount.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            AsteriskExpansionIndicator(
                expanded = expanded,
                contentDescription = stringResource(R.string.monitor_connections_app_details),
                modifier = Modifier.size(20.dp),
                tint = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HomeRequestAppBadge(
    packageName: String?,
    label: String,
    iconSizePx: Int,
) {
    Box(
        modifier = Modifier
            .size(HomeRequestAppIconSize)
            .clip(AsteriskShapeTokens.SmallContainer)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)),
        contentAlignment = Alignment.Center,
    ) {
        if (packageName == null) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            AsyncImage(
                model = ProxyAppIconRequest(packageName = packageName, sizePx = iconSizePx),
                contentDescription = label,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

@Composable
private fun HomeRequestDetailRow(label: String, value: String) {
    if (value.isBlank()) return
    MonitoringValueRow(label, value)
}

private fun homeConnectionPolicyChain(
    connection: SingBoxConnection,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
): String = connection.chains.asReversed().joinToString(" → ") { chain ->
    visibleManagedReference(chain, referenceLabels, unavailableLabel)
}

private fun formatHomeRequestDuration(startedAtMillis: Long?): String? {
    val start = startedAtMillis ?: return null
    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
    return DateUtils.formatElapsedTime(elapsed / 1_000L)
}
