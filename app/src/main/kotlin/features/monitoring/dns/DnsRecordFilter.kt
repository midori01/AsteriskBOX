// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.dns

internal enum class DnsRecordFilter {
    A,
    AAAA,
    HttpsOrSvcb,
}

internal val DnsQueryTypeFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.A,
    DnsRecordFilter.AAAA,
    DnsRecordFilter.HttpsOrSvcb,
)

private fun DnsRecord.matchesDnsFilter(filter: DnsRecordFilter?): Boolean = when (filter) {
    null -> true
    DnsRecordFilter.A -> event.qtype == 1
    DnsRecordFilter.AAAA -> event.qtype == 28
    DnsRecordFilter.HttpsOrSvcb -> event.qtype == 64 || event.qtype == 65
}

private fun DnsRecord.matchesDnsQuery(term: String): Boolean {
    if (term.isEmpty()) return true
    return domain.contains(term, ignoreCase = true) ||
        recordType?.contains(term, ignoreCase = true) == true ||
        event.answers.any { it.data.contains(term, ignoreCase = true) }
}

internal fun filterDnsRecords(
    records: List<DnsRecord>,
    filter: DnsRecordFilter?,
    query: String,
): List<DnsRecord> {
    val term = query.trim()
    if (filter == null && term.isEmpty()) return records
    return records.filter { record -> record.matchesDnsFilter(filter) && record.matchesDnsQuery(term) }
}
