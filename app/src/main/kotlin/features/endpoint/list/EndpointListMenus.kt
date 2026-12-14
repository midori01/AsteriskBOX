// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.R
import app.modes.OutboundListLayoutAuto
import app.modes.OutboundListLayoutDouble
import app.modes.OutboundListLayoutMultiple
import app.modes.OutboundListLayoutSingle
import app.modes.OutboundListSortDefault
import app.modes.OutboundListSortLatency
import app.modes.OutboundListSortName
import app.modes.OutboundListSortType
import ui.components.AsteriskDropdownMenuItem
import ui.theme.AsteriskMotion
import ui.icons.AsteriskIcons as Icons

private enum class EndpointOptionsMenuLevel {
    MAIN,
    LAYOUT,
    SORT,
    DELETE,
}

@Composable
internal fun EndpointOptionsMenu(
    layout: Int,
    sort: Int,
    pingRunning: Boolean,
    onPing: () -> Unit,
    onLayoutChange: (Int) -> Unit,
    onSortChange: (Int) -> Unit,
    toolsEnabled: Boolean,
    onCopyAll: () -> Unit,
    onExportFile: () -> Unit,
    onDeleteEndpoints: (EndpointBatchDeleteAction) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var level by rememberSaveable { mutableStateOf(EndpointOptionsMenuLevel.MAIN) }
    val dismissMenu = {
        expanded = false
        level = EndpointOptionsMenuLevel.MAIN
    }
    val layoutLabel = stringResource(
        when (layout) {
            OutboundListLayoutSingle -> R.string.outbound_option_layout_single
            OutboundListLayoutDouble -> R.string.outbound_option_layout_double
            OutboundListLayoutMultiple -> R.string.outbound_option_layout_multiple
            else -> R.string.outbound_option_layout_auto
        },
    )
    val sortLabel = stringResource(
        when (sort) {
            OutboundListSortName -> R.string.outbound_sort_remarks
            OutboundListSortLatency -> R.string.outbound_sort_latency
            OutboundListSortType -> R.string.outbound_sort_type
            else -> R.string.outbound_sort_original
        },
    )
    val menuSpatialMotion = AsteriskMotion.fastSpatial<IntOffset>()
    val menuSizeMotion = AsteriskMotion.fastSpatial<IntSize>()
    val menuEffectsMotion = AsteriskMotion.fastEffects<Float>()
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.common_more_actions))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = dismissMenu,
            modifier = Modifier.width(EndpointOptionsMenuWidth),
        ) {
            AnimatedContent(
                targetState = level,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = AsteriskMotion.horizontalSlideFade(
                    spatialSpec = menuSpatialMotion,
                    effectsSpec = menuEffectsMotion,
                    sizeSpec = menuSizeMotion,
                ) {
                    if (targetState == EndpointOptionsMenuLevel.MAIN) -1 else 1
                },
                contentAlignment = Alignment.TopStart,
                label = "endpoint-options-level",
            ) { currentLevel ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (currentLevel) {
                        EndpointOptionsMenuLevel.MAIN -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.endpoint_ping_all)) },
                                leadingIcon = {
                                    if (pingRunning) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Speed, contentDescription = null)
                                    }
                                },
                                enabled = !pingRunning,
                                onClick = {
                                    dismissMenu()
                                    onPing()
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(stringResource(R.string.outbound_option_layout))
                                        Text(
                                            layoutLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ViewModule, contentDescription = null)
                                },
                                trailingIcon = {
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                                },
                                onClick = { level = EndpointOptionsMenuLevel.LAYOUT },
                            )
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(stringResource(R.string.outbound_sort))
                                        Text(
                                            sortLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null)
                                },
                                trailingIcon = {
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                                },
                                onClick = { level = EndpointOptionsMenuLevel.SORT },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.endpoint_copy_all)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                },
                                enabled = toolsEnabled,
                                onClick = {
                                    dismissMenu()
                                    onCopyAll()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.endpoint_export_file)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.FileUpload, contentDescription = null)
                                },
                                enabled = toolsEnabled,
                                onClick = {
                                    dismissMenu()
                                    onExportFile()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.endpoint_delete_endpoints)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Delete, contentDescription = null)
                                },
                                trailingIcon = {
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                                },
                                enabled = toolsEnabled,
                                onClick = { level = EndpointOptionsMenuLevel.DELETE },
                            )
                        }

                        EndpointOptionsMenuLevel.DELETE -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.endpoint_delete_endpoints)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                                },
                                onClick = { level = EndpointOptionsMenuLevel.MAIN },
                            )
                            HorizontalDivider()
                            EndpointBatchDeleteAction.entries.forEach { action ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(action.titleResource)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = when (action) {
                                                EndpointBatchDeleteAction.DUPLICATES -> Icons.Rounded.ContentCopy
                                                EndpointBatchDeleteAction.INVALID -> Icons.Rounded.ErrorOutline
                                                EndpointBatchDeleteAction.ALL -> Icons.Rounded.Delete
                                            },
                                            contentDescription = null,
                                        )
                                    },
                                    enabled = toolsEnabled,
                                    onClick = {
                                        dismissMenu()
                                        onDeleteEndpoints(action)
                                    },
                                )
                            }
                        }

                        EndpointOptionsMenuLevel.LAYOUT -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.outbound_option_layout)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                                },
                                onClick = { level = EndpointOptionsMenuLevel.MAIN },
                            )
                            HorizontalDivider()
                            listOf(
                                OutboundListLayoutAuto to R.string.outbound_option_layout_auto,
                                OutboundListLayoutSingle to R.string.outbound_option_layout_single,
                                OutboundListLayoutDouble to R.string.outbound_option_layout_double,
                                OutboundListLayoutMultiple to R.string.outbound_option_layout_multiple,
                            ).forEach { (value, label) ->
                                AsteriskDropdownMenuItem(
                                    text = stringResource(label),
                                    selected = layout == value,
                                    onClick = {
                                        dismissMenu()
                                        onLayoutChange(value)
                                    },
                                )
                            }
                        }

                        EndpointOptionsMenuLevel.SORT -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.outbound_sort)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                                },
                                onClick = { level = EndpointOptionsMenuLevel.MAIN },
                            )
                            HorizontalDivider()
                            listOf(
                                OutboundListSortDefault to R.string.outbound_sort_original,
                                OutboundListSortName to R.string.outbound_sort_remarks,
                                OutboundListSortLatency to R.string.outbound_sort_latency,
                                OutboundListSortType to R.string.outbound_sort_type,
                            ).forEach { (value, label) ->
                                AsteriskDropdownMenuItem(
                                    text = stringResource(label),
                                    selected = sort == value,
                                    onClick = {
                                        dismissMenu()
                                        onSortChange(value)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun EndpointMenuItem(
    text: String,
    icon: ImageVector?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = {
            if (icon == null) {
                Spacer(Modifier.size(24.dp))
            } else {
                Icon(icon, contentDescription = null)
            }
        },
        enabled = enabled,
        onClick = onClick,
    )
}

private val EndpointOptionsMenuWidth = 224.dp
