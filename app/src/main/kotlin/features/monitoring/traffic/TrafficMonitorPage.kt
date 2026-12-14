// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.traffic

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.LocalAppServices
import app.R
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringScaffold
import features.monitoring.MonitoringSectionCard
import features.monitoring.MonitoringValueRow
import features.monitoring.ObserveMonitoring
import ui.components.TrackTopBarScroll
import ui.isInDarkTheme
import ui.layout.LocalAdaptiveWindow
import ui.layout.pageReadableWidth
import ui.layout.rememberPageGutter
import utils.toReadableBytes

@Composable
internal fun TrafficMonitorPage(padding: PaddingValues) {
    val horizontalPadding = rememberPageGutter()
    val services = LocalAppServices.current
    val monitoring by services.monitoring.state.collectAsState()
    val traffic = monitoring.traffic
    ObserveMonitoring(MonitoringIntent.Traffic)

    MonitoringScaffold(
        title = stringResource(R.string.monitor_traffic_title),
        outerPadding = padding,
    ) { contentPadding ->
        val todayCard: @Composable () -> Unit = {
            MonitoringSectionCard(stringResource(R.string.monitor_traffic_today)) {
                Column {
                    MonitoringValueRow(
                        stringResource(R.string.monitor_traffic_total),
                        traffic.today.total.toReadableBytes(),
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_download),
                        traffic.today.download.toReadableBytes(),
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_upload),
                        traffic.today.upload.toReadableBytes(),
                    )
                }
            }
        }
        val sessionCard: @Composable () -> Unit = {
            MonitoringSectionCard(stringResource(R.string.monitor_traffic_session)) {
                val uptime = monitoring.resource.uptimeMillis
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        combinedBytes(traffic.sessionDownloadBytes, traffic.sessionUploadBytes),
                        style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_download),
                        traffic.sessionDownloadBytes?.toReadableBytes() ?: "—",
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_upload),
                        traffic.sessionUploadBytes?.toReadableBytes() ?: "—",
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_traffic_runtime),
                        uptime?.let { DateUtils.formatElapsedTime(it / 1_000L) } ?: "—",
                    )
                }
            }
        }
        val sevenDayCard: @Composable (Boolean) -> Unit = { showZeroValues ->
            SevenDayTrafficCard(traffic.dailyTotals, traffic.sevenDays, showZeroValues)
        }
        val thirtyDayCard: @Composable () -> Unit = {
            MonitoringSectionCard(stringResource(R.string.monitor_traffic_30_days)) {
                Column {
                    MonitoringValueRow(
                        stringResource(R.string.monitor_traffic_total),
                        traffic.thirtyDays.total.toReadableBytes(),
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_download),
                        traffic.thirtyDays.download.toReadableBytes(),
                    )
                    MonitoringValueRow(
                        stringResource(R.string.monitor_connections_upload),
                        traffic.thirtyDays.upload.toReadableBytes(),
                    )
                    Text(
                        stringResource(R.string.monitor_traffic_local_notice),
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        BoxWithConstraints(Modifier.pageReadableWidth(maxWidth = 1008.dp).fillMaxSize()) {
            val twoColumns = LocalAdaptiveWindow.current.supportsWideContent &&
                maxWidth - horizontalPadding * 2 >= 680.dp &&
                LocalDensity.current.fontScale <= 1.3f
            val listState = rememberLazyListState()
            TrackTopBarScroll { listState.canScrollBackward }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    end = horizontalPadding,
                    bottom = contentPadding.calculateBottomPadding() + 20.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (twoColumns) {
                    item("traffic-columns") {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                sessionCard()
                                sevenDayCard(false)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                todayCard()
                                thirtyDayCard()
                            }
                        }
                    }
                } else {
                    item("session") { sessionCard() }
                    item("today") { todayCard() }
                    item("week") { sevenDayCard(true) }
                    item("month") { thirtyDayCard() }
                }
            }
        }
    }
}

@Composable
private fun SevenDayTrafficCard(
    dailyTotals: Map<String, TrafficBytes>,
    total: TrafficBytes,
    showZeroValues: Boolean,
) {
    val today = localTrafficDay(System.currentTimeMillis())
    val days = localTrafficDaysEndingAt(today, 7)
    val values = days.map { day -> dailyTotals[day] ?: TrafficBytes() }
    val hasTraffic = values.any { it.total > 0L }
    // Same fixed pair as the dashboard download/upload badges, which avoid the dynamic primary on purpose.
    val dark = isInDarkTheme()
    val downloadColor = if (dark) Color(0xFF6BA2F2) else Color(0xFF2F7CF6)
    val uploadColor = if (dark) Color(0xFFF09A4F) else Color(0xFFF08A24)
    val guide = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    val chartDescription = stringResource(
        R.string.monitor_traffic_7_days_chart_description,
        total.total.toReadableBytes(),
        total.download.toReadableBytes(),
        total.upload.toReadableBytes(),
    )
    MonitoringSectionCard(stringResource(R.string.monitor_traffic_7_days)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                total.total.toReadableBytes(),
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
            )
            if (values.isNotEmpty() && (showZeroValues || hasTraffic)) {
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .semantics { contentDescription = chartDescription },
                ) {
                    val peak = maxOf(1L, values.maxOf { maxOf(it.download, it.upload) }).toFloat()
                    val groupWidth = size.width / values.size
                    val barWidth = minOf(groupWidth * 0.26f, 18.dp.toPx())
                    for (step in 1..4) {
                        val y = size.height * step / 4
                        drawLine(guide, Offset(0f, y), Offset(size.width, y))
                    }
                    fun bar(center: Float, bytes: Long, color: Color) {
                        if (bytes == 0L) return
                        val height = size.height * (bytes / peak)
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(center - barWidth / 2, size.height - height),
                            size = Size(barWidth, height),
                            cornerRadius = CornerRadius(minOf(barWidth, height) * 0.32f),
                        )
                    }
                    values.forEachIndexed { index, bytes ->
                        val center = groupWidth * (index + 0.5f)
                        bar(center - barWidth * 0.65f, bytes.download, downloadColor)
                        bar(center + barWidth * 0.65f, bytes.upload, uploadColor)
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compact = maxWidth < 270.dp * LocalDensity.current.fontScale
                    Row(Modifier.fillMaxWidth()) {
                        days.forEach { day ->
                            Text(
                                text = day.takeLast(if (compact) 2 else 5),
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.End),
                ) {
                    TrafficLegend(downloadColor, stringResource(R.string.monitor_connections_download))
                    TrafficLegend(uploadColor, stringResource(R.string.monitor_connections_upload))
                }
            }
        }
    }
}

@Composable
private fun TrafficLegend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.height(3.dp).widthIn(min = 20.dp, max = 20.dp)) {
            drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), size.height, cap = StrokeCap.Round)
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

private fun combinedBytes(download: Long?, upload: Long?): String {
    if (download == null && upload == null) return "—"
    val safeDownload = download?.coerceAtLeast(0L) ?: 0L
    val safeUpload = upload?.coerceAtLeast(0L) ?: 0L
    val total = if (Long.MAX_VALUE - safeDownload < safeUpload) Long.MAX_VALUE else safeDownload + safeUpload
    return total.toReadableBytes()
}
