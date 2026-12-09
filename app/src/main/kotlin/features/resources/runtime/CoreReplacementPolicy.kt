// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.resources.runtime

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex

internal enum class CoreCandidateInstallPath {
    InitialNoReplace,
    ReplaceAppOwned,
    ReplaceWithRoot,
}

internal inline fun resolveCoreCandidateInstallPath(
    targetOwnerUid: () -> Int?,
): CoreCandidateInstallPath {
    val ownerUid = targetOwnerUid() ?: return CoreCandidateInstallPath.InitialNoReplace
    if (ownerUid != RootUid) return CoreCandidateInstallPath.ReplaceAppOwned
    return CoreCandidateInstallPath.ReplaceWithRoot
}

internal class CoreReplacementCoordinator(
    private val mutex: Mutex = Mutex(),
) {
    suspend fun <Candidate> execute(
        targetOwnerUid: () -> Int?,
        candidateFactory: () -> Candidate,
        installInitial: suspend (Candidate) -> Unit,
        replaceAppOwned: suspend (Candidate) -> Unit,
        replaceWithRoot: suspend (Candidate) -> Unit,
    ) {
        mutex.lock()
        try {
            when (resolveCoreCandidateInstallPath(targetOwnerUid)) {
                CoreCandidateInstallPath.InitialNoReplace -> installInitial(candidateFactory())
                CoreCandidateInstallPath.ReplaceAppOwned -> replaceAppOwned(candidateFactory())
                CoreCandidateInstallPath.ReplaceWithRoot -> replaceWithRoot(candidateFactory())
            }
        } finally {
            mutex.unlock()
        }
    }
}

internal val sharedCoreReplacementCoordinator = CoreReplacementCoordinator()

internal fun File.coreBinaryOwnerUidOrNull(): Int? {
    return try {
        Os.lstat(absolutePath).st_uid
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) return null
        throw IOException("Failed to inspect $absolutePath", error)
    }
}

private const val RootUid = 0
