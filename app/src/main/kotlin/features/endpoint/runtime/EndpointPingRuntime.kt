// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.runtime

import app.SingBoxEndpointState
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class EndpointPingIdentity(
    val endpointId: Int,
    val json: String,
)

internal enum class EndpointPingStatus {
    Testing,
    Measured,
    Failed,
}

internal data class EndpointPingEntry(
    val identity: EndpointPingIdentity,
    val status: EndpointPingStatus,
    val latencyMillis: Long? = null,
    val batchId: Long,
)

internal data class EndpointPingRuntimeState(
    val entries: Map<Int, EndpointPingEntry> = emptyMap(),
    val runningIds: Set<Int> = emptySet(),
)

internal class EndpointPingRuntimeRepository(
    private val scope: CoroutineScope,
    private val pinger: EndpointPinger,
    private val concurrency: Int = 8,
    private val snapshotIntervalMillis: Long = 1_000L,
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(EndpointPingRuntimeState())
    private var nextBatchId = 0L
    private val activeBatchIds = mutableSetOf<Long>()
    private val pendingCompletions = mutableListOf<Completion>()
    private var nextPublisherToken = 0L
    private var publisherToken: Long? = null
    private var publisherJob: Job? = null
    private val semaphore: Semaphore

    val state: StateFlow<EndpointPingRuntimeState> = mutableState.asStateFlow()

    init {
        require(concurrency > 0) { "concurrency must be positive" }
        require(snapshotIntervalMillis >= 0L) { "snapshotIntervalMillis must not be negative" }
        semaphore = Semaphore(concurrency)
    }

    fun start(targets: List<SingBoxEndpointState>): Job? {
        val distinctTargets = targets.distinctBy(SingBoxEndpointState::id)
        if (distinctTargets.isEmpty()) return null

        val plan = synchronized(lock) {
            val current = mutableState.value
            if (distinctTargets.any { endpoint -> endpoint.id in current.runningIds }) {
                return null
            }
            val identities = distinctTargets.associate { endpoint ->
                endpoint.id to EndpointPingIdentity(endpoint.id, endpoint.json)
            }
            val batchId = ++nextBatchId
            val targetIds = identities.keys
            mutableState.value = current.copy(
                entries = current.entries + identities.mapValues { (_, identity) ->
                    EndpointPingEntry(
                        identity = identity,
                        status = EndpointPingStatus.Testing,
                        batchId = batchId,
                    )
                },
                runningIds = current.runningIds + targetIds,
            )
            activeBatchIds += batchId
            RunPlan(
                batchId = batchId,
                targets = distinctTargets,
                identities = identities,
            )
        }

        return scope.launch {
            var cancelled = false

            try {
                supervisorScope {
                    plan.targets.map { endpoint ->
                        launch {
                            val latencyMillis = semaphore.withPermit {
                                pingOrFailure { pinger.ping(endpoint) }
                            }
                            recordCompletion(
                                Completion(
                                    identity = plan.identities.getValue(endpoint.id),
                                    batchId = plan.batchId,
                                    latencyMillis = latencyMillis,
                                ),
                            )
                        }
                    }.joinAll()
                }
            } catch (error: CancellationException) {
                cancelled = true
                throw error
            } finally {
                synchronized(lock) {
                    activeBatchIds -= plan.batchId
                    if (cancelled) {
                        publishPendingForBatchLocked(plan.batchId)
                        clearTestingEntriesLocked(plan)
                    }
                    if (activeBatchIds.isEmpty()) {
                        flushPendingLocked()
                    }
                }
            }
        }
    }

    fun reconcile(current: List<SingBoxEndpointState>) {
        val currentJsonById = current.associate { endpoint -> endpoint.id to endpoint.json }
        synchronized(lock) {
            val previous = mutableState.value
            val retainedEntries = previous.entries.filter { (endpointId, entry) ->
                currentJsonById[endpointId] == entry.identity.json
            }
            val retainedIds = retainedEntries.keys
            mutableState.value = previous.copy(
                entries = retainedEntries,
                runningIds = previous.runningIds.intersect(retainedIds),
            )
        }
    }

    private fun recordCompletion(completion: Completion) {
        var newPublisherToken: Long? = null
        synchronized(lock) {
            pendingCompletions += completion
            if (snapshotIntervalMillis == 0L) {
                publishPendingLocked()
            } else if (publisherToken == null) {
                newPublisherToken = ++nextPublisherToken
                publisherToken = newPublisherToken
            }
        }
        newPublisherToken?.let(::launchPublisher)
    }

    private fun launchPublisher(token: Long) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(snapshotIntervalMillis.milliseconds)
            synchronized(lock) {
                if (publisherToken == token) {
                    publisherToken = null
                    publisherJob = null
                    publishPendingLocked()
                }
            }
        }
        synchronized(lock) {
            if (publisherToken == token && publisherJob == null) {
                publisherJob = job
                job.start()
            } else {
                job.cancel()
            }
        }
    }

    private fun flushPendingLocked() {
        publisherToken = null
        publisherJob?.cancel()
        publisherJob = null
        publishPendingLocked()
    }

    private fun publishPendingLocked() {
        if (pendingCompletions.isEmpty()) return
        val completions = pendingCompletions.toList()
        pendingCompletions.clear()
        publishCompletionsLocked(completions)
    }

    private fun publishPendingForBatchLocked(batchId: Long) {
        val completions = pendingCompletions.filter { completion ->
            completion.batchId == batchId
        }
        if (completions.isEmpty()) return
        pendingCompletions.removeAll(completions.toSet())
        publishCompletionsLocked(completions)
    }

    private fun publishCompletionsLocked(completions: List<Completion>) {
        val current = mutableState.value
        var entries = current.entries
        var runningIds = current.runningIds
        completions.forEach { completion ->
            val endpointId = completion.identity.endpointId
            val entry = entries[endpointId]
            if (entry?.batchId == completion.batchId && entry.identity == completion.identity) {
                entries = entries + (
                    endpointId to entry.copy(
                        status = if (completion.latencyMillis >= 0L) {
                            EndpointPingStatus.Measured
                        } else {
                            EndpointPingStatus.Failed
                        },
                        latencyMillis = completion.latencyMillis,
                    )
                )
                runningIds -= endpointId
            }
        }
        mutableState.value = current.copy(entries = entries, runningIds = runningIds)
    }

    private fun clearTestingEntriesLocked(plan: RunPlan) {
        val current = mutableState.value
        val testingIds = plan.identities
            .filter { (endpointId, identity) ->
                current.entries[endpointId]?.let { entry ->
                    entry.batchId == plan.batchId &&
                        entry.identity == identity &&
                        entry.status == EndpointPingStatus.Testing
                } == true
            }
            .keys
        if (testingIds.isNotEmpty()) {
            mutableState.value = current.copy(
                entries = current.entries - testingIds,
                runningIds = current.runningIds - testingIds,
            )
        }
    }

    private data class Completion(
        val identity: EndpointPingIdentity,
        val batchId: Long,
        val latencyMillis: Long,
    )

    private data class RunPlan(
        val batchId: Long,
        val targets: List<SingBoxEndpointState>,
        val identities: Map<Int, EndpointPingIdentity>,
    )
}
