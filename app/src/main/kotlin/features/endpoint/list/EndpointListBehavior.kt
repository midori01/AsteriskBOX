// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.list

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.R
import app.modes.OutboundListLayoutAuto
import app.modes.OutboundListLayoutDouble
import app.modes.OutboundListLayoutMultiple
import app.modes.OutboundListLayoutSingle
import ui.icons.AsteriskIcons as Icons

internal const val EndpointListBaseBottomExtraDp = 12
internal const val EndpointGridSpacingDp = 10
internal const val EndpointCardHeightDp = 112

internal data class EndpointCardMenuIconOffsetDp(
    val x: Int,
    val y: Int,
)

internal fun endpointCardMenuIconOffsetDp(
    touchTargetDp: Int,
    iconSizeDp: Int,
): EndpointCardMenuIconOffsetDp {
    require(touchTargetDp >= iconSizeDp)
    val centeredInsetDp = (touchTargetDp - iconSizeDp) / 2
    return EndpointCardMenuIconOffsetDp(
        x = centeredInsetDp,
        y = -centeredInsetDp,
    )
}

internal fun resolveEndpointListColumns(
    layout: Int,
    isWideScreen: Boolean,
): Int = when (layout) {
    OutboundListLayoutSingle -> 1
    OutboundListLayoutDouble -> 2
    OutboundListLayoutMultiple -> 3
    OutboundListLayoutAuto -> if (isWideScreen) 3 else 2
    else -> if (isWideScreen) 3 else 2
}

internal fun Long?.toEndpointPingSortKey(): Long = when {
    this == null -> Long.MAX_VALUE
    this < 0L -> Long.MAX_VALUE - 1L
    else -> this
}

@Composable
internal fun endpointTypeTitle(type: String): String = stringResource(
    when (type) {
        "wireguard" -> R.string.endpoint_type_wireguard
        "tailscale" -> R.string.endpoint_type_tailscale
        "openconnect" -> R.string.endpoint_type_openconnect
        "openvpn-client" -> R.string.endpoint_type_openvpn_client
        "masque-client" -> R.string.endpoint_type_masque_client
        "ikev2-client" -> R.string.endpoint_type_ikev2_client
        else -> R.string.endpoint_editor_invalid
    },
)

@Composable
internal fun endpointTypeSummary(type: String): String = stringResource(
    when (type) {
        "wireguard" -> R.string.endpoint_type_wireguard_summary
        "tailscale" -> R.string.endpoint_type_tailscale_summary
        "openconnect" -> R.string.endpoint_type_openconnect_summary
        "openvpn-client" -> R.string.endpoint_type_openvpn_client_summary
        "masque-client" -> R.string.endpoint_type_masque_client_summary
        "ikev2-client" -> R.string.endpoint_type_ikev2_client_summary
        else -> R.string.endpoint_editor_invalid
    },
)

internal fun endpointTypeIcon(type: String): ImageVector = when (type) {
    "wireguard" -> Icons.Rounded.Lan
    "tailscale" -> Icons.Rounded.Hub
    "openconnect" -> Icons.Rounded.Security
    "openvpn-client" -> Icons.Rounded.VpnLock
    "masque-client" -> Icons.Rounded.Router
    "ikev2-client" -> Icons.Rounded.Lock
    else -> Icons.Rounded.Router
}
