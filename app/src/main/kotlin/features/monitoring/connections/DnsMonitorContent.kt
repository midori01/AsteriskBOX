// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.connections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.LocalAppServices
import app.R
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.MonitoringDnsSummary
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringMenuGroupHeader
import features.monitoring.MonitoringPauseButton
import features.monitoring.MonitoringStatusHeader
import features.monitoring.MonitoringStatusMenu
import features.monitoring.ObserveMonitoring
import features.monitoring.dns.DnsQueryTypeFilters
import features.monitoring.dns.DnsRecord
import features.monitoring.dns.DnsRecordFilter
import features.monitoring.dns.dnsRcodeLabel
import features.monitoring.dns.dnsStatusLabel
import features.monitoring.dns.filterDnsRecords
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.components.AsteriskDropdownMenuItem
import ui.components.AsteriskSelectionCard
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun DnsMonitorContent(
    contentPadding: PaddingValues,
    query: String = "",
) {
    ObserveMonitoring(MonitoringIntent.Dns)
    val live by LocalAppServices.current.monitoring.dns.collectAsState()
    var paused by remember { mutableStateOf<MonitoringDnsSummary?>(null) }
    val summary = paused ?: live
    val records = summary.records
    var filter by rememberSaveable { mutableStateOf<DnsRecordFilter?>(null) }
    val hasActiveFilter = filter != null || query.isNotBlank()
    val filteredRecords = if (!hasActiveFilter) records else key(filter, query) {
        val selectedFilter = filter
        val filtered by produceState<List<DnsRecord>?>(null, records) {
            value = withContext(Dispatchers.Default) { filterDnsRecords(records, selectedFilter, query) }
        }
        filtered
    }
    val listState = rememberLazyListState()
    val locale = LocalLocale.current.platformLocale
    val listTimeFormat = remember(locale) { SimpleDateFormat("HH:mm:ss", locale) }
    val detailTimeFormat = remember(locale) { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", locale) }
    var detailId by remember { mutableStateOf<Long?>(null) }
    val visibleRecords = remember(filteredRecords) { filteredRecords?.asReversed() }
    val detailRecord = remember(records, detailId) { detailId?.let { id -> records.find { it.id == id } } }

    MonitoringRecordList(
        state = listState,
        contentPadding = contentPadding,
        selection = detailRecord,
        title = stringResource(R.string.monitor_dns_detail_title),
        selectionKey = DnsRecord::id,
        onDismiss = { detailId = null },
        details = { record -> DnsDetailContent(record, detailTimeFormat) },
    ) {
        when (summary.status) {
            ConnectionMonitorStatus.ServiceStopped, ConnectionMonitorStatus.Loading -> {
                item("dns-loading") { StatusCard(stringResource(R.string.monitor_loading), loading = true) }
                return@MonitoringRecordList
            }
            ConnectionMonitorStatus.Error -> {
                item("dns-error") {
                    StatusCard(stringResource(R.string.monitor_data_unavailable))
                }
                return@MonitoringRecordList
            }
            ConnectionMonitorStatus.Available -> Unit
        }
        item("dns-summary") {
            MonitoringStatusHeader(
                title = stringResource(R.string.monitor_dns_count),
                value = records.size.toString(),
                summary = null,
                controls = {
                    DnsFilterMenu(
                        filter = filter,
                        onFilterChange = { filter = it },
                    )
                },
                statusRowOffset = 4.dp,
                titleAction = { actionModifier ->
                    MonitoringPauseButton(
                        paused = paused != null,
                        contentDescription = stringResource(
                            if (paused != null) R.string.monitor_dns_resume else R.string.monitor_dns_pause,
                        ),
                        onClick = { paused = live.takeIf { paused == null } },
                        modifier = actionModifier,
                    )
                },
            )
        }
        when {
            visibleRecords == null -> item("dns-filtering") {
                StatusCard(stringResource(R.string.monitor_loading), loading = true)
            }
            visibleRecords.isEmpty() -> item("dns-empty") {
                StatusCard(
                    stringResource(
                        if (records.isEmpty()) R.string.monitor_dns_enable_info
                        else R.string.monitor_dns_no_match,
                    ),
                )
            }
            else -> items(
                visibleRecords,
                key = { "dns-${it.id}" },
            ) { record ->
                DnsRecordCard(
                    record = record,
                    timeFormat = listTimeFormat,
                    selected = detailId == record.id,
                    onDetail = { detailId = record.id.takeUnless { it == detailId } },
                )
            }
        }
    }
}

@Composable
private fun DnsDetailContent(
    record: DnsRecord,
    timeFormat: SimpleDateFormat,
) {
    MonitoringDetailRow(
        label = stringResource(R.string.monitor_dns_detail_time),
        value = timeFormat.format(Date(record.timestampMillis)),
    )
    MonitoringDetailRow(
        label = stringResource(R.string.monitor_dns_detail_domain),
        value = record.domain,
    )
    record.recordType?.let {
        MonitoringDetailRow(stringResource(R.string.monitor_dns_detail_type), it)
    }
    val source = when (record.event.answerSource) {
        "cache" -> R.string.monitor_dns_cached
        "upstream" -> R.string.monitor_dns_upstream
        else -> null
    }
    source?.let {
        MonitoringDetailRow(stringResource(R.string.monitor_dns_detail_answer_source), stringResource(it))
    }
    MonitoringDetailRow(
        label = stringResource(R.string.monitor_dns_detail_status),
        value = dnsStatusLabel(record),
    )
    record.event.rcode?.let {
        MonitoringDetailRow(stringResource(R.string.monitor_dns_detail_rcode), dnsRcodeLabel(it))
    }
    record.elapsedMillis?.let {
        MonitoringDetailRow(
            stringResource(R.string.monitor_dns_detail_delay),
            stringResource(R.string.monitor_dns_elapsed, it),
        )
    }
    if (record.event.answers.isNotEmpty()) {
        MonitoringDetailRow(
            stringResource(R.string.monitor_dns_detail_answers),
            record.event.answers.joinToString("\n") { it.data },
        )
    }
}

private const val DnsDetailUnavailable = "—"

@Composable
private fun DnsRecordCard(
    record: DnsRecord,
    timeFormat: SimpleDateFormat,
    selected: Boolean,
    onDetail: () -> Unit,
) {
    val failed = record.failed
    val answer = if (failed) {
        dnsResultLabel(record)
    } else {
        record.event.answers.joinToString(limit = 2) { it.data }.ifBlank { DnsDetailUnavailable }
    }
    val metadata = listOfNotNull(
        record.recordType,
        if (record.cached && !failed) stringResource(R.string.monitor_dns_cached) else null,
        timeFormat.format(Date(record.timestampMillis)),
    ).joinToString(" · ")
    val metadataStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    val colors = MaterialTheme.colorScheme

    AsteriskSelectionCard(
        selected = selected,
        onClick = onDetail,
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
        containerColor = colors.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = record.domain.ifBlank { DnsDetailUnavailable },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.monitor_dns_detail_title),
                        modifier = Modifier.size(20.dp),
                        tint = colors.onSurfaceVariant,
                    )
                }
                Text(
                    text = answer,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (failed) colors.error else colors.onSurfaceVariant,
                    fontWeight = if (failed) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = metadata,
                        modifier = Modifier.weight(1f),
                        style = metadataStyle,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    record.elapsedMillis?.let {
                        Text(
                            text = stringResource(R.string.monitor_dns_elapsed, it),
                            style = metadataStyle,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** The label of a DNS filter, used by the filter menu. */
@Composable
private fun dnsFilterLabel(filter: DnsRecordFilter): String = when (filter) {
    DnsRecordFilter.A -> "A"
    DnsRecordFilter.AAAA -> "AAAA"
    DnsRecordFilter.HttpsOrSvcb -> stringResource(R.string.monitor_dns_filter_https)
}

@Composable
private fun dnsResultLabel(record: DnsRecord): String =
    if (record.event.status == "answered") {
        record.event.rcode?.let(::dnsRcodeLabel) ?: DnsDetailUnavailable
    } else {
        dnsStatusLabel(record)
    }

@Composable
private fun DnsFilterMenu(
    filter: DnsRecordFilter?,
    onFilterChange: (DnsRecordFilter?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val filterLabel = stringResource(R.string.monitor_dns_filter)
    MonitoringStatusMenu(
        label = if (filter == null) filterLabel else "$filterLabel · ${dnsFilterLabel(filter)}",
        expanded = expanded,
        onExpandedChange = { expanded = it },
    ) {
        MonitoringMenuGroupHeader(stringResource(R.string.monitor_dns_filter_types))
        DnsQueryTypeFilters.forEach { option ->
            AsteriskDropdownMenuItem(
                text = dnsFilterLabel(option),
                selected = option == filter,
                onClick = {
                    onFilterChange(option.takeUnless { it == filter })
                    expanded = false
                },
            )
        }
    }
}
