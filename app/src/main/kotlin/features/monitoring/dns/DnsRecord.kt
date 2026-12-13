// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.dns

import app.AppState
import app.effectiveFakeIpEnabled
import app.effectiveLocalDnsEnabled
import engine.network.DnsEvent
import engine.network.isIpv4Address
import engine.network.normalizedFakeIpIpv4Pool
import engine.network.parseCidrAddressOrNull
import engine.singbox.config.parsePredefinedHosts

internal data class DnsRecord(
    val id: Long,
    val event: DnsEvent,
    val source: String?,
) {
    val timestampMillis: Long get() = event.time
    val domain: String get() = event.qname
    val recordType: String? = when {
        event.qtype != 0 -> dnsTypeLabel(event.qtype)
        event.answers.any { it.type == 1 } && event.answers.any { it.type == 28 } -> "A / AAAA"
        else -> null
    }
    val elapsedMillis: Long? get() = event.delay
    val cached: Boolean get() = event.answerSource == "cache"
    val failed: Boolean get() = event.status != "answered" || (event.rcode ?: 0) != 0
}

internal class DnsAnswerSources(state: AppState) {
    private val pool = if (state.effectiveFakeIpEnabled && !state.pendingConfigRestart) {
        parseCidrAddressOrNull(state.dnsFakeIpRange.normalizedFakeIpIpv4Pool())
    } else null
    private val network = pool?.let { ipv4(it.address) ushr (32 - it.prefixLength) }
    private val hosts = if (state.effectiveLocalDnsEnabled && !state.pendingConfigRestart) {
        state.dnsServers.filter { it.type == "hosts" }.map { server ->
            parsePredefinedHosts(server.predefinedHosts).mapKeys { it.key.trimEnd('.').lowercase() }
        }
    } else emptyList()

    fun resolve(event: DnsEvent): String? {
        if (event.answerSource == "cache") return "cache"
        for (answer in event.answers) {
            if (answer.type != 1 && answer.type != 28) continue
            if (hosts.any { it[answer.name.lowercase()]?.contains(answer.data) == true }) return "local"
            if (pool != null && answer.type == 1 && isIpv4Address(answer.data)) {
                if ((ipv4(answer.data) ushr (32 - pool.prefixLength)) == network) return "fakeip"
            }
        }
        return event.answerSource
    }

    private fun ipv4(address: String): Long =
        address.split('.').fold(0L) { value, part -> (value shl 8) or part.toLong() }
}

internal fun dnsTypeLabel(type: Int): String = when (type) {
    1 -> "A"
    2 -> "NS"
    5 -> "CNAME"
    6 -> "SOA"
    12 -> "PTR"
    15 -> "MX"
    16 -> "TXT"
    28 -> "AAAA"
    33 -> "SRV"
    35 -> "NAPTR"
    43 -> "DS"
    46 -> "RRSIG"
    48 -> "DNSKEY"
    64 -> "SVCB"
    65 -> "HTTPS"
    255 -> "ANY"
    257 -> "CAA"
    else -> "TYPE$type"
}

internal fun dnsRcodeLabel(rcode: Int): String = when (rcode) {
    0 -> "NOERROR"
    1 -> "FORMERR"
    2 -> "SERVFAIL"
    3 -> "NXDOMAIN"
    4 -> "NOTIMP"
    5 -> "REFUSED"
    else -> rcode.toString()
}
