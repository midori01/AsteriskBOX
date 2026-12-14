// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring

import android.content.Context
import android.os.SystemClock
import data.AndroidAppStateStore
import engine.proxy.LocalProxyLoopbackAddress
import engine.proxy.LocalProxyRuntime
import engine.proxy.toLocalProxyOptions
import engine.singbox.runtime.ConnectionRouteKind
import engine.singbox.runtime.SingBoxConnection
import engine.singbox.runtime.SingBoxConnectionsState
import engine.singbox.runtime.SingBoxRuntimeRepository
import engine.singbox.runtime.connectionCounts
import engine.singbox.runtime.resolvedConnectionRoute
import features.home.HomeFlowCityGeoCache
import features.home.HomeGeoIpCountryIndex
import features.home.HomeProxyCountryFlow
import features.home.flowGeoHostKeyOrNull
import features.home.publicIpv4Prefix24OrNull
import features.logs.AndroidAppLogger
import features.monitoring.dns.DnsMonitorCollector
import features.monitoring.dns.DnsMonitorTarget
import features.monitoring.network.AddressFamily
import features.monitoring.network.AndroidNetworkMonitor
import features.monitoring.network.PublicAddressProbeResult
import features.monitoring.network.PublicNetworkProbeClient
import features.monitoring.network.PublicNetworkProbeMemoryCache
import features.monitoring.network.PublicNetworkProbeState
import features.monitoring.network.PublicProbeProxy
import features.monitoring.network.applyPublicProbeAttempt
import features.monitoring.network.applyPublicProbeAttempts
import features.monitoring.resource.AndroidProcessStatsSource
import features.monitoring.resource.AppProcessStatsReading
import features.monitoring.resource.ProcessStatsReading
import features.monitoring.resource.ProcessStatsSample
import features.monitoring.resource.ProcessStatsSourceKind
import features.monitoring.resource.ProcessTickSnapshot
import features.monitoring.resource.appendProcessStatsSample
import features.monitoring.resource.calculateProcessCpuPercent
import features.monitoring.traffic.TrafficLedgerSample
import features.monitoring.traffic.TrafficLedgerStore
import features.monitoring.traffic.localTrafficDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import utils.encodeBase64
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.time.Duration.Companion.milliseconds

internal class MonitoringRepository(
    private val appScope: CoroutineScope,
    context: Context,
    rootAccess: AndroidRootShellGateway,
    private val stateStore: AndroidAppStateStore,
    private val singBoxRuntime: SingBoxRuntimeRepository,
) {
    private val processStatsSource = AndroidProcessStatsSource(context, rootAccess)
    private val appContext = context.applicationContext
    private val networkMonitor = AndroidNetworkMonitor(context)
    private val publicNetworkProbeClient = PublicNetworkProbeClient(
        proxyProvider = { resolvePublicProbeProxy() },
    )
    private val trafficLedgerStore = TrafficLedgerStore(context)
    private val dnsCollector by lazy { DnsMonitorCollector { stateStore.state.value } }
    private var previousProcessSnapshot: ProcessTickSnapshot? = null
    private var previousProcessSource: ProcessStatsSourceKind? = null
    private var previousBoxdSnapshot: ProcessTickSnapshot? = null
    private var previousAppSnapshot: ProcessTickSnapshot? = null
    private var previousAppKeys: List<Pair<Int, Long>> = emptyList()
    private var previousAppTicksFromProcStat: Boolean? = null
    private var lastProcessSampleElapsedMillis: Long = 0L
    private var lastCoreSuccessElapsedMillis: Long = 0L
    private var lastBoxdSuccessElapsedMillis: Long = 0L
    private var networkPageWasVisible = false
    private var networkPageSessionId: String? = null
    private var publicProbeGeneration = 0L
    private var publicProbeJob: Job? = null
    private var publicProbeNetworkPageScoped = false
    private var homeProbeProxyRunning: Boolean? = null
    private var homeProbeContextKey: String? = null
    @Volatile
    private var directSystemNetworkProbe: Boolean = false
    @Volatile
    private var connectionDetailsCollected: Boolean = false
    private var lastPublicProbeCompletedAtMillis: Long = 0L
    private var previousFlowConnBytes: Map<String, Pair<Long, Long>> = emptyMap()
    private val previousFlowDirection = HashMap<String, Boolean>(16)
    private var flowCityLookupJob: Job? = null
    private var lastFlowCityLookupElapsedMillis: Long = 0L
    private val connectionRefreshMutex = Mutex()
    private val exitLocationPrefs =
        context.applicationContext.getSharedPreferences(HomeExitLocationPrefsName, Context.MODE_PRIVATE)
    private val observerCounts = MutableStateFlow<Map<MonitoringIntent, Int>>(emptyMap())
    private val observerRegistry = MonitoringObserverRegistry { counts ->
        observerCounts.value = counts
    }
    private val mutableState = restoreInitialPublicProbe().let { probe ->
        MutableStateFlow(
            MonitoringState(
                network = MonitoringNetworkSummary(publicProbe = probe, lastExitLocation = probe.exitLocationCandidate()),
            ),
        )
    }

    private fun restoreInitialPublicProbe(): PublicNetworkProbeState {
        val memory = PublicNetworkProbeMemoryCache.read()
        if (memory.exitLocationCandidate() != null) return memory
        val countryCode = exitLocationPrefs.getString(PrefExitCountryCode, null)?.trim().orEmpty()
        if (countryCode.length != 2) return memory
        val city = exitLocationPrefs.getString(PrefExitCity, null)?.trim().orEmpty()
        val lat = if (exitLocationPrefs.contains(PrefExitLatitude)) {
            java.lang.Double.longBitsToDouble(exitLocationPrefs.getLong(PrefExitLatitude, 0L))
        } else {
            null
        }
        val lon = if (exitLocationPrefs.contains(PrefExitLongitude)) {
            java.lang.Double.longBitsToDouble(exitLocationPrefs.getLong(PrefExitLongitude, 0L))
        } else {
            null
        }
        return memory.copy(
            ipv4 = memory.ipv4.copy(
                countryCode = countryCode,
                city = city,
                latitude = lat,
                longitude = lon,
            ),
        ).also(PublicNetworkProbeMemoryCache::write)
    }

    private fun persistExitLocation(candidate: PublicAddressProbeResult) {
        val editor = exitLocationPrefs.edit()
            .putString(PrefExitCountryCode, candidate.countryCode.trim())
        val city = candidate.city.trim()
        if (city.isNotEmpty()) {
            editor.putString(PrefExitCity, city)
        } else {
            editor.remove(PrefExitCity)
        }
        val lat = candidate.latitude
        val lon = candidate.longitude
        if (lat != null && lon != null) {
            editor.putLong(PrefExitLatitude, java.lang.Double.doubleToRawLongBits(lat))
            editor.putLong(PrefExitLongitude, java.lang.Double.doubleToRawLongBits(lon))
        } else {
            editor.remove(PrefExitLatitude).remove(PrefExitLongitude)
        }
        editor.apply()
    }

    val state: StateFlow<MonitoringState> = mutableState.asStateFlow()
    val dns get() = dnsCollector.state
    val dnsAvailable: Flow<Boolean> = stateStore.state.map { it.proxyRunning }.distinctUntilChanged()

    init {
        appScope.launch {
            var dnsJob: Job? = null
            observerCounts
                .map(::resolveMonitoringPlan)
                .distinctUntilChanged()
                .map { plan ->
                    if (plan.observeDnsEvents && dnsJob == null) {
                        dnsJob = launch { collectDnsEvents() }
                    } else if (!plan.observeDnsEvents && dnsJob != null) {
                        dnsJob?.cancelAndJoin()
                        dnsJob = null
                    }
                    // Changes to other monitoring demands do not restart DNS.
                    plan.copy(observeDnsEvents = false)
                }
                .distinctUntilChanged()
                .collectLatest { plan ->
                    updateNetworkPageVisibility(plan.networkPageVisible)
                    if (plan.refreshLocalNetworkOnEnter) refreshLocalNetworkSnapshot()
                    coroutineScope {
                        if (plan.observeRuntimeSummary) {
                            launch {
                                singBoxRuntime.state
                                    .map { runtime -> runtime.running }
                                    .distinctUntilChanged()
                                    .collect(::refreshRuntimeSummary)
                            }
                        }
                        plan.resourceIntervalMillis?.let { interval ->
                            launch { collectResourceStats(interval, plan.recordResourceHistory) }
                        }
                        plan.connectionIntervalMillis?.let { interval ->
                            launch { collectConnections(interval, plan.collectConnectionDetails) }
                        }
                        plan.trafficIntervalMillis?.let { interval ->
                            launch { collectTrafficStats(interval) }
                        }
                    }
                }
        }
    }

    private suspend fun collectDnsEvents() {
        val target = combine(stateStore.state, singBoxRuntime.state) { app, runtime ->
            val coreEpoch = runtime.serviceStartedAtMillis.takeIf { it > 0L }
            DnsMonitorTarget(app.runMode, coreEpoch, runtime.running && coreEpoch != null)
                .takeIf { app.proxyRunning }
        }.distinctUntilChanged()
        dnsCollector.observe(target) { singBoxRuntime.dnsEvents(stateStore.state.value) }
    }

    fun connectionOverlayStats(): Flow<ConnectionOverlayStats> {
        val traffic = singBoxRuntime.state
            .map { runtime -> runtime.traffic.takeIf { runtime.running && it.connected } }
            .distinctUntilChanged()
            .map { current ->
                ConnectionOverlayStats(
                    uploadRate = current?.latest?.up,
                    downloadRate = current?.latest?.down,
                    sessionUploadBytes = current?.totalUp,
                    sessionDownloadBytes = current?.totalDown,
                    trafficSamples = current?.let {
                        singBoxRuntime.trafficHistorySnapshot(ConnectionOverlayTrafficSampleLimit)
                    }.orEmpty(),
                )
            }
        val resources = state.map { it.resource.cpuPercent to it.resource.memoryBytes }.distinctUntilChanged()
        return combine(traffic, resources) { stats, [cpuPercent, memoryBytes] ->
            stats.copy(cpuPercent = cpuPercent, memoryBytes = memoryBytes)
        }.distinctUntilChanged()
    }

    fun observe(intent: MonitoringIntent, pageSessionId: String? = null): MonitoringObservation {
        if (intent == MonitoringIntent.Network && pageSessionId != null) {
            networkPageSessionId = pageSessionId
        }
        observerRegistry.acquire(intent)
        if (intent == MonitoringIntent.Home) {
            refreshHomePublicIpv4()
        }
        return MonitoringObservation {
            observerRegistry.release(intent)
        }
    }

    suspend fun probeProxyEntry(hosts: List<String>, family: AddressFamily?) = networkMonitor.probeProxyEntry(hosts, family)

    fun refreshPublicNetworkProbe(family: AddressFamily? = null) {
        startPublicNetworkProbe(family)
    }

    fun refreshHomeExitProbe(contextKey: String, useDirectSystemNetwork: Boolean = false) {
        val routeChanged = useDirectSystemNetwork != directSystemNetworkProbe
        directSystemNetworkProbe = useDirectSystemNetwork
        val proxyRunning = stateStore.state.value.proxyRunning
        val probe = mutableState.value.network.publicProbe
        val lastCompletedAt = lastPublicProbeCompletedAtMillis
        val age = System.currentTimeMillis() - lastCompletedAt
        val fresh = lastCompletedAt > 0L && age in 0 until HomePublicProbeMinIntervalMillis
        if (proxyRunning == homeProbeProxyRunning && !routeChanged) {
            if (homeProbeContextKey == null && (probe.refreshing || fresh)) {
                homeProbeContextKey = contextKey
                return
            }
            if (contextKey == homeProbeContextKey && (probe.refreshing || fresh)) return
        }
        val invalidateExitLocation = (homeProbeContextKey != null && contextKey != homeProbeContextKey) ||
            routeChanged || (homeProbeProxyRunning != null && proxyRunning != homeProbeProxyRunning)
        homeProbeProxyRunning = proxyRunning
        homeProbeContextKey = contextKey
        startPublicNetworkProbe(AddressFamily.Ipv4, networkPageScoped = false, invalidateExitLocation = invalidateExitLocation)
    }

    // Home only shows the public IPv4. Re-entering Home (tab switch, foreground) reuses a recent
    // result instead of contacting the third-party probe endpoints again; a proxy start/stop changes
    // the egress address, so it invalidates the cached value.
    private fun refreshHomePublicIpv4() {
        val proxyRunning = stateStore.state.value.proxyRunning
        val probe = mutableState.value.network.publicProbe
        // Throttle on the last completed attempt (success or failure) so an unreachable endpoint isn't hammered.
        val lastCompletedAt = lastPublicProbeCompletedAtMillis
        val age = System.currentTimeMillis() - lastCompletedAt
        val fresh = lastCompletedAt > 0L && age in 0 until HomePublicProbeMinIntervalMillis
        if (probe.refreshing || (fresh && proxyRunning == homeProbeProxyRunning)) return
        val invalidateExitLocation = homeProbeProxyRunning != null && proxyRunning != homeProbeProxyRunning
        homeProbeProxyRunning = proxyRunning
        startPublicNetworkProbe(AddressFamily.Ipv4, networkPageScoped = false, invalidateExitLocation = invalidateExitLocation)
    }

    fun refreshNetworkStatus() {
        refreshLocalNetworkSnapshot()
        startPublicNetworkProbe()
    }

    suspend fun closeConnection(connectionId: String): Result<Unit> {
        val connectionIsVisible = mutableState.value.connections.snapshot.connections.any { connection ->
            connection.id == connectionId
        }
        if (!connectionIsVisible) {
            AndroidAppLogger.debug(LogTag, "Discarded close request for vanished connection: $connectionId")
            return Result.success(Unit)
        }
        val result = singBoxRuntime.closeConnection(stateStore.state.value, connectionId)
        if (result.isFailure) return result.map { }
        if (result.getOrNull() == false) {
            AndroidAppLogger.debug(LogTag, "Connection vanished before it could be closed: $connectionId")
        }
        refreshConnections()
        return Result.success(Unit)
    }

    suspend fun closeAllConnections(): Result<Unit> {
        val result = singBoxRuntime.closeAllConnections(stateStore.state.value)
        if (result.isSuccess) refreshConnections()
        return result
    }

    private fun refreshRuntimeSummary(running: Boolean) {
        mutableState.update { current ->
            current.copy(
                serviceRunning = running,
                network = current.network.copy(proxyConnected = running),
            )
        }
    }

    private suspend fun collectResourceStats(
        intervalMillis: Long,
        recordHistory: Boolean,
    ) = coroutineScope {
        launch { collectProcessStats(intervalMillis, recordHistory) }
        launch { collectMemoryStats(maxOf(intervalMillis, MemoryMonitoringIntervalMillis)) }
    }

    private fun resetProcessBaselines() {
        previousProcessSnapshot = null
        previousProcessSource = null
        previousBoxdSnapshot = null
        previousAppSnapshot = null
        previousAppKeys = emptyList()
        previousAppTicksFromProcStat = null
        lastProcessSampleElapsedMillis = 0L
        lastCoreSuccessElapsedMillis = 0L
        lastBoxdSuccessElapsedMillis = 0L
    }

    private suspend fun collectProcessStats(
        intervalMillis: Long,
        recordHistory: Boolean,
    ) {
        resetProcessBaselines()
        try {
            while (currentCoroutineContext().isActive) {
                val nowElapsed = SystemClock.elapsedRealtime()
                val maxSampleGapMillis = maxOf(intervalMillis * 4L, 10_000L)
                if (lastProcessSampleElapsedMillis > 0L && nowElapsed - lastProcessSampleElapsedMillis > maxSampleGapMillis) {
                    resetProcessBaselines()
                }
                lastProcessSampleElapsedMillis = nowElapsed
                val appState = stateStore.state.value
                val bundle = processStatsSource.read(appState)
                val appBaselineFresh = previousAppSnapshot == null
                val appUsage = computeAppUsage(bundle.app)
                val boxdReading = bundle.boxd
                val boxdBaselineFresh = previousBoxdSnapshot == null
                val sameBoxdProcess = previousBoxdSnapshot != null && boxdReading != null &&
                    previousBoxdSnapshot?.pid == boxdReading.snapshot.pid &&
                    previousBoxdSnapshot?.startTimeTicks == boxdReading.snapshot.startTimeTicks
                val boxdCpuPercent = boxdReading?.let { current ->
                    calculateProcessCpuPercent(
                        previous = previousBoxdSnapshot,
                        current = current.snapshot,
                        uptimeMillis = current.uptimeMillis,
                    )
                }
                val boxdStale = boxdReading == null &&
                    (lastBoxdSuccessElapsedMillis == 0L || nowElapsed - lastBoxdSuccessElapsedMillis > maxSampleGapMillis)
                val boxdPidUnchanged = !boxdStale && bundle.boxdPid != null && previousBoxdSnapshot?.pid == bundle.boxdPid
                if (boxdReading != null) {
                    previousBoxdSnapshot = boxdReading.snapshot
                    lastBoxdSuccessElapsedMillis = nowElapsed
                } else if (!boxdPidUnchanged) {
                    previousBoxdSnapshot = null
                    lastBoxdSuccessElapsedMillis = 0L
                }
                if (!appState.proxyRunning) {
                    previousProcessSnapshot = null
                    previousProcessSource = null
                    lastCoreSuccessElapsedMillis = 0L
                    mutableState.update { current ->
                        if (stateStore.state.value.proxyRunning) return@update current
                        val previousBoxdUsage = current.resource.processes.firstOrNull { it.kind == ProcessKind.Boxd }
                        val boxdUsage = resolveBoxdUsage(
                            previousBoxdUsage = previousBoxdUsage,
                            boxdReading = boxdReading,
                            boxdCpuPercent = boxdCpuPercent,
                            sameBoxdProcess = sameBoxdProcess,
                            boxdPidUnchanged = boxdPidUnchanged,
                        )
                        current.copy(
                            resource = current.resource.copy(
                                cpuPercent = null,
                                source = null,
                                uptimeMillis = null,
                                uptimeMeasuredAtElapsedMillis = 0L,
                                processId = null,
                                processes = listOf(
                                    ProcessUsage(ProcessKind.Core),
                                    boxdUsage,
                                    appUsage,
                                ),
                            ),
                        )
                    }
                    val needsFastSample = (appBaselineFresh && bundle.app != null) || (boxdBaselineFresh && boxdReading != null)
                    val nextDelayMillis = if (needsFastSample) {
                        minOf(intervalMillis, InitialCpuSampleGapMillis)
                    } else {
                        intervalMillis
                    }
                    delay(nextDelayMillis.milliseconds)
                    continue
                }
                val reading = bundle.core
                val baseline = previousProcessSnapshot.takeIf {
                    previousProcessSource == reading?.source
                }
                val sameProcess = baseline != null && reading != null &&
                    baseline.pid == reading.snapshot.pid &&
                    baseline.startTimeTicks == reading.snapshot.startTimeTicks
                val cpuPercent = reading?.let { current ->
                    calculateProcessCpuPercent(
                        previous = baseline,
                        current = current.snapshot,
                        uptimeMillis = current.uptimeMillis,
                    )
                }
                val coreStale = reading == null &&
                    (lastCoreSuccessElapsedMillis == 0L || nowElapsed - lastCoreSuccessElapsedMillis > maxSampleGapMillis)
                if (reading != null) {
                    previousProcessSnapshot = reading.snapshot
                    previousProcessSource = reading.source
                    lastCoreSuccessElapsedMillis = nowElapsed
                } else if (coreStale) {
                    previousProcessSnapshot = null
                    previousProcessSource = null
                    lastCoreSuccessElapsedMillis = 0L
                }
                val timestampMillis = System.currentTimeMillis()
                mutableState.update { current ->
                    val latestAppState = stateStore.state.value
                    if (!latestAppState.proxyRunning || latestAppState.runMode != appState.runMode) {
                        return@update current
                    }
                    val previousCoreUsage = current.resource.processes.firstOrNull { it.kind == ProcessKind.Core }
                    val previousBoxdUsage = current.resource.processes.firstOrNull { it.kind == ProcessKind.Boxd }
                    val sample = ProcessStatsSample(
                        timestampMillis = timestampMillis,
                        cpuPercent = cpuPercent,
                        memoryBytes = current.resource.memoryBytes,
                    )
                    val history = if (recordHistory) {
                        val previousSamples = current.resource.oneHourSamples.takeIf {
                            reading == null || current.resource.source == reading.source
                        }.orEmpty()
                        appendProcessStatsSample(previousSamples, sample)
                    } else {
                        null
                    }
                    val resolvedCpuPercent = when {
                        cpuPercent != null -> cpuPercent
                        (reading == null && !coreStale) || sameProcess -> current.resource.cpuPercent
                        else -> null
                    }
                    val coreUsage = when {
                        reading != null -> ProcessUsage(
                            kind = ProcessKind.Core,
                            pids = listOf(reading.snapshot.pid),
                            cpuPercent = resolvedCpuPercent,
                            memoryBytes = reading.memoryBytes
                                ?: previousCoreUsage?.takeIf { it.pids == listOf(reading.snapshot.pid) }?.memoryBytes,
                        )
                        !coreStale && previousCoreUsage != null && previousCoreUsage.pids.isNotEmpty() ->
                            previousCoreUsage.copy(cpuPercent = resolvedCpuPercent)
                        else -> ProcessUsage(ProcessKind.Core)
                    }
                    val boxdUsage = resolveBoxdUsage(
                        previousBoxdUsage = previousBoxdUsage,
                        boxdReading = boxdReading,
                        boxdCpuPercent = boxdCpuPercent,
                        sameBoxdProcess = sameBoxdProcess,
                        boxdPidUnchanged = boxdPidUnchanged,
                    )
                    current.copy(
                        resource = current.resource.copy(
                            cpuPercent = resolvedCpuPercent,
                            source = reading?.source ?: current.resource.source,
                            uptimeMillis = reading?.uptimeMillis ?: current.resource.uptimeMillis,
                            uptimeMeasuredAtElapsedMillis = if (reading?.uptimeMillis != null) {
                                SystemClock.elapsedRealtime()
                            } else {
                                current.resource.uptimeMeasuredAtElapsedMillis
                            },
                            processId = reading?.snapshot?.pid ?: current.resource.processId,
                            sampleIntervalMillis = intervalMillis,
                            fifteenMinuteSamples = history?.fifteenMinutes.orEmpty(),
                            oneHourSamples = history?.oneHour.orEmpty(),
                            processes = listOf(coreUsage, boxdUsage, appUsage),
                        ),
                    )
                }
                val needsFastSample = (baseline == null && reading != null) ||
                    (boxdBaselineFresh && boxdReading != null) ||
                    (appBaselineFresh && bundle.app != null)
                val nextDelayMillis = if (needsFastSample) {
                    minOf(intervalMillis, InitialCpuSampleGapMillis)
                } else {
                    intervalMillis
                }
                delay(nextDelayMillis.milliseconds)
            }
        } finally {
            resetProcessBaselines()
        }
    }

    private fun resolveBoxdUsage(
        previousBoxdUsage: ProcessUsage?,
        boxdReading: ProcessStatsReading?,
        boxdCpuPercent: Double?,
        sameBoxdProcess: Boolean,
        boxdPidUnchanged: Boolean,
    ): ProcessUsage = when {
        boxdReading != null -> ProcessUsage(
            kind = ProcessKind.Boxd,
            pids = listOf(boxdReading.snapshot.pid),
            cpuPercent = boxdCpuPercent ?: previousBoxdUsage?.takeIf { sameBoxdProcess }?.cpuPercent,
            memoryBytes = boxdReading.memoryBytes
                ?: previousBoxdUsage?.takeIf { it.pids == listOf(boxdReading.snapshot.pid) }?.memoryBytes,
        )
        boxdPidUnchanged && previousBoxdUsage != null -> previousBoxdUsage
        else -> ProcessUsage(ProcessKind.Boxd)
    }

    private fun computeAppUsage(app: AppProcessStatsReading?): ProcessUsage {
        if (app == null) {
            previousAppSnapshot = null
            previousAppKeys = emptyList()
            previousAppTicksFromProcStat = null
            return ProcessUsage(ProcessKind.App)
        }
        val sameAppSet = previousAppKeys == app.processKeys &&
            previousAppTicksFromProcStat == app.ticksFromProcStat
        val cpuPercent = calculateProcessCpuPercent(
            previous = previousAppSnapshot.takeIf { sameAppSet },
            current = app.snapshot,
            uptimeMillis = app.uptimeMillis,
        )
        previousAppSnapshot = app.snapshot
        previousAppKeys = app.processKeys
        previousAppTicksFromProcStat = app.ticksFromProcStat
        return ProcessUsage(
            kind = ProcessKind.App,
            pids = app.pids,
            cpuPercent = cpuPercent,
            memoryBytes = app.memoryBytes,
        )
    }

    private suspend fun collectMemoryStats(intervalMillis: Long) {
        while (currentCoroutineContext().isActive) {
            val appState = stateStore.state.value
            if (!appState.proxyRunning) {
                mutableState.update { current ->
                    current.copy(
                        resource = current.resource.copy(
                            memoryBytes = null,
                            memoryLimitBytes = null,
                        ),
                    )
                }
            } else {
                val statusMemoryBytes = singBoxRuntime.state.value.memory.inUseBytes.takeIf { it > 0L }
                val memoryBytes = singBoxRuntime.refreshMemoryNow(appState) ?: statusMemoryBytes
                val memoryLimitBytes = singBoxRuntime.state.value.memory.osLimitBytes.takeIf { it > 0L }
                mutableState.update { current ->
                    val latestAppState = stateStore.state.value
                    if (!latestAppState.proxyRunning || latestAppState.runMode != appState.runMode) {
                        return@update current
                    }
                    current.copy(
                        resource = current.resource.copy(
                            memoryBytes = memoryBytes ?: current.resource.memoryBytes,
                            memoryLimitBytes = memoryLimitBytes ?: current.resource.memoryLimitBytes,
                        ),
                    )
                }
                if (mutableState.value.resource.memoryBytes == null) {
                    delay(minOf(intervalMillis, FastInitialRetryMillis).milliseconds)
                    continue
                }
            }
            delay(intervalMillis.milliseconds)
        }
    }

    private suspend fun collectTrafficStats(intervalMillis: Long) {
        try {
            while (currentCoroutineContext().isActive) {
                val runtime = singBoxRuntime.state.value
                val appState = stateStore.state.value
                val connected = appState.proxyRunning && runtime.running && runtime.traffic.connected
                val now = System.currentTimeMillis()
                val today = localTrafficDay(now)
                if (!connected) {
                    updateTrafficSummary(
                        ledger = trafficLedgerStore.snapshot(),
                        today = today,
                        runtimeTraffic = null,
                    )
                } else {
                    val runtimeTraffic = runtime.traffic
                    val observedAt = runtimeTraffic.latest.timestampMillis
                    val sourceId = "root:${appState.runMode}"
                    val serviceStartedAtMillis = runtime.serviceStartedAtMillis
                    val ledger = if (serviceStartedAtMillis > 0L) {
                        trafficLedgerStore.update(
                            TrafficLedgerSample(
                                sessionId = "$sourceId:$serviceStartedAtMillis",
                                serviceStartedAtMillis = serviceStartedAtMillis,
                                uploadTotalBytes = runtimeTraffic.totalUp,
                                downloadTotalBytes = runtimeTraffic.totalDown,
                                observedAtMillis = observedAt,
                                localDay = localTrafficDay(observedAt),
                                sourceId = sourceId,
                            ),
                        ).ledger
                    } else {
                        trafficLedgerStore.snapshot()
                    }
                    updateTrafficSummary(
                        ledger = ledger,
                        today = today,
                        runtimeTraffic = TrafficRuntimeSummary(
                            uploadBytesPerSecond = runtimeTraffic.latest.up,
                            downloadBytesPerSecond = runtimeTraffic.latest.down,
                            sessionUploadBytes = runtimeTraffic.totalUp,
                            sessionDownloadBytes = runtimeTraffic.totalDown,
                        ),
                    )
                }
                delay(intervalMillis.milliseconds)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                trafficLedgerStore.flush()
            }
        }
    }

    private suspend fun collectConnections(
        intervalMillis: Long,
        includeDetails: Boolean,
    ) {
        while (currentCoroutineContext().isActive) {
            connectionDetailsCollected = includeDetails
            refreshConnections(includeDetails)
            val appState = stateStore.state.value
            val needsFastRetry = appState.proxyRunning && mutableState.value.connections.activeCount == null
            val nextDelay = if (needsFastRetry) minOf(intervalMillis, FastInitialRetryMillis) else intervalMillis
            delay(nextDelay.milliseconds)
        }
    }

    private suspend fun refreshConnections(includeDetails: Boolean = true) = connectionRefreshMutex.withLock {
        val appState = stateStore.state.value
        if (!appState.proxyRunning) {
            mutableState.update { current ->
                current.copy(
                    connections = MonitoringConnectionsSummary(status = ConnectionMonitorStatus.ServiceStopped),
                )
            }
            return@withLock
        }
        mutableState.update { current ->
            when {
                !includeDetails && current.connections.snapshot.updatedAtMillis > 0L -> {
                    current.copy(connections = current.connections.copy(snapshot = SingBoxConnectionsState()))
                }

                includeDetails && current.connections.snapshot.updatedAtMillis == 0L -> {
                current.copy(connections = current.connections.copy(status = ConnectionMonitorStatus.Loading, error = ""))
                }

                else -> current
            }
        }
        if (!includeDetails) {
            singBoxRuntime.getConnections(appState)
                .onSuccess { snapshot ->
                    val counts = snapshot.connections.connectionCounts()
                    val proxyFlows = computeProxyCountryFlows(snapshot.connections)
                    mutableState.update { current ->
                        current.copy(
                            connections = MonitoringConnectionsSummary(
                                activeCount = counts.activeCount,
                                directCount = counts.directCount,
                                proxyCount = counts.proxyCount,
                                proxyFlows = proxyFlows,
                                status = ConnectionMonitorStatus.Available,
                            ),
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    mutableState.update { current ->
                        current.copy(
                            connections = current.connections.copy(
                                snapshot = SingBoxConnectionsState(),
                                status = ConnectionMonitorStatus.Error,
                                error = error.message.orEmpty(),
                                stale = false,
                            ),
                        )
                    }
                }
            return@withLock
        }
        singBoxRuntime.getConnections(appState)
            .onSuccess { snapshot ->
                val counts = snapshot.connections.connectionCounts()
                val proxyFlows = computeProxyCountryFlows(snapshot.connections)
                mutableState.update { current ->
                    val detailSnapshot = deriveConnectionRates(
                        previous = current.connections.snapshot.takeIf { it.updatedAtMillis > 0L },
                        current = snapshot,
                    )
                    current.copy(
                        connections = MonitoringConnectionsSummary(
                            activeCount = counts.activeCount,
                            directCount = counts.directCount,
                            proxyCount = counts.proxyCount,
                            proxyFlows = proxyFlows,
                            uploadBytesPerSecond = detailSnapshot.connections
                                .sumKnownRates(SingBoxConnection::uploadBytesPerSecond),
                            downloadBytesPerSecond = detailSnapshot.connections
                                .sumKnownRates(SingBoxConnection::downloadBytesPerSecond),
                            sessionUploadBytes = detailSnapshot.uploadTotalBytes,
                            sessionDownloadBytes = detailSnapshot.downloadTotalBytes,
                            snapshot = detailSnapshot,
                            status = ConnectionMonitorStatus.Available,
                        ),
                    )
                }
            }
            .onFailure { error ->
                if (error is CancellationException) throw error
                mutableState.update { current ->
                    current.copy(
                        connections = current.connections.copy(
                            snapshot = current.connections.snapshot,
                            status = ConnectionMonitorStatus.Error,
                            error = error.message.orEmpty(),
                            stale = current.connections.snapshot.updatedAtMillis > 0L,
                        ),
                    )
                }
            }
    }

    private fun updateTrafficSummary(
        ledger: features.monitoring.traffic.TrafficLedger,
        today: String,
        runtimeTraffic: TrafficRuntimeSummary?,
    ) {
        mutableState.update { current ->
            current.copy(
                traffic = current.traffic.copy(
                    uploadBytesPerSecond = runtimeTraffic?.uploadBytesPerSecond,
                    downloadBytesPerSecond = runtimeTraffic?.downloadBytesPerSecond,
                    sessionUploadBytes = runtimeTraffic?.sessionUploadBytes,
                    sessionDownloadBytes = runtimeTraffic?.sessionDownloadBytes,
                    today = ledger.totalForDay(today),
                    sevenDays = ledger.totalForLastDays(7, today),
                    thirtyDays = ledger.totalForLastDays(30, today),
                    dailyTotals = ledger.days,
                ),
            )
        }
    }

    private fun updateNetworkPageVisibility(visible: Boolean) {
        if (visible && !networkPageWasVisible) {
            networkPageWasVisible = true
            if (PublicNetworkProbeMemoryCache.shouldProbe(networkPageSessionId)) {
                refreshLocalNetworkSnapshot()
                startPublicNetworkProbe()
            }
        } else if (!visible && networkPageWasVisible) {
            networkPageWasVisible = false
            // Leaving the network page must not cancel a probe the home dashboard is waiting on.
            if (!publicProbeNetworkPageScoped) return
            publicProbeGeneration += 1L
            publicProbeJob?.cancel()
            publicProbeJob = null
            mutableState.update { current ->
                current.copy(
                    network = current.network.copy(
                        publicProbe = current.network.publicProbe.copy(refreshingFamilies = emptyList()),
                    ),
                )
            }
        }
    }

    private fun refreshLocalNetworkSnapshot() {
        val snapshot = networkMonitor.snapshot()
        mutableState.update { current ->
            current.copy(network = current.network.copy(local = snapshot))
        }
    }

    private fun startPublicNetworkProbe(
        family: AddressFamily? = null,
        networkPageScoped: Boolean = true,
        invalidateExitLocation: Boolean = false,
    ) {
        publicProbeNetworkPageScoped = networkPageScoped
        publicProbeGeneration += 1L
        val generation = publicProbeGeneration
        publicProbeJob?.cancel()
        mutableState.update { current ->
            current.copy(
                network = current.network.copy(
                    publicProbe = current.network.publicProbe.copy(
                        refreshingFamilies = family?.let(::listOf) ?: AddressFamily.entries,
                    ),
                    lastExitLocation = current.network.lastExitLocation.takeUnless { invalidateExitLocation },
                ),
            )
        }
        publicProbeJob = appScope.launch {
            try {
                if (generation != publicProbeGeneration) return@launch
                val batch = if (family == null) publicNetworkProbeClient.probe() else null
                val single = family?.let { selected -> publicNetworkProbeClient.probe(selected) }
                if (generation != publicProbeGeneration) return@launch
                mutableState.update { current ->
                    val probe = if (family == null) {
                        applyPublicProbeAttempts(checkNotNull(batch))
                    } else {
                        applyPublicProbeAttempt(
                            previous = current.network.publicProbe,
                            family = family,
                            batch = checkNotNull(single),
                        )
                    }
                    val exitLocation = probe.exitLocationCandidate()
                    PublicNetworkProbeMemoryCache.write(probe)
                    if (exitLocation != null) persistExitLocation(exitLocation)
                    current.copy(
                        network = current.network.copy(
                            publicProbe = probe,
                            lastExitLocation = exitLocation ?: current.network.lastExitLocation,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } finally {
                if (generation == publicProbeGeneration) {
                    lastPublicProbeCompletedAtMillis = System.currentTimeMillis()
                    mutableState.update { current ->
                        current.copy(
                            network = current.network.copy(
                                publicProbe = current.network.publicProbe.copy(refreshingFamilies = emptyList()),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun resolvePublicProbeProxy(): PublicProbeProxy? {
        val appState = stateStore.state.value
        // The control runtime can remain connected while the proxy service is stopped, and
        // when a system VPN owns the device exit (bypass or non-overridden VPN), probing
        // directly via the default system network reflects the actual VPN exit IP.
        if (!appState.proxyRunning || directSystemNetworkProbe) return null
        val runtimeOptions = LocalProxyRuntime.current()
        val options = runtimeOptions ?: appState.toLocalProxyOptions()
        val host = options.listenAddress.takeIf { it != "0.0.0.0" } ?: LocalProxyLoopbackAddress
        val authHeader = if (options.username.isNotBlank()) {
            "Basic " + "${options.username}:${options.password}".encodeBase64()
        } else {
            null
        }
        return PublicProbeProxy(
            proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(host, options.port)),
            host = host,
            port = options.port,
            username = options.username,
            password = options.password,
            proxyAuthorization = authHeader,
        )
    }

    private suspend fun computeProxyCountryFlows(
        connections: List<SingBoxConnection>,
    ): List<HomeProxyCountryFlow> {
        if (connections.isEmpty()) {
            previousFlowConnBytes = emptyMap()
            previousFlowDirection.clear()
            return emptyList()
        }
        val geoTable = HomeGeoIpCountryIndex.peekCached()
            ?: runCatching { HomeGeoIpCountryIndex.load(appContext) }.getOrNull()

        class FlowAccumulator(
            val countryCode: String,
            var city: String?,
            var lat: Float?,
            var lon: Float?,
            var count: Int = 0,
            var deltaUp: Long = 0L,
            var deltaDown: Long = 0L,
            var totalUp: Long = 0L,
            var totalDown: Long = 0L,
        )

        val buckets = HashMap<String, FlowAccumulator>(12)
        val nextConnBytes = HashMap<String, Pair<Long, Long>>(connections.size)
        val pendingCityPrefixes = LinkedHashMap<String, String>(MaxFlowCityLookups)

        for (connection in connections) {
            val rawIp = connection.destinationIp
            val prefix24 = if (rawIp.isNotEmpty()) publicIpv4Prefix24OrNull(rawIp) else null
            val geoKey = prefix24 ?: flowGeoHostKeyOrNull(rawIp, connection.destinationAddress)
            val cachedCity = geoKey?.let { HomeFlowCityGeoCache.peek(it) }
            // Queue the lookup before the offline fallback so destinations it cannot place still get resolved.
            if (geoKey != null && cachedCity == null && pendingCityPrefixes.size < MaxFlowCityLookups) {
                if (HomeFlowCityGeoCache.shouldQuery(geoKey)) {
                    pendingCityPrefixes.putIfAbsent(geoKey, if (prefix24 != null) rawIp else geoKey)
                }
            }
            if (geoTable == null || connection.resolvedConnectionRoute() != ConnectionRouteKind.Proxy) continue
            val iso = cachedCity?.countryCode
                ?: geoTable.lookupConnectionDestination(rawIp, connection.destinationAddress)
                ?: continue
            val cityName = cachedCity?.city
            val lat = cachedCity?.latitude
            val lon = cachedCity?.longitude
            val bucketKey = when {
                !cityName.isNullOrBlank() -> "$iso:$cityName"
                lat != null && lon != null -> "$iso:${(lat * 2f).toInt()},${(lon * 2f).toInt()}"
                else -> iso
            }
            val prev = previousFlowConnBytes[connection.id]
            val dUp = if (prev != null) (connection.uploadBytes - prev.first).coerceAtLeast(0L) else 0L
            val dDown = if (prev != null) (connection.downloadBytes - prev.second).coerceAtLeast(0L) else 0L
            nextConnBytes[connection.id] = connection.uploadBytes to connection.downloadBytes

            val acc = buckets.getOrPut(bucketKey) {
                FlowAccumulator(countryCode = iso, city = cityName, lat = lat, lon = lon)
            }
            acc.count += 1
            acc.deltaUp += dUp
            acc.deltaDown += dDown
            acc.totalUp += connection.uploadBytes
            acc.totalDown += connection.downloadBytes
            if (acc.city == null && cityName != null) acc.city = cityName
            if (acc.lat == null && lat != null && lon != null) {
                acc.lat = lat
                acc.lon = lon
            }
        }
        previousFlowConnBytes = nextConnBytes

        if (pendingCityPrefixes.isNotEmpty() && !directSystemNetworkProbe) {
            scheduleFlowCityLookup(pendingCityPrefixes)
        }
        if (buckets.isEmpty()) return emptyList()

        val ranked = buckets.entries.sortedWith(
            compareByDescending<Map.Entry<String, FlowAccumulator>> { it.value.count }
                .thenByDescending { it.value.deltaUp + it.value.deltaDown }
                .thenBy { it.key },
        )
        // Keep every proxied connection counted: buckets past the limit fold into one country-level
        // bucket per country instead of being dropped, so city counts are never inflated.
        val sorted = LinkedHashMap<String, FlowAccumulator>(MaxHomeProxyFlowBuckets * 2)
        for ((key, acc) in ranked) {
            if (sorted.size < MaxHomeProxyCountryFlows) {
                sorted[key] = acc
                continue
            }
            val countryKey = "${acc.countryCode}:*"
            val target = sorted[acc.countryCode] ?: sorted[countryKey]
                ?: if (sorted.size < MaxHomeProxyFlowBuckets) {
                    FlowAccumulator(countryCode = acc.countryCode, city = null, lat = null, lon = null)
                        .also { sorted[countryKey] = it }
                } else {
                    continue
                }
            target.count += acc.count
            target.deltaUp += acc.deltaUp
            target.deltaDown += acc.deltaDown
            target.totalUp += acc.totalUp
            target.totalDown += acc.totalDown
        }
        val maxCount = sorted.values.maxOf { it.count }.coerceAtLeast(1).toFloat()
        val flows = sorted.map { (key, acc) ->
            val previousDirection = previousFlowDirection[key]
            val outboundDominant = when {
                acc.deltaUp == 0L && acc.deltaDown == 0L -> previousDirection ?: (acc.totalUp >= acc.totalDown)
                previousDirection == null -> acc.deltaUp >= acc.deltaDown
                acc.deltaUp > acc.deltaDown * 1.5 -> true
                acc.deltaDown > acc.deltaUp * 1.5 -> false
                else -> previousDirection
            }
            previousFlowDirection[key] = outboundDominant
            HomeProxyCountryFlow(
                countryCode = acc.countryCode,
                connectionCount = acc.count,
                weight = (acc.count / maxCount).coerceIn(0.35f, 1f),
                city = acc.city,
                latitude = acc.lat,
                longitude = acc.lon,
                outboundDominant = outboundDominant,
            )
        }
        previousFlowDirection.keys.retainAll(sorted.keys)
        return flows
    }

    private fun scheduleFlowCityLookup(pendingPrefixes: Map<String, String>) {
        val now = SystemClock.elapsedRealtime()
        if (flowCityLookupJob?.isActive == true) return
        if (now - lastFlowCityLookupElapsedMillis < FlowCityLookupCooldownMillis) return
        lastFlowCityLookupElapsedMillis = now
        val snapshot = HashMap(pendingPrefixes)
        flowCityLookupJob = appScope.launch {
            val proxy = resolvePublicProbeProxy() ?: return@launch
            val updated = HomeFlowCityGeoCache.fetchBatch(snapshot, proxy, appContext)
            if (updated && stateStore.state.value.proxyRunning) {
                refreshConnections(includeDetails = connectionDetailsCollected)
            }
        }
    }
}

private data class TrafficRuntimeSummary(
    val uploadBytesPerSecond: Long,
    val downloadBytesPerSecond: Long,
    val sessionUploadBytes: Long,
    val sessionDownloadBytes: Long,
)

private fun List<SingBoxConnection>.sumKnownRates(selector: (SingBoxConnection) -> Long?): Long? {
    val rates = mapNotNull(selector)
    if (rates.isEmpty()) return null
    return rates.fold(0L) { total, rate ->
        if (Long.MAX_VALUE - total < rate.coerceAtLeast(0L)) Long.MAX_VALUE else total + rate.coerceAtLeast(0L)
    }
}

private const val HomePublicProbeMinIntervalMillis = 5L * 60L * 1_000L
private const val MemoryMonitoringIntervalMillis = 3_000L
private const val InitialCpuSampleGapMillis = 250L
private const val FastInitialRetryMillis = 300L
private const val HomeExitLocationPrefsName = "home_exit_location_cache"
private const val PrefExitCountryCode = "country_code"
private const val PrefExitCity = "city"
private const val PrefExitLatitude = "latitude_bits"
private const val PrefExitLongitude = "longitude_bits"
private const val MaxHomeProxyCountryFlows = 8
private const val MaxHomeProxyFlowBuckets = 12
private const val MaxFlowCityLookups = 24
private const val FlowCityLookupCooldownMillis = 4_000L
private const val LogTag = "MonitoringRepository"
