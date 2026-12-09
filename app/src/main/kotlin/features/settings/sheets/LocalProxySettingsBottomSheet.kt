// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings.sheets

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import app.R
import engine.singbox.DefaultSingBoxControlPort
import features.settings.SettingsSwitchRow
import ui.components.AsteriskCancelButton
import ui.components.AsteriskSaveButton
import ui.icons.AsteriskIcons as Icons


@Composable
internal fun LocalProxySettingsBottomSheet(
    show: Boolean,
    saving: Boolean,
    port: String,
    enableDynamicPort: Boolean,
    listenAllInterfaces: Boolean,
    username: String,
    password: String,
    onPortChange: (String) -> Unit,
    onEnableDynamicPortChange: (Boolean) -> Unit,
    onListenAllInterfacesChange: (Boolean) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String, Boolean, Boolean, String, String) -> Unit,
) {
    val portError = when {
        !isPort(port) -> stringResource(R.string.settings_local_proxy_port_invalid)
        !enableDynamicPort && port.trim().toIntOrNull() == DefaultSingBoxControlPort ->
            stringResource(R.string.settings_proxy_ports_conflict)
        else -> null
    }

    SettingsModalBottomSheet(
        show = show,
        title = stringResource(R.string.settings_local_proxy),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = !saving && portError == null,
                onClick = {
                    if (portError == null) {
                        onSave(
                            port.trim(),
                            enableDynamicPort,
                            listenAllInterfaces,
                            username.trim(),
                            password,
                        )
                    }
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        key(show) {
            SettingsSheetContent {
                SettingsTextField(
                    value = port,
                    onValueChange = onPortChange,
                    label = stringResource(R.string.settings_local_proxy_port),
                    errorText = portError,
                    keyboardOptions = fiveDigitKeyboardOptions(),
                    sanitizeInput = ::sanitizeFiveDigitInput,
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_local_proxy_dynamic_port),
                    icon = Icons.Rounded.Refresh,
                    summary = stringResource(R.string.settings_local_proxy_dynamic_port_summary),
                    checked = enableDynamicPort,
                    onCheckedChange = onEnableDynamicPortChange,
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_local_proxy_listen_all_interfaces),
                    icon = Icons.Rounded.Lan,
                    summary = stringResource(R.string.settings_local_proxy_listen_all_interfaces_summary),
                    checked = listenAllInterfaces,
                    onCheckedChange = onListenAllInterfacesChange,
                )
                SettingsTextField(
                    value = username,
                    onValueChange = onUsernameChange,
                    label = stringResource(R.string.settings_local_proxy_username),
                    errorText = null,
                )
                SettingsTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = stringResource(R.string.settings_local_proxy_password),
                    errorText = null,
                )
            }
        }
    }
}
