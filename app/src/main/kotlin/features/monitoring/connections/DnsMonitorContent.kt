// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.connections

import android.os.Build
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.LocalAppServices
import app.R
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.MonitoringDnsSummary
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringMenuGroupHeader
import features.monitoring.MonitoringPauseButton
import features.monitoring.MonitoringStatusMenu
import features.monitoring.ObserveMonitoring
import features.monitoring.dns.DnsQueryTypeFilters
import features.monitoring.dns.DnsRecord
import features.monitoring.dns.DnsRecordFilter
import features.monitoring.dns.DnsSourceFilters
import features.monitoring.dns.DnsStatusFilters
import features.monitoring.dns.dnsRcodeLabel
import features.monitoring.dns.dnsStatusLabel
import features.monitoring.dns.filterDnsRecords
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.clipboard.setPlainText
import ui.components.AsteriskDropdownMenuItem
import ui.components.AsteriskInfoChip
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun DnsMonitorContent(
    contentPadding: PaddingValues,
    query: String = "",
    onDomainClick: (String) -> Unit,
) {
    ObserveMonitoring(MonitoringIntent.Dns)
    val live by LocalAppServices.current.monitoring.dns.collectAsStateWithLifecycle()
    var paused by remember { mutableStateOf<MonitoringDnsSummary?>(null) }
    val summary = paused ?: live
    val records = summary.records
    var filters by rememberSaveable { mutableStateOf(arrayListOf<DnsRecordFilter>()) }
    var slowestFirst by rememberSaveable { mutableStateOf(false) }
    val visibleRecords = if (filters.isEmpty() && query.isBlank() && !slowestFirst) {
        remember(records) { records.asReversed() }
    } else key(filters, query, slowestFirst) {
        val selected = filters
        val byDelay = slowestFirst
        produceState<List<DnsRecord>?>(null, records) {
            value = withContext(Dispatchers.Default) { filterDnsRecords(records, selected, byDelay, query) }
        }.value
    }
    val listState = key(filters, query, slowestFirst) { rememberLazyListState() }
    val locale = LocalLocale.current.platformLocale
    val listTimeFormat = remember(locale) { SimpleDateFormat("HH:mm:ss", locale) }
    val detailTimeFormat = remember(locale) { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", locale) }
    var detailRecord by remember(filters, query) { mutableStateOf<DnsRecord?>(null) }

    MonitoringRecordList(
        state = listState,
        contentPadding = contentPadding,
        selection = detailRecord,
        title = stringResource(R.string.monitor_dns_detail_title),
        selectionKey = DnsRecord::id,
        onDismiss = { detailRecord = null },
        details = { record ->
            DnsDetailContent(record, detailTimeFormat) {
                detailRecord = null
                onDomainClick(record.domain.trimEnd('.'))
            }
        },
    ) {
        item("dns-summary") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.monitor_dns_count),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AsteriskInfoChip(text = visibleRecords?.size?.toString() ?: DnsDetailUnavailable)
                Box(Modifier.weight(1f, fill = false).widthIn(max = 148.dp * LocalDensity.current.fontScale)) {
                    DnsFilterMenu(
                        filters = filters,
                        onFilterChange = { filters = ArrayList(it) },
                        slowestFirst = slowestFirst,
                        onSortChange = { slowestFirst = it },
                    )
                }
                MonitoringPauseButton(
                    paused = paused != null,
                    contentDescription = stringResource(
                        if (paused != null) R.string.monitor_dns_resume else R.string.monitor_dns_pause,
                    ),
                    onClick = { paused = live.takeIf { paused == null } },
                )
            }
        }
        when (summary.status) {
            ConnectionMonitorStatus.ServiceStopped -> {
                item("dns-stopped") { StatusCard(stringResource(R.string.monitor_service_not_enabled)) }
                return@MonitoringRecordList
            }
            ConnectionMonitorStatus.Loading -> {
                item("dns-loading") { StatusCard(stringResource(R.string.monitor_loading), loading = true) }
                return@MonitoringRecordList
            }
            ConnectionMonitorStatus.Error -> if (records.isEmpty()) {
                item("dns-error") {
                    StatusCard(stringResource(R.string.monitor_data_unavailable))
                }
                return@MonitoringRecordList
            }
            ConnectionMonitorStatus.Available -> Unit
        }
        if (summary.status == ConnectionMonitorStatus.Error) {
            item("dns-stale") { StatusCard(stringResource(R.string.monitor_data_stale)) }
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
            else -> itemsIndexed(
                visibleRecords,
                key = { _, record -> record.id },
            ) { index, record ->
                DnsRecordCard(
                    record = record,
                    timeFormat = listTimeFormat,
                    first = index == 0,
                    last = index == visibleRecords.lastIndex,
                    selected = detailRecord?.id == record.id,
                    onDetail = { detailRecord = record.takeUnless { it.id == detailRecord?.id } },
                )
            }
        }
    }
}

@Composable
private fun DnsDetailContent(
    record: DnsRecord,
    timeFormat: SimpleDateFormat,
    onDomainClick: () -> Unit,
) {
    MonitoringDetailRow(
        label = stringResource(R.string.monitor_dns_detail_time),
        value = timeFormat.format(Date(record.timestampMillis)),
    )
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val notifier = LocalAppServices.current.tipNotifier
    val copied = stringResource(R.string.common_copied)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.monitor_dns_detail_domain),
            modifier = Modifier.widthIn(min = 112.dp).padding(top = 12.dp, bottom = 12.dp, end = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .offset(x = 5.dp)
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .combinedClickable(
                    onClickLabel = stringResource(R.string.monitor_dns_view_connections),
                    onClick = onDomainClick,
                    onLongClickLabel = stringResource(R.string.monitor_copy_value),
                    onLongClick = {
                        scope.launch {
                            clipboard.setPlainText(record.domain)
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) notifier.show(copied)
                        }
                    },
                )
                .padding(start = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                record.domain,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
    record.recordType?.let {
        MonitoringDetailRow(stringResource(R.string.monitor_dns_detail_type), it)
    }
    val source = when (record.source) {
        "fakeip" -> R.string.monitor_dns_fake_ip
        "local", "hosts" -> R.string.monitor_dns_local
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
        val answers = remember(record) { record.event.answers.joinToString("\n") { it.data } }
        MonitoringDetailRow(
            stringResource(R.string.monitor_dns_detail_answers),
            answers,
        )
    }
}

private const val DnsDetailUnavailable = "—"

@Composable
private fun DnsRecordCard(
    record: DnsRecord,
    timeFormat: SimpleDateFormat,
    first: Boolean,
    last: Boolean,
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
        if (record.cached) stringResource(R.string.monitor_dns_cached) else null,
        timeFormat.format(Date(record.timestampMillis)),
    ).joinToString(" · ")
    val metadataStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    val colors = MaterialTheme.colorScheme

    MonitoringRecordCard(first, last, selected, onDetail) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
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
                        style = MaterialTheme.typography.bodyMedium,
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
    DnsRecordFilter.Answered -> stringResource(R.string.monitor_dns_answered)
    DnsRecordFilter.Failed -> stringResource(R.string.monitor_dns_failed)
    DnsRecordFilter.Timeout -> stringResource(R.string.monitor_dns_timeout)
    DnsRecordFilter.Cached -> stringResource(R.string.monitor_dns_cached)
    DnsRecordFilter.Upstream -> stringResource(R.string.monitor_dns_upstream)
    DnsRecordFilter.FakeIp -> stringResource(R.string.monitor_dns_fake_ip)
    DnsRecordFilter.Local -> stringResource(R.string.monitor_dns_local)
    DnsRecordFilter.A -> "A"
    DnsRecordFilter.AAAA -> "AAAA"
    DnsRecordFilter.HttpsOrSvcb -> stringResource(R.string.monitor_dns_filter_https)
}

@Composable
private fun dnsResultLabel(record: DnsRecord): String =
    record.event.rcode?.takeIf { it != 0 }?.let(::dnsRcodeLabel) ?: dnsStatusLabel(record)

@Composable
private fun DnsFilterMenu(
    filters: List<DnsRecordFilter>,
    onFilterChange: (List<DnsRecordFilter>) -> Unit,
    slowestFirst: Boolean,
    onSortChange: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val filterLabel = stringResource(R.string.monitor_dns_filter)
    val delayLabel = stringResource(R.string.monitor_dns_slowest)
    val label = when {
        filters.size > 1 -> "$filterLabel · ${filters.size}"
        filters.size == 1 -> dnsFilterLabel(filters.first())
        slowestFirst -> delayLabel
        else -> filterLabel
    }
    MonitoringStatusMenu(
        label = label,
        expanded = expanded,
        onExpandedChange = { expanded = it },
    ) {
        MonitoringMenuGroupHeader(stringResource(R.string.monitor_connections_menu_sort))
        listOf(false, true).forEach { byDelay ->
            AsteriskDropdownMenuItem(
                text = if (byDelay) delayLabel else stringResource(R.string.home_requests_sort_newest),
                selected = byDelay == slowestFirst,
                onClick = {
                    onSortChange(byDelay)
                    expanded = false
                },
            )
        }
        AsteriskDropdownMenuItem(
            text = stringResource(R.string.monitor_dns_filter_clear),
            selected = false,
            enabled = filters.isNotEmpty(),
            onClick = {
                onFilterChange(emptyList())
                expanded = false
            },
        )
        listOf(
            R.string.monitor_dns_detail_status to DnsStatusFilters,
            R.string.monitor_dns_detail_answer_source to DnsSourceFilters,
            R.string.monitor_dns_filter_types to DnsQueryTypeFilters,
        ).forEach { (title, options) ->
            MonitoringMenuGroupHeader(stringResource(title))
            options.forEach { option ->
                AsteriskDropdownMenuItem(
                    text = dnsFilterLabel(option),
                    selected = option in filters,
                    onClick = {
                        val remaining = filters.filterNot { it in options }
                        onFilterChange(if (option in filters) remaining else remaining + option)
                    },
                )
            }
        }
    }
}
