// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.connections

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.LocalAppServices
import app.LocalAppStateStore
import app.R
import app.collectAppState
import app.managedReferenceRemarks
import app.navigation.Route
import app.visibleManagedReference
import coil3.compose.AsyncImage
import engine.singbox.runtime.ConnectionRouteKind
import engine.singbox.runtime.SingBoxConnection
import engine.singbox.runtime.connectionCounts
import features.home.destinationGeo
import features.home.formatHomeCompactBytes
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.ConnectionSort
import features.monitoring.overlay.ConnectionOverlayToggle
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringScaffold
import features.monitoring.MonitoringMenuGroupHeader
import features.monitoring.MonitoringPauseButton
import features.monitoring.MonitoringStatusMenu
import features.monitoring.formatMonitoringRatePair
import features.monitoring.totalBytes
import features.monitoring.totalRate
import features.monitoring.ObserveMonitoring
import features.monitoring.clearDisplayedConnections
import features.monitoring.discardDisplayedConnection
import features.monitoring.filterConnections
import features.monitoring.network.countryCodeToEmoji
import features.monitoring.reduceConnections
import features.monitoring.resolveDisplayedConnections
import features.proxy.app.model.ProxyAppIconRequest
import features.tailscale.TailscaleButton
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.components.AsteriskActionButton
import ui.components.AsteriskCancelButton
import ui.components.AsteriskDropdownMenuItem
import ui.components.AsteriskExpansionIndicator
import ui.components.AsteriskFilterChip
import ui.components.AsteriskTopBarControls
import ui.components.TrackTopBarScroll
import ui.components.singBoxProtocolLabel
import ui.layout.rememberPageGutter
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.theme.asteriskSurfaceStyle
import utils.toReadableBytes
import ui.icons.AsteriskIcons as Icons

internal enum class ConnectionMonitorTab(val routeFilter: ConnectionRouteKind? = null) {
    All,
    Proxy(ConnectionRouteKind.Proxy),
    Direct(ConnectionRouteKind.Direct),
    App,
    Dns,
}

internal const val ConnectionIconSizeDp = 36
internal val ExpandedAppKeysSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() },
)
internal val ConnectionAppLookupDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun ConnectionsMonitorPage(
    padding: PaddingValues,
    route: Route.ConnectionsMonitor,
) {
    val horizontalPadding = rememberPageGutter()
    val services = LocalAppServices.current
    val appState by LocalAppStateStore.current.collectAppState()
    val monitoring by services.monitoring.state.collectAsStateWithLifecycle()
    val connections = monitoring.connections
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val iconSizePx = with(LocalDensity.current) { ConnectionIconSizeDp.dp.roundToPx() }
    var query by rememberSaveable { mutableStateOf("") }
    val dnsState = rememberSaveableStateHolder()
    var dnsQuery by rememberSaveable { mutableStateOf("") }
    var country by rememberSaveable { mutableStateOf(route.country) }
    var domain by rememberSaveable { mutableStateOf(route.domain) }
    var selectedTab by rememberSaveable {
        mutableStateOf(if (route.country == null) ConnectionMonitorTab.All else ConnectionMonitorTab.Proxy)
    }
    val tab = if (selectedTab == ConnectionMonitorTab.Dns && !appState.proxyRunning) ConnectionMonitorTab.All else selectedTab
    val showDns = tab == ConnectionMonitorTab.Dns
    var showClosed by remember { mutableStateOf(false) }
    var activeSort by rememberSaveable { mutableStateOf(route.sort) }
    var closedSort by rememberSaveable { mutableStateOf(ConnectionSort.ClosedAt) }
    val sort = if (showClosed) closedSort else activeSort
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = key(query, country, domain, showClosed) {
        List(ConnectionMonitorTab.entries.size) { key(it) { rememberLazyListState() } }[tab.ordinal]
    }
    var expandedAppKeys by rememberSaveable(stateSaver = ExpandedAppKeysSaver) { mutableStateOf(emptySet<String>()) }
    var showCloseAllConfirmation by rememberSaveable { mutableStateOf(false) }
    var operationInProgress by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var frozenConnections by remember { mutableStateOf(connections) }
    val history = remember { ConnectionPageHistory(SingBoxConnection::id) }
    var pageSnapshot by remember { mutableStateOf(ConnectionPageSnapshot<SingBoxConnection>()) }
    var frozenPageSnapshot by remember { mutableStateOf(pageSnapshot) }
    var previousServiceRunning by remember { mutableStateOf(appState.proxyRunning) }
    LaunchedEffect(appState.proxyRunning, connections) {
        val restarted = !previousServiceRunning && appState.proxyRunning
        previousServiceRunning = appState.proxyRunning
        pageSnapshot = history.update(
            running = appState.proxyRunning,
            successful = connections.status == ConnectionMonitorStatus.Available && !connections.stale,
            snapshotMillis = connections.snapshot.updatedAtMillis,
            connections = connections.snapshot.connections,
            nowMillis = System.currentTimeMillis(),
        )
        if (restarted || !appState.proxyRunning) {
            showCloseAllConfirmation = false
            paused = false
            if (!appState.proxyRunning && selectedTab == ConnectionMonitorTab.Dns) selectedTab = ConnectionMonitorTab.All
            selectedId = null
            frozenPageSnapshot = pageSnapshot
            frozenConnections = connections
        }
    }
    val displayedHistory = if (paused) frozenPageSnapshot else pageSnapshot
    val listedConnections = if (showClosed) remember(displayedHistory.closed) {
        displayedHistory.closed.values.map {
            it.connection.copy(uploadBytesPerSecond = null, downloadBytesPerSecond = null)
        }
    } else displayedHistory.active
    val liveIds = remember(pageSnapshot.active) { pageSnapshot.active.mapTo(HashSet(), SingBoxConnection::id) }
    val closeFailed = stringResource(R.string.monitor_connections_close_failed)
    val closeAllFailed = stringResource(R.string.monitor_connections_close_all_failed)
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val globalSelectorLabel = stringResource(R.string.routing_global)
    val directLabel = stringResource(R.string.routing_direct)
    val referenceLabels = remember(appState, globalSelectorLabel, directLabel) {
        connectionPolicyChainReferenceLabels(
            managedLabels = appState.managedReferenceRemarks(),
            globalSelectorLabel = globalSelectorLabel,
            directLabel = directLabel,
        )
    }
    ObserveMonitoring(MonitoringIntent.Connections)

    val displayedConnections = resolveDisplayedConnections(
        latest = connections,
        frozen = frozenConnections,
        paused = paused,
    )
    val connectionRefreshMillis = displayedConnections.snapshot.updatedAtMillis
    val appResolver = remember(context) { ConnectionAppResolver(context) }
    val locale = LocalConfiguration.current.locales[0]
    val filtered = if (query.isBlank() && country == null && domain == null) listedConnections else {
        key(query, country, domain, showClosed) {
            produceState<List<SingBoxConnection>?>(null, listedConnections, locale, referenceLabels, connectionRefreshMillis) {
                val search = query
                val region = country
                val host = domain
                value = withContext(ConnectionAppLookupDispatcher) {
                    filterConnections(listedConnections, search, region, route.city, host, locale, referenceLabels, appResolver)
                }
            }.value
        }
    }
    val closed = displayedHistory.closed.takeIf { showClosed }
    val reduced = if (showDns || filtered == null) null else key(tab, showClosed) {
        produceState<List<SingBoxConnection>?>(null, filtered, sort, closed) {
            value = withContext(Dispatchers.Default) {
                reduceConnections(filtered, route = tab.routeFilter, sort = sort) { closed?.get(it)?.detectedAtMillis }
            }
        }.value
    }
    val visibleConnections = reduced.orEmpty()
    val appGroups = if (tab == ConnectionMonitorTab.App) {
        rememberConnectionGroups(visibleConnections, appResolver)
    } else emptyList()
    val appCount = if (tab == ConnectionMonitorTab.App) appGroups.size else {
        rememberConnectionAppCount(filtered.orEmpty(), appResolver)
    }
    val loading = reduced == null || (tab == ConnectionMonitorTab.App && visibleConnections.isNotEmpty() && appGroups.isEmpty())
    val appRows = if (tab == ConnectionMonitorTab.App) remember(appGroups, expandedAppKeys) {
        buildConnectionAppRows(appGroups, expandedAppKeys)
    } else emptyList()

    fun launchClose(operation: suspend () -> Unit) {
        operationInProgress = true
        scope.launch {
            try {
                operation()
            } finally {
                operationInProgress = false
            }
        }
    }

    fun closeConnection(connection: SingBoxConnection) {
        if (operationInProgress || !appState.proxyRunning || connection.id !in liveIds) return
        if (selectedId == connection.id) selectedId = null
        launchClose {
            services.monitoring.closeConnection(connection.id)
                .onSuccess {
                    frozenConnections = discardDisplayedConnection(frozenConnections, connection.id)
                    frozenPageSnapshot = frozenPageSnapshot.copy(
                        active = frozenPageSnapshot.active.filterNot { it.id == connection.id },
                    )
                }
                .onFailure { error -> services.tipNotifier.showError(error, closeFailed) }
        }
    }

    @Composable
    fun ConnectionCardItem(
        connection: SingBoxConnection,
        first: Boolean,
        last: Boolean,
        modifier: Modifier = Modifier,
    ) {
        val app = if (tab != ConnectionMonitorTab.App) {
            key(connection.uid, connection.process, connection.processPath) {
                val identity by produceState<ConnectionAppIdentity?>(null, appResolver) {
                    value = withContext(ConnectionAppLookupDispatcher) { appResolver.resolve(connection) }
                }
                identity ?: unknownConnectionAppIdentity
            }
        } else null
        ConnectionCard(
            connection = connection,
            connectionRefreshMillis = connectionRefreshMillis,
            app = app,
            first = first,
            last = last,
            iconSizePx = iconSizePx,
            selected = selectedId == connection.id,
            onOpen = {
                selectedId = if (selectedId == connection.id) null else connection.id
            },
            onClose = { closeConnection(connection) },
            closeEnabled = !showClosed && appState.proxyRunning &&
                connection.id in liveIds && !operationInProgress,
            detectedClosedAt = if (showClosed) displayedHistory.closed[connection.id]?.detectedAtMillis else null,
            modifier = modifier,
            referenceLabels = referenceLabels,
            unavailableLabel = unavailableLabel,
        )
    }

    MonitoringScaffold(
        searchQuery = if (showDns) dnsQuery else query,
        onSearchQueryChange = { if (showDns) dnsQuery = it else query = it },
        searchPlaceholder = stringResource(
            if (showDns) R.string.monitor_dns_search else R.string.monitor_connections_search,
        ),
        title = stringResource(R.string.monitor_connections_title),
        titleCount = visibleConnections.size.takeIf { reduced != null && (showClosed || displayedConnections.activeCount != null) },
        beforeSearch = {
            ConnectionOverlayToggle(appState.proxyRunning)
            TailscaleButton(appState)
        },
        outerPadding = padding,
        toolbar = {
            AsteriskTopBarControls {
                if (!showDns && (country != null || domain != null)) {
                    ConnectionScopeChip(
                        country = country,
                        city = route.city,
                        domain = domain,
                        onClear = {
                            if (country != null && tab == ConnectionMonitorTab.Proxy) selectedTab = ConnectionMonitorTab.All
                            country = null
                            domain = null
                            selectedId = null
                        },
                    )
                }
                ConnectionControls(
                    connections = filtered.orEmpty(),
                    appCount = appCount,
                    running = appState.proxyRunning,
                    showClosed = showClosed,
                    tab = tab,
                    onTabChange = { next ->
                        selectedId = null
                        selectedTab = next
                        if (next == ConnectionMonitorTab.Dns) {
                            showCloseAllConfirmation = false
                        }
                    },
                )
            }
        },
    ) { contentPadding ->
        if (showDns) {
            dnsState.SaveableStateProvider("dns") {
                DnsMonitorContent(contentPadding = contentPadding, query = dnsQuery) { host ->
                    country = null
                    domain = host
                    query = ""
                    showClosed = false
                    paused = false
                    selectedTab = ConnectionMonitorTab.All
                }
            }
            return@MonitoringScaffold
        }
        val selectedConnection = selectedId?.let { id -> visibleConnections.firstOrNull { it.id == id } }
        ConnectionMonitorLayout(
            contentPadding = contentPadding,
            selection = selectedConnection,
            title = stringResource(R.string.monitor_connections_details),
            selectionKey = SingBoxConnection::id,
            onDismiss = { selectedId = null },
            list = { modifier ->
                val visibleListState = if (loading || visibleConnections.isEmpty()) rememberLazyListState() else listState
                TrackTopBarScroll { visibleListState.canScrollBackward }
                LazyColumn(
                    state = visibleListState,
                    modifier = modifier,
                    contentPadding = PaddingValues(
                        start = horizontalPadding,
                        top = contentPadding.calculateTopPadding() + 8.dp,
                        end = horizontalPadding,
                        bottom = contentPadding.calculateBottomPadding() + 20.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    item("status") {
                        ConnectionsMonitorStatus(
                            sort = sort,
                            onSortChange = { if (showClosed) closedSort = it else activeSort = it },
                            closeAllEnabled = appState.proxyRunning && liveIds.isNotEmpty() && !operationInProgress,
                            onCloseAll = { showCloseAllConfirmation = true },
                            paused = paused,
                            onTogglePaused = {
                                if (!paused) {
                                    frozenConnections = connections
                                    frozenPageSnapshot = pageSnapshot
                                }
                                paused = !paused
                            },
                            showClosed = showClosed,
                            onShowClosedChange = { closed ->
                                showClosed = closed
                                selectedId = null
                            },
                        )
                    }
                    when {
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.ServiceStopped -> item("stopped") {
                            StatusCard(stringResource(R.string.monitor_service_not_enabled))
                        }
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.Loading -> item("loading") {
                            StatusCard(stringResource(R.string.monitor_loading), loading = true)
                        }
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.Error &&
                            displayedConnections.snapshot.updatedAtMillis == 0L -> item("error") {
                            StatusCard(displayedConnections.error.ifBlank { unavailableLabel })
                        }
                        loading -> item("filtering") {
                            StatusCard(stringResource(R.string.monitor_loading), loading = true)
                        }
                        visibleConnections.isEmpty() -> item("empty") {
                            StatusCard(
                                empty = true,
                                message = if (query.isBlank() && tab.routeFilter == null && country == null && domain == null) {
                                    stringResource(
                                        if (showClosed) R.string.monitor_connections_closed_empty
                                        else R.string.monitor_connections_empty,
                                    )
                                } else {
                                    stringResource(R.string.common_no_matches)
                                },
                            )
                        }
                        else -> {
                            if (!showClosed && (displayedConnections.stale || displayedConnections.status == ConnectionMonitorStatus.Error)) item("stale") {
                                StatusCard(stringResource(R.string.monitor_data_stale))
                                Spacer(Modifier.size(8.dp))
                            }
                            if (tab == ConnectionMonitorTab.App) {
                                itemsIndexed(appRows, key = { _, row -> row.key }) { index, row ->
                                    val modifier = Modifier.animateItem(
                                        fadeInSpec = AsteriskMotion.effects(),
                                        placementSpec = AsteriskMotion.spatial(),
                                        fadeOutSpec = AsteriskMotion.effects(),
                                    )
                                    when (row) {
                                        is ConnectionAppRow.Group -> ConnectionAppGroupCard(
                                            group = row.group,
                                            expanded = row.group.key in expandedAppKeys,
                                            iconSizePx = iconSizePx,
                                            modifier = modifier,
                                            onToggle = {
                                                expandedAppKeys = expandedAppKeys.toggleAppGroup(row.group.key)
                                            },
                                        )
                                        is ConnectionAppRow.Link -> ConnectionCardItem(
                                            connection = row.connection,
                                            first = appRows.getOrNull(index - 1) !is ConnectionAppRow.Link,
                                            last = appRows.getOrNull(index + 1) !is ConnectionAppRow.Link,
                                            modifier = modifier,
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(visibleConnections, key = { _, connection -> connection.id }) { index, connection ->
                                    ConnectionCardItem(connection, first = index == 0, last = index == visibleConnections.lastIndex)
                                }
                            }
                        }
                    }
                }
            },
            details = { connection ->
                ConnectionDetails(
                    connection = connection,
                    connectionRefreshMillis = connectionRefreshMillis,
                    policyChain = connectionPolicyChain(connection, referenceLabels, unavailableLabel),
                    detectedClosedAt = if (showClosed) {
                        displayedHistory.closed[connection.id]?.detectedAtMillis
                    } else null,
                )
            },
        )
    }

    if (!showDns && showCloseAllConfirmation) {
        AlertDialog(
            onDismissRequest = { showCloseAllConfirmation = false },
            title = { Text(stringResource(R.string.monitor_connections_close_all)) },
            text = {
                val activeCount = liveIds.size
                Text(
                    pluralStringResource(
                        R.plurals.monitor_connections_close_all_message,
                        activeCount,
                        activeCount,
                    ),
                )
            },
            confirmButton = {
                AsteriskActionButton(
                    text = stringResource(R.string.monitor_connections_close_all_confirm),
                    icon = Icons.Rounded.LinkOff,
                    enabled = appState.proxyRunning && liveIds.isNotEmpty() && !operationInProgress,
                    onClick = {
                        showCloseAllConfirmation = false
                        launchClose {
                            services.monitoring.closeAllConnections()
                                .onSuccess {
                                    frozenConnections = clearDisplayedConnections(frozenConnections)
                                    frozenPageSnapshot = frozenPageSnapshot.copy(active = emptyList())
                                }
                                .onFailure { error -> services.tipNotifier.showError(error, closeAllFailed) }
                        }
                    },
                )
            },
            dismissButton = {
                AsteriskCancelButton(
                    onClick = { showCloseAllConfirmation = false },
                )
            },
        )
    }
}

@Composable
private fun ConnectionsMonitorStatus(
    sort: ConnectionSort,
    onSortChange: (ConnectionSort) -> Unit,
    closeAllEnabled: Boolean,
    onCloseAll: () -> Unit,
    paused: Boolean,
    onTogglePaused: () -> Unit,
    showClosed: Boolean,
    onShowClosedChange: (Boolean) -> Unit,
) {
    var showOptionsMenu by remember { mutableStateOf(false) }
    val activeLabel = stringResource(R.string.monitor_connections_active)
    val closedLabel = stringResource(R.string.monitor_connections_closed)
    var moreExpanded by remember { mutableStateOf(false) }
    Row(modifier = ContentWidthModifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            val stateLabel = if (showClosed) closedLabel else activeLabel
            MonitoringStatusMenu(
                label = "$stateLabel · ${connectionSortLabel(sort, showClosed)}",
                expanded = showOptionsMenu,
                onExpandedChange = { showOptionsMenu = it },
            ) {
                MonitoringMenuGroupHeader(stringResource(R.string.monitor_connections_menu_state))
                listOf(false, true).forEach { closed ->
                    AsteriskDropdownMenuItem(
                        text = if (closed) closedLabel else activeLabel,
                        selected = closed == showClosed,
                        onClick = {
                            showOptionsMenu = false
                            onShowClosedChange(closed)
                        },
                    )
                }
                MonitoringMenuGroupHeader(stringResource(R.string.monitor_connections_menu_sort))
                ConnectionSort.entries.forEach { option ->
                    if (option == ConnectionSort.ClosedAt && !showClosed) return@forEach
                    AsteriskDropdownMenuItem(
                        text = connectionSortLabel(option, showClosed),
                        selected = sort == option,
                        onClick = {
                            showOptionsMenu = false
                            onSortChange(option)
                        },
                    )
                }
            }
        }
        MonitoringPauseButton(
            paused = paused,
            contentDescription = stringResource(
                if (paused) R.string.monitor_connections_resume else R.string.monitor_connections_pause,
            ),
            onClick = onTogglePaused,
        )
        if (!showClosed) {
            Box {
                IconButton(onClick = { moreExpanded = true }, enabled = closeAllEnabled) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.common_more_actions))
                }
                DropdownMenu(expanded = moreExpanded, onDismissRequest = { moreExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.monitor_connections_close_all)) },
                        leadingIcon = { Icon(Icons.Rounded.LinkOff, contentDescription = null) },
                        enabled = closeAllEnabled,
                        onClick = {
                            moreExpanded = false
                            onCloseAll()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun rememberConnectionAppCount(
    connections: List<SingBoxConnection>,
    resolver: ConnectionAppResolver,
): Int {
    if (connections.isEmpty()) return 0
    return produceState(0, connections, resolver) {
        value = withContext(ConnectionAppLookupDispatcher) {
            connections.mapTo(HashSet()) { resolver.resolve(it).key }.size
        }
    }.value
}

@Composable
internal fun rememberConnectionGroups(
    connections: List<SingBoxConnection>,
    resolver: ConnectionAppResolver,
): List<ConnectionAppGroup> {
    if (connections.isEmpty()) return emptyList()
    val groups by produceState(emptyList<ConnectionAppGroup>(), connections, resolver) {
        value = withContext(ConnectionAppLookupDispatcher) {
            groupConnectionsByApp(connections, resolver::resolve)
        }
    }
    return groups
}

@Composable
internal fun ConnectionScopeChip(
    country: String?,
    city: String?,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    domain: String? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val label = domain ?: remember(country, city, locale) {
        val code = requireNotNull(country)
        val place = city ?: Locale.forLanguageTag("und-$code").getDisplayCountry(locale)
        val name = if (place.isBlank() || place == code) code else "$place · $code"
        "${countryCodeToEmoji(code)} $name"
    }
    AsteriskFilterChip(
        label = label,
        selected = true,
        onClick = onClear,
        modifier = modifier,
        trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_clear)) },
    )
}

@Composable
internal fun ConnectionControls(
    connections: List<SingBoxConnection>,
    appCount: Int,
    running: Boolean,
    showClosed: Boolean,
    tab: ConnectionMonitorTab,
    onTabChange: (ConnectionMonitorTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts = remember(connections) { connections.connectionCounts() }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConnectionMonitorTab.entries.forEach { option ->
            if (option == ConnectionMonitorTab.Dns && !running) return@forEach
            val count = when (option) {
                ConnectionMonitorTab.All -> counts.activeCount
                ConnectionMonitorTab.Proxy -> counts.proxyCount
                ConnectionMonitorTab.Direct -> counts.directCount
                ConnectionMonitorTab.App -> appCount
                ConnectionMonitorTab.Dns -> null
            }
            val label = connectionMonitorTabLabel(option)
            AsteriskFilterChip(
                selected = tab == option,
                onClick = { onTabChange(option) },
                label = if (count != null && (running || showClosed)) "$label $count" else label,
            )
        }
    }
}

@Composable
private fun ConnectionAppGroupCard(
    group: ConnectionAppGroup,
    expanded: Boolean,
    iconSizePx: Int,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val label = group.label.ifBlank { stringResource(R.string.monitor_connections_unknown_source) }
    val packageName = group.packageName
    val connectionCountDescription = pluralStringResource(
        R.plurals.monitor_connections_app_count,
        group.connectionCount,
        group.connectionCount,
    )
    val style = asteriskSurfaceStyle()
    Card(
        onClick = onToggle,
        modifier = ContentWidthModifier.then(modifier).padding(vertical = 4.dp),
        // One step above the connection cards so a group header reads as their parent.
        border = style.cardBorder,
        colors = CardDefaults.cardColors(
            containerColor = style.cardColor(false, MaterialTheme.colorScheme.surfaceContainer),
        ),
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ConnectionAppIcon(
                packageName = packageName,
                label = label,
                iconSizePx = iconSizePx,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (packageName != null && packageName != label) {
                    Text(
                        text = packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = group.connectionCount.toString(),
                modifier = Modifier.clearAndSetSemantics { contentDescription = connectionCountDescription },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(6.dp))
            AsteriskExpansionIndicator(
                expanded = expanded,
                contentDescription = stringResource(R.string.monitor_connections_app_details),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ConnectionAppIcon(
    packageName: String?,
    label: String,
    iconSizePx: Int,
) {
    Box(
        modifier = Modifier
            .size(ConnectionIconSizeDp.dp)
            .clip(AsteriskShapeTokens.SmallContainer)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (packageName == null) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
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
private fun ConnectionCard(
    connection: SingBoxConnection,
    connectionRefreshMillis: Long,
    app: ConnectionAppIdentity?,
    first: Boolean,
    last: Boolean,
    iconSizePx: Int,
    selected: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    closeEnabled: Boolean,
    modifier: Modifier = Modifier,
    detectedClosedAt: Long? = null,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
) {
    val policyChain = connectionPolicyChain(connection, referenceLabels, unavailableLabel)
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    val colors = MaterialTheme.colorScheme
    val closed = detectedClosedAt != null
    val activeRate = !closed && (connection.totalRate() ?: 0L) > 0L
    MonitoringRecordCard(
        first = first,
        last = last,
        selected = selected,
        onClick = onOpen,
        modifier = ContentWidthModifier.then(modifier),
        dividerStart = if (app == null) 16.dp else (28 + ConnectionIconSizeDp).dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = if (closed) 16.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (app != null) {
                ConnectionAppIcon(
                    packageName = app.packageName,
                    label = app.label,
                    iconSizePx = iconSizePx,
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = connection.destinationAddress.ifBlank { stringResource(R.string.common_unknown) },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (closed) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = listOfNotNull(
                            connection.inboundType.takeIf { it.isNotBlank() },
                            connection.network.uppercase().ifBlank { stringResource(R.string.common_unknown) },
                            formatDuration(connection.startedAtMillis, detectedClosedAt),
                        ).joinToString(" · "),
                        modifier = Modifier.padding(end = 8.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (geo != null) {
                        Text(
                            text = geo.label(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatConnectionTraffic(connection, activeRate),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = if (activeRate) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (activeRate) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
            if (!closed) {
                IconButton(onClick = onClose, enabled = closeEnabled) {
                    Icon(Icons.Rounded.LinkOff, stringResource(R.string.monitor_connections_close_one), Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
internal fun ConnectionDetails(
    connection: SingBoxConnection,
    connectionRefreshMillis: Long,
    policyChain: String,
    detectedClosedAt: Long?,
) {
    if (detectedClosedAt == null) {
        MonitoringDetailRow(stringResource(R.string.monitor_connections_rate), formatConnectionTraffic(connection, showRate = true))
    }
    detectedClosedAt?.let { time ->
        MonitoringDetailRow(
            stringResource(R.string.monitor_connections_closed_time),
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time)),
        )
    }
    MonitoringDetailRow(stringResource(R.string.monitor_connections_source), connection.sourceAddress, address = true)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_inbound), connection.inboundType)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_target), connection.destinationAddress, address = true)
    val locale = LocalConfiguration.current.locales[0]
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    geo?.let {
        MonitoringDetailRow(
            stringResource(R.string.monitor_connections_location),
            formatConnectionDetailLocation(it.countryCode, it.city, locale),
        )
    }
    MonitoringDetailRow(stringResource(R.string.monitor_connections_process), connection.process)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_network), connection.network.uppercase())
    MonitoringDetailRow(stringResource(R.string.monitor_connections_protocol), singBoxProtocolLabel(connection.protocol))
    MonitoringDetailRow(
        stringResource(R.string.monitor_connections_rule),
        connection.rule,
    )
    MonitoringDetailRow(
        stringResource(R.string.monitor_connections_chain),
        policyChain,
    )
    MonitoringDetailRow(stringResource(R.string.monitor_connections_download), connection.downloadBytes.toReadableBytes())
    MonitoringDetailRow(stringResource(R.string.monitor_connections_upload), connection.uploadBytes.toReadableBytes())
}

// The core reports the final outbound first, followed by its enclosing groups.
internal fun connectionPolicyChain(
    connection: SingBoxConnection,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
): String = connection.chains.asReversed().joinToString(" → ") { chain ->
    visibleManagedReference(chain, referenceLabels, unavailableLabel)
}

@Composable
internal fun StatusCard(message: String, loading: Boolean = false, empty: Boolean = false) {
    val style = asteriskSurfaceStyle()
    Card(
        modifier = ContentWidthModifier,
        border = style.cardBorder,
        colors = CardDefaults.cardColors(
            containerColor = style.cardColor(false, MaterialTheme.colorScheme.surfaceContainerLow),
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (empty) {
                Icon(Icons.AutoMirrored.Rounded.AltRoute, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
            } else if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
            }
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun connectionMonitorTabLabel(tab: ConnectionMonitorTab): String = stringResource(
    when (tab) {
        ConnectionMonitorTab.All -> R.string.common_all
        ConnectionMonitorTab.Proxy -> R.string.monitor_filter_proxy
        ConnectionMonitorTab.Direct -> R.string.monitor_filter_direct
        ConnectionMonitorTab.App -> R.string.monitor_filter_app
        ConnectionMonitorTab.Dns -> R.string.monitor_filter_dns
    },
)

@Composable
private fun connectionSortLabel(sort: ConnectionSort, showClosed: Boolean): String = stringResource(
    when (sort) {
        ConnectionSort.ClosedAt -> R.string.monitor_connections_closed_time
        ConnectionSort.Traffic -> if (showClosed) R.string.monitor_sort_total else R.string.monitor_sort_rate
        ConnectionSort.Download -> if (showClosed) R.string.monitor_connections_download else R.string.monitor_sort_download
        ConnectionSort.Upload -> if (showClosed) R.string.monitor_connections_upload else R.string.monitor_sort_upload
        ConnectionSort.StartedAt -> R.string.monitor_sort_started
        ConnectionSort.Target -> R.string.monitor_sort_target
    },
)

@Composable
internal fun formatConnectionTraffic(connection: SingBoxConnection, showRate: Boolean): String {
    if (showRate) return formatMonitoringRatePair(connection.uploadBytesPerSecond, connection.downloadBytesPerSecond)
    val total = formatHomeCompactBytes(connection.totalBytes()) ?: return "—"
    return "${total.number} ${total.unit}"
}

private fun formatConnectionDetailLocation(
    countryCode: String,
    city: String?,
    locale: Locale,
): String {
    val countryName = Locale.forLanguageTag("und-$countryCode")
        .getDisplayCountry(locale)
        .takeIf { it.isNotBlank() && !it.equals(countryCode, ignoreCase = true) }
        ?: countryCode
    val place = city?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it, $countryName" } ?: countryName
    return "$place ${countryCodeToEmoji(countryCode)}"
}

private fun formatDuration(startedAtMillis: Long?, endedAtMillis: Long? = null): String {
    val start = startedAtMillis ?: return "—"
    val elapsed = ((endedAtMillis ?: System.currentTimeMillis()) - start).coerceAtLeast(0L)
    return DateUtils.formatElapsedTime(elapsed / 1_000L)
}

private val ContentWidthModifier = Modifier.widthIn(max = ConnectionMonitorContentMaxWidth).fillMaxWidth()

private fun Set<String>.toggleAppGroup(key: String): Set<String> =
    if (key in this) this - key else this + key
