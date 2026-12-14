// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.runtime

import engine.root.boxd.BoxdPhase

internal data class RootProcessPids(
    val boxdPid: Int,
    val corePid: Int?,
)

internal suspend fun RootSupervisorController.runningProcessPids(): RootProcessPids? =
    status()?.let { snapshot ->
        RootProcessPids(
            boxdPid = snapshot.pid,
            corePid = snapshot.corePid.takeIf { snapshot.phase == BoxdPhase.Running },
        )
    }
