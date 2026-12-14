// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.share

import android.content.Context
import android.net.Uri
import androidx.compose.ui.platform.Clipboard
import app.R
import app.SingBoxEndpointState
import engine.singbox.config.SingBoxJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import ui.clipboard.setPlainText
import ui.feedback.AndroidToastTipNotifier
import utils.stringOrNull

internal enum class EndpointShareAction {
    QR_CODE,
    URL,
    QR_JSON,
    JSON,
}

internal fun endpointShareActions(shareUrl: String?): List<EndpointShareAction> = buildList {
    if (!shareUrl.isNullOrBlank()) {
        add(EndpointShareAction.QR_CODE)
        add(EndpointShareAction.URL)
    }
    add(EndpointShareAction.QR_JSON)
    add(EndpointShareAction.JSON)
}

internal fun endpointShareJson(json: String, compact: Boolean = false): String {
    val endpoint = SingBoxJson.parseToJsonElement(json) as? JsonObject
        ?: throw IllegalArgumentException("Stored endpoint is not a JSON object")
    val format = if (compact) CompactEndpointJson else SingBoxJson
    return format.encodeToString(
        JsonElement.serializer(),
        JsonObject(endpoint - setOf("tag", "detour", "domain_resolver", "inner_domain_resolver")),
    )
}

internal suspend fun Clipboard.copyEndpointText(text: String, context: Context, notifier: AndroidToastTipNotifier) {
    try {
        setPlainText(text)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        notifier.show(context.getString(R.string.endpoint_copy_failed))
        return
    }
    notifier.show(context.getString(R.string.common_copied))
}

internal fun endpointsExportDocument(endpoints: List<SingBoxEndpointState>, entries: List<JsonObject>): String {
    val used = mutableSetOf<String>()
    val tags = endpoints.associate { endpoint ->
        val base = endpoint.remarks.trim().ifEmpty { endpoint.type }
        var name = base
        var suffix = 2
        while (!used.add(name)) name = "$base (" + suffix++ + ")"
        endpoint.tag to name
    }
    val portable = entries.mapIndexed { index, entry ->
        val tag = endpoints[index].tag
        val detour = entry.stringOrNull("detour")
        val fields = (entry - "domain_resolver" - "inner_domain_resolver" - "detour").toMutableMap()
        fields["tag"] = JsonPrimitive(tags.getValue(tag))
        if (detour != tag) tags[detour]?.let { fields["detour"] = JsonPrimitive(it) }
        JsonObject(fields)
    }
    val document = buildJsonObject {
        put("endpoints", JsonArray(portable))
    }
    return SingBoxJson.encodeToString(JsonElement.serializer(), document)
}

internal suspend fun Context.writeEndpointShareDocument(uri: Uri, content: String) {
    withContext(Dispatchers.IO) {
        val stream = contentResolver.openOutputStream(uri)
            ?: error("Unable to open the endpoint export document")
        stream.bufferedWriter(Charsets.UTF_8).use { writer -> writer.write(content) }
    }
}

internal const val DefaultEndpointExportFileName = "endpoints.json"

private val CompactEndpointJson = Json {
    explicitNulls = false
}
