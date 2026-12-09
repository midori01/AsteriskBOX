// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.singbox.config

import android.content.Context
import android.os.Process
import app.AppState
import app.ManagedApiServiceTag
import app.ManagedDirectOutboundTag
import app.ManagedGlobalSelectorTag
import app.ManagedLocalInboundTag
import app.ManagedRootInboundTag
import app.ManagedTunInboundTag
import app.effectiveFakeIpEnabled
import app.managedRuleSetChoices
import app.modes.RunModeTun
import app.withCanonicalManagedTagReferences
import app.withPrunedDnsServerReferences
import app.withResolvedSelectorRegexMembers
import app.withUnavailableManagedRuleSetsDisabled
import engine.singbox.singBoxControlConfig
import features.resources.resourceAutoUpdateIntervalMillis
import features.resources.runtime.singBoxHostsFiles
import features.resources.runtime.singBoxRuleSetFiles
import features.resources.singBoxRuleSetFormatOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

internal const val APP_GLOBAL_SELECTOR = ManagedGlobalSelectorTag
internal const val APP_LOCAL_INBOUND = ManagedLocalInboundTag
internal const val APP_TUN_INBOUND = ManagedTunInboundTag
internal const val APP_DIRECT_OUTBOUND = ManagedDirectOutboundTag
internal const val APP_ROOT_INBOUND = ManagedRootInboundTag

internal object SingBoxConfigCompiler {
    fun compile(
        context: Context,
        appState: AppState,
        runMode: Int = appState.runMode,
        exposePorts: Boolean = true,
        customResourceFileOverrides: Map<Int, File> = emptyMap(),
    ): String {
        val effectiveState = if (runMode == appState.runMode) appState else appState.copy(runMode = runMode)
        val generated = generate(context, effectiveState, exposePorts, customResourceFileOverrides)
        val overridden = applySingBoxConfigOverride(
            generated, appState.enableConfigOverrideScript, appState.configOverrideScript,
        )
        val runtime = overridden.withRootInboundSelfBypass(Process.myUid())
        SingBoxConfigChecker.check(runtime)
        return encodeSingBoxJson(runtime)
    }

    internal fun generate(
        context: Context,
        appState: AppState,
        exposePorts: Boolean = true,
        customResourceFileOverrides: Map<Int, File> = emptyMap(),
    ): JsonObject {
        val runMode = appState.runMode
        val canonicalState = appState.withCanonicalManagedTagReferences()
        val filesByName = context.singBoxRuleSetFiles(canonicalState.customResourceFiles)
            .associateByTo(linkedMapOf()) { file -> file.name.lowercase() }
        canonicalState.customResourceFiles.forEach { customFile ->
            customResourceFileOverrides[customFile.id]
                ?.takeIf { file -> file.isFile && file.length() > 0L }
                ?.let { file -> filesByName[customFile.name.lowercase()] = file }
        }
        val hostsResourcePaths = context.singBoxHostsFiles(
            canonicalState.customResourceFiles,
            customResourceFileOverrides,
        ).mapValues { [_, file] -> file.absolutePath }
        val choicesByFileName = canonicalState
            .managedRuleSetChoices(filesByName.keys)
            .associateBy { choice -> choice.fileName }
        val customFilesByFileName = canonicalState.customResourceFiles
            .associateBy { file -> file.name.lowercase() }
        val coreUpdateInterval = resourceAutoUpdateIntervalMillis(
            enabled = canonicalState.enableResourceCoreAutoUpdate,
            hours = canonicalState.resourceAutoUpdateInterval,
        )?.let { millis -> "${millis / 1_000L}s" }
        val remoteDetour = APP_GLOBAL_SELECTOR.takeIf { exposePorts }
        val managedRuleSets = choicesByFileName.values.mapNotNull { choice ->
            val fileName = choice.fileName.lowercase()
            val file = filesByName[fileName] ?: return@mapNotNull null
            val format = choice.fileName.singBoxRuleSetFormatOrNull() ?: return@mapNotNull null
            val remoteUrl = customFilesByFileName[fileName]
                ?.takeUnless { customFile -> customFile.id in customResourceFileOverrides }
                ?.url?.trim()
                ?.takeIf { url ->
                    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
                }
            SingBoxManagedRuleSet(
                tag = choice.tag,
                path = file.absolutePath,
                format = format,
                remote = if (remoteUrl != null && coreUpdateInterval != null) {
                    SingBoxManagedRuleSet.Remote(remoteUrl, coreUpdateInterval, remoteDetour)
                } else {
                    null
                },
            )
        }.distinctBy(SingBoxManagedRuleSet::tag)
        val runtimeState = canonicalState
            .withUnavailableManagedRuleSetsDisabled(
                managedRuleSets.mapTo(mutableSetOf(), SingBoxManagedRuleSet::tag),
            )
            .withPrunedDnsServerReferences()
        return compileGeneratedRoot(
            appState = runtimeState.withCanonicalManagedTagReferences().withResolvedSelectorRegexMembers(),
            runMode = runMode,
            exposePorts = exposePorts,
            managedRuleSets = managedRuleSets,
            hostsResourcePaths = hostsResourcePaths,
            rootUidPolicy = context.resolveRootInboundUidPolicy(runtimeState),
        )
    }

    private fun compileGeneratedRoot(
        appState: AppState,
        runMode: Int,
        exposePorts: Boolean,
        managedRuleSets: List<SingBoxManagedRuleSet>,
        rootUidPolicy: RootInboundUidPolicy,
        hostsResourcePaths: Map<Int, String>,
    ): JsonObject {
        val dnsResult = SingBoxDnsCompiler.compile(appState, hostsResourcePaths)
        val availableRuleSetTags = managedRuleSets.mapTo(linkedSetOf(), SingBoxManagedRuleSet::tag)
        val inbounds = SingBoxInboundCompiler.compile(
            appState = appState,
            runMode = runMode,
            exposePorts = exposePorts,
            rootUidPolicy = rootUidPolicy,
            availableRuleSetTags = availableRuleSetTags,
        )
        val outboundResult = SingBoxOutboundCompiler.compile(appState, dnsResult?.defaultDomainResolver)
        val route = SingBoxRouteCompiler.compile(
            appState = appState,
            managedRuleSets = managedRuleSets,
            availableOutboundTags = outboundResult.availableTags,
            dnsEnabled = dnsResult != null,
            defaultDomainResolver = dnsResult?.defaultDomainResolver,
            tunInbound = exposePorts && runMode == RunModeTun,
            availableRuleSetTags = availableRuleSetTags,
        )
        // Preserve the key order seen by override scripts and bytewise config comparisons.
        val routeFirst = managedRuleSets.isNotEmpty()
        val runtime = buildJsonObject {
            if (routeFirst) put("route", route)
            putJsonObject("log") {
                put("level", appState.coreLogLevel)
            }
            put("inbounds", inbounds)
            put("endpoints", outboundResult.endpoints)
            put("outbounds", outboundResult.outbounds)
            if (exposePorts) {
                putJsonArray("services") {
                    add(compileApiService(appState))
                }
            }
            dnsResult?.let { put("dns", it.dns) }
            if (!routeFirst) put("route", route)
            put("experimental", compileExperimental(appState))
        }
        SingBoxDeprecatedConfigValidator.validate(runtime)
        return runtime
    }
}

private fun compileApiService(appState: AppState): JsonObject {
    val control = appState.singBoxControlConfig()
    return buildJsonObject {
        put("type", "api")
        put("tag", ManagedApiServiceTag)
        put("listen", control.host)
        put("listen_port", control.port)
        if (control.secret.isNotEmpty()) {
            put("secret", control.secret)
        }
    }
}

private fun compileExperimental(appState: AppState): JsonObject {
    // The FakeIP store only matters while the managed FakeIP server is compiled.
    val storeFakeIp = appState.storeFakeIp && appState.effectiveFakeIpEnabled
    // The cache also retains the ROOT mode and downloaded remote rule sets across restarts.
    return buildJsonObject {
        putJsonObject("cache_file") {
            put("enabled", true)
            if (storeFakeIp) put("store_fakeip", true)
            if (appState.storeDns) put("store_dns", true)
        }
        if (appState.connectionTestUnifiedDelay) {
            put("urltest_unified_delay", true)
        }
    }
}
