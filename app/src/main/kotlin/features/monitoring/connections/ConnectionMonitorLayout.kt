// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.connections

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.R
import ui.components.AsteriskExpressiveCard
import ui.components.AsteriskModalBottomSheet
import ui.components.sheetBottomInsetPadding
import ui.components.TrackTopBarScroll
import features.monitoring.MonitoringValueRow
import ui.icons.AsteriskIcons as Icons
import ui.layout.LocalAdaptiveWindow
import ui.layout.pageListPadding
import ui.theme.AsteriskShapeTokens
import ui.layout.pageReadableWidth
import ui.theme.AsteriskMotion
import ui.theme.asteriskSurfaceStyle

internal val ConnectionMonitorContentMaxWidth = 960.dp
private val ConnectionMonitorPageMaxWidth = 1260.dp

@Composable
internal fun <T : Any> ConnectionMonitorLayout(
    contentPadding: PaddingValues,
    selection: T?,
    title: String,
    onDismiss: () -> Unit,
    selectionKey: (T) -> Any,
    list: @Composable (Modifier) -> Unit,
    details: @Composable (T) -> Unit,
) {
    BoxWithConstraints(Modifier.pageReadableWidth(ConnectionMonitorPageMaxWidth).fillMaxSize()) {
        val split = LocalAdaptiveWindow.current.supportsWideContent &&
            maxWidth >= 760.dp && LocalDensity.current.fontScale <= 1.3f
        val detailsWidth = (maxWidth * 0.43f).coerceAtMost(520.dp)
        val spatial = AsteriskMotion.fastSpatial<IntSize>()
        val effects = AsteriskMotion.fastEffects<Float>()
        val padding = pageListPadding(contentPadding, bottomExtra = 20.dp)
        val endPadding = padding.calculateEndPadding(LocalLayoutDirection.current)
        if (split) {
            BackHandler(enabled = selection != null, onBack = onDismiss)
        } else {
            MonitoringDetailsSheet(selection, selectionKey, title, onDismiss, details)
        }
        Row(Modifier.fillMaxSize()) {
            list(Modifier.weight(1f).fillMaxHeight())
            AnimatedContent(
                targetState = selection.takeIf { split },
                contentKey = { it != null },
                contentAlignment = Alignment.CenterEnd,
                transitionSpec = {
                    ((expandHorizontally(spatial, expandFrom = Alignment.End) + fadeIn(effects)) togetherWith
                        (shrinkHorizontally(spatial, shrinkTowards = Alignment.End) + fadeOut(effects))).using(null)
                },
                label = "monitorDetails",
            ) { item ->
                if (item != null) {
                    val scrollState = key(selectionKey(item)) { rememberScrollState() }
                    Column(
                        modifier = Modifier.width(detailsWidth).fillMaxHeight()
                            .padding(
                                top = padding.calculateTopPadding(),
                                bottom = padding.calculateBottomPadding(),
                                end = endPadding,
                            )
                            .verticalScroll(scrollState),
                    ) {
                        AsteriskExpressiveCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, top = 8.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                                IconButton(onClick = onDismiss) {
                                    Icon(Icons.Rounded.Close, stringResource(R.string.common_close))
                                }
                            }
                            MonitoringDetailContent { details(item) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T : Any> MonitoringRecordList(
    state: LazyListState,
    contentPadding: PaddingValues,
    selection: T?,
    title: String,
    onDismiss: () -> Unit,
    selectionKey: (T) -> Any,
    details: @Composable (T) -> Unit,
    content: LazyListScope.() -> Unit,
) {
    ConnectionMonitorLayout(
        contentPadding = contentPadding,
        selection = selection,
        title = title,
        onDismiss = onDismiss,
        selectionKey = selectionKey,
        list = { modifier ->
            val padding = pageListPadding(contentPadding, bottomExtra = 20.dp)
            val layoutDirection = LocalLayoutDirection.current
            val listWidth = ConnectionMonitorContentMaxWidth +
                padding.calculateStartPadding(layoutDirection) + padding.calculateEndPadding(layoutDirection)
            TrackTopBarScroll { state.canScrollBackward }
            LazyColumn(
                modifier = modifier.pageReadableWidth(listWidth),
                state = state,
                contentPadding = padding,
                content = content,
            )
        },
        details = details,
    )
}

@Composable
internal fun MonitoringRecordCard(
    first: Boolean,
    last: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dividerStart: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val top = if (first) AsteriskShapeTokens.InnerContainerRadius else 0.dp
    val bottom = if (last) AsteriskShapeTokens.InnerContainerRadius else 0.dp
    val style = asteriskSurfaceStyle()
    val border = style.cardBorder
    val outline = if (border == null) Modifier else Modifier.drawWithCache {
        val width = border.width.toPx()
        val radius = AsteriskShapeTokens.InnerContainerRadius.toPx()
        val above = if (first) 0f else radius + width
        val below = if (last) 0f else radius + width
        val origin = Offset(width / 2, width / 2 - above)
        val bounds = Size(size.width - width, size.height - width + above + below)
        val corner = CornerRadius(radius - width / 2)
        val stroke = Stroke(width)
        onDrawWithContent {
            drawContent()
            clipRect {
                drawRoundRect(border.brush, origin, bounds, corner, style = stroke)
            }
        }
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().then(outline).semantics { this.selected = selected },
        shape = RoundedCornerShape(top, top, bottom, bottom),
        colors = CardDefaults.cardColors(
            containerColor = style.cardColor(selected, if (selected) colors.primaryContainer else colors.surfaceContainerLow),
        ),
    ) {
        content()
        if (!last) {
            HorizontalDivider(
                modifier = Modifier.padding(start = dividerStart, end = 16.dp),
                thickness = 0.5.dp,
                color = colors.outlineVariant.copy(alpha = 0.22f),
            )
        }
    }
}

@Composable
private fun <T : Any> MonitoringDetailsSheet(
    selection: T?,
    selectionKey: (T) -> Any,
    title: String,
    onDismiss: () -> Unit,
    details: @Composable (T) -> Unit,
) {
    AsteriskModalBottomSheet(
        show = selection != null,
        onDismissRequest = onDismiss,
        foldedDismissGestures = true,
        title = title,
    ) {
        // The sheet content stays composed until the hide animation finishes.
        var lastSelection by remember { mutableStateOf(selection) }
        if (selection != null) SideEffect { lastSelection = selection }
        (selection ?: lastSelection)?.let { item ->
            val scrollState = key(selectionKey(item)) { rememberScrollState() }
            MonitoringDetailContent(
                modifier = Modifier
                    .verticalScroll(scrollState)
                    .sheetBottomInsetPadding(),
            ) { details(item) }
        }
    }
}

@Composable
private fun MonitoringDetailContent(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

@Composable
internal fun MonitoringDetailRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    address: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (value.isBlank()) return
    MonitoringValueRow(
        label = label,
        value = value,
        modifier = modifier,
        monospace = address,
        valueMaxLines = Int.MAX_VALUE,
        trailing = trailing,
    )
}
