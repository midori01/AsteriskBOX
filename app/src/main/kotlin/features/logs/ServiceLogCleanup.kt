// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.logs

internal fun clearServiceLogRepositories() {
    AndroidCoreLogRepository.clearInMemory()
    AndroidAsteriskdLogRepository.clearInMemory()
}
