// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.AppState
import app.LocalAppServices
import app.LocalNavigator
import app.navigation.Route
import app.R
import app.managedReferenceRemarks
import engine.singbox.runtime.ConnectionRouteKind
import engine.singbox.runtime.SingBoxConnection
import features.home.HomeUnavailableValue
import features.home.destinationGeo
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.ConnectionSort
import features.monitoring.MonitoringIntent
import features.monitoring.ObserveMonitoring
import features.monitoring.discardDisplayedConnection
import features.monitoring.totalRate
import features.monitoring.reduceConnections
import features.monitoring.resolveDisplayedConnections
import features.monitoring.connections.ConnectionAppIcon
import features.monitoring.connections.ConnectionAppLookupDispatcher
import features.monitoring.connections.ConnectionControls
import features.monitoring.connections.ConnectionScopeChip
import features.monitoring.connections.ConnectionIconSizeDp
import features.monitoring.connections.ConnectionMonitorTab
import features.monitoring.connections.ExpandedAppKeysSaver
import features.monitoring.connections.rememberConnectionAppCount
import features.monitoring.connections.rememberConnectionGroups
import features.monitoring.connections.ConnectionAppGroup
import features.monitoring.connections.ConnectionAppIdentity
import features.monitoring.connections.ConnectionAppResolver
import features.monitoring.connections.ConnectionDetails
import features.monitoring.connections.DnsMonitorContent
import features.monitoring.connections.ConnectionAppRow
import features.monitoring.connections.buildConnectionAppRows
import features.monitoring.connections.connectionPolicyChain
import features.monitoring.connections.connectionPolicyChainReferenceLabels
import features.monitoring.connections.formatConnectionTraffic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.components.AsteriskActionButton
import ui.components.AsteriskExpansionIndicator
import ui.components.AsteriskFilterChip
import ui.components.AsteriskInfoChip
import ui.icons.AsteriskIcons as Icons
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens

@Composable
internal fun HomeRequestsPane(
    appState: AppState,
    destination: RadarDestination?,
    onClearDestination: () -> Unit,
    modifier: Modifier = Modifier,
    endpointBypassActive: Boolean = false,
    inBottomSheet: Boolean = false,
) {
    val services = LocalAppServices.current
    val navigator = LocalNavigator.current
    val connections by remember(services.monitoring) {
        services.monitoring.state.map { it.connections }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(services.monitoring.state.value.connections)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iconSizePx = with(LocalDensity.current) { ConnectionIconSizeDp.dp.roundToPx() }
    val colorScheme = MaterialTheme.colorScheme

    var filter by rememberSaveable { mutableStateOf(ConnectionMonitorTab.All) }
    val showDns = destination == null && filter == ConnectionMonitorTab.Dns && appState.proxyRunning
    ObserveMonitoring(MonitoringIntent.Connections)
    var sort by rememberSaveable { mutableStateOf(ConnectionSort.StartedAt) }
    var paused by remember { mutableStateOf(false) }
    var frozenConnections by remember { mutableStateOf(connections) }
    var selectedId by rememberSaveable(destination) { mutableStateOf<String?>(null) }
    var closingConnection by remember { mutableStateOf(false) }
    var expandedAppKeys by rememberSaveable(stateSaver = ExpandedAppKeysSaver) { mutableStateOf(emptySet<String>()) }
    val listState = key(destination, filter) { rememberLazyListState() }

    LaunchedEffect(appState.proxyRunning) {
        if (!appState.proxyRunning) {
            if (filter == ConnectionMonitorTab.Dns) filter = ConnectionMonitorTab.All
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
                    reduceConnections(allActive, route = filter.routeFilter, sort = sort)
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
    val liveIds = if (inBottomSheet && paused) remember(connections.snapshot.connections) {
        connections.snapshot.connections.mapTo(HashSet(), SingBoxConnection::id)
    } else null

    val appResolver = remember(context) { ConnectionAppResolver(context) }
    val showApps = destination == null && filter == ConnectionMonitorTab.App
    val appGroups = if (showApps) rememberConnectionGroups(visibleRequests, appResolver) else emptyList()
    val appCount = when {
        destination != null -> 0
        showApps -> appGroups.size
        else -> rememberConnectionAppCount(allActive, appResolver)
    }
    val appRows = if (showApps) remember(appGroups, expandedAppKeys) {
        buildConnectionAppRows(appGroups, expandedAppKeys)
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

    fun closeConnection(id: String) {
        if (closingConnection || !appState.proxyRunning) return
        if (services.monitoring.state.value.connections.snapshot.connections.none { it.id == id }) return
        if (selectedId == id) selectedId = null
        closingConnection = true
        scope.launch {
            services.monitoring.closeConnection(id)
                .onSuccess { frozenConnections = discardDisplayedConnection(frozenConnections, id) }
                .onFailure { error -> services.tipNotifier.showError(error, closeFailed) }
            closingConnection = false
        }
    }

    @Composable
    fun RequestList(compact: Boolean) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header: title, active count, sort toggle, pause/resume, open full monitor.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!compact) {
                    Surface(
                        modifier = Modifier.size(22.dp),
                        shape = RoundedCornerShape(7.dp),
                        color = colorScheme.primaryContainer,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.AltRoute,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.home_requests_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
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
                        AsteriskInfoChip(text = countText)
                    }
                }
                Spacer(Modifier.width(6.dp))
                if (!showDns) {
                    val nextSort = if (sort == ConnectionSort.StartedAt) ConnectionSort.Traffic else ConnectionSort.StartedAt
                    val sortLabel = stringResource(
                        if (sort == ConnectionSort.StartedAt) R.string.home_requests_sort_newest else R.string.home_requests_sort_rate,
                    )
                    if (compact) {
                        IconButton(onClick = { sort = nextSort }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = sortLabel,
                                modifier = Modifier.size(20.dp),
                                tint = if (sort == ConnectionSort.Traffic) colorScheme.primary else colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        AsteriskFilterChip(
                            label = sortLabel,
                            selected = sort == ConnectionSort.Traffic,
                            onClick = { sort = nextSort },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null) },
                        )
                    }
                    IconButton(
                        onClick = {
                            if (!paused) frozenConnections = connections
                            paused = !paused
                        },
                        enabled = appState.proxyRunning,
                    ) {
                        Icon(
                            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(
                                if (paused) R.string.monitor_connections_resume else R.string.monitor_connections_pause,
                            ),
                            modifier = Modifier.size(20.dp),
                            tint = if (paused) colorScheme.primary else colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = {
                    navigator.push(Route.ConnectionsMonitor(sort, destination?.country, destination?.city))
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = stringResource(R.string.home_requests_open_full),
                        modifier = Modifier.size(20.dp),
                        tint = colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (destination != null) {
                ConnectionScopeChip(
                    country = destination.country,
                    city = destination.city,
                    onClear = onClearDestination,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            } else {
                ConnectionControls(
                    connections = allActive,
                    appCount = appCount,
                    running = appState.proxyRunning,
                    showClosed = false,
                    tab = filter,
                    onTabChange = {
                        filter = it
                        selectedId = null
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.25f),
            )

            when {
                showDns -> {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        DnsMonitorContent(contentPadding = PaddingValues(0.dp)) { domain ->
                            navigator.push(Route.ConnectionsMonitor(domain = domain))
                        }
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
                                filter.routeFilter == null && endpointBypassActive ->
                                    R.string.home_requests_endpoint_bypass_empty
                                filter.routeFilter == null ->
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
                        if (showApps) {
                            items(appRows, key = ConnectionAppRow::key) { row ->
                                val itemModifier = Modifier.animateItem(
                                    fadeInSpec = AsteriskMotion.effects(),
                                    placementSpec = AsteriskMotion.spatial(),
                                    fadeOutSpec = AsteriskMotion.effects(),
                                )
                                when (row) {
                                    is ConnectionAppRow.Group -> HomeRequestAppGroupRow(
                                        group = row.group,
                                        modifier = itemModifier,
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
                                        modifier = itemModifier,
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
                                        value = withContext(ConnectionAppLookupDispatcher) {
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
                                    onClose = if (inBottomSheet) ({ closeConnection(connection.id) }) else null,
                                    closeEnabled = !closingConnection && liveIds?.contains(connection.id) != false,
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
    BackHandler(enabled = selectedConnection != null) { selectedId = null }
    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()
    Surface(
        modifier = modifier,
        shape = shape,
        color = if (inBottomSheet) Color.Transparent else glass.container,
        border = if (inBottomSheet) null else BorderStroke(1.dp, glass.border),
        contentColor = colorScheme.onSurface,
    ) {
        AnimatedContent(
            targetState = selectedConnection,
            contentKey = { it?.id },
            transitionSpec = AsteriskMotion.fadeThrough(AsteriskMotion.fastEffects<Float>()),
            label = "homeRequestDetails",
        ) { connection ->
            if (connection == null) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    RequestList(compact = maxWidth < 380.dp * LocalDensity.current.fontScale)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.monitor_connections_details),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        IconButton(onClick = { selectedId = null }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.common_close))
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ConnectionDetails(
                            connection = connection,
                            connectionRefreshMillis = connectionRefreshMillis,
                            policyChain = connectionPolicyChain(connection, referenceLabels, unavailableLabel),
                            detectedClosedAt = null,
                        )
                    }
                    if (!inBottomSheet) {
                        AsteriskActionButton(
                            text = stringResource(R.string.monitor_connections_close_one),
                            icon = Icons.Rounded.LinkOff,
                            modifier = Modifier.align(Alignment.End).padding(end = 8.dp, bottom = 8.dp),
                            enabled = appState.proxyRunning && !closingConnection && selectedId == connection.id &&
                                connections.snapshot.connections.any { it.id == connection.id },
                            onClick = { closeConnection(connection.id) },
                        )
                    }
                }
            }
        }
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
    modifier: Modifier = Modifier,
    nested: Boolean = false,
    onClose: (() -> Unit)? = null,
    closeEnabled: Boolean = false,
) {
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    val colorScheme = MaterialTheme.colorScheme
    val policyChain = remember(connection.chains, referenceLabels, unavailableLabel) {
        connectionPolicyChain(connection, referenceLabels, unavailableLabel)
    }
    val hasActiveRate = (connection.totalRate() ?: 0L) > 0L
    val trafficText = formatConnectionTraffic(connection, hasActiveRate)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (nested) 64.dp else 16.dp, top = 10.dp, end = if (onClose == null) 16.dp else 4.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!nested) {
            ConnectionAppIcon(
                packageName = app?.packageName,
                label = app?.label.orEmpty(),
                iconSizePx = iconSizePx,
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = connection.destinationAddress.ifBlank { stringResource(R.string.common_unknown) },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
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
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = meta,
                        modifier = Modifier.padding(end = 8.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (location != null) {
                        Text(
                            text = location,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = policyChain.ifBlank { connection.rule },
                    modifier = Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = trafficText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = if (hasActiveRate) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (hasActiveRate) colorScheme.primary else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (onClose != null) {
            IconButton(onClick = onClose, enabled = closeEnabled) {
                Icon(Icons.Rounded.LinkOff, stringResource(R.string.monitor_connections_close_one), Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun HomeRequestAppGroupRow(
    group: ConnectionAppGroup,
    modifier: Modifier,
    expanded: Boolean,
    iconSizePx: Int,
    showDivider: Boolean,
    onToggle: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val label = group.label.ifBlank { stringResource(R.string.monitor_connections_unknown_source) }
    val packageName = group.packageName
    Column(modifier) {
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
            ConnectionAppIcon(packageName = packageName, label = label, iconSizePx = iconSizePx)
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
                        style = MaterialTheme.typography.bodySmall,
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

private fun formatHomeRequestDuration(startedAtMillis: Long?): String? {
    val start = startedAtMillis ?: return null
    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
    return DateUtils.formatElapsedTime(elapsed / 1_000L)
}
