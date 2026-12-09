// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox

import app.AppState
import app.managedReferenceRemarks
import engine.singbox.runtime.SingBoxCommandClient
import engine.singbox.runtime.SingBoxRuntimeState
import engine.singbox.runtime.SingBoxTailscaleEndpoint
import engine.singbox.runtime.SingBoxTailscalePeer
import features.tailscale.TailscaleManager
import features.tailscale.TailscalePeer
import features.tailscale.TailscalePing
import features.tailscale.TailscaleStatus
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class SingBoxTailscaleManager(
    runtime: StateFlow<SingBoxRuntimeState>,
    private val clientForSession: (AppState, Long) -> SingBoxCommandClient,
) : TailscaleManager {
    override val sessionId: Flow<Long?> = runtime.map { current ->
        current.serviceStartedAtMillis.takeIf { current.running && it > 0L }
    }.distinctUntilChanged()

    override fun observe(state: AppState, sessionId: Long): Flow<List<TailscaleStatus>> = callbackFlow {
        val labels = state.managedReferenceRemarks()
        val client = clientForSession(state, sessionId)
        // Optional subscriptions end silently when a command session ends.
        val disconnected = launch {
            this@SingBoxTailscaleManager.sessionId.first { it != sessionId }
            close(IOException("Tailscale command session ended"))
        }
        val handshake = launch {
            delay(5.seconds)
            close(IOException("Tailscale status handshake timed out"))
        }
        val subscription = launch {
            try {
                client.tailscaleStatus().collect { endpoints ->
                    handshake.cancel()
                    trySend(endpoints.map { it.toModel(labels) })
                }
                close(IOException("Tailscale status subscription failed"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                close(IOException("Tailscale status subscription failed"))
            }
        }
        awaitClose {
            handshake.cancel()
            disconnected.cancel()
            subscription.cancel()
        }
    }.conflate().flowOn(Dispatchers.IO)

    override suspend fun setExitNode(state: AppState, sessionId: Long, tag: String, peerId: String) {
        withContext(Dispatchers.IO) {
            clientForSession(state, sessionId).setTailscaleExitNode(tag, peerId)
        }
    }

    override suspend fun ping(state: AppState, sessionId: Long, tag: String, peer: TailscalePeer): TailscalePing =
        withContext(Dispatchers.IO) {
            clientForSession(state, sessionId).pingTailscale(tag, requireNotNull(peer.address))
        }
}

private fun SingBoxTailscaleEndpoint.toModel(labels: Map<String, String>) = TailscaleStatus(
    tag = tag,
    displayName = labels[tag] ?: tag,
    state = backendState,
    networkName = networkName.ifBlank { magicDnsSuffix },
    self = self?.toModel(),
    peers = peers.map { it.toModel() },
    exitNodeId = exitNodeId,
)

private fun SingBoxTailscalePeer.toModel() = TailscalePeer(
    id = stableId,
    name = dnsName.substringBefore('.').ifBlank { hostName.ifBlank { ips.firstOrNull() ?: stableId } },
    dnsName = dnsName.trimEnd('.'),
    ips = ips,
    os = os,
    online = online && !expired,
    exitNodeOption = exitNodeOption,
    lastSeenMillis = lastSeen * 1_000L,
    keyExpiryMillis = keyExpiry * 1_000L,
)

private suspend fun SingBoxCommandClient.pingTailscale(tag: String, address: String): TailscalePing {
    // The core sends a series of replies; take the first result and release the stream.
    val result = withTimeoutOrNull(10.seconds) { tailscalePing(tag, address).first() }
        ?: throw IOException("Tailscale ping timed out")
    if (result.error.isNotEmpty()) throw IOException("Tailscale ping failed")
    return TailscalePing(
        latencyMillis = result.latencyMs.roundToLong(),
        direct = result.isDirect,
        relay = result.peerRelay.ifBlank { result.derpRegionCode },
    )
}
