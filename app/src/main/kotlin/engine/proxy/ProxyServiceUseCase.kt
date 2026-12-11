// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import app.AppState
import engine.root.runtime.RootFailureKind
import engine.root.runtime.RootOperationLogRecord
import engine.root.runtime.RootOperationResult
import engine.root.runtime.RootRequestedAction
import engine.root.runtime.toSanitizedLogRecord
import features.logs.AndroidAppLogger
import kotlin.coroutines.cancellation.CancellationException

internal class ProxyServiceUseCase(
    private val proxyEngine: AndroidProxyEngine,
    private val requestVpnPermission: VpnPermissionRequester = DenyVpnPermission,
) {
    suspend fun toggle(state: AppState): ProxyServiceResult {
        val live = try {
            proxyEngine.status(state.runMode, state)
        } catch (error: Throwable) {
            return error.toProxyServiceFailure(RootRequestedAction.Toggle)
        }
        return if (live.running) stop(state.runMode) else start(state)
    }

    suspend fun restart(state: AppState): ProxyServiceResult = restart(state, onlyIfRunning = false)

    private suspend fun restart(state: AppState, onlyIfRunning: Boolean): ProxyServiceResult {
        return runCatching {
            val request = ProxyEngineStartRequest(state)
            if (onlyIfRunning) {
                proxyEngine.restartIfRunning(request, requestVpnPermission)
            } else {
                proxyEngine.restart(request, requestVpnPermission)
            }
        }.fold(
            onSuccess = { status -> ProxyServiceResult.Success(proxyRunning = status.running, appState = status.appState) },
            onFailure = { error -> error.toProxyServiceFailure(RootRequestedAction.Restart) },
        )
    }

    /**
     * Applies changed configuration to the running core. ROOT modes have no hot API and take a
     * supervised restart, which is skipped when the core stopped in the meantime.
     */
    suspend fun applyConfiguration(
        state: AppState,
        reloadVpn: suspend (AppState) -> Unit = {},
    ): ProxyServiceResult = restart(state, onlyIfRunning = true)

    /** The live running state for [state]'s run mode, or `null` when it cannot be read. */
    suspend fun isRunning(state: AppState): Boolean? = try {
        proxyEngine.status(state.runMode, state).running
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        AndroidAppLogger.warn(LogTag, "Failed to read proxy status", error)
        null
    }

    /** An explicit start never turns an already running proxy off. */
    suspend fun start(state: AppState): ProxyServiceResult {
        return runCatching {
            proxyEngine.start(ProxyEngineStartRequest(state), requestVpnPermission)
        }.fold(
            onSuccess = { status -> ProxyServiceResult.Success(proxyRunning = status.running, appState = status.appState) },
            onFailure = { error -> error.toProxyServiceFailure(RootRequestedAction.OrdinaryStart) },
        )
    }

    suspend fun stop(runMode: Int): ProxyServiceResult {
        return runCatching { proxyEngine.stop(runMode) }.fold(
            onSuccess = { status -> ProxyServiceResult.Success(proxyRunning = status.running, appState = status.appState) },
            onFailure = { error -> error.toProxyServiceFailure(RootRequestedAction.StopOwn) },
        )
    }

    suspend fun shutdown(runMode: Int): ProxyServiceResult {
        return runCatching { proxyEngine.shutdownCurrentRunMode(runMode) }.fold(
            onSuccess = { status -> ProxyServiceResult.Success(status.running, status.appState) },
            onFailure = { error -> error.toProxyServiceFailure(RootRequestedAction.StopOwn) },
        )
    }

    private fun Throwable.toProxyServiceFailure(action: RootRequestedAction): ProxyServiceResult.Failed {
        if (this is CancellationException) throw this
        val rootResult = RootOperationResult.Failure(RootFailureKind.StartFailure)
        logRootResult(rootResult.toSanitizedLogRecord(action))
        return ProxyServiceResult.Failed(this)
    }

    private fun logRootResult(record: RootOperationLogRecord) {
        AndroidAppLogger.error(LogTag, record.asLogMessage())
    }
}

internal sealed interface ProxyServiceResult {
    data class Success(
        val proxyRunning: Boolean,
        val appState: AppState? = null,
    ) : ProxyServiceResult

    data class Failed(val error: Throwable) : ProxyServiceResult
}

private const val LogTag = "ProxyServiceUseCase"
