// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import app.AppState
import engine.singbox.DefaultSingBoxControlPort
import engine.singbox.withResolvedSingBoxControlPort
import engine.network.findAvailableTcpPort
import engine.network.isTcpPortAvailable
import engine.network.NetworkDefaults
import engine.network.toPortOrNull
import java.util.concurrent.atomic.AtomicReference

internal const val LocalProxyLoopbackAddress = NetworkDefaults.IPV4_LOOPBACK_ADDRESS
private const val LocalProxyAllInterfacesAddress = NetworkDefaults.IPV4_ANY_ADDRESS

internal data class LocalProxyOptions(
    val listenAddress: String,
    val port: Int,
    val username: String,
    val password: String,
)

internal object LocalProxyRuntime {
    private val currentOptions = AtomicReference<LocalProxyOptions?>()

    fun update(options: LocalProxyOptions) {
        currentOptions.set(options)
    }

    fun clear() {
        currentOptions.set(null)
    }

    fun current(): LocalProxyOptions? {
        return currentOptions.get()
    }
}

internal fun AppState.withResolvedProxyPorts(verifyAvailability: Boolean): AppState =
    withResolvedDynamicLocalProxyPort(verifyAvailability)
        .withResolvedSingBoxControlPort(verifyAvailability)

private fun AppState.withResolvedDynamicLocalProxyPort(verifyAvailability: Boolean): AppState {
    val configuredPort = localProxyPort.toPortOrNull()
    if (!enableDynamicLocalProxyPort) {
        check((configuredPort ?: 10_810) != DefaultSingBoxControlPort) {
            "Local proxy port conflicts with another configured port"
        }
        return this
    }

    val listenAddress = localProxyListenAddress()
    val currentOptions = LocalProxyRuntime.current()
    val canKeepConfiguredPort = configuredPort != null &&
        configuredPort != DefaultSingBoxControlPort &&
        (
            !verifyAvailability || isTcpPortAvailable(listenAddress, configuredPort) ||
                currentOptions?.matches(listenAddress, configuredPort) == true
            )
    val resolvedPort = when {
        canKeepConfiguredPort -> configuredPort
        else -> findAvailableTcpPort(listenAddress, setOf(DefaultSingBoxControlPort))
            ?: error("No free local proxy port")
    }
    val resolvedPortText = resolvedPort.toString()
    return if (localProxyPort == resolvedPortText) this else copy(localProxyPort = resolvedPortText)
}

internal fun AppState.toLocalProxyOptions(): LocalProxyOptions {
    return LocalProxyOptions(
        listenAddress = localProxyListenAddress(),
        port = localProxyPort.toPortOrNull() ?: 10_810,
        username = localProxyUsername.trim(),
        password = localProxyPassword,
    )
}

private fun AppState.localProxyListenAddress(): String {
    return if (localProxyListenAllInterfaces) {
        LocalProxyAllInterfacesAddress
    } else {
        LocalProxyLoopbackAddress
    }
}

private fun LocalProxyOptions.matches(listenAddress: String, port: Int): Boolean {
    return this.port == port &&
        (
            this.listenAddress == listenAddress ||
                this.listenAddress == LocalProxyAllInterfacesAddress &&
                listenAddress == LocalProxyLoopbackAddress
            )
}
