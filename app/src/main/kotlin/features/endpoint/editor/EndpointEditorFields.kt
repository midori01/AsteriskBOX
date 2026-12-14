// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.R
import features.settings.SettingsDropdownRow
import features.settings.SettingsSectionCard
import features.settings.SettingsSectionTitle
import features.settings.SettingsSwitchRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import ui.components.AsteriskFilterChip
import ui.components.AsteriskNoWrapTextField
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.theme.asteriskSurfaceStyle
import ui.icons.AsteriskIcons as Icons

internal data class EndpointChoices(val values: List<String>, val labels: List<String>)

private val LocalEndpointRevealInsets = staticCompositionLocalOf { PaddingValues() }

private class EndpointReveal(private val insets: PaddingValues, private val density: Density) {
    private val requester = BringIntoViewRequester()
    private var size = IntSize.Zero
    val modifier = Modifier.bringIntoViewRequester(requester).onSizeChanged { size = it }

    suspend fun reveal() = with(density) {
        requester.bringIntoView(
            Rect(
                0f,
                -insets.calculateTopPadding().toPx(),
                size.width.toFloat(),
                size.height + insets.calculateBottomPadding().toPx(),
            ),
        )
    }
}

@Composable
private fun rememberEndpointReveal(): EndpointReveal {
    val insets = LocalEndpointRevealInsets.current
    val density = LocalDensity.current
    return remember(insets, density) { EndpointReveal(insets, density) }
}

@Composable
internal fun EndpointForm(
    document: EndpointEditorDocument,
    saveAttempt: Int,
    errors: Map<String, EndpointFieldError>,
    resolvers: EndpointChoices,
    enabled: Boolean,
    revealInsets: PaddingValues,
    onChange: (EndpointEditorDocument) -> Unit,
) = CompositionLocalProvider(LocalEndpointRevealInsets provides revealInsets) {
    val context = LocalContext.current
    val first = remember(saveAttempt) { errors.keys.firstOrNull() }
    endpointSections(document.type).forEach { section ->
        val fields = section.fields.filter { document.visible(it.path) }
        val sectionErrors = errors.filterKeys { path ->
            if (path in listOf("detour", "domain_resolver", "domain_resolver.server")) return@filterKeys false
            section.fields.any { it.path == path || path.startsWith(it.path + ".") || it.path.startsWith("$path.") }
        }
        if (fields.isEmpty() && sectionErrors.isEmpty()) return@forEach
        key(section.titleRes) {
            var expanded by rememberSaveable {
                mutableStateOf(section.expanded || fields.any { document.has(it.path) })
            }
            val reveal = rememberEndpointReveal()
            LaunchedEffect(saveAttempt) {
                if (sectionErrors.isNotEmpty()) expanded = true
                if (first in sectionErrors && fields.none {
                        it.path == first && it.kind != EndpointFieldKind.OBJECT_LIST ||
                            first?.startsWith(it.path + ".") == true
                    }
                ) {
                    withFrameNanos { }
                    reveal.reveal()
                }
            }
            EndpointHeading(
                stringResource(section.titleRes),
                expanded,
                sectionErrors.isNotEmpty(),
                reveal.modifier,
            ) { expanded = !expanded }
            val summary = when (section.titleRes) {
                R.string.endpoint_section_dial -> if (document.viaDetour) R.string.endpoint_detour_hint
                    else R.string.endpoint_dial_summary
                R.string.endpoint_section_tls -> if (document.type == "masque-client") {
                    R.string.outbound_editor_section_tls_summary
                } else null
                R.string.endpoint_section_http -> R.string.endpoint_http_summary
                else -> null
            }
            val card = if (expanded) Modifier else Modifier.clickable { expanded = true }
            SettingsSectionCard(modifier = card, bottomPadding = 0.dp) {
                Column {
                    Text(
                        if (summary != null) stringResource(summary)
                        else if (expanded) fields.take(3).joinToString(" · ") { context.getString(it.labelRes) }
                        else pluralStringResource(R.plurals.endpoint_option_count, fields.size, fields.size),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (expanded) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
                sectionErrors.forEach { (path, error) ->
                    if (expanded && fields.none { it.path == path || path.startsWith(it.path + ".") }) {
                        Text(
                            error.localized(LocalContext.current, document.type, path),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Column(if (sectionErrors.isEmpty()) Modifier.animateContentSize(AsteriskMotion.contentSize()) else Modifier) {
                    if (expanded) section.fields.forEach { field ->
                        key(field.path) {
                            AnimatedVisibility(field in fields) {
                                val bypassed = section.titleRes == R.string.endpoint_section_dial && document.viaDetour &&
                                    !field.path.startsWith("domain_resolver.") && field.path !in listOf("udp_gso", "fallback_delay")
                                EndpointEditorField(
                                    field, document, saveAttempt, first, errors, resolvers, enabled && !bypassed, onChange,
                                )
                            }
                        }
                    }
                    val endsWithTextField = expanded && when (fields.lastOrNull()?.kind) {
                        EndpointFieldKind.TEXT, EndpointFieldKind.INTEGER, EndpointFieldKind.DURATION,
                        EndpointFieldKind.TEXT_LIST, EndpointFieldKind.MULTILINE, EndpointFieldKind.KEY_VALUE -> true
                        else -> false
                    }
                    if (expanded) Spacer(Modifier.height(if (endsWithTextField) 10.dp else 4.dp))
                }
            }
        }
    }
}

@Composable
private fun EndpointHeading(
    title: String,
    expanded: Boolean,
    error: Boolean,
    modifier: Modifier = Modifier,
    nested: Boolean = false,
    onClick: () -> Unit,
) {
    val state = stringResource(
        if (expanded) R.string.sing_box_proxies_group_expanded else R.string.sing_box_proxies_group_collapsed,
    )
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).semantics {
            heading()
            stateDescription = state
        }.padding(end = if (nested) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (nested) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            } else {
                SettingsSectionTitle(title, if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        }
        Icon(Icons.Rounded.ExpandMore, null, Modifier.rotate(if (expanded) 180f else 0f))
    }
}

@Composable
internal fun EndpointEditorField(
    field: EndpointFieldSpec,
    document: EndpointEditorDocument,
    saveAttempt: Int,
    first: String?,
    errors: Map<String, EndpointFieldError>,
    references: EndpointChoices,
    enabled: Boolean,
    onChange: (EndpointEditorDocument) -> Unit,
) {
    val path = field.path
    val label = stringResource(field.labelRes)
    val input = document.text(path)
    val error = errors[path]?.localized(LocalContext.current, document.type, path)
    val target = if (path == first && field.kind != EndpointFieldKind.OBJECT_LIST) {
        val reveal = rememberEndpointReveal()
        LaunchedEffect(saveAttempt) {
            withFrameNanos { }
            reveal.reveal()
        }
        reveal.modifier
    } else Modifier
    val padding = target.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
    val hint = when {
        path == "system" || path == "system_interface" -> R.string.endpoint_system_hint
        !document.activeFlavor(path) -> R.string.endpoint_inactive_hint
        field.kind == EndpointFieldKind.DURATION -> R.string.endpoint_duration_hint
        path.endsWith(".persistent_keepalive_interval") -> R.string.endpoint_seconds_hint
        path in listOf("mss_fix", "fragment", "renegotiate_bytes", "initial_packet_size") -> R.string.endpoint_bytes_hint
        path in listOf("replay_window", "renegotiate_packets") -> R.string.endpoint_packets_hint
        path == "redirect_private" || path == "redirect_gateway_flags" -> R.string.endpoint_redirect_hint
        path != "protect_path" && path.endsWith("_path") || path in listOf("state_directory", "taildrop_directory") -> R.string.endpoint_path_hint
        path == "auth_key" -> R.string.endpoint_login_hint
        path == "external_auth_disabled" || path.endsWith(".promote") || path == "static_challenge" ||
            (path == "auth_retry" && input == "interact") -> R.string.endpoint_interactive_hint
        field.kind == EndpointFieldKind.TEXT_LIST -> R.string.endpoint_list_hint
        else -> null
    }
    val support = error ?: hint?.let { stringResource(it) }
    when (field.kind) {
        EndpointFieldKind.OBJECT_LIST -> {
            if (hint != null) Text(stringResource(hint), modifier = padding, style = MaterialTheme.typography.bodySmall)
            val items = (document[path] as? JsonArray).orEmpty()
            fun update(values: List<JsonElement>) {
                onChange(document.set(path, if (values.isEmpty()) null else JsonArray(values)))
            }
            val style = asteriskSurfaceStyle()
            val ids = remember { MutableList(items.size) { Any() } }
            items.indices.forEach { index ->
                key(ids[index]) {
                    val prefix = "$path.$index."
                    val hasErrors = errors.keys.any { it.startsWith(prefix) }
                    var expanded by rememberSaveable { mutableStateOf(true) }
                    LaunchedEffect(saveAttempt) { if (hasErrors) expanded = true }
                    val identifier = when (path) {
                        "servers", "peers" -> {
                            val host = document.text(prefix + if (path == "servers") "server" else "address")
                            val port = document.text(prefix + if (path == "servers") "server_port" else "port")
                            if (host.isBlank()) document.text(prefix + "public_key").take(8)
                            else if (port.isBlank()) host else "$host:$port"
                        }
                        "form_entries" -> document.text(prefix + "name").ifBlank { document.text(prefix + "form_id") }
                        "tncc.certificates" -> document.text(prefix + "certificate_path").substringAfterLast('/')
                            .ifBlank { document.text(prefix + "certificate").takeIf(String::isNotEmpty)
                                ?.hashCode()?.toUInt()?.toString(16).orEmpty() }
                        "pull_filters" -> document.text(prefix + "action")
                        else -> ""
                    }
                    val title = "$label ${index + 1}" +
                        if (!expanded && identifier.isNotBlank()) " · $identifier" else ""
                    val cardModifier = if (hasErrors) padding else padding.animateContentSize(AsteriskMotion.contentSize())
                    Card(
                        modifier = cardModifier,
                        colors = CardDefaults.cardColors(
                            containerColor = style.cardColor(false, MaterialTheme.colorScheme.surfaceContainerHigh),
                        ),
                        shape = AsteriskShapeTokens.InnerContainer,
                        border = style.cardBorder,
                    ) {
                        EndpointHeading(
                            title, expanded, hasErrors,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            nested = true,
                        ) { expanded = !expanded }
                        if (expanded) {
                            field.children.forEach { child ->
                                EndpointEditorField(
                                    child.copy(path = prefix + child.path), document, saveAttempt, first, errors,
                                    references, enabled, onChange,
                                )
                            }
                        }
                        Row(modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp)) {
                            IconButton(
                                enabled = enabled && index > 0,
                                onClick = {
                                    ids.apply { add(index - 1, removeAt(index)) }
                                    update(items.toMutableList().apply { add(index - 1, removeAt(index)) })
                                },
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.endpoint_move_up))
                            }
                            IconButton(
                                enabled = enabled && index < items.lastIndex,
                                onClick = {
                                    ids.apply { add(index + 1, removeAt(index)) }
                                    update(items.toMutableList().apply { add(index + 1, removeAt(index)) })
                                },
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, stringResource(R.string.endpoint_move_down))
                            }
                            IconButton(
                                enabled = enabled,
                                onClick = {
                                    ids.apply { removeAt(index) }
                                    update(items.toMutableList().apply { removeAt(index) })
                                },
                            ) {
                                Icon(Icons.Rounded.Delete, stringResource(R.string.common_delete))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
            Column(modifier = padding, horizontalAlignment = Alignment.End) {
                if (items.isEmpty()) {
                    Text(
                        stringResource(R.string.outbound_editor_key_value_empty),
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = {
                        ids.add(Any())
                        update(items + JsonObject(emptyMap()))
                    },
                    enabled = enabled,
                ) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.endpoint_add_item, label))
                }
            }
        }
        EndpointFieldKind.SELECT, EndpointFieldKind.BOOLEAN, EndpointFieldKind.REFERENCE -> {
            val icon = field.editorIcon()
            if (field.kind == EndpointFieldKind.BOOLEAN &&
                path !in listOf("gso", "system_interface_gso", "capsule_include_context_id", "udp_gso", "udp_fragment")
            ) {
                SettingsSwitchRow(
                    modifier = target,
                    title = label,
                    icon = icon,
                    summary = hint?.let { stringResource(it) }.orEmpty(),
                    checked = input == "true",
                    enabled = enabled,
                    onCheckedChange = { onChange(document.edit(field, if (it) "true" else "")) },
                )
            } else {
                val unset = stringResource(R.string.common_not_specified)
                val choices = when (field.kind) {
                    EndpointFieldKind.REFERENCE -> references
                    EndpointFieldKind.BOOLEAN -> EndpointChoices(
                        listOf("", "true", "false"),
                        listOf(unset, stringResource(R.string.common_enabled), stringResource(R.string.common_disabled)),
                    )
                    else -> EndpointChoices(listOf("") + field.options, listOf(unset) + field.options.map { option ->
                        when {
                            path == "version" && option == "0" -> stringResource(R.string.outbound_editor_http_version_auto)
                            path == "version" && option == "1" -> "HTTP/1.1"
                            path == "version" -> "HTTP/$option"
                            option == "tcp" -> stringResource(R.string.common_tcp)
                            option == "udp" -> stringResource(R.string.common_udp)
                            else -> endpointOptionLabel(option)
                        }
                    })
                }
                val index = choices.values.indexOf(input)
                SettingsDropdownRow(
                    modifier = target,
                    title = label,
                    icon = icon,
                    summary = hint?.let { stringResource(it) }.orEmpty(),
                    items = if (index < 0) choices.labels + input else choices.labels,
                    selectedIndex = if (index < 0) choices.labels.size else index,
                    onSelectedIndexChange = { selected ->
                        choices.values.getOrNull(selected)?.let { onChange(document.edit(field, it)) }
                    },
                    enabled = enabled,
                )
            }
        }
        EndpointFieldKind.KEY_VALUE -> {
            var entries by remember(field.path) { mutableStateOf(document.headerEntries()) }

            fun update(updated: List<Pair<String, String>>) {
                entries = updated
                onChange(document.setHeaders(updated))
            }

            val style = asteriskSurfaceStyle()
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .animateContentSize(animationSpec = AsteriskMotion.contentSize()),
                colors = CardDefaults.cardColors(
                    containerColor = style.cardColor(false, MaterialTheme.colorScheme.surfaceContainerHigh),
                ),
                shape = AsteriskShapeTokens.InnerContainer,
                border = style.cardBorder,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge)
                    if (entries.isEmpty()) {
                        Text(
                            stringResource(R.string.outbound_editor_key_value_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    entries.forEachIndexed { index, (key, value) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                enabled = enabled,
                                value = key,
                                onValueChange = { newKey ->
                                    update(entries.toMutableList().also { it[index] = newKey to value })
                                },
                                label = { Text(stringResource(R.string.outbound_editor_key)) },
                                singleLine = true,
                                shape = AsteriskShapeTokens.InnerContainer,
                                modifier = Modifier.weight(0.42f),
                            )
                            OutlinedTextField(
                                enabled = enabled,
                                value = value,
                                onValueChange = { newValue ->
                                    update(entries.toMutableList().also { it[index] = key to newValue })
                                },
                                label = { Text(stringResource(R.string.outbound_editor_value)) },
                                singleLine = true,
                                shape = AsteriskShapeTokens.InnerContainer,
                                modifier = Modifier.weight(0.58f),
                            )
                            IconButton(
                                enabled = enabled,
                                onClick = {
                                    update(entries.toMutableList().also { it.removeAt(index) })
                                },
                            ) {
                                Icon(Icons.Rounded.Delete, stringResource(R.string.common_delete))
                            }
                        }
                    }
                    TextButton(
                        enabled = enabled,
                        onClick = { entries = entries + ("" to "") },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.common_add))
                    }
                }
            }
        }
        EndpointFieldKind.MULTI_SELECT -> {
            val selected = input.lines().filter(String::isNotBlank)
            Column(modifier = padding.animateContentSize(AsteriskMotion.contentSize())) {
                Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    hint?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                    val unknown = selected.filter { item -> field.options.none { field.matchesOption(item, it) } }
                    (field.options + unknown.distinct()).forEach { option ->
                        val checked = selected.any { field.matchesOption(it, option) }
                        AsteriskFilterChip(
                            selected = checked,
                            enabled = enabled,
                            onClick = {
                                val values = if (checked) selected.filterNot { field.matchesOption(it, option) }
                                else selected + option
                                onChange(document.edit(field, values.joinToString("\n")))
                            },
                            label = option,
                        )
                    }
                }
            }
        }
        else -> {
            val multiline = path.startsWith("warp.") || field.kind in listOf(
                EndpointFieldKind.MULTILINE, EndpointFieldKind.TEXT_LIST,
            )
            var draft by remember(path) { mutableStateOf(input to input) }
            val value = if (draft.first == input) draft.second else input
            val edit: (String) -> Unit = {
                val updated = document.edit(field, it)
                draft = updated.text(path) to it
                onChange(updated)
            }
            val supporting: (@Composable () -> Unit)? = support?.let { { Text(it) } }
            Row(modifier = padding, verticalAlignment = Alignment.CenterVertically) {
                if (multiline) {
                    AsteriskNoWrapTextField(
                        value = value,
                        onValueChange = edit,
                        label = { Text(label) },
                        modifier = Modifier.weight(1f),
                        isError = error != null,
                        minLines = if (field.kind == EndpointFieldKind.MULTILINE) 3 else 1,
                        enabled = enabled,
                        supportingText = supporting,
                    )
                } else {
                    OutlinedTextField(
                        value = value,
                        onValueChange = edit,
                        label = { Text(label) },
                        modifier = Modifier.weight(1f),
                        enabled = enabled,
                        isError = error != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when {
                                field.kind == EndpointFieldKind.INTEGER -> KeyboardType.Number
                                path.endsWith("_url") || (document.type == "openconnect" && path == "server") ->
                                    KeyboardType.Uri
                                else -> KeyboardType.Text
                            },
                            imeAction = ImeAction.Next,
                        ),
                        supportingText = supporting,
                        shape = AsteriskShapeTokens.InnerContainer,
                    )
                }
                if (field.signed) {
                    IconButton(enabled = enabled, onClick = {
                        edit(if (value.startsWith("-")) value.drop(1) else "-$value")
                    }) {
                        Icon(Icons.Rounded.Remove, stringResource(R.string.endpoint_change_sign))
                    }
                }
            }
            return
        }
    }
    if (error != null) {
        Text(
            error,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

private fun EndpointFieldSpec.editorIcon(): ImageVector = when {
    path.contains("route") || path.contains("exit_node") -> Icons.AutoMirrored.Rounded.AltRoute
    path == "system" || path.endsWith("gso") -> Icons.Rounded.SettingsEthernet
    path == "warp.enabled" -> Icons.Rounded.Security
    path == "server" || path.startsWith("domain_resolver") -> Icons.Rounded.Dns
    path == "server_port" || path.endsWith("_port") -> Icons.Rounded.SettingsEthernet
    path.contains("password") ||
        path.endsWith("psk") ||
        path.contains("private_key") ||
        path in setOf("auth", "auth_str") -> Icons.Rounded.Lock
    path.contains("certificate") -> Icons.Rounded.VpnLock
    path.endsWith("server_name") -> Icons.Rounded.Language
    path.contains("insecure") -> Icons.Rounded.Warning
    path.contains("upload") || path.startsWith("up_") -> Icons.Rounded.Upload
    path.contains("download") || path.startsWith("down_") -> Icons.Rounded.Download
    path.contains("bandwidth") || path.contains("congestion") -> Icons.Rounded.Speed
    path.contains("timeout") ||
        path.contains("interval") ||
        path.contains("delay") ||
        path.contains("keep_alive") ||
        path.contains("heartbeat") -> Icons.Rounded.Timer
    path == "detour" -> Icons.AutoMirrored.Rounded.AltRoute
    path.startsWith("transport.") ||
        path.contains("headers") ||
        path.endsWith("path") ||
        path.endsWith("host") -> Icons.Rounded.Http
    path.startsWith("multiplex.") -> Icons.Rounded.Hub
    path.contains("network") ||
        path.contains("interface") ||
        path.contains("address") -> Icons.Rounded.Public
    path.contains("fingerprint") ||
        path.contains("public_key") ||
        path.contains("short_id") ||
        path.contains("uuid") -> Icons.Rounded.Policy
    path.startsWith("tls.") -> Icons.Rounded.Security
    path.contains("version") ||
        path.contains("method") ||
        path.contains("mode") ||
        path.contains("flow") -> Icons.Rounded.DataObject
    kind in setOf(EndpointFieldKind.TEXT_LIST, EndpointFieldKind.MULTI_SELECT) ->
        Icons.Rounded.ViewAgenda
    kind == EndpointFieldKind.INTEGER -> Icons.Rounded.DataUsage
    kind == EndpointFieldKind.REFERENCE -> Icons.Rounded.Dns
    else -> Icons.Rounded.Tune
}

internal fun EndpointFieldError.localized(context: Context, type: String, path: String): String {
    val sections = endpointSections(type)
    fun label(key: String): String {
        val fields = sections.flatMap { it.fields }
        fields.firstOrNull { it.path == key }?.let { return context.getString(it.labelRes) }
        for (field in fields) {
            if (!key.startsWith(field.path + ".")) continue
            val suffix = key.removePrefix(field.path + ".")
            val index = suffix.substringBefore('.').toIntOrNull() ?: continue
            val child = field.children.firstOrNull { it.path == suffix.substringAfter('.') } ?: continue
            return context.getString(field.labelRes) + " " + (index + 1) + " · " + context.getString(child.labelRes)
        }
        val section = sections.firstOrNull { section -> section.fields.any { it.path.startsWith("$key.") } }
        return context.getString(section?.titleRes ?: R.string.endpoint_editor_json)
    }
    if (message == R.string.unsupported_by_core) return context.getString(message, argument)
    val detail = context.getString(message, if (argument.isEmpty()) "" else label(argument))
    return if (message == R.string.outbound_editor_field_invalid) detail else label(path) + ": " + detail
}

@Composable
private fun endpointOptionLabel(option: String): String = when (option) {
    "all" -> stringResource(R.string.common_all)
    "disabled" -> stringResource(R.string.common_disabled)
    "endpoint_independent" -> stringResource(R.string.endpoint_option_endpoint_independent)
    "address_dependent" -> stringResource(R.string.endpoint_option_address_dependent)
    "address_and_port_dependent" -> stringResource(R.string.endpoint_option_address_and_port_dependent)
    "as_is" -> stringResource(R.string.endpoint_option_as_is)
    "prefer_ipv4" -> stringResource(R.string.endpoint_option_prefer_ipv4)
    "prefer_ipv6" -> stringResource(R.string.endpoint_option_prefer_ipv6)
    "ipv4_only" -> stringResource(R.string.endpoint_option_ipv4_only)
    "ipv6_only" -> stringResource(R.string.endpoint_option_ipv6_only)
    "wrong-sequence" -> stringResource(R.string.endpoint_option_wrong_sequence)
    "wrong-checksum" -> stringResource(R.string.endpoint_option_wrong_checksum)
    "wrong-ack" -> stringResource(R.string.endpoint_option_wrong_ack)
    "wrong-md5" -> stringResource(R.string.endpoint_option_wrong_md5)
    "wrong-timestamp" -> stringResource(R.string.endpoint_option_wrong_timestamp)
    "extended" -> stringResource(R.string.endpoint_option_extended)
    "plain" -> stringResource(R.string.endpoint_option_plain)
    "static" -> stringResource(R.string.endpoint_option_static)
    "request" -> stringResource(R.string.endpoint_option_request)
    "stateless" -> stringResource(R.string.endpoint_option_stateless)
    "static_key" -> stringResource(R.string.endpoint_option_static_key)
    "subnet" -> stringResource(R.string.endpoint_option_subnet)
    "none" -> stringResource(R.string.endpoint_option_none)
    "nointeract" -> stringResource(R.string.endpoint_option_nointeract)
    "interact" -> stringResource(R.string.endpoint_option_interact)
    "server" -> stringResource(R.string.endpoint_option_server)
    "client" -> stringResource(R.string.endpoint_option_client)
    "subject" -> stringResource(R.string.endpoint_option_subject)
    "name" -> stringResource(R.string.endpoint_option_name)
    "name-prefix" -> stringResource(R.string.endpoint_option_name_prefix)
    "legacy" -> stringResource(R.string.endpoint_option_legacy)
    "preferred" -> stringResource(R.string.endpoint_option_preferred)
    "insecure" -> stringResource(R.string.endpoint_option_insecure)
    "fixed" -> stringResource(R.string.endpoint_option_fixed)
    "no" -> stringResource(R.string.endpoint_option_no)
    "yes" -> stringResource(R.string.endpoint_option_yes)
    "off" -> stringResource(R.string.endpoint_option_off)
    "adaptive" -> stringResource(R.string.endpoint_option_adaptive)
    "asym" -> stringResource(R.string.endpoint_option_asym)
    "migrate" -> stringResource(R.string.endpoint_option_migrate)
    "accept" -> stringResource(R.string.endpoint_option_accept)
    "ignore" -> stringResource(R.string.endpoint_option_ignore)
    "reject" -> stringResource(R.string.endpoint_option_reject)
    "udp_encapsulation" -> stringResource(R.string.endpoint_option_udp_encapsulation)
    "required" -> stringResource(R.string.endpoint_option_required)
    "reno" -> "Reno"
    "cubic" -> "CUBIC"
    "bbr" -> "BBR"
    "new_reno" -> "New Reno"
    "go" -> "Go"
    "anyconnect" -> "AnyConnect"
    "gp" -> "GlobalProtect"
    "fortinet" -> "Fortinet"
    "f5" -> "F5"
    "pulse" -> "Pulse"
    "nc" -> "Network Connect"
    "linux" -> "Linux"
    "linux-64" -> "Linux (64-bit)"
    "win" -> "Windows"
    "mac-intel" -> "macOS (Intel)"
    "android" -> "Android"
    "apple-ios" -> "iOS"
    "totp" -> "TOTP"
    "hotp" -> "HOTP"
    "stoken" -> "SecurID"
    "oidc" -> "OpenID Connect"
    "tls" -> "TLS"
    "udp4" -> "UDP (IPv4)"
    "udp6" -> "UDP (IPv6)"
    "tcp4" -> "TCP (IPv4)"
    "tcp6" -> "TCP (IPv6)"
    "net30" -> "Net30"
    "p2p" -> "P2P"
    "suiteb" -> "Suite B"
    "tls_auth" -> "TLS Auth"
    "tls_crypt" -> "TLS Crypt"
    "tls_crypt_v2" -> "TLS Crypt v2"
    "mtu" -> "MTU"
    "lzo" -> "LZO"
    "lz4" -> "LZ4"
    "lz4-v2" -> "LZ4 v2"
    "stub" -> "Stub"
    "stub-v2" -> "Stub v2"
    else -> option
}
