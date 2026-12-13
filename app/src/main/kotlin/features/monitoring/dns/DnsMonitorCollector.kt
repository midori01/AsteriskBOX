// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.dns

import app.AppState
import engine.network.DnsEventUpdate
import features.logs.AndroidAppLogger
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.MonitoringDnsSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

internal data class DnsMonitorTarget(
    val runMode: Int,
    val runtimeEpoch: Long?,
    val connected: Boolean,
)

internal class DnsMonitorCollector(private val appState: () -> AppState) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val mutableState = MutableStateFlow(MonitoringDnsSummary())
    val state = mutableState.asStateFlow()
    private var session: Pair<Int, Long?>? = null
    private var nextId = 0L

    suspend fun observe(
        target: Flow<DnsMonitorTarget?>,
        events: () -> Flow<DnsEventUpdate>,
    ) = withContext(dispatcher) {
        target.collectLatest targetChanged@{ current ->
            val nextSession = current?.let { target ->
                val epoch = target.runtimeEpoch ?: session?.takeIf { it.first == target.runMode }?.second
                target.runMode to epoch
            }
            if (session != nextSession) {
                session = nextSession
                mutableState.value = MonitoringDnsSummary(
                    status = if (current == null) {
                        ConnectionMonitorStatus.ServiceStopped
                    } else {
                        ConnectionMonitorStatus.Loading
                    },
                )
            }
            if (current == null) return@targetChanged
            if (!current.connected) {
                mutableState.update {
                    it.copy(status = if (it.records.isEmpty()) ConnectionMonitorStatus.Loading else ConnectionMonitorStatus.Error)
                }
                return@targetChanged
            }

            while (true) {
                val sources = DnsAnswerSources(appState())
                val records = LinkedHashMap<Long, DnsRecord>(MaxRecords)
                var unpublished = false
                try {
                    coroutineScope {
                        var pendingPublish: Job? = null
                        events().collect { update ->
                            when (update) {
                                DnsEventUpdate.Reset -> {
                                    pendingPublish?.cancel()
                                    pendingPublish = null
                                    records.clear()
                                    unpublished = false
                                    mutableState.value = MonitoringDnsSummary(status = ConnectionMonitorStatus.Available)
                                }

                                is DnsEventUpdate.Received -> {
                                    val event = update.event
                                    val id = records[event.seq]?.id ?: nextId++
                                    records[event.seq] = DnsRecord(id, event, sources.resolve(event))
                                    if (records.size > MaxRecords) records.remove(records.keys.first())
                                    unpublished = true
                                    if (pendingPublish == null) {
                                        pendingPublish = launch {
                                            delay(PublishIntervalMillis.milliseconds)
                                            mutableState.value = MonitoringDnsSummary(
                                                status = ConnectionMonitorStatus.Available,
                                                records = records.values.toList(),
                                            )
                                            unpublished = false
                                            pendingPublish = null
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (mutableState.value.status != ConnectionMonitorStatus.Error) {
                        AndroidAppLogger.warn(LogTag, "DNS event stream failed (${error.javaClass.simpleName})")
                    }
                } finally {
                    if (unpublished) mutableState.update { it.copy(records = records.values.toList()) }
                }
                mutableState.update {
                    it.copy(status = ConnectionMonitorStatus.Error)
                }
                delay(ReconnectDelayMillis.milliseconds)
            }
        }
    }

    private companion object {
        const val LogTag = "DnsMonitorCollector"
        const val MaxRecords = 2_000
        const val PublishIntervalMillis = 250L
        const val ReconnectDelayMillis = 1_000L
    }
}
