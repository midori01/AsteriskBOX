// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.boxd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket

internal enum class BoxdPhase { Idle, Starting, Running, Stopping, Failed }

internal data class BoxdError(val code: String, val message: String, val exitCode: Int?, val signal: Int?)

internal data class BoxdSnapshot(
    val phase: BoxdPhase,
    val mode: BoxdMode,
    val pid: Int,
    val corePid: Int?,
    val coreStartedAt: Long?,
    val coreRestarts: ULong,
    val automation: Automation,
    val error: BoxdError?,
    val coreExited: Boolean = false,
) {
    data class Automation(val schedule: Boolean, val wifi: Boolean)
}

internal sealed interface BoxdResult {
    data object NotRunning : BoxdResult
    data class Success(val snapshot: BoxdSnapshot) : BoxdResult
    data class Failure(val code: String, val message: String, val snapshot: BoxdSnapshot?) : BoxdResult

    fun snapshotOrNull(): BoxdSnapshot? = when (this) {
        NotRunning -> null
        is Success -> snapshot
        is Failure -> if (code == "already_running") checkNotNull(snapshot) else error(message)
    }
}

internal class BoxdClient(private val token: () -> String) {
    suspend fun status(): BoxdResult = request("status")
    suspend fun reload(): BoxdResult = request("reload")
    suspend fun start(): BoxdResult = request("start")
    suspend fun stop(): BoxdResult = request("stop")
    suspend fun shutdown(): BoxdResult = request("shutdown")

    fun check(path: String): String? {
        return try {
            Socket().use { socket ->
                val params = buildJsonObject { put("path", path) }
                val reader = socket.openRequest("check", 17_000, params) ?: return null
                val response = parseClosedPayload(reader.readLine() ?: return null)
                if (response["id"] != JsonPrimitive("check") || response["ok"] != JsonPrimitive(false)) {
                    return null
                }
                (response["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun request(method: String): BoxdResult = withContext(Dispatchers.IO) {
        Socket().use { socket ->
            socket.openRequest(method, 5_000)?.readResponse(method) ?: BoxdResult.NotRunning
        }
    }

    fun watch(): Flow<BoxdSnapshot> = channelFlow {
        val socket = Socket()
        launch(Dispatchers.IO) {
            try {
                socket.use {
                    val reader = socket.openRequest("watch", 45_000)
                    if (reader != null) {
                        send(checkNotNull(reader.readResponse("watch").snapshotOrNull()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            val payload = parseClosedPayload(line)
                            if ("heartbeat" in payload) continue
                            val event = payload.getValue("event").jsonObject
                            send(event.getValue("snapshot").jsonObject.decodeSnapshot().copy(
                                coreExited = event.getValue("type").string() == "core-exited",
                            ))
                        }
                    }
                }
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                throw error
            }
            channel.close()
        }
        awaitClose { socket.close() }
    }

    private fun Socket.openRequest(
        method: String,
        timeout: Int,
        params: JsonObject = buildJsonObject {},
    ): BufferedReader? {
        try {
            connect(InetSocketAddress("127.0.0.1", BoxdPort), 1_000)
        } catch (_: ConnectException) {
            return null
        }
        soTimeout = timeout
        val payload = buildJsonObject {
            put("token", token())
            put("id", method)
            put("method", method)
            put("params", params)
        }
        getOutputStream().write(("$payload\n").toByteArray(Charsets.UTF_8))
        return getInputStream().bufferedReader(Charsets.UTF_8)
    }
}

private fun BufferedReader.readResponse(method: String): BoxdResult {
    val line = readLine() ?: throw EOFException("boxd closed the $method request without a response")
    val response = parseClosedPayload(line)
    require(response.getValue("id").string() == method)
    val snapshot = response.getValue("snapshot").takeUnless { it == JsonNull }?.jsonObject?.decodeSnapshot()
    if (response.getValue("ok").booleanValue()) {
        return BoxdResult.Success(checkNotNull(snapshot))
    }
    val error = response.getValue("error").jsonObject
    return BoxdResult.Failure(error.getValue("code").string(), error.getValue("message").string(), snapshot)
}

private fun JsonObject.decodeSnapshot(): BoxdSnapshot {
    require(keys == SnapshotKeys)
    val phase = getValue("phase").string()
    val mode = getValue("mode").string()
    val automation = getValue("automation").jsonObject
    require(automation.keys == setOf("schedule", "wifi"))
    val failure = getValue("error").takeUnless { it == JsonNull }?.jsonObject?.let { error ->
        require(error.keys == setOf("code", "message", "exitCode", "signal"))
        BoxdError(
            code = error.getValue("code").string(),
            message = error.getValue("message").string(),
            exitCode = error.getValue("exitCode").nullableInt(),
            signal = error.getValue("signal").nullableInt(),
        )
    }
    return BoxdSnapshot(
        phase = BoxdPhase.entries.single { it.name.lowercase() == phase },
        mode = BoxdMode.entries.single { it.wireValue == mode },
        pid = getValue("pid").literal().int.also { require(it > 0) },
        corePid = getValue("corePid").nullableInt()?.also { require(it > 0) },
        coreStartedAt = getValue("coreStartedAt").takeUnless { it == JsonNull }
            ?.literal()?.long?.also { require(it >= 0) },
        coreRestarts = getValue("coreRestarts").literal().content.toULong(),
        automation = BoxdSnapshot.Automation(
            schedule = automation.getValue("schedule").booleanValue(),
            wifi = automation.getValue("wifi").booleanValue(),
        ),
        error = failure,
    )
}

private fun JsonElement.string(): String = jsonPrimitive.also { require(it.isString) }.content

private fun JsonElement.literal(): JsonPrimitive = jsonPrimitive.also { require(!it.isString) }

private fun JsonElement.booleanValue(): Boolean = when (literal().content) {
    "true" -> true
    "false" -> false
    else -> error("Invalid boxd boolean")
}

private fun JsonElement.nullableInt(): Int? = takeUnless { it == JsonNull }?.literal()?.int

private val SnapshotKeys = setOf("phase", "mode", "pid", "corePid", "coreStartedAt", "coreRestarts", "automation", "error")
