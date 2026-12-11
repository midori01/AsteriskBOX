// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.runtime

import engine.root.boxd.BoxdPhase

internal suspend fun RootSupervisorController.runningCorePid(): Int? =
    status()?.takeIf { it.phase == BoxdPhase.Running }?.corePid
