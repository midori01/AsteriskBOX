// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import android.content.Context
import app.AppState
import app.R
import kotlin.coroutines.cancellation.CancellationException
import engine.root.RootModeEngine
import engine.stats.SingBoxTrafficStatsNotificationService
import engine.stats.toSingBoxTrafficStatsRuntime
import engine.singbox.withResolvedSingBoxControlPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway

/**
 * Process-wide proxy engine shared by the UI, quick settings tile and broadcast control so
 * that every lifecycle operation is serialized by one mutex.
 */
internal class AndroidProxyEngine(
    context: Context,
    private val rootAccess: AndroidRootShellGateway,
) : ProxyLifecycleLock {
    private val appContext = context.applicationContext
    private val rootEngines = RootModeEngine.createAll(appContext, rootAccess)
    private val rootEnginesByRunMode = rootEngines.associateBy(RootModeEngine::runMode)
    private val operationMutex = Mutex()
    private val mutableRootStatusWatchGeneration = MutableStateFlow(0L)
    private var activeEngine: RootModeEngine? = null
    internal val rootStatusWatchGeneration: StateFlow<Long> =
        mutableRootStatusWatchGeneration.asStateFlow()

    suspend fun start(request: ProxyEngineStartRequest): ProxyEngineStatus = operationMutex.withLock {
        startUnlocked(request)
    }

    suspend fun stop(preferredRunMode: Int? = null): ProxyEngineStatus = operationMutex.withLock {
        stopUnlocked(preferredRunMode)
    }

    suspend fun shutdownCurrentRunMode(runMode: Int): ProxyEngineStatus = operationMutex.withLock {
        shutdownRunModeUnlocked(runMode)
    }

    override suspend fun <T> withLifecycleLock(action: suspend () -> T): T =
        operationMutex.withLock { action() }

    suspend fun changeBoxd(
        publish: suspend () -> AppState,
        onRestart: (ProxyEngineStatus) -> Unit,
    ) = operationMutex.withLock {
        val state = publish()
        val live = statusUnlocked(state.runMode, state)
        val runMode = live.runMode ?: state.runMode
        val engine = runMode.engine()
        if (!live.running && !state.serviceControl.enabled && !engine.ownsRuntime()) return@withLock
        try {
            shutdownRunModeUnlocked(runMode)
            val request = ProxyEngineStartRequest(state.copy(runMode = runMode))
            val status = if (live.running) {
                startUnlocked(request)
            } else {
                val running = engine.reconfigureServiceControl(request)
                activeEngine = engine.takeIf { running }
                ProxyEngineStatus(running = running, runMode = runMode)
            }
            onRestart(status)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            onRestart(ProxyEngineStatus(running = false, runMode = runMode))
            val message = appContext.getString(R.string.boxd_restart_failed)
            throw IllegalStateException("$message ${error.message.orEmpty()}", error)
        } finally {
            mutableRootStatusWatchGeneration.update { it + 1L }
        }
    }

    suspend fun restart(request: ProxyEngineStartRequest): ProxyEngineStatus {
        val status = operationMutex.withLock {
            startUnlocked(request, explicitRestart = true)
        }
        mutableRootStatusWatchGeneration.update { generation -> generation + 1L }
        return status
    }

    /**
     * An explicit [restart] that only runs when the core is still running once the lifecycle
     * lock is held, so a stop from the tile or a broadcast that lands first is not undone by
     * applying a configuration change.
     */
    suspend fun restartIfRunning(request: ProxyEngineStartRequest): ProxyEngineStatus {
        val status = operationMutex.withLock {
            val live = statusUnlocked(request.appState.runMode, request.appState)
            if (!live.running) return@withLock live
            startUnlocked(request, explicitRestart = true)
        }
        mutableRootStatusWatchGeneration.update { generation -> generation + 1L }
        return status
    }

    suspend fun reconfigureServiceControl(nextState: app.AppState): app.AppState {
        val appliedState = operationMutex.withLock {
            val rootEngine = rootEnginesByRunMode[nextState.runMode] ?: return@withLock nextState
            val resolvedState = nextState.withResolvedDynamicLocalProxyPort()
            val wasRunning = withContext(Dispatchers.Default) {
                rootEngine.reconfigureServiceControl(ProxyEngineStartRequest(resolvedState))
            }
            activeEngine = rootEngine.takeIf { wasRunning }
            resolvedState.copy(proxyRunning = wasRunning)
        }
        mutableRootStatusWatchGeneration.update { generation -> generation + 1L }
        return appliedState
    }

    suspend fun status(
        preferredRunMode: Int? = null,
        appState: app.AppState? = null,
    ): ProxyEngineStatus = operationMutex.withLock {
        statusUnlocked(preferredRunMode, appState)
    }

    /** Reads ROOT status without adopting the engine or starting runtime monitors. */
    internal suspend fun readRootStatus(runMode: Int): ProxyEngineStatus = operationMutex.withLock {
        rootEnginesByRunMode.getValue(runMode).status()
    }

    internal fun observeRootStatus(runMode: Int): Flow<ProxyEngineStatus> {
        val engine = rootEnginesByRunMode[runMode] ?: return emptyFlow()
        return engine.observeStatus()
    }

    private suspend fun startUnlocked(
        request: ProxyEngineStartRequest,
        explicitRestart: Boolean = false,
    ): ProxyEngineStatus = withContext(Dispatchers.Default) {
        val requestedEngine = request.appState.runMode.engine()
        val hasOtherActiveEngine = activeEngine.let { active -> active != null && active !== requestedEngine }
        val rootResumeChecked = !explicitRestart && !hasOtherActiveEngine
        if (rootResumeChecked) {
            requestedEngine.resumeIfRunning(request)?.let { status ->
                activeEngine = requestedEngine
                val resumed = status.copy(appState = request.appState)
                SingBoxTrafficStatsNotificationService.reconcile(
                    appContext,
                    request.appState.toSingBoxTrafficStatsRuntime(status.runMode ?: request.appState.runMode),
                )
                return@withContext resumed
            }
        }
        SingBoxTrafficStatsNotificationService.reconcile(appContext, null)
        // A known active engine may still hold the controller port until it is replaced below.
        val ownRuntimeMayHoldPorts = activeEngine != null
        val resolvedRequest = request.copy(
            appState = request.appState
                .withResolvedDynamicLocalProxyPort()
                .withResolvedSingBoxControlPort(verifyAvailability = !ownRuntimeMayHoldPorts),
        )
        val nextEngine = resolvedRequest.appState.runMode.engine()
        val currentEngine = activeEngine ?: findEngineToStop(resolvedRequest.appState.runMode)
        if (!explicitRestart && currentEngine != null && currentEngine !== nextEngine) {
            currentEngine.shutdown()
        }
        activeEngine = nextEngine
        try {
            val status = when {
                explicitRestart -> nextEngine.restart(resolvedRequest)
                rootResumeChecked -> nextEngine.startAfterResumeCheck(resolvedRequest)
                else -> nextEngine.start(resolvedRequest)
            }
                .copy(
                    appState = resolvedRequest.appState,
                )
            val runtime = if (status.running) {
                resolvedRequest.appState.toSingBoxTrafficStatsRuntime(
                    runMode = status.runMode ?: resolvedRequest.appState.runMode,
                )
            } else {
                null
            }
            SingBoxTrafficStatsNotificationService.reconcile(appContext, runtime)
            status
        } catch (error: Throwable) {
            SingBoxTrafficStatsNotificationService.reconcile(appContext, null)
            throw error
        }
    }

    private suspend fun stopUnlocked(preferredRunMode: Int? = null): ProxyEngineStatus = withContext(Dispatchers.Default) {
        val engine = findEngineToStop(preferredRunMode)
        val stoppedMode = engine?.runMode
        engine?.stop()
        activeEngine = null
        SingBoxTrafficStatsNotificationService.reconcile(appContext, null)
        ProxyEngineStatus(running = false, runMode = stoppedMode)
    }

    private suspend fun shutdownRunModeUnlocked(runMode: Int): ProxyEngineStatus =
        withContext(Dispatchers.Default) {
            val engine = runMode.engine()
            activeEngine
                ?.takeIf { active -> active !== engine }
                ?.shutdown()
            val status = engine.shutdown()
            activeEngine = null
            SingBoxTrafficStatsNotificationService.reconcile(appContext, null)
            status
        }

    private suspend fun findEngineToStop(preferredRunMode: Int?): RootModeEngine? {
        val preferredEngine = preferredRunMode?.engine()
        return activeEngine
            ?: preferredEngine?.takeIf { it.status().running }
            ?: preferredEngine?.takeIf { it.ownsRuntime() }
            ?: rootEngines.firstOrNull { engine -> engine.status().running }
            ?: rootEngines.firstOrNull { engine -> engine.ownsRuntime() }
    }

    private suspend fun statusUnlocked(
        preferredRunMode: Int? = null,
        appState: app.AppState? = null,
    ): ProxyEngineStatus = withContext(Dispatchers.Default) {
        val engine = activeEngine ?: preferredRunMode?.engine() ?: rootEngines.first()
        val status = engine.status()
        activeEngine = if (status.running) {
            status.runMode?.let(rootEnginesByRunMode::get) ?: engine
        } else {
            null
        }
        status.withTrafficStatsReconciled(appState)
    }

    private fun Int.engine(): RootModeEngine {
        return rootEnginesByRunMode[this] ?: error("Unsupported run mode: $this")
    }

    /**
     * Status reads only stop the traffic stats service. They must not start it: entry points
     * such as the quick settings tile read the status right before a stop request, and the
     * visible UI restores the notification through TrafficStatsNotificationSynchronizer.
     */
    private fun ProxyEngineStatus.withTrafficStatsReconciled(appState: app.AppState?): ProxyEngineStatus {
        if (!running || appState?.enableTrafficStatsNotification == false) {
            SingBoxTrafficStatsNotificationService.reconcile(appContext, null)
        }
        return this
    }
}
