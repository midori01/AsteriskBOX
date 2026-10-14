// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.runtime

import android.content.Context
import engine.proxy.ProxyErrorBus
import engine.proxy.VpnTetheringRelayManager
import engine.root.boxd.BoxdClient
import engine.root.boxd.BoxdConfig
import engine.root.boxd.BoxdError
import engine.root.boxd.BoxdMode
import engine.root.boxd.BoxdPhase
import engine.root.boxd.BoxdSnapshot
import engine.root.boxd.BoxdToken
import engine.root.config.RootStartConfig
import engine.root.publication.RootBootPublicationCommand
import engine.root.publication.RootPublicationCommand
import engine.root.publication.RootPublicationWriter
import engine.root.publication.RootServiceLogCleanupWarningPrefix
import engine.root.publication.prepareRootPublicationDirectories
import engine.root.publication.rootRuntimeLayout
import features.logs.AndroidAppLogger
import features.logs.clearServiceLogRepositories
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import system.RootShellGateway
import system.ShellExecOptions
import system.ShellExecResult
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException

internal class RootSupervisorController(
    context: Context,
    private val shell: RootShellGateway,
) {
    private val appContext = context.applicationContext
    private val runtimeLayout get() = appContext.rootRuntimeLayout()
    private val relayManager = VpnTetheringRelayManager(appContext)
    private val client = BoxdClient { BoxdToken.readOrCreate(appContext) }

    suspend fun status(): BoxdSnapshot? = client.status().snapshotOrNull()

    suspend fun ownsRuntime(): Boolean = status() != null

    fun observeStatus(): Flow<BoxdSnapshot> = flow {
        var lastFailure: BoxdErrorEpisode? = null
        client.watch().collect { snapshot ->
            val failure = snapshot.error
            if (failure == null) lastFailure = null
            if (failure != null && (snapshot.phase == BoxdPhase.Failed || snapshot.coreExited)) {
                val episode = BoxdErrorEpisode(snapshot.pid, snapshot.coreRestarts, failure)
                if (episode != lastFailure) {
                    lastFailure = episode
                    val time = System.currentTimeMillis()
                    val report = RootFailureReport.build(appContext, shell, runtimeLayout, time)
                    val errorTail = RootFailureReport.readText(shell, "${runtimeLayout.logDirectoryPath}/error.log", 20)
                    val fatal = errorTail?.lineSequence()?.map(String::trim)?.lastOrNull { it.startsWith("FATAL[") }
                    ProxyErrorBus.publish(
                        RootEbpfFailureAnalyzer.analyze(
                            errorCode = failure.code,
                            exitCode = failure.exitCode,
                            message = failure.message,
                            mode = snapshot.mode.wireValue,
                            extraContext = fatal,
                            occurredAtEpochMillis = time,
                        ).copy(deviceInfo = report.deviceInfo, serviceLog = report.serviceLog),
                    )
                }
            }
            emit(snapshot)
        }
    }

    suspend fun start(root: RootStartConfig, config: BoxdConfig): BoxdSnapshot {
        val current = status()
        publish(root, config, clearServiceLogs = current == null)
        return withTimeoutOrNull(StartTimeoutMilliseconds) {
            current?.let { reloadAndStart(it) } ?: launch(config, idle = false)
        } ?: error("boxd did not reach running before timeout")
    }

    suspend fun restart(root: RootStartConfig, config: BoxdConfig): BoxdSnapshot {
        // A rewrite of config.json keeps the same path, so reload alone may retain the old core.
        shutdownOwn()
        return start(root, config)
    }

    suspend fun reconfigureServiceControl(root: RootStartConfig, config: BoxdConfig): Boolean {
        appContext.prepareRootPublicationDirectories()
        val current = status()
        if (current != null || !config.automation.enabled) {
            RootPublicationWriter.writeBoxd(runtimeLayout, encodeConfig(root, config))
            val reloaded = if (current != null) client.reload().snapshotOrNull() else null
            if (reloaded != null || !config.automation.enabled) return reloaded?.phase == BoxdPhase.Running
        }
        publish(root, config, clearServiceLogs = true)
        val started = withTimeoutOrNull(StartTimeoutMilliseconds) { launch(config, idle = true) }
            ?: error("boxd did not answer before timeout")
        return started.phase == BoxdPhase.Running
    }

    private suspend fun reloadAndStart(current: BoxdSnapshot): BoxdSnapshot? {
        val reloaded = try {
            client.reload().snapshotOrNull()
        } catch (_: SocketTimeoutException) {
            return waitForSnapshot { snapshot ->
                snapshot.phase == BoxdPhase.Failed ||
                    (snapshot.phase == BoxdPhase.Running &&
                        (snapshot.pid != current.pid || snapshot.coreStartedAt != current.coreStartedAt))
            }.requireReady()
        } ?: return null
        if (reloaded.phase == BoxdPhase.Running) return reloaded
        val started = try {
            client.start().snapshotOrNull()
        } catch (_: SocketTimeoutException) {
            return awaitRunning()
        } ?: return null
        return if (started.phase == BoxdPhase.Running) started else awaitRunning()
    }

    private suspend fun launch(config: BoxdConfig, idle: Boolean): BoxdSnapshot {
        val result = shell.exec(RootPublicationCommand.buildLaunch(runtimeLayout, idle), ShellExecOptions(logFailure = false))
        if (result.errno != 0 && result.errno != 4) throw launchFailure(result)
        val pid = if (result.errno == 4) null else result.stdout.trim().toIntOrNull()
            ?: throw launchFailure(result)
        val snapshot = waitForSnapshot {
            it.pid != pid || idle || it.phase == BoxdPhase.Running || it.phase == BoxdPhase.Failed
        }
        // nohup runs asynchronously. A different daemon PID means it won the lock race.
        if (snapshot.pid != pid) {
            return if (idle) {
                client.reload().snapshotOrNull() ?: error("boxd exited before reload")
            } else {
                reloadAndStart(snapshot) ?: awaitRunning()
            }
        }
        if (!idle) snapshot.requireReady()
        check(snapshot.mode == config.mode) { "Unexpected ROOT mode ${snapshot.mode.wireValue}" }
        return snapshot
    }

    private suspend fun awaitRunning(): BoxdSnapshot = waitForSnapshot {
        it.phase == BoxdPhase.Running || it.phase == BoxdPhase.Failed
    }.requireReady()

    private suspend fun waitForSnapshot(predicate: (BoxdSnapshot) -> Boolean): BoxdSnapshot {
        while (true) {
            client.watch().firstOrNull(predicate)?.let { return it }
            delay(100)
        }
    }

    suspend fun stopOwn() {
        val stopped = try {
            client.stop().snapshotOrNull()
        } catch (_: SocketTimeoutException) {
            withTimeoutOrNull(StartTimeoutMilliseconds) {
                val snapshot = client.watch().firstOrNull { it.phase == BoxdPhase.Idle || it.phase == BoxdPhase.Failed }
                if (snapshot?.phase == BoxdPhase.Failed) error(checkNotNull(snapshot.error).message)
                snapshot
            } ?: status()?.also { check(it.phase == BoxdPhase.Idle) { "boxd did not finish stopping" } }
        }
        if (stopped != null && !stopped.automation.schedule && !stopped.automation.wifi) awaitShutdown()
    }

    suspend fun shutdownOwn() {
        try {
            client.shutdown().snapshotOrNull() ?: return
        } catch (_: SocketTimeoutException) {
            // The daemon may still be waiting for the core to exit.
        }
        awaitShutdown()
    }

    private suspend fun awaitShutdown() {
        withTimeoutOrNull(StartTimeoutMilliseconds) {
            while (true) {
                try {
                    if (status() == null) break
                } catch (_: EOFException) {
                    // The listener may close after a connection has been accepted.
                } catch (_: SocketException) {
                } catch (_: SocketTimeoutException) {
                }
                delay(100)
            }
        } ?: error("boxd did not shut down before timeout")
    }

    private suspend fun publish(root: RootStartConfig, config: BoxdConfig, clearServiceLogs: Boolean) {
        appContext.prepareRootPublicationDirectories()
        if (clearServiceLogs) clearServiceLogRepositories()
        val result = shell.exec(
            RootPublicationCommand.buildPreparation(runtimeLayout, clearServiceLogs),
            ShellExecOptions(logFailure = false),
        )
        result.stderr.lineSequence()
            .filter { it.startsWith(RootServiceLogCleanupWarningPrefix) }
            .forEach { warning -> AndroidAppLogger.warn(LogTag, warning) }
        requirePublicationSuccess(result)
        writeConfig(root, config)
        if (root.enableBoot) installBoot() else removeBoot()
    }

    suspend fun publishBoot(root: RootStartConfig, config: BoxdConfig) {
        appContext.prepareRootPublicationDirectories()
        writeConfig(root, config)
        installBoot()
    }

    private fun writeConfig(root: RootStartConfig, config: BoxdConfig) {
        RootPublicationWriter.write(
            runtimeLayout,
            root.singBoxConfigBytes,
            encodeConfig(root, config),
        )
    }

    private fun encodeConfig(root: RootStartConfig, config: BoxdConfig): ByteArray {
        val relay = root.relayInterfaces?.let { interfaces ->
            relayManager.publish(interfaces, config.mode == BoxdMode.Tun, runtimeLayout.logDirectoryPath)
        }
        return config.copy(relay = relay).encode(BoxdToken.readOrCreate(appContext))
    }

    private suspend fun installBoot() {
        requirePublicationSuccess(shell.exec(
            RootBootPublicationCommand.buildInstallation(runtimeLayout),
            ShellExecOptions(logFailure = false),
        ))
    }

    suspend fun removeBoot() {
        requirePublicationSuccess(shell.exec(
            RootBootPublicationCommand.buildRemoval(runtimeLayout),
            ShellExecOptions(logFailure = false),
        ))
    }

    private fun requirePublicationSuccess(result: ShellExecResult) {
        if (result.errno != 0 || result.stdout.isNotBlank()) throw launchFailure(result)
    }

    private fun launchFailure(result: ShellExecResult): IllegalStateException =
        IllegalStateException(sanitizeLauncherStderr(result.stderr).ifBlank { "boxd launcher exited with ${result.errno}" })
}

private fun BoxdSnapshot.requireReady(): BoxdSnapshot {
    if (phase == BoxdPhase.Failed) error(checkNotNull(error).message)
    return this
}

private data class BoxdErrorEpisode(val pid: Int, val restarts: ULong, val error: BoxdError)

private const val LogTag = "RootSupervisorController"
private const val StartTimeoutMilliseconds = 30_000L

internal fun sanitizeLauncherStderr(stderr: String): String {
    val retained = mutableListOf<String>()
    var readingFileContexts = false
    stderr.lineSequence().forEach { line ->
        if (line.startsWith(RootServiceLogCleanupWarningPrefix)) return@forEach
        if (line.trim() == "SELinux: Loaded file context from:") {
            readingFileContexts = true
            return@forEach
        }
        val trimmed = line.trim()
        if (
            readingFileContexts &&
            trimmed.startsWith('/') &&
            "/selinux/" in trimmed &&
            trimmed.endsWith("_file_contexts")
        ) {
            return@forEach
        }
        readingFileContexts = false
        retained += line
    }
    val stderrWithoutCleanupWarnings = stderr.lineSequence()
        .filterNot { line -> line.startsWith(RootServiceLogCleanupWarningPrefix) }
        .joinToString("\n")
        .trim()
    return retained.joinToString("\n").trim().ifBlank { stderrWithoutCleanupWarnings }
}
