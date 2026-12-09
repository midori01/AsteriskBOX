// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import data.AndroidAppStateStore
import features.updater.AppUpdateCoordinator

@Composable
internal fun AppUpdateSynchronizer(
    stateStore: AndroidAppStateStore,
) {
    val context = LocalContext.current.applicationContext
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stateStore.state.value.enableAppAutoUpdateCheck) {
            AppUpdateCoordinator.checkForUpdate(context, manual = false)
        }
    }
}
