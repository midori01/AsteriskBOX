// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.publication

import android.system.Os
import android.util.AtomicFile
import java.io.File

internal object RootPublicationWriter {
    fun write(
        layout: RootRuntimeLayout,
        coreConfigBytes: ByteArray,
        daemonConfigBytes: ByteArray,
    ) {
        writeFile(File(layout.configPath), coreConfigBytes)
        writeBoxd(layout, daemonConfigBytes)
    }

    fun writeBoxd(layout: RootRuntimeLayout, content: ByteArray) {
        val file = AtomicFile(File(layout.boxdConfigPath))
        val output = file.startWrite()
        try {
            Os.fchmod(output.fd, 0b110_000_000)
            output.write(content)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun writeFile(file: File, content: ByteArray) {
        val parent = requireNotNull(file.parentFile)
        require(parent.isDirectory && file.canonicalFile == File(parent.canonicalFile, file.name)) {
            "Unsafe ROOT configuration path: ${file.absolutePath}"
        }
        require(file.createNewFile() || file.isFile) {
            "Invalid ROOT configuration file: ${file.absolutePath}"
        }
        check(file.setReadable(false, false) && file.setReadable(true, true)) {
            "Failed to set ROOT configuration read permissions"
        }
        check(file.setWritable(false, false) && file.setWritable(true, true)) {
            "Failed to set ROOT configuration write permissions"
        }
        check(file.setExecutable(false, false)) {
            "Failed to set ROOT configuration execute permissions"
        }
        file.outputStream().use { it.write(content) }
    }
}
