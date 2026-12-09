// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

plugins {
    alias(libs.plugins.android.library)
}

val supportedAbis = ProjectConfig.SUPPORTED_ANDROID_ABIS
if (supportedAbis != listOf("arm64-v8a")) {
    throw GradleException("boxd supports only arm64-v8a, requested $supportedAbis")
}

android {
    namespace = "boxd"
    buildToolsVersion = ProjectConfig.BUILD_TOOLS_VERSION
    compileSdk = ProjectConfig.TARGET_SDK
    ndkVersion = ProjectConfig.NDK_VERSION

    defaultConfig {
        minSdk = ProjectConfig.MIN_SDK
        ndk {
            abiFilters += supportedAbis
        }
    }

    lint {
        disable += "ChromeOsAbiSupport"
    }
}

val crateDir = layout.projectDirectory.dir("src/main/rust")
val buildBoxd = tasks.register<BuildBoxdTask>("buildBoxd") {
    manifest.set(crateDir.file("Cargo.toml"))
    lockfile.set(crateDir.file("Cargo.lock"))
    sources.set(crateDir.dir("src"))
    targetDirectory.set(layout.buildDirectory.dir("cargo-target"))
    outputDirectory.set(layout.buildDirectory.dir("generated/jniLibs"))

    externalBuild.set(providers.gradleProperty("boxd.external").map(String::toBoolean).orElse(false))
    if (!externalBuild.get() && !file("/system/bin/linker64").isFile) {
        val os = System.getProperty("os.name")
        val hostTag = when {
            os.startsWith("Windows", ignoreCase = true) -> "windows-x86_64"
            os.contains("Mac", ignoreCase = true) -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val extension = if (hostTag == "windows-x86_64") ".cmd" else ""
        linker.set(androidComponents.sdkComponents.ndkDirectory.map { ndk ->
            ndk.file("toolchains/llvm/prebuilt/$hostTag/bin/aarch64-linux-android${ProjectConfig.MIN_SDK}-clang$extension")
        })
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildBoxd, BuildBoxdTask::outputDirectory)
    }
}
