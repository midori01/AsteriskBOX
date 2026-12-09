// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings.sheets

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import app.R
import ui.components.AsteriskCancelButton
import ui.components.AsteriskSaveButton
import engine.network.isCidrAddress
import engine.root.mode.TunDefaults
import ui.text.formatTemplate
import utils.toIntInRangeOrNull


@Composable
internal fun tunSettingsSummary(
    mtu: String,
    ipv4Cidr: String,
    ipv6Cidr: String,
): String {
    return stringResource(R.string.settings_tun_summary).formatTemplate(
        "mtu" to mtu,
        "ipv4" to ipv4Cidr,
        "ipv6" to ipv6Cidr,
    )
}

@Composable
internal fun TunSettingsBottomSheet(
    show: Boolean,
    saving: Boolean,
    mtu: String,
    ipv4Cidr: String,
    ipv6Cidr: String,
    onMtuChange: (String) -> Unit,
    onIpv4CidrChange: (String) -> Unit,
    onIpv6CidrChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    val mtuError = if (isTunMtu(mtu)) null else stringResource(R.string.settings_tun_mtu_invalid)
    val ipv4CidrError = if (isTunIpv4Cidr(ipv4Cidr)) {
        null
    } else {
        stringResource(R.string.settings_tun_ipv4_cidr_invalid)
    }
    val ipv6CidrError = if (isTunIpv6Cidr(ipv6Cidr)) {
        null
    } else {
        stringResource(R.string.settings_tun_ipv6_cidr_invalid)
    }
    val canSave = listOf(mtuError, ipv4CidrError, ipv6CidrError).all { it == null }

    SettingsModalBottomSheet(
        show = show,
        title = stringResource(R.string.settings_tun),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = canSave && !saving,
                onClick = {
                    if (canSave) {
                        onSave(
                            mtu.trim(),
                            ipv4Cidr.trim(),
                            ipv6Cidr.trim(),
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
                    value = mtu,
                    onValueChange = onMtuChange,
                    label = stringResource(R.string.settings_tun_mtu),
                    errorText = mtuError,
                    keyboardOptions = fiveDigitKeyboardOptions(),
                    sanitizeInput = ::sanitizeFiveDigitInput,
                )
                SettingsTextField(
                    value = ipv4Cidr,
                    onValueChange = onIpv4CidrChange,
                    label = stringResource(R.string.settings_tun_ipv4_cidr),
                    errorText = ipv4CidrError,
                )
                SettingsTextField(
                    value = ipv6Cidr,
                    onValueChange = onIpv6CidrChange,
                    label = stringResource(R.string.settings_tun_ipv6_cidr),
                    errorText = ipv6CidrError,
                )
            }
        }
    }
}


internal fun isTunMtu(value: String): Boolean {
    return value.toIntInRangeOrNull(TunDefaults.MTU_MIN..TunDefaults.MTU_MAX) != null
}

internal fun isTunIpv4Cidr(value: String): Boolean {
    return value.contains(".") && !value.contains(":") && isCidrAddress(value)
}

internal fun isTunIpv6Cidr(value: String): Boolean {
    return value.contains(":") && isCidrAddress(value)
}
