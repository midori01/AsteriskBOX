// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.boxd

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import features.settings.servicecontrol.ServiceControlSettings
import features.settings.servicecontrol.ServiceControlWifiRule
import features.settings.servicecontrol.normalizeServiceControlSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom

@Serializable
internal enum class BoxdMode(val wireValue: String) {
    @SerialName("tun") Tun("tun"),
    @SerialName("ebpf") Ebpf("ebpf"),
}

@Serializable
internal data class BoxdConfig(
    val mode: BoxdMode,
    val core: Core,
    val logDirectory: String,
    val tun: Tun? = null,
    val network: Network,
    val automation: Automation,
    val notifyReceiver: String,
    val rules: Rules? = null,
    val relay: Relay? = null,
) {
    @Serializable
    data class Control(val port: Int, val token: String)

    @Serializable
    data class Core(
        val executable: String,
        val config: String,
        val workingDirectory: String,
        val readinessTimeoutMillis: Int,
    )

    @Serializable
    data class Tun(val `interface`: String, val sharedInterfaces: List<String>)

    @Serializable
    data class Rules(val apply: List<String>, val revert: List<String>)

    @Serializable
    data class Relay(val script: String, val log: String)

    @Serializable
    data class Network(val disableSystemIpv6: Boolean)

    @Serializable
    data class Automation(val schedule: Schedule, val wifi: Wifi) {
        val enabled: Boolean
            get() = schedule.enabled || wifi.enabled
    }

    @Serializable
    data class Schedule(val enabled: Boolean, val startCron: String, val stopCron: String)

    @Serializable
    data class Wifi(
        val enabled: Boolean,
        val connectStart: WifiRule,
        val connectStop: WifiRule,
        val disconnectStart: WifiRule,
        val disconnectStop: WifiRule,
    )

    @Serializable
    data class WifiRule(val enabled: Boolean, val ssids: List<String>, val bssids: List<String>)

    fun encode(token: String): ByteArray = buildJsonObject {
        put("schemaVersion", 1)
        put("control", Json.encodeToJsonElement(Control(BoxdPort, token)))
        Json.encodeToJsonElement(this@BoxdConfig).jsonObject.forEach { (key, value) -> put(key, value) }
    }.toString().toByteArray(Charsets.UTF_8)
}

internal fun ServiceControlSettings.toBoxdAutomation(): BoxdConfig.Automation {
    val value = normalizeServiceControlSettings(this)
    return BoxdConfig.Automation(
        schedule = BoxdConfig.Schedule(
            enabled = value.enabled && value.schedule.enabled,
            startCron = value.schedule.startCron,
            stopCron = value.schedule.stopCron,
        ),
        wifi = BoxdConfig.Wifi(
            enabled = value.enabled && value.wifi.enabled,
            connectStart = value.wifi.connectStart.toBoxdRule(),
            connectStop = value.wifi.connectStop.toBoxdRule(),
            disconnectStart = value.wifi.disconnectStart.toBoxdRule(),
            disconnectStop = value.wifi.disconnectStop.toBoxdRule(),
        ),
    )
}

private fun ServiceControlWifiRule.toBoxdRule(): BoxdConfig.WifiRule =
    BoxdConfig.WifiRule(enabled, ssids, bssids)

internal const val BoxdPort = 9091

internal object BoxdToken {
    @Synchronized
    fun readOrCreate(context: Context): String {
        val file = AtomicFile(File(context.filesDir, "boxd.token"))
        try {
            val token = file.readFully().toString(Charsets.UTF_8)
            if (token.length == 64 && token.all { it in '0'..'9' || it in 'a'..'f' }) return token
        } catch (_: FileNotFoundException) {
        }

        val token = ByteArray(32).apply(SecureRandom()::nextBytes).toHexString()
        val output = file.startWrite()
        try {
            Os.fchmod(output.fd, 0b110_000_000)
            output.write(token.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        return token
    }
}
