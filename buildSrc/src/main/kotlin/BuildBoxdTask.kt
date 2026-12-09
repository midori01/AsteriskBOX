// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.nio.file.Files
import javax.inject.Inject

abstract class BuildBoxdTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:InputFile
    abstract val lockfile: RegularFileProperty

    @get:InputDirectory
    abstract val sources: DirectoryProperty

    @get:InputFile
    @get:Optional
    abstract val linker: RegularFileProperty

    @get:Input
    abstract val externalBuild: Property<Boolean>

    @get:LocalState
    abstract val targetDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun build() {
        if (externalBuild.get()) {
            val output = outputDirectory.get().asFile
            check(output.deleteRecursively()) { "Unable to clear ${output.absolutePath}" }
            Files.createDirectories(output.toPath())
            return
        }

        val manifestFile = manifest.get().asFile
        val targetDir = targetDirectory.get().asFile
        val linkerFile = linker.orNull?.asFile
        val target = "aarch64-linux-android"
        execOperations.exec {
            val args = mutableListOf("cargo", "build", "--release", "--locked")
            if (linkerFile != null) {
                args.addAll(listOf("--target", target))
                environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", linkerFile.absolutePath)
            }
            args.addAll(listOf("--manifest-path", manifestFile.absolutePath))
            commandLine(args)
            workingDir(manifestFile.parentFile)
            environment("CARGO_TARGET_DIR", targetDir.absolutePath)
        }
        val binaryDir = if (linkerFile == null) targetDir else targetDir.resolve(target)
        binaryDir.resolve("release/boxd").copyTo(
            outputDirectory.file("arm64-v8a/libboxd.so").get().asFile,
            overwrite = true,
        )
    }
}
