// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

object ProjectConfig {
    const val JVM_VERSION = 26
    const val PROJECT_NAME = "MidoriBOX"
    const val VERSION_NAME = "1.2.10-dev"
    const val PACKAGE_NAME = "org.asterisk.zcc.abox"
    const val SING_BOX_VERSION = "android-arm64-with-ebpf"
    const val BUILD_TOOLS_VERSION = "37.0.0"
    const val TARGET_SDK = 37
    const val TARGET_SDK_MINOR = 2
    const val MIN_SDK = 26
    const val NDK_VERSION = "30.0.16248370"
    val SUPPORTED_ANDROID_ABIS = listOf("arm64-v8a")
}

fun org.gradle.api.Project.getGitVersionCode(): Int {
    return providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
    }.standardOutput.asText.get().trim().toInt()
}

fun org.gradle.api.Project.getGitCommitHash(): String {
    return providers.exec {
        commandLine("git", "rev-parse", "HEAD")
    }.standardOutput.asText.get().trim()
}

abstract class GenerateProjectInfoTask : DefaultTask() {
    @get:Input
    abstract val packageName: Property<String>

    @get:Input
    abstract val projectName: Property<String>

    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val commitHash: Property<String>

    @get:Input
    abstract val singBoxVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val packagePath = packageName.get().replace('.', '/')
        val file = outputDirectory.file("$packagePath/ProjectInfo.kt").get().asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            package ${packageName.get()}

            object ProjectInfo {
                const val PROJECT_NAME = "${projectName.get()}"
                const val VERSION_NAME = "${versionName.get()}"
                const val VERSION_CODE = ${versionCode.get()}
                const val COMMIT_HASH = "${commitHash.get()}"
                const val SING_BOX_VERSION = "${singBoxVersion.get()}"
            }
            """.trimIndent(),
        )
    }
}
