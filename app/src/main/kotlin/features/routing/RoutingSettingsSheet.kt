// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.routing

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import features.settings.SettingsActionRow
import features.settings.SettingsSectionCard
import features.settings.SettingsSwitchRow
import features.settings.sheets.SettingsSheetContent
import app.R
import ui.components.AsteriskCancelButton
import ui.components.AsteriskModalBottomSheet
import ui.components.AsteriskSaveButton
import ui.components.singBoxOptionLabel
import ui.icons.AsteriskIcons as Icons

@Composable
internal fun RoutingSettingsEntryCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSectionCard(
        modifier = modifier,
        bottomPadding = 0.dp,
    ) {
        SettingsActionRow(
            title = stringResource(R.string.routing_settings_title),
            summary = stringResource(R.string.routing_settings_summary),
            icon = Icons.Rounded.Tune,
            onClick = onClick,
        )
    }
}

@Composable
internal fun RoutingSettingsSheet(
    show: Boolean,
    initialDraft: RoutingSettingsDraft,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (RoutingSettingsDraft) -> Unit,
) {
    var draft by remember { mutableStateOf(initialDraft) }
    LaunchedEffect(show) {
        if (show) draft = initialDraft
    }

    AsteriskModalBottomSheet(
        show = show,
        onDismissRequest = onDismiss,
        title = stringResource(R.string.routing_settings_title),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismiss,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = !saving,
                onClick = { onSave(draft) },
            )
        },
    ) {
        SettingsSheetContent {
            RoutingSettingsSectionTitle(
                stringResource(R.string.routing_settings_section_interface),
            )
            SettingsSectionCard(
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                SettingsSwitchRow(
                    title = routingSettingLabel(
                        R.string.routing_settings_auto_detect_interface,
                        "auto_detect_interface",
                    ),
                    summary = stringResource(
                        R.string.routing_settings_auto_detect_interface_summary,
                    ),
                    icon = Icons.Rounded.SettingsInputComponent,
                    checked = draft.routeAutoDetectInterface,
                    onCheckedChange = { checked ->
                        draft = draft.copy(routeAutoDetectInterface = checked)
                    },
                )
                SettingsSwitchRow(
                    title = routingSettingLabel(
                        R.string.routing_settings_override_android_vpn,
                        "override_android_vpn",
                    ),
                    summary = stringResource(
                        R.string.routing_settings_override_android_vpn_summary,
                    ),
                    icon = Icons.Rounded.VpnLock,
                    checked = draft.routeOverrideAndroidVpn,
                    enabled = draft.routeAutoDetectInterface,
                    onCheckedChange = { checked ->
                        draft = draft.copy(routeOverrideAndroidVpn = checked)
                    },
                )
            }

            RoutingSettingsSectionTitle(
                stringResource(R.string.routing_settings_section_diagnostics),
            )
            SettingsSectionCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                bottomPadding = 0.dp,
            ) {
                SettingsSwitchRow(
                    title = routingSettingLabel(
                        R.string.routing_settings_find_process,
                        "find_process",
                    ),
                    summary = stringResource(R.string.routing_settings_find_process_summary),
                    icon = Icons.Rounded.TravelExplore,
                    checked = draft.routeFindProcess,
                    onCheckedChange = { checked ->
                        draft = draft.copy(routeFindProcess = checked)
                    },
                )
            }
        }
    }
}

@Composable
private fun RoutingSettingsSectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun routingSettingLabel(
    @StringRes labelResource: Int,
    coreValue: String,
): String = singBoxOptionLabel(stringResource(labelResource), coreValue)
