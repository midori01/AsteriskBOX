// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.AppState
import app.modes.RunModeEbpf
import engine.network.isIpAddress
import engine.network.parseCidrAddressOrNull
import engine.network.toPortOrNull
import engine.singbox.normalizedEbpfLocalDataPlane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import system.AndroidNetworks
import system.AndroidRootShellGateway
import system.ShellExecOptions
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteOrder
import java.util.Locale

internal enum class HomeSystemVpnMode {
    None,
    EndpointBypass,
    VpnExit,
    VpnUpstream,
}

internal data class HomeSystemVpnState(
    val mode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    val interfaceName: String? = null,
) {
    val isEndpointBypass: Boolean get() = mode == HomeSystemVpnMode.EndpointBypass
    val usesSystemVpnExit: Boolean get() = mode == HomeSystemVpnMode.EndpointBypass || mode == HomeSystemVpnMode.VpnExit
}

internal val LocalHomeSystemVpnState = compositionLocalOf { HomeSystemVpnState() }

private data class ActiveVpnCandidate(
    val interfaceName: String,
    val tunnelAddresses: Set<NormalizedIp>,
)

private class NormalizedIp(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean = other is NormalizedIp && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
}

private data class IpCidrRule(
    val networkBytes: ByteArray,
    val prefixLength: Int,
) {
    fun matches(target: NormalizedIp): Boolean {
        val targetBytes = target.bytes
        if (targetBytes.size != networkBytes.size) return false
        val fullBytes = prefixLength / 8
        for (i in 0 until fullBytes) {
            if (targetBytes[i] != networkBytes[i]) return false
        }
        val remBits = prefixLength % 8
        if (remBits > 0) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            if ((targetBytes[fullBytes].toInt() and mask) != (networkBytes[fullBytes].toInt() and mask)) {
                return false
            }
        }
        return true
    }

    override fun equals(other: Any?): Boolean =
        other is IpCidrRule && prefixLength == other.prefixLength && networkBytes.contentEquals(other.networkBytes)

    override fun hashCode(): Int = 31 * networkBytes.contentHashCode() + prefixLength
}

private data class EndpointBypassMatcher(
    val cidrs: List<IpCidrRule>,
    val ports: Set<Int>,
) {
    fun matches(ip: NormalizedIp, port: Int): Boolean {
        if (port !in ports) return false
        return cidrs.any { rule -> rule.matches(ip) }
    }
}

private fun AppState.buildEndpointBypassMatcherOrNull(): EndpointBypassMatcher? {
    if (!proxyRunning || runMode != RunModeEbpf) return null
    if (ebpfLocalDataPlane.normalizedEbpfLocalDataPlane() != "socket_assign") return null
    if (!ebpfEndpointConnectedBypassEnabled) return null
    val cidrs = ebpfEndpointConnectedBypassIpCidr.mapNotNull(::parseIpOrCidrRule).distinct()
    val ports = ebpfEndpointConnectedBypassPort.mapNotNull(String::toPortOrNull).toSet()
    if (cidrs.isEmpty() || ports.isEmpty()) return null
    return EndpointBypassMatcher(cidrs = cidrs, ports = ports)
}

@Composable
internal fun rememberHomeSystemVpnState(appState: AppState): HomeSystemVpnState {
    val proxyRunning = appState.proxyRunning
    val overrideAndroidVpn = appState.routeOverrideAndroidVpn
    val matcher = remember(
        proxyRunning,
        appState.runMode,
        appState.ebpfLocalDataPlane,
        appState.ebpfEndpointConnectedBypassEnabled,
        appState.ebpfEndpointConnectedBypassIpCidr,
        appState.ebpfEndpointConnectedBypassPort,
    ) {
        appState.buildEndpointBypassMatcherOrNull()
    }
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by produceState(
        initialValue = HomeSystemVpnState(),
        proxyRunning,
        overrideAndroidVpn,
        matcher,
        context,
        lifecycleOwner,
    ) {
        if (!proxyRunning) {
            value = HomeSystemVpnState()
            return@produceState
        }
        val fallbackMode = if (overrideAndroidVpn) {
            HomeSystemVpnMode.VpnUpstream
        } else {
            HomeSystemVpnMode.VpnExit
        }
        val rootShell = if (matcher != null) AndroidRootShellGateway() else null
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            observeActiveVpnCandidate(context)
                .distinctUntilChanged()
                .collectLatest { candidate ->
                    if (candidate == null) {
                        value = HomeSystemVpnState()
                        return@collectLatest
                    }
                    if (matcher == null || rootShell == null) {
                        value = HomeSystemVpnState(
                            mode = fallbackMode,
                            interfaceName = candidate.interfaceName,
                        )
                        return@collectLatest
                    }
                    // Verify whether the active outer VPN endpoint matches the configured bypass
                    // IP/CIDR + UDP port; otherwise report it as an active system VPN (exit or upstream).
                    var firstTick = true
                    while (true) {
                        val matched = withContext(Dispatchers.IO) {
                            probeKernelEndpointBypassMatch(rootShell, matcher, candidate.tunnelAddresses)
                        }
                        value = HomeSystemVpnState(
                            mode = if (matched) HomeSystemVpnMode.EndpointBypass else fallbackMode,
                            interfaceName = candidate.interfaceName,
                        )
                        val nextDelay = if (firstTick && !matched) {
                            firstTick = false
                            InitialHandshakeRetryMillis
                        } else {
                            firstTick = false
                            ActiveVpnRefreshIntervalMillis
                        }
                        delay(nextDelay)
                    }
                }
        }
    }
    return if (proxyRunning) state else HomeSystemVpnState()
}

private fun observeActiveVpnCandidate(context: Context): Flow<ActiveVpnCandidate?> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        trySend(null)
        close()
        return@callbackFlow
    }

    val knownVpnNetworks = linkedSetOf<Network>()
    knownVpnNetworks.addAll(AndroidNetworks.get(context).snapshot())

    fun publish() {
        val snapshot = synchronized(knownVpnNetworks) { knownVpnNetworks.toList() }
        trySend(connectivity.resolveActiveVpnCandidate(snapshot))
    }

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }

        override fun onLost(network: Network) {
            synchronized(knownVpnNetworks) { knownVpnNetworks -= network }
            publish()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }
    }

    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    val registered = try {
        connectivity.registerNetworkCallback(request, callback)
        true
    } catch (_: Throwable) {
        false
    }
    publish()
    awaitClose {
        if (registered) {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
            }
        }
    }
}.conflate()

// Mirrors core protocol/ebpf/vpn_ready.go: active UP `tun*` / `ipsec*` VPN interface with global unicast IP,
// plus default-route requirement on `ipsec*` interfaces.
private fun ConnectivityManager.resolveActiveVpnCandidate(networks: List<Network>): ActiveVpnCandidate? {
    val active = activeNetwork
    val ordered = if (active != null && active in networks) {
        listOf(active) + networks.filter { it != active }
    } else {
        networks
    }
    for (network in ordered) {
        val capabilities = getNetworkCapabilities(network) ?: continue
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
        val linkProperties = getLinkProperties(network) ?: continue
        val iface = linkProperties.interfaceName?.trim().orEmpty()
        val lower = iface.lowercase(Locale.ROOT)
        if (!lower.startsWith("tun") && !lower.startsWith("ipsec")) continue
        val tunnelIps = linkProperties.linkAddresses
            .mapNotNull { linkAddress ->
                val addr = linkAddress.address
                if (addr.isTunnelUnicastAddress()) normalizeInetAddress(addr) else null
            }
            .toSet()
        if (tunnelIps.isEmpty()) continue
        if (lower.startsWith("ipsec") && !linkProperties.routes.any { route -> route.isDefaultRoute }) {
            continue
        }
        return ActiveVpnCandidate(interfaceName = iface, tunnelAddresses = tunnelIps)
    }
    return null
}

private suspend fun probeKernelEndpointBypassMatch(
    rootShell: AndroidRootShellGateway,
    matcher: EndpointBypassMatcher,
    tunnelAddresses: Set<NormalizedIp>,
): Boolean {
    // Only inspect live kernel XFRM SAs and connected UDP sockets: nf_conntrack retains old [ASSURED]
    // UDP entries for 120-180 s after a VPN disconnects, which would falsely flag a newly connected VPN.
    val command = buildString {
        append("echo '")
        append(SectionXfrm)
        append("'; ip xfrm state 2>/dev/null | grep -E '^src |^[[:space:]]+encap '; echo '")
        append(SectionUdp)
        append("'; cat /proc/net/udp /proc/net/udp6 2>/dev/null")
    }
    val result = try {
        rootShell.exec(command, ShellExecOptions(logFailure = false))
    } catch (_: Throwable) {
        return false
    }
    if (result.stdout.isBlank()) return false
    return parseKernelEndpointBypassMatch(result.stdout, matcher, tunnelAddresses)
}

private fun parseKernelEndpointBypassMatch(
    output: String,
    matcher: EndpointBypassMatcher,
    tunnelAddresses: Set<NormalizedIp>,
): Boolean {
    var section = ""
    var xfrmSrc: NormalizedIp? = null
    var xfrmDst: NormalizedIp? = null

    for (rawLine in output.lineSequence()) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) continue
        when (trimmed) {
            SectionXfrm, SectionUdp -> {
                section = trimmed
                xfrmSrc = null
                xfrmDst = null
                continue
            }
        }
        when (section) {
            SectionXfrm -> {
                if (trimmed.startsWith("src ") && " dst " in trimmed) {
                    val tokens = trimmed.split(WhitespaceRegex)
                    xfrmSrc = tokens.getOrNull(1)?.let(::parseNormalizedIpLiteral)
                    val dstIdx = tokens.indexOf("dst")
                    xfrmDst = if (dstIdx >= 0) tokens.getOrNull(dstIdx + 1)?.let(::parseNormalizedIpLiteral) else null
                } else if (trimmed.startsWith("encap ")) {
                    val tokens = trimmed.split(WhitespaceRegex)
                    val sportIdx = tokens.indexOf("sport")
                    val dportIdx = tokens.indexOf("dport")
                    val sport = if (sportIdx >= 0) tokens.getOrNull(sportIdx + 1)?.toIntOrNull() else null
                    val dport = if (dportIdx >= 0) tokens.getOrNull(dportIdx + 1)?.toIntOrNull() else null
                    val dst = xfrmDst
                    val src = xfrmSrc
                    if (dst != null && dst !in tunnelAddresses && (src == null || src !in tunnelAddresses) && dport != null && matcher.matches(dst, dport)) {
                        return true
                    }
                    if (src != null && src !in tunnelAddresses && (dst == null || dst !in tunnelAddresses) && sport != null && matcher.matches(src, sport)) {
                        return true
                    }
                }
            }

            SectionUdp -> {
                val tokens = trimmed.split(WhitespaceRegex)
                if (tokens.size < 4) continue
                val localField = tokens[1]
                val remField = tokens[2]
                val localColon = localField.indexOf(':')
                val remColon = remField.indexOf(':')
                if (localColon <= 0 || remColon <= 0) continue
                val remPort = remField.substring(remColon + 1).toIntOrNull(16) ?: continue
                if (remPort !in matcher.ports) continue
                val localIp = decodeProcNetHexIp(localField.substring(0, localColon))
                if (localIp != null && localIp in tunnelAddresses) continue
                val remIp = decodeProcNetHexIp(remField.substring(0, remColon)) ?: continue
                if (matcher.matches(remIp, remPort)) return true
            }
        }
    }
    return false
}

private fun parseIpOrCidrRule(raw: String): IpCidrRule? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val cidr = parseCidrAddressOrNull(trimmed)
    if (cidr != null) {
        val ip = parseNormalizedIpLiteral(cidr.address) ?: return null
        val maxBits = ip.bytes.size * 8
        if (cidr.prefixLength !in 0..maxBits) return null
        return IpCidrRule(networkBytes = ip.bytes, prefixLength = cidr.prefixLength)
    }
    if (!isIpAddress(trimmed)) return null
    val ip = parseNormalizedIpLiteral(trimmed) ?: return null
    return IpCidrRule(networkBytes = ip.bytes, prefixLength = ip.bytes.size * 8)
}

private fun parseNormalizedIpLiteral(raw: String): NormalizedIp? {
    val clean = raw.trim().substringBefore('%')
    if (!isIpAddress(clean)) return null
    val addr = try {
        InetAddress.getByName(clean)
    } catch (_: Throwable) {
        return null
    }
    return normalizeInetAddress(addr)
}

private fun decodeProcNetHexIp(hex: String): NormalizedIp? {
    val littleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
    val bytes = when (hex.length) {
        8 -> ByteArray(4) { i ->
            val srcIdx = if (littleEndian) (3 - i) * 2 else i * 2
            hex.substring(srcIdx, srcIdx + 2).toIntOrNull(16)?.toByte() ?: return null
        }

        32 -> ByteArray(16) { i ->
            val word = i / 4
            val byteInWord = i % 4
            val srcIdx = word * 8 + (if (littleEndian) (3 - byteInWord) * 2 else byteInWord * 2)
            hex.substring(srcIdx, srcIdx + 2).toIntOrNull(16)?.toByte() ?: return null
        }

        else -> return null
    }
    val addr = try {
        InetAddress.getByAddress(bytes)
    } catch (_: Throwable) {
        return null
    }
    return normalizeInetAddress(addr)
}

private fun normalizeInetAddress(address: InetAddress): NormalizedIp? {
    val bytes = address.address
    // Unwrap IPv4-mapped IPv6 (::ffff:a.b.c.d) to 4-byte IPv4 for uniform CIDR & set comparison.
    if (bytes.size == 16 &&
        bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 0.toByte() && bytes[3] == 0.toByte() &&
        bytes[4] == 0.toByte() && bytes[5] == 0.toByte() && bytes[6] == 0.toByte() && bytes[7] == 0.toByte() &&
        bytes[8] == 0.toByte() && bytes[9] == 0.toByte() &&
        bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
    ) {
        return NormalizedIp(bytes.copyOfRange(12, 16))
    }
    return if (bytes.size == 4 || bytes.size == 16) NormalizedIp(bytes) else null
}

private fun InetAddress.isTunnelUnicastAddress(): Boolean {
    if (this !is Inet4Address && this !is Inet6Address) return false
    return !isAnyLocalAddress && !isLoopbackAddress && !isLinkLocalAddress && !isMulticastAddress
}

private val WhitespaceRegex = Regex("\\s+")
private const val SectionXfrm = "---XFRM---"
private const val SectionUdp = "---UDP---"
private const val InitialHandshakeRetryMillis = 700L
private const val ActiveVpnRefreshIntervalMillis = 4_000L
