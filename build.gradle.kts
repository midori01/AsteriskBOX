plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

tasks.register<UpdateResourceFileAssetsTask>("updateResourceFileAssets") {
    singBoxVersion.set(ProjectConfig.SING_BOX_VERSION)
    singBoxLocalPath.set(project.findProperty("singbox.local") as? String ?: "")
    singBoxExternal.set(providers.gradleProperty("singbox.external").map(String::toBoolean).orElse(false))
    resourceFileAssetsDir.set(layout.projectDirectory.dir("app/build/generated/resourceFileAssets"))
}
