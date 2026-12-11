// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.resources.runtime

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.R
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import system.RootShellGateway
import system.ShellExecOptions
import system.getPackageInfoCompat
import utils.shellQuote

private val Context.customBoxd: File get() = File(filesDir, "boxd/boxd")

internal fun Context.boxdBinary(): File {
    val custom = customBoxd
    // The app cannot exec its own data files. Check the mode used by the root launcher.
    val executable = try {
        val mode = Os.lstat(custom.path).st_mode
        OsConstants.S_ISREG(mode) && (mode and 0b001_001_001) != 0
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        false
    }
    return if (executable) custom else File(applicationInfo.nativeLibraryDir, "libboxd.so")
}

internal data class BoxdBinaryStatus(
    val version: String?,
    val exists: Boolean,
    val sizeBytes: Long,
    val updatedAtMillis: Long,
)

internal class BoxdBinaryStore(private val context: Context, private val root: RootShellGateway) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<BoxdBinaryStatus?>(null)
    val status = current.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (current.value?.version == null) readStatus()
        }
    }

    private suspend fun readStatus(knownVersion: String? = null) {
        val file = context.boxdBinary()
        current.value = BoxdBinaryStatus(
            version = knownVersion ?: version(file),
            exists = file.isFile,
            sizeBytes = file.length(),
            // Extracted native libraries keep the APK's fixed zip timestamp; use the install time.
            updatedAtMillis = if (file == context.customBoxd) {
                file.lastModified()
            } else {
                context.packageManager.getPackageInfoCompat(context.packageName).lastUpdateTime
            },
        )
    }

    private suspend fun version(file: File): String? {
        val result = try {
            root.exec("timeout 10 " + file.path.shellQuote() + " version", ShellExecOptions(logFailure = false))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        if (result.errno != 0) return null
        return Regex("""^boxd (\d+\.\d+\.\d+)""").find(result.stdout)?.groupValues?.get(1)
    }

    suspend fun publish(uri: Uri?, refreshBoot: suspend () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = context.customBoxd
            val owner = target.coreBinaryOwnerUidOrNull()
            val directory = checkNotNull(target.parentFile)
            check(directory.isDirectory || directory.mkdirs())
            val staged = File.createTempFile("boxd-", ".tmp", directory)
            val previous = File(directory, staged.name + ".old")
            try {
                val version = uri?.let { stage(it, staged) }
                if (owner != null) {
                    if (uri == null) {
                        move(target, previous, owner)
                    } else if (owner == 0) {
                        check(root.exec("ln -- " + target.path.shellQuote() + " " + previous.path.shellQuote()).errno == 0)
                    } else {
                        Os.link(target.path, previous.path)
                    }
                }
                try {
                    if (uri != null) move(staged, target, owner)
                    refreshBoot()
                } catch (error: Throwable) {
                    if (owner != null) {
                        move(previous, target, owner)
                    } else if (uri != null && target.exists()) {
                        Os.remove(target.path)
                    }
                    throw error
                }
                if (owner == 0) {
                    check(root.exec("rm -f -- " + previous.path.shellQuote()).errno == 0)
                } else if (owner != null) {
                    Os.remove(previous.path)
                }
                readStatus(version)
            } finally {
                staged.delete()
            }
        }
    }

    private suspend fun move(source: File, target: File, owner: Int?) {
        if (owner == 0) {
            check(root.exec("mv -f -- " + source.path.shellQuote() + " " + target.path.shellQuote()).errno == 0)
        } else {
            Os.rename(source.path, target.path)
        }
    }

    private suspend fun stage(uri: Uri, staged: File): String {
        val invalid = context.getString(R.string.boxd_invalid)
        val input = context.contentResolver.openInputStream(uri) ?: error(invalid)
        input.use {
            FileOutputStream(staged).use { output ->
                it.copyTo(output)
                output.fd.sync()
            }
        }
        val header = ByteArray(20)
        staged.inputStream().use { check(it.read(header) == header.size) { invalid } }
        check(
            header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte() &&
                header[4] == 2.toByte() && header[5] == 1.toByte() &&
                header[18] == 0xb7.toByte() && header[19] == 0.toByte(),
        ) { invalid }
        check(root.exec("chmod 0755 " + staged.path.shellQuote()).errno == 0) { invalid }
        return version(staged) ?: error(invalid)
    }
}
