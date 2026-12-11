
// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root

import android.content.Context
import engine.root.boxd.BoxdPhase
import engine.root.boxd.BoxdSnapshot
import engine.proxy.LocalProxyRuntime
import engine.proxy.ProxyEngineStartRequest
import engine.proxy.ProxyEngineStatus
import engine.proxy.ProxyStartRequirementException
import engine.proxy.ReportedProxyStartException
import engine.root.config.prepareRootConfigBuildContext
import engine.root.config.RootModeStartConfig
import engine.root.mode.RootModeCatalog
import engine.root.mode.RootModeDefinition
import engine.root.publication.rootRuntimeLayout
import engine.root.runtime.RootEbpfFailureAnalyzer
import engine.root.runtime.RootFailureReport
import engine.proxy.ProxyErrorBus
import engine.root.runtime.RootSupervisorController
import engine.singbox.runtime.restoreRootSingBoxMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import system.RootShellGateway

internal class RootModeEngine(
    private val context: Context,
    private val rootAccess: RootShellGateway,
    private val definition: RootModeDefinition,
) {
    private val controller = RootSupervisorController(context, rootAccess)

    val runMode: Int
        get() = definition.runMode

    suspend fun start(request: ProxyEngineStartRequest): ProxyEngineStatus {
        return start(request, explicitRestart = false, resumeAlreadyChecked = false)
    }

    suspend fun startAfterResumeCheck(request: ProxyEngineStartRequest): ProxyEngineStatus {
        return start(request, explicitRestart = false, resumeAlreadyChecked = true)
    }

    suspend fun restart(request: ProxyEngineStartRequest): ProxyEngineStatus {
        return start(request, explicitRestart = true, resumeAlreadyChecked = false)
    }

    suspend fun resumeIfRunning(request: ProxyEngineStartRequest): ProxyEngineStatus? {
        if (!rootAccess.hasRootAccess()) throw ProxyStartRequirementException(context, definition.rootRequiredErrorResId)
        val current = controller.status() ?: return null
        if (current.phase != BoxdPhase.Running || current.mode != definition.daemonMode) return null
        val restored = buildLocalProxyOptions(request)
        val confirmed = controller.status()?.takeIf { it.phase == BoxdPhase.Running && it.mode == definition.daemonMode } ?: return null
        restoreRootSingBoxMode(request.appState)
        restored?.let(LocalProxyRuntime::update) ?: LocalProxyRuntime.clear()
        return confirmed.toProxyStatus()
    }

    private suspend fun start(
        request: ProxyEngineStartRequest,
        explicitRestart: Boolean,
        resumeAlreadyChecked: Boolean,
    ): ProxyEngineStatus {
        if (!resumeAlreadyChecked && !rootAccess.hasRootAccess()) {
            throw ProxyStartRequirementException(context, definition.rootRequiredErrorResId)
        }
        if (!explicitRestart && !resumeAlreadyChecked) resumeIfRunning(request)?.let { return it }

        LocalProxyRuntime.clear()
        val rootContext = context.prepareRootConfigBuildContext(request)
        val config = definition.buildConfig(rootContext)
        require(config.boxdConfig.mode == definition.daemonMode)
        return runCatching {
            val snapshot = if (explicitRestart) {
                controller.restart(config.root, config.boxdConfig)
            } else {
                controller.start(config.root, config.boxdConfig)
            }
            check(snapshot.phase == BoxdPhase.Running && snapshot.mode == definition.daemonMode)
            restoreStartedMode(request)
            config.localProxyOptions?.let(LocalProxyRuntime::update) ?: LocalProxyRuntime.clear()
            snapshot.toProxyStatus()
        }.onFailure {
            LocalProxyRuntime.clear()
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            val occurredAt = System.currentTimeMillis()
            val report = RootFailureReport.build(
                context = context,
                shell = rootAccess,
                layout = context.rootRuntimeLayout(),
                occurredAtEpochMillis = occurredAt,
            )
            ProxyErrorBus.publish(
                RootEbpfFailureAnalyzer.analyze(
                    runMode = runMode,
                    error = error,
                    occurredAtEpochMillis = occurredAt,
                ).copy(
                    deviceInfo = report.deviceInfo,
                    serviceLog = report.serviceLog,
                ),
            )
            throw ReportedProxyStartException(
                context.getString(definition.startFailedErrorResId, error.message.orEmpty()),
                error,
            )
        }
    }

    private fun buildLocalProxyOptions(request: ProxyEngineStartRequest) =
        LocalProxyRuntime.current() ?: definition
            .buildConfig(context.prepareRootConfigBuildContext(request))
            .localProxyOptions

    suspend fun stop(): ProxyEngineStatus {
        controller.stopOwn()
        LocalProxyRuntime.clear()
        return ProxyEngineStatus(running = false, runMode = runMode)
    }

    suspend fun shutdown(): ProxyEngineStatus {
        controller.shutdownOwn()
        LocalProxyRuntime.clear()
        return ProxyEngineStatus(running = false, runMode = runMode)
    }

    suspend fun reconfigureServiceControl(request: ProxyEngineStartRequest): Boolean {
        if (!rootAccess.hasRootAccess()) throw ProxyStartRequirementException(context, definition.rootRequiredErrorResId)
        val config = definition.buildConfig(context.prepareRootConfigBuildContext(request))
        require(config.boxdConfig.mode == definition.daemonMode)
        val running = controller.reconfigureServiceControl(config.root, config.boxdConfig)
        if (!running) LocalProxyRuntime.clear()
        return running
    }

    suspend fun ownsRuntime(): Boolean {
        return controller.ownsRuntime()
    }

    private suspend fun restoreStartedMode(request: ProxyEngineStartRequest) {
        try {
            restoreRootSingBoxMode(request.appState)
        } catch (error: Exception) {
            // Do not leave a newly started cycle running in an unconfirmed mode.
            withContext(NonCancellable) {
                runCatching { controller.stopOwn() }.exceptionOrNull()?.let(error::addSuppressed)
            }
            LocalProxyRuntime.clear()
            throw error
        }
    }

    suspend fun status(): ProxyEngineStatus =
        controller.status()?.toProxyStatus() ?: ProxyEngineStatus(running = false, runMode = runMode)

    fun observeStatus(): Flow<ProxyEngineStatus> = controller.observeStatus()
        .mapNotNull { snapshot ->
            when (snapshot.phase) {
                BoxdPhase.Starting, BoxdPhase.Stopping -> null
                else -> snapshot.toProxyStatus()
            }
        }
        .distinctUntilChanged()

    private fun BoxdSnapshot.toProxyStatus(): ProxyEngineStatus = ProxyEngineStatus(
        running = phase == BoxdPhase.Running,
        runMode = RootModeCatalog.definitions.single { it.daemonMode == mode }.runMode,
    )

    companion object {

        fun createAll(context: Context, rootAccess: RootShellGateway): List<RootModeEngine> =
            RootModeCatalog.definitions.map { definition -> RootModeEngine(context, rootAccess, definition) }

        fun prepareConfig(context: Context, runMode: Int, request: ProxyEngineStartRequest): RootModeStartConfig {
            val definition = RootModeCatalog.require(runMode)
            return definition.buildConfig(context.prepareRootConfigBuildContext(request)).also { config ->
                require(config.boxdConfig.mode == definition.daemonMode)
            }
        }
    }
}
