// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.R
import features.endpoint.runtime.EndpointPingRuntimeState
import features.endpoint.share.EndpointShareAction
import features.endpoint.share.endpointShareActions
import features.endpoint.share.wireGuardShareUrl
import features.singbox.displaySingBoxProtocolName
import ui.components.AsteriskExpressiveCard
import ui.components.AsteriskInfoChip
import ui.components.animateDraggedCardLift
import ui.components.draggedCardLift
import ui.isInDarkTheme
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.icons.AsteriskIcons as Icons

private enum class EndpointCardMenuLevel {
    MAIN,
    SHARE,
}

@Composable
internal fun EndpointCard(
    item: EndpointListItem,
    compact: Boolean,
    pingState: EndpointPingRuntimeState,
    isDragging: Boolean,
    onEdit: () -> Unit,
    onShare: (EndpointShareAction, String?) -> Unit,
    onPing: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val endpoint = item.endpoint
    val pinging = endpoint.id in pingState.runningIds
    val shareUrl = remember(endpoint.type, endpoint.json, endpoint.remarks) {
        if (endpoint.type == "wireguard") {
            wireGuardShareUrl(endpoint.json, endpoint.remarks)
        } else {
            null
        }
    }
    val containerColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = AsteriskMotion.effects(),
        label = "endpoint-card-color",
    )
    val lift = animateDraggedCardLift(isDragging, label = "endpoint-drag")
    AsteriskExpressiveCard(
        onClick = onEdit,
        modifier = modifier
            .fillMaxWidth()
            .height(if (compact) EndpointCompactCardHeight else EndpointCardHeight)
            .draggedCardLift(lift, cornerRadius = AsteriskShapeTokens.PageCardRadius),
        containerColor = containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(EndpointCardPadding),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f).padding(top = 2.dp)) {
                    Text(
                        text = endpoint.remarks.ifBlank { endpointTypeTitle(endpoint.type) },
                        style = if (compact) {
                            MaterialTheme.typography.titleSmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                            )
                        } else {
                            MaterialTheme.typography.titleMedium
                        },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (compact) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.endpointSummary?.takeUnless { compact }?.let { summary ->
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                EndpointCardMenu(
                    pingHost = item.pingHost,
                    pinging = pinging,
                    shareUrl = shareUrl,
                    onEdit = onEdit,
                    onShare = onShare,
                    onPing = onPing,
                    onDelete = onDelete,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(28.dp).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AsteriskInfoChip(
                    text = endpoint.type.displaySingBoxProtocolName(compact = compact),
                    modifier = Modifier.weight(1f, fill = false),
                    textStyle = if (compact) {
                        MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        )
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                )
                EndpointPingStatus(item.pingLatencyMillis(pingState), pinging)
            }
        }
    }
}

@Composable
private fun EndpointCardMenu(
    pingHost: String?,
    pinging: Boolean,
    shareUrl: String?,
    onEdit: () -> Unit,
    onShare: (EndpointShareAction, String?) -> Unit,
    onPing: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(EndpointCardMenuLevel.MAIN) }
    val dismissMenu = {
        menuExpanded = false
        level = EndpointCardMenuLevel.MAIN
    }
    val menuSpatialMotion = AsteriskMotion.fastSpatial<IntOffset>()
    val menuSizeMotion = AsteriskMotion.fastSpatial<IntSize>()
    val menuEffectsMotion = AsteriskMotion.fastEffects<Float>()
    Box(
        modifier = Modifier.offset(
            x = EndpointCardMenuIconOffset.x.dp,
            y = EndpointCardMenuIconOffset.y.dp,
        ),
    ) {
        IconButton(onClick = { menuExpanded = true }) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.common_more),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = dismissMenu,
            modifier = Modifier.width(EndpointCardMenuWidth),
        ) {
            AnimatedContent(
                targetState = level,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = AsteriskMotion.horizontalSlideFade(
                    spatialSpec = menuSpatialMotion,
                    effectsSpec = menuEffectsMotion,
                    sizeSpec = menuSizeMotion,
                ) {
                    if (targetState == EndpointCardMenuLevel.MAIN) -1 else 1
                },
                contentAlignment = Alignment.TopStart,
                label = "endpoint-card-menu-level",
            ) { currentLevel ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (currentLevel) {
                        EndpointCardMenuLevel.MAIN -> {
                            EndpointMenuItem(
                                text = listOfNotNull(stringResource(R.string.outbound_ping), pingHost).joinToString(" · "),
                                icon = Icons.Rounded.Speed,
                                enabled = pingHost != null && !pinging,
                                onClick = {
                                    dismissMenu()
                                    onPing()
                                },
                            )
                            HorizontalDivider()
                            EndpointMenuItem(
                                text = stringResource(R.string.common_edit),
                                icon = Icons.Rounded.Edit,
                                onClick = {
                                    dismissMenu()
                                    onEdit()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_share)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Link, contentDescription = null)
                                },
                                trailingIcon = {
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                                },
                                onClick = { level = EndpointCardMenuLevel.SHARE },
                            )
                            EndpointMenuItem(
                                text = stringResource(R.string.common_delete),
                                icon = Icons.Rounded.Delete,
                                onClick = {
                                    dismissMenu()
                                    onDelete()
                                },
                            )
                        }

                        EndpointCardMenuLevel.SHARE -> {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.common_share)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                                },
                                onClick = { level = EndpointCardMenuLevel.MAIN },
                            )
                            HorizontalDivider()
                            endpointShareActions(shareUrl).forEach { action ->
                                val label = when (action) {
                                    EndpointShareAction.QR_CODE -> R.string.outbound_share_qr
                                    EndpointShareAction.URL -> R.string.outbound_share_url
                                    EndpointShareAction.QR_JSON -> R.string.endpoint_share_qr_json
                                    EndpointShareAction.JSON -> R.string.outbound_share_json
                                }
                                val icon = when (action) {
                                    EndpointShareAction.QR_CODE -> Icons.Rounded.QrCodeScanner
                                    EndpointShareAction.URL -> Icons.Rounded.Link
                                    EndpointShareAction.QR_JSON -> Icons.Rounded.QrCodeScanner
                                    EndpointShareAction.JSON -> Icons.Rounded.ContentCopy
                                }
                                EndpointMenuItem(
                                    text = stringResource(label),
                                    icon = icon,
                                    onClick = {
                                        dismissMenu()
                                        onShare(action, shareUrl)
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
private fun EndpointPingStatus(
    latencyMillis: Long?,
    pinging: Boolean,
) {
    if (pinging) {
        val description = stringResource(R.string.outbound_ping_running)
        CircularProgressIndicator(
            modifier = Modifier
                .size(18.dp)
                .semantics { contentDescription = description },
            strokeWidth = 2.dp,
        )
        return
    }
    latencyMillis ?: return
    Text(
        text = if (latencyMillis >= 0L) {
            stringResource(R.string.outbound_ping_latency, latencyMillis)
        } else {
            stringResource(R.string.outbound_ping_failed)
        },
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = endpointPingColor(latencyMillis),
        maxLines = 1,
    )
}

@Composable
private fun endpointPingColor(latencyMillis: Long): Color {
    val darkTheme = isInDarkTheme()
    return when {
        latencyMillis < 0L -> if (darkTheme) Color(0xFFF12522) else Color(0xFFE94634)
        latencyMillis < 100L -> if (darkTheme) Color(0xFF6BD58A) else Color(0xFF128A3C)
        latencyMillis < 200L -> if (darkTheme) Color(0xFFFFC857) else Color(0xFFD18A00)
        latencyMillis < 300L -> if (darkTheme) Color(0xFFFF9B63) else Color(0xFFE06400)
        else -> if (darkTheme) Color(0xFFF12522) else Color(0xFFE94634)
    }
}

private val EndpointCardMenuWidth = 224.dp
private val EndpointCardHeight = EndpointCardHeightDp.dp
private val EndpointCompactCardHeight = 100.dp
private val EndpointCardPadding =
    PaddingValues(start = 10.dp, top = 14.dp, end = 10.dp, bottom = 10.dp)
private val EndpointCardMenuIconOffset = endpointCardMenuIconOffsetDp(
    touchTargetDp = 48,
    iconSizeDp = 24,
)
