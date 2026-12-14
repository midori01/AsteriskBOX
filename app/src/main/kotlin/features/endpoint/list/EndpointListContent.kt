// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.R
import app.SingBoxEndpointState
import features.endpoint.runtime.EndpointPingRuntimeState
import features.endpoint.share.EndpointShareAction
import sh.calvin.reorderable.ReorderableItem
import ui.components.TrackTopBarScroll
import ui.components.longPressReorderDragHandle
import ui.components.rememberAsteriskReorderableLazyGridState
import ui.components.verticalReorderScrollThresholdPadding
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun EndpointListContent(
    endpoints: List<EndpointListItem>,
    contentPadding: PaddingValues,
    dragScrollThresholdBottomPadding: Dp,
    hasQuery: Boolean,
    columns: Int,
    reorderEnabled: Boolean,
    pingState: EndpointPingRuntimeState,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onDragStarted: () -> Unit,
    onDragStopped: () -> Unit,
    onEdit: (SingBoxEndpointState) -> Unit,
    onShare: (SingBoxEndpointState, EndpointShareAction, String?) -> Unit,
    onPing: (SingBoxEndpointState) -> Unit,
    onDelete: (SingBoxEndpointState) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val reorderableState = rememberAsteriskReorderableLazyGridState(
        lazyGridState = gridState,
        itemCount = endpoints.size,
        scrollThresholdPadding = verticalReorderScrollThresholdPadding(
            contentPadding = contentPadding,
            bottomPadding = dragScrollThresholdBottomPadding,
        ),
        onMove = onMove,
    )
    TrackTopBarScroll { gridState.canScrollBackward }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(EndpointGridSpacing),
        horizontalArrangement = Arrangement.spacedBy(EndpointGridSpacing),
    ) {
        if (endpoints.isEmpty()) {
            item(
                key = "empty",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = EndpointEmptyStateMinHeight)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (hasQuery) Icons.Rounded.SearchOff else Icons.Rounded.VpnLock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        text = stringResource(
                            if (hasQuery) R.string.endpoint_search_empty else R.string.endpoint_empty,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    Text(
                        text = stringResource(
                            if (hasQuery) {
                                R.string.endpoint_search_empty_summary
                            } else {
                                R.string.endpoint_empty_summary
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        } else {
            gridItems(
                items = endpoints,
                key = EndpointListItem::id,
                contentType = { "endpoint" },
            ) { item ->
                val endpoint = item.endpoint
                ReorderableItem(
                    state = reorderableState.reorderableState,
                    key = endpoint.id,
                    enabled = reorderEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    animateItemModifier = Modifier.animateItem(),
                ) { isDragging ->
                    EndpointCard(
                        item = item,
                        compact = columns > 1,
                        pingState = pingState,
                        isDragging = isDragging && reorderEnabled,
                        onEdit = { onEdit(endpoint) },
                        onShare = { action, shareUrl -> onShare(endpoint, action, shareUrl) },
                        onPing = { onPing(endpoint) },
                        onDelete = { onDelete(endpoint) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .longPressReorderDragHandle(
                                scope = this,
                                enabled = reorderEnabled && endpoints.size > 1,
                                state = reorderableState,
                                onDragStarted = onDragStarted,
                                onDragStopped = onDragStopped,
                            ),
                    )
                }
            }
        }
    }
}

private val EndpointGridSpacing = EndpointGridSpacingDp.dp
private val EndpointEmptyStateMinHeight = 320.dp
