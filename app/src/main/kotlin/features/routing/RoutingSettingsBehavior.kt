// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.routing

import app.AppState

internal data class RoutingSettingsDraft(
    val routeAutoDetectInterface: Boolean = false,
    val routeOverrideAndroidVpn: Boolean = false,
    val routeFindProcess: Boolean = true,
)

internal fun AppState.toRoutingSettingsDraft(): RoutingSettingsDraft =
    RoutingSettingsDraft(
        routeAutoDetectInterface = routeAutoDetectInterface,
        routeOverrideAndroidVpn = routeOverrideAndroidVpn,
        routeFindProcess = routeFindProcess,
    )

internal fun AppState.withRoutingSettings(draft: RoutingSettingsDraft): AppState {
    return copy(
        routeAutoDetectInterface = draft.routeAutoDetectInterface,
        routeOverrideAndroidVpn = draft.routeOverrideAndroidVpn,
        routeFindProcess = draft.routeFindProcess,
    )
}
