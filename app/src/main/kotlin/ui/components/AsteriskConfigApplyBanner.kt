// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalUpdateAppState
import app.R
import app.runtimeConfigChangedFrom
import engine.proxy.ProxyServiceResult
import features.home.HomeServiceOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ui.icons.AsteriskIcons as Icons
import ui.layout.pageListPadding
import ui.theme.LocalAsteriskSurfaceStyle
import ui.theme.LocalSpacing

@Stable
internal class AsteriskConfigApplyController(
    private val applyingProvider: () -> Boolean,
    private val busyProvider: () -> Boolean,
    private val applyAction: () -> Unit,
) {
    val applying: Boolean get() = applyingProvider()
    val busy: Boolean get() = busyProvider()
    fun apply() = applyAction()
}

@Composable
internal fun rememberAsteriskConfigApplyController(): AsteriskConfigApplyController {
    val services = LocalAppServices.current
    val stateStore = LocalAppStateStore.current
    val updateAppState = LocalUpdateAppState.current
    val serviceOperationState = services.homeServiceOperationState
    val appliedMessage = stringResource(R.string.outbound_group_config_applied)

    return remember(services, stateStore, updateAppState, appliedMessage) {
        AsteriskConfigApplyController(
            applyingProvider = { serviceOperationState.operation == HomeServiceOperation.Applying },
            busyProvider = {
                serviceOperationState.operation != HomeServiceOperation.Idle ||
                    serviceOperationState.modeOperationInProgress
            },
            applyAction = {
                val isBusy = serviceOperationState.operation != HomeServiceOperation.Idle ||
                    serviceOperationState.modeOperationInProgress
                if (!isBusy) {
                    val snapshot = stateStore.state.value
                    serviceOperationState.operation = HomeServiceOperation.Applying
                    services.appScope.launch(Dispatchers.Main.immediate) {
                        try {
                            val result = services.proxyServiceUseCase.applyConfiguration(snapshot)
                            when (result) {
                                is ProxyServiceResult.Success -> {
                                    updateAppState { state ->
                                        state.copy(
                                            proxyRunning = result.proxyRunning,
                                            localProxyPort = result.appState?.localProxyPort
                                                ?: state.localProxyPort,
                                            singBoxControlPort = result.appState?.singBoxControlPort
                                                ?: state.singBoxControlPort,
                                            pendingConfigRestart = state.pendingConfigRestart &&
                                                state.runtimeConfigChangedFrom(snapshot),
                                        )
                                    }
                                    if (result.proxyRunning) services.tipNotifier.show(appliedMessage)
                                }

                                is ProxyServiceResult.Failed -> {
                                    val running = services.proxyServiceUseCase.isRunning(snapshot)
                                    if (running != null) {
                                        updateAppState { state -> state.copy(proxyRunning = running) }
                                    }
                                    services.tipNotifier.showStartFailure(
                                        result.error,
                                        snapshot.runMode,
                                        R.string.outbound_group_config_apply_failed,
                                    )
                                }
                            }
                        } finally {
                            serviceOperationState.operation = HomeServiceOperation.Idle
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun AsteriskPinnedConfigApplyLayout(
    visible: Boolean,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    summary: String = stringResource(R.string.config_apply_banner_summary),
    content: @Composable (adjustedContentPadding: PaddingValues) -> Unit,
) {
    val controller = rememberAsteriskConfigApplyController()
    val layoutDirection = LocalLayoutDirection.current
    val bannerPadding = pageListPadding(contentPadding)
    val adjustedContentPadding = if (visible) {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            top = 4.dp,
            end = contentPadding.calculateEndPadding(layoutDirection),
            bottom = contentPadding.calculateBottomPadding(),
        )
    } else {
        contentPadding
    }
    Column(modifier = modifier.fillMaxSize()) {
        if (visible) {
            AsteriskConfigApplyBanner(
                title = stringResource(R.string.outbound_group_config_apply_title),
                summary = summary,
                actionLabel = stringResource(R.string.outbound_group_config_apply_action),
                applying = controller.applying,
                enabled = !controller.busy,
                onApply = controller::apply,
                modifier = Modifier.padding(
                    start = bannerPadding.calculateStartPadding(layoutDirection),
                    end = bannerPadding.calculateEndPadding(layoutDirection),
                    top = bannerPadding.calculateTopPadding(),
                ),
            )
        }
        content(adjustedContentPadding)
    }
}

@Composable
internal fun AsteriskConfigApplyBanner(
    title: String,
    summary: String,
    actionLabel: String,
    applying: Boolean,
    enabled: Boolean,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSpacing.current
    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
    AsteriskExpressiveCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        style = LocalAsteriskSurfaceStyle.current.opaque,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(spacing.large),
            verticalArrangement = Arrangement.spacedBy(spacing.small),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.medium),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(spacing.extraLarge),
                )
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                )
            }
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
            )
            AsteriskActionButton(
                text = actionLabel,
                icon = Icons.Rounded.Refresh,
                enabled = enabled,
                loading = applying,
                onClick = onApply,
                colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
}
