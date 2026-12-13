// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.dns

internal enum class DnsRecordFilter {
    A,
    AAAA,
    HttpsOrSvcb,
    Answered,
    Failed,
    Timeout,
    Cached,
    Upstream,
    FakeIp,
    Local,
}

internal val DnsQueryTypeFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.A,
    DnsRecordFilter.AAAA,
    DnsRecordFilter.HttpsOrSvcb,
)

internal val DnsStatusFilters = listOf(DnsRecordFilter.Answered, DnsRecordFilter.Failed, DnsRecordFilter.Timeout)
internal val DnsSourceFilters = listOf(
    DnsRecordFilter.Cached, DnsRecordFilter.Upstream, DnsRecordFilter.FakeIp, DnsRecordFilter.Local,
)

private fun DnsRecord.matchesDnsFilter(filter: DnsRecordFilter): Boolean = when (filter) {
    DnsRecordFilter.Answered -> !failed
    DnsRecordFilter.Failed -> failed && event.status != "timeout"
    DnsRecordFilter.Timeout -> event.status == "timeout"
    DnsRecordFilter.Cached -> cached
    DnsRecordFilter.Upstream -> source == "upstream"
    DnsRecordFilter.FakeIp -> source == "fakeip"
    DnsRecordFilter.Local -> source == "local" || source == "hosts"
    DnsRecordFilter.A -> event.qtype == 1 || (event.qtype == 0 && event.answers.any { it.type == 1 })
    DnsRecordFilter.AAAA -> event.qtype == 28 || (event.qtype == 0 && event.answers.any { it.type == 28 })
    DnsRecordFilter.HttpsOrSvcb -> event.qtype == 64 || event.qtype == 65
}

private fun DnsRecord.matchesDnsQuery(term: String): Boolean {
    if (term.isEmpty()) return true
    return domain.contains(term, ignoreCase = true) ||
        recordType?.contains(term, ignoreCase = true) == true ||
        event.rcode?.let { dnsRcodeLabel(it).contains(term, ignoreCase = true) } == true ||
        event.answers.any { it.name.contains(term, ignoreCase = true) || it.data.contains(term, ignoreCase = true) }
}

internal fun filterDnsRecords(
    records: List<DnsRecord>,
    filters: List<DnsRecordFilter>,
    slowestFirst: Boolean,
    query: String,
): List<DnsRecord> {
    val term = query.trim()
    val recent = records.asReversed()
    val matching = if (filters.isEmpty() && term.isEmpty()) recent else recent.filter { record ->
        filters.all { record.matchesDnsFilter(it) } && record.matchesDnsQuery(term)
    }
    return if (slowestFirst) matching.sortedByDescending { it.elapsedMillis } else matching
}
