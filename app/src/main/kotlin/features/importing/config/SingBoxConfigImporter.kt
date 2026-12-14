package features.importing.config

import app.AppState
import app.CustomResourceFileState
import app.EndpointResolverFields
import app.ManagedDirectOutboundTag
import app.ManagedTagKind
import app.OutboundGroupState
import app.OutboundState
import app.R
import app.SingBoxDnsRuleState
import app.SingBoxDnsServerState
import app.SingBoxEndpointState
import app.SingBoxRouteRuleState
import app.SingBoxSelectorState
import app.SupportedSingBoxSelectorTypes
import app.managedCustomRuleSetTag
import app.managedOutboundGroupSelectorTag
import app.managedOutboundGroupLandingTag
import app.managedTagIdentityOrNull
import app.nextAvailableOutboundGroupId
import app.sanitizeCustomResourceFileName
import app.withCanonicalManagedTagReferences
import app.withCompatibleProxyAppListMode
import app.withRemovedManagedOutboundTags
import app.withSettledConfigRestart
import engine.singbox.SingBoxLogLevels
import engine.singbox.config.DnsConfigurationServerTypes
import engine.singbox.config.encodeSingBoxJson
import engine.singbox.config.parseSingBoxJson
import features.dns.ManagedFakeIpDnsTag
import features.endpoint.usecase.importer.SingBoxEndpointImporter
import features.importing.ImportIssueReason
import features.importing.MaxTransientImportDetails
import features.importing.requireImportCandidateCount
import features.importing.sanitizeImportMessage
import features.outbound.usecase.importer.SingBoxOutboundConfigFormatter
import features.outbound.usecase.importer.SingBoxOutboundImporter
import features.resources.isValidHttpResourceUrl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal enum class ConfigIssueGroup(val title: Int) {
    Automatic(R.string.config_import_automatic),
    Skipped(R.string.config_import_skipped),
    Adjusted(R.string.config_import_adjusted),
}

internal data class ConfigImportIssue(val message: Int, val arguments: List<String>)

internal data class ConfigImportPlan(
    val snapshot: AppState,
    val state: AppState,
    val counts: List<Int>,
    val issues: Map<ConfigIssueGroup, List<ConfigImportIssue>>,
    val omitted: Map<ConfigIssueGroup, Int>,
    val newFiles: List<CustomResourceFileState>,
)

internal class ConfigImportField(val field: String, val missing: Boolean = false) : IllegalArgumentException()

internal fun JsonElement?.importString(): String? =
    (this as? JsonPrimitive)?.takeIf { it !== JsonNull && it.isString }?.content

internal fun JsonObject.text(field: String, default: String = ""): String =
    this[field]?.takeUnless { it === JsonNull }?.let { it.importString() ?: throw ConfigImportField(field) } ?: default

internal fun JsonObject.flag(field: String): Boolean =
    this[field]?.takeUnless { it === JsonNull }?.let {
        (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
            ?: throw ConfigImportField(field)
    } ?: false

internal fun JsonObject.number(field: String, default: String = ""): String =
    this[field]?.takeUnless { it === JsonNull }?.let {
        (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.content
            ?.takeIf { value -> value.toLongOrNull() != null } ?: throw ConfigImportField(field)
    } ?: default

internal fun JsonObject.section(field: String): JsonObject? =
    this[field]?.let { it as? JsonObject ?: throw ConfigImportField(field) }

internal fun JsonObject.entries(field: String): JsonArray =
    this[field]?.let { it as? JsonArray ?: throw ConfigImportField(field) } ?: JsonArray(emptyList())

internal fun JsonObject.only(fields: Set<String>) {
    keys.firstOrNull { it !in fields }?.let { throw ConfigImportField(it) }
}

internal fun importValues(element: JsonElement, field: String, read: (JsonElement) -> String?): List<String> {
    val entries = if (element is JsonArray) element else listOf(element)
    if (entries.isEmpty()) throw ConfigImportField(field)
    return entries.map { read(it)?.takeIf(String::isNotBlank) ?: throw ConfigImportField(field) }
}

internal fun JsonObject.members(field: String): List<String> =
    this[field]?.takeUnless { it is JsonArray && it.isEmpty() }
        ?.takeUnless { it === JsonNull }
        ?.let { importValues(it, field) { value -> value.importString() } }.orEmpty()

internal data class ConfigImportItem(val label: String, val json: JsonObject) {
    val sourceTag: String get() = json["tag"].importString().orEmpty()
}

internal class ConfigImportIds(first: Int, existing: List<Int>) {
    private val used = existing.toSet()
    var next = first.coerceAtLeast(1)
        private set

    fun allocate(): Int {
        while (next in used) next++
        return next++
    }
}

private val OutboundKinds = setOf(
    ManagedTagKind.OUTBOUND, ManagedTagKind.ENDPOINT, ManagedTagKind.SELECTOR, ManagedTagKind.DIRECT_OUTBOUND,
)
internal val ImportDnsKinds = setOf(ManagedTagKind.DNS_SERVER, ManagedTagKind.FAKE_IP_DNS)

internal enum class ConfigTagNamespace(val kinds: Set<ManagedTagKind>) {
    Outbound(OutboundKinds),
    Dns(ImportDnsKinds),
    RuleSet(setOf(ManagedTagKind.CUSTOM_RULE_SET)),
    Evaluation(setOf(ManagedTagKind.DNS_EVALUATION)),
}

internal class SingBoxConfigImporter(private val snapshot: AppState, internal val replace: Boolean) {
    private val tags = ConfigTagNamespace.entries.associateWith { mutableMapOf<String, String>() }
    private var ambiguousTags = emptyMap<ConfigTagNamespace, Set<String>>()
    private val issues = ConfigIssueGroup.entries.associateWith { mutableListOf<ConfigImportIssue>() }
    private val omitted = mutableMapOf<ConfigIssueGroup, Int>()
    private val blockTags = mutableSetOf<String>()
    private val dnsOutboundTags = mutableSetOf<String>()
    internal var configurationTags: Set<String> = emptySet()
        private set
    internal var dnsPreferredByTags: Set<String> = emptySet()
        private set
    internal var routePreferredByTags: Set<String> = emptySet()
        private set

    internal fun note(group: ConfigIssueGroup, message: Int, vararg arguments: String) {
        val list = issues.getValue(group)
        if (list.size >= MaxTransientImportDetails) {
            omitted[group] = (omitted[group] ?: 0) + 1
        } else {
            list += ConfigImportIssue(message, arguments.map { sanitizeImportMessage(it).take(160) })
        }
    }

    internal fun unsupportedFields(label: String, source: JsonObject, supported: Set<String>) {
        source.keys.filterNot(supported::contains).forEach { key ->
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, label, key)
        }
    }

    internal inline fun <T> item(label: String, read: () -> T): T? = try {
        read()
    } catch (error: ConfigImportField) {
        note(
            ConfigIssueGroup.Skipped,
            if (error.missing) R.string.config_import_reference_required else R.string.config_import_field_skipped,
            label,
            error.field,
        )
        null
    }

    internal fun items(section: JsonObject, field: String, label: String): List<ConfigImportItem> {
        val entries = section.entries(field)
        requireImportCandidateCount(entries.size)
        return entries.mapIndexedNotNull { index, value ->
            val indexLabel = "$label #${index + 1}"
            val json = value as? JsonObject
            if (json == null) {
                note(ConfigIssueGroup.Skipped, R.string.config_import_invalid_item, indexLabel)
                null
            } else {
                val tag = json["tag"].importString()
                ConfigImportItem(if (tag.isNullOrBlank()) indexLabel else "$indexLabel ($tag)", json)
            }
        }
    }

    internal fun register(source: ConfigImportItem, target: String): Boolean {
        val tag = source.json.text("tag")
        if (tag.isEmpty()) return true
        if (tag.isBlank()) throw ConfigImportField("tag")
        val namespace = namespaceOf(target)
        if (rejectAmbiguousTag(namespace, source)) return false
        tags.getValue(namespace)[tag] = target
        return true
    }

    internal fun rejectAmbiguousTag(namespace: ConfigTagNamespace, source: ConfigImportItem): Boolean {
        if (source.sourceTag !in ambiguousTags[namespace].orEmpty()) return false
        note(ConfigIssueGroup.Skipped, R.string.config_import_duplicate_tag, source.label)
        return true
    }

    private fun namespaceOf(target: String): ConfigTagNamespace {
        val kind = managedTagIdentityOrNull(target)?.kind
        return ConfigTagNamespace.entries.first { kind in it.kinds }
    }

    internal fun forget(tag: String) {
        tags.getValue(namespaceOf(tag)).values.removeAll { it == tag }
    }

    internal fun reference(source: String, kinds: Set<ManagedTagKind>): String? =
        ConfigTagNamespace.entries.firstOrNull { namespace -> kinds.any(namespace.kinds::contains) }
            ?.let { tags.getValue(it)[source] }
            ?.takeIf { managedTagIdentityOrNull(it)?.kind in kinds }

    internal fun outboundReference(source: String): String? = reference(source, OutboundKinds)

    internal fun isBlock(source: String): Boolean =
        source in blockTags && source !in tags.getValue(ConfigTagNamespace.Outbound)

    internal fun isDnsOutbound(source: String): Boolean =
        source in dnsOutboundTags && source !in tags.getValue(ConfigTagNamespace.Outbound)

    internal fun optionalReference(label: String, field: String, source: String, resolve: (String) -> String?): String {
        if (source.isBlank()) return ""
        return resolve(source) ?: run {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_reference_ignored, label, field, source)
            ""
        }
    }

    internal fun requiredReference(field: String, source: String, resolve: (String) -> String?): String =
        resolve(source) ?: throw ConfigImportField("$field ($source)", missing = true)

    internal fun dialDetour(label: String, source: String): String =
        optionalReference(label, "detour", source, ::outboundReference)
            .takeUnless { it == ManagedDirectOutboundTag }.orEmpty()

    private fun rewriteDialFields(
        label: String,
        content: String,
        resolverFields: List<String> = listOf("domain_resolver"),
    ): String {
        val json = parseSingBoxJson(content)
        val fields = json.toMutableMap()
        json["detour"]?.let {
            val target = dialDetour(label, it.importString() ?: "detour")
            if (target.isEmpty()) fields.remove("detour") else fields["detour"] = JsonPrimitive(target)
        }
        resolverFields.forEach { field ->
            val value = json[field] ?: return@forEach
            val source = if (value is JsonObject) value["server"].importString() else value.importString()
            val target = optionalReference(label, field, source ?: field) { tag ->
                reference(tag, setOf(ManagedTagKind.DNS_SERVER))
            }
            when {
                target.isEmpty() -> fields.remove(field)
                value is JsonObject -> fields[field] = JsonObject(value + ("server" to JsonPrimitive(target)))
                else -> fields[field] = JsonPrimitive(target)
            }
        }
        return encodeSingBoxJson(JsonObject(fields))
    }

    private fun selector(source: ConfigImportItem, id: Int): SingBoxSelectorState {
        val json = source.json
        val type = json.text("type")
        val urlTest = type == "urltest"
        val rawMembers = json.members("outbounds")
        unsupportedFields(
            source.label, json,
            setOf("type", "tag", "outbounds", "interrupt_exist_connections") +
                if (urlTest) setOf("url", "interval", "tolerance", "idle_timeout") else setOf("default"),
        )
        val defaults = SingBoxSelectorState(id = id, remarks = source.sourceTag.ifBlank { source.label })
        val tolerance = if (urlTest) {
            json.number("tolerance", defaults.tolerance.toString()).toIntOrNull()
                ?.takeIf { it in 0..65535 } ?: throw ConfigImportField("tolerance")
        } else defaults.tolerance
        return defaults.copy(
            type = type,
            outbounds = rawMembers,
            default = if (urlTest) "" else json.text("default"),
            url = if (urlTest) json.text("url", defaults.url).ifBlank { defaults.url } else defaults.url,
            interval = if (urlTest) json.text("interval", defaults.interval).ifBlank { defaults.interval } else defaults.interval,
            tolerance = tolerance,
            idleTimeout = if (urlTest) json.text("idle_timeout", defaults.idleTimeout).ifBlank { defaults.idleTimeout } else defaults.idleTimeout,
            interruptExistConnections = json.flag("interrupt_exist_connections"),
        )
    }

    private fun AppState.cleanRemovedOutbounds(): AppState {
        val removed = snapshot.outbounds.map(OutboundState::tag) + snapshot.endpoints.map(SingBoxEndpointState::tag) +
            snapshot.selectors.map(SingBoxSelectorState::tag) + snapshot.outboundGroups.flatMap { group ->
                listOf(managedOutboundGroupSelectorTag(group.id, group.name), managedOutboundGroupLandingTag(group.id))
            }
        return protectExistingRules(this, withRemovedManagedOutboundTags(removed.toSet()))
    }

    internal fun protectExistingRules(previous: AppState, cleaned: AppState): AppState {
        listOf(
            Triple("route.final", previous.routeFinal, cleaned.routeFinal),
            Triple("route.default_domain_resolver", previous.routeDefaultDomainResolver, cleaned.routeDefaultDomainResolver),
            Triple("dns.final", previous.dnsFinal, cleaned.dnsFinal),
        ).forEach { (field, old, new) ->
            if (old.isNotEmpty() && old != new) {
                note(ConfigIssueGroup.Adjusted, R.string.config_import_reference_ignored, field, "tag", old)
            }
        }
        val routes = previous.routeRules.associateBy(SingBoxRouteRuleState::id)
        val dns = previous.dnsRules.associateBy(SingBoxDnsRuleState::id)
        val cleanedDnsIds = cleaned.dnsRules.mapTo(mutableSetOf(), SingBoxDnsRuleState::id)
        previous.dnsRules.filter { it.id !in cleanedDnsIds }.forEach { rule ->
            note(ConfigIssueGroup.Skipped, R.string.config_import_reference_required, "dns.rules #${rule.id}", "server")
        }
        return cleaned.copy(
            routeRules = cleaned.routeRules.map { updated ->
                val old = routes[updated.id]
                if (old?.enabled == true && updated != old) {
                    note(ConfigIssueGroup.Adjusted, R.string.config_import_existing_disabled, "route.rules #${updated.id}")
                    updated.copy(enabled = false)
                } else updated
            },
            dnsRules = cleaned.dnsRules.map { updated ->
                val old = dns[updated.id]
                if (old?.enabled == true && updated != old) {
                    note(ConfigIssueGroup.Adjusted, R.string.config_import_existing_disabled, "dns.rules #${updated.id}")
                    updated.copy(enabled = false)
                } else updated
            },
        )
    }

    internal fun plan(
        root: JsonObject,
        displayName: String,
        fallbackName: String,
        formatter: SingBoxOutboundConfigFormatter,
    ): ConfigImportPlan {
        val route = root.section("route")
        val dns = root.section("dns")
        val rawOutbounds = items(root, "outbounds", "outbounds")
        val rawEndpoints = items(root, "endpoints", "endpoints")
        val rawRuleSets = route?.let { items(it, "rule_set", "route.rule_set") }.orEmpty()
        val rawDns = dns?.let { items(it, "servers", "dns.servers") }.orEmpty()
        val ruleTags = dns?.entries("rules").orEmpty().mapNotNull { rule ->
            (rule as? JsonObject)?.takeIf { it["action"].importString() == "evaluate" }?.get("tag").importString()
        }
        ambiguousTags = mapOf(
            ConfigTagNamespace.Outbound to (rawOutbounds + rawEndpoints).map(ConfigImportItem::sourceTag),
            ConfigTagNamespace.Dns to rawDns.map(ConfigImportItem::sourceTag),
            ConfigTagNamespace.RuleSet to rawRuleSets.map(ConfigImportItem::sourceTag),
            ConfigTagNamespace.Evaluation to ruleTags,
        ).mapValues { (_, sourceTags) ->
            sourceTags.filter(String::isNotEmpty).groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        }
        val replaceOutbounds = replace && ("outbounds" in root || "endpoints" in root)
        val groupId = snapshot.nextAvailableOutboundGroupId()
        val nodeIds = ConfigImportIds(snapshot.nextOutboundId, snapshot.outbounds.map(OutboundState::id))
        val endpointIds = ConfigImportIds(snapshot.nextEndpointId, snapshot.endpoints.map(SingBoxEndpointState::id))
        val selectorIds = ConfigImportIds(snapshot.nextSelectorId, snapshot.selectors.map(SingBoxSelectorState::id))
        val fileIds = ConfigImportIds(snapshot.nextCustomResourceFileId, snapshot.customResourceFiles.map(CustomResourceFileState::id))
        val nodes = mutableListOf<Pair<ConfigImportItem, OutboundState>>()
        val endpoints = mutableListOf<Pair<ConfigImportItem, SingBoxEndpointState>>()
        val selectors = mutableListOf<Pair<ConfigImportItem, SingBoxSelectorState>>()
        rawOutbounds.forEach { source ->
            item(source.label) {
                if (rejectAmbiguousTag(ConfigTagNamespace.Outbound, source)) return@item
                when (source.json.text("type")) {
                    "direct" -> if (register(source, ManagedDirectOutboundTag)) {
                        unsupportedFields(source.label, source.json, setOf("type", "tag"))
                    }
                    "block", "dns" -> {
                        val type = source.json.text("type")
                        if (source.sourceTag.isNotBlank()) {
                            (if (type == "block") blockTags else dnsOutboundTags).add(source.sourceTag)
                        }
                        if (type == "dns") {
                            note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, source.label)
                        } else {
                            note(ConfigIssueGroup.Adjusted, R.string.config_import_block, source.label)
                        }
                    }
                    in SupportedSingBoxSelectorTypes -> {
                        val state = selector(source, selectorIds.allocate())
                        if (register(source, state.tag)) selectors += source to state
                    }
                    else -> {
                        val outcome = SingBoxOutboundImporter.parseImportOutcome(source.json, formatter)
                        outcome.issues.forEach { issue ->
                            note(
                                ConfigIssueGroup.Skipped,
                                if (issue.reason == ImportIssueReason.UNSUPPORTED_TYPE) {
                                    R.string.config_import_type_skipped
                                } else {
                                    R.string.config_import_invalid_item
                                },
                                source.label,
                            )
                        }
                        outcome.accepted.singleOrNull()?.let { parsed ->
                            val state = OutboundState(nodeIds.allocate(), groupId, parsed.remarks, parsed.type, parsed.json)
                            if (register(source, state.tag)) nodes += source to state
                        }
                    }
                }
            }
        }
        rawEndpoints.forEach { source ->
            item(source.label) {
                val outcome = SingBoxEndpointImporter.parseImportOutcome(source.json.toString())
                outcome.issues.forEach { issue ->
                    note(
                        ConfigIssueGroup.Skipped,
                        if (issue.reason == ImportIssueReason.UNSUPPORTED_TYPE) {
                            R.string.config_import_type_skipped
                        } else {
                            R.string.config_import_invalid_item
                        },
                        source.label,
                    )
                }
                outcome.accepted.singleOrNull()?.let { parsed ->
                    val state = SingBoxEndpointState(endpointIds.allocate(), parsed.remarks, parsed.type, parsed.json)
                    if (register(source, state.tag)) endpoints += source to state
                }
            }
        }
        val availableGroups = mutableSetOf<String>()
        var previousSize: Int
        do {
            previousSize = availableGroups.size
            selectors.forEach { (_, selector) ->
                if (selector.tag !in availableGroups && selector.outbounds.any { sourceTag ->
                    val target = outboundReference(sourceTag)
                    target != null && target != selector.tag &&
                        (managedTagIdentityOrNull(target)?.kind != ManagedTagKind.SELECTOR || target in availableGroups)
                }) {
                    availableGroups += selector.tag
                }
            }
        } while (availableGroups.size != previousSize)
        selectors.filterNot { (_, selector) -> selector.tag in availableGroups }.forEach { (source, selector) ->
            forget(selector.tag)
            note(ConfigIssueGroup.Skipped, R.string.config_import_empty_members, source.label)
        }
        val importedSelectors = selectors.filter { (_, selector) -> selector.tag in availableGroups }.map { (source, state) ->
            val members = state.outbounds.map { reference ->
                optionalReference(source.label, "outbounds", reference) {
                    outboundReference(it)?.takeUnless(state.tag::equals)
                }
            }.filter(String::isNotEmpty).distinct()
            state.copy(
                outbounds = members,
                default = optionalReference(source.label, "default", state.default) {
                    outboundReference(it)?.takeIf(members::contains)
                },
            )
        }

        val files = snapshot.customResourceFiles.toMutableList()
        val importedFiles = mutableSetOf<Int>()
        rawRuleSets.forEach { source ->
            item(source.label) {
                val json = source.json
                if (json.text("type") != "remote") {
                    note(ConfigIssueGroup.Skipped, R.string.config_import_type_skipped, source.label)
                    return@item
                }
                val url = json.text("url").takeIf(String::isValidHttpResourceUrl)
                    ?: throw ConfigImportField("url")
                val extension = when (json.text("format").ifBlank { url.substringBefore('?').substringAfterLast('.') }) {
                    "binary", "srs" -> "srs"
                    "source", "json" -> "json"
                    else -> throw ConfigImportField("format")
                }
                val existing = files.firstOrNull { it.url == url }
                if (existing != null && !existing.name.endsWith(".$extension", ignoreCase = true)) {
                    throw ConfigImportField("format")
                }
                val base = sanitizeCustomResourceFileName(source.sourceTag, "rule-set").take(100)
                val name = generateSequence(1) { it + 1 }.map { index ->
                    if (index == 1) "$base.$extension" else "$base-$index.$extension"
                }.first { candidate -> files.none { it.name.equals(candidate, ignoreCase = true) } }
                val file = existing ?: CustomResourceFileState(fileIds.allocate(), name, url)
                if (register(source, managedCustomRuleSetTag(file.id, file.name))) {
                    if (existing == null) {
                        files += file
                        note(ConfigIssueGroup.Automatic, R.string.config_import_resource_pending, source.label)
                    }
                    importedFiles += file.id
                    json.keys.filter { it == "download_detour" || it == "update_interval" }.forEach { field ->
                        note(ConfigIssueGroup.Automatic, R.string.config_import_resource_setting, source.label, field)
                    }
                    unsupportedFields(
                        source.label, json, setOf("tag", "type", "format", "url", "download_detour", "update_interval"),
                    )
                }
            }
        }

        val legacyDefault = route?.get("final").importString().orEmpty()
            .ifBlank { rawOutbounds.firstOrNull()?.sourceTag.orEmpty() }
        val dnsObjects = dns?.let { importDnsServers(it, rawDns, snapshot, legacyDefault) }
        val importedDns = dnsObjects?.servers.orEmpty()
        configurationTags = importedDns.filter { it.type in DnsConfigurationServerTypes }.mapTo(mutableSetOf(), SingBoxDnsServerState::tag)
        dnsPreferredByTags = app.selectablePreferredByDnsServerTags(snapshot.copy(dnsServers = importedDns)).toSet()
        routePreferredByTags = app.selectablePreferredByRouteEndpointTags(snapshot.copy(endpoints = endpoints.map { it.second })).toSet()
        val name = displayName.substringBeforeLast('.').trim().ifBlank { fallbackName }
        val groupName = generateSequence(1) { it + 1 }.map { index ->
            if (index == 1) name else "$name ($index)"
        }.first { candidate -> snapshot.outboundGroups.none { it.name == candidate } }
        val groups = if (nodes.isEmpty()) emptyList() else listOf(
            OutboundGroupState(id = groupId, name = groupName, exposeSelector = false),
        )
        var updated = snapshot.copy(
            outboundGroups = snapshot.outboundGroups.takeUnless { replaceOutbounds }.orEmpty() + groups,
            outbounds = snapshot.outbounds.takeUnless { replaceOutbounds }.orEmpty() + nodes.map { (source, state) ->
                state.copy(json = rewriteDialFields(source.label, state.json))
            },
            endpoints = snapshot.endpoints.takeUnless { replaceOutbounds }.orEmpty() + endpoints.map { (source, state) ->
                state.copy(json = rewriteDialFields(source.label, state.json, EndpointResolverFields))
            },
            selectors = snapshot.selectors.takeUnless { replaceOutbounds }.orEmpty() + importedSelectors,
            selectorSelections = snapshot.selectorSelections.takeUnless { replaceOutbounds }.orEmpty(),
            nextOutboundGroupId = if (groups.isNotEmpty()) groupId + 1 else snapshot.nextOutboundGroupId,
            nextOutboundId = if (nodes.isNotEmpty()) nodeIds.next else snapshot.nextOutboundId,
            nextEndpointId = if (endpoints.isNotEmpty()) endpointIds.next else snapshot.nextEndpointId,
            nextSelectorId = if (importedSelectors.isNotEmpty()) selectorIds.next else snapshot.nextSelectorId,
            customResourceFiles = files,
            nextCustomResourceFileId = if (files.size > snapshot.customResourceFiles.size) fileIds.next else snapshot.nextCustomResourceFileId,
        )
        if (replaceOutbounds) {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_replace_groups)
            updated = updated.cleanRemovedOutbounds()
        }
        val routeRules = route?.let { importRouteRules(it, updated) }
        val dnsRules = if (dns != null && dnsObjects != null) importDnsRules(dns, updated) else null
        if (dns != null && dnsObjects != null && dnsRules != null) {
            updated = applyDns(dns, dnsObjects, dnsRules, updated)
            if (replace) {
                val compatible = updated.withCompatibleProxyAppListMode()
                if (compatible.proxyAppListMode != updated.proxyAppListMode) {
                    note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, "proxyAppListMode (FakeIP)")
                }
                updated = compatible
            }
        }
        if (route != null && routeRules != null) updated = applyRoute(route, routeRules, updated)
        root.section("log")?.let { log ->
            if ("level" in log) {
                val level = item("log") {
                    log.text("level").takeIf(SingBoxLogLevels::contains) ?: throw ConfigImportField("level")
                }
                if (replace && level != null && level != updated.coreLogLevel) {
                    updated = updated.copy(
                        coreLogLevel = level,
                        pendingConfigRestart = updated.pendingConfigRestart || updated.proxyRunning,
                    )
                }
                if (!replace && level != null) kept("log.level")
            }
            log.keys.filterNot { it == "level" }.forEach { key ->
                note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, "log.$key")
            }
        }
        root.keys.forEach { key ->
            when (key) {
                "outbounds", "endpoints", "route", "dns", "log" -> Unit
                "inbounds", "services" -> {
                    val entries = root[key] as? JsonArray
                    if (entries == null) note(ConfigIssueGroup.Skipped, R.string.config_import_invalid_item, key)
                    else items(root, key, key).forEach { source ->
                        note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, source.label)
                    }
                }
                "experimental" -> {
                    val options = root[key] as? JsonObject
                    if (options == null) note(ConfigIssueGroup.Skipped, R.string.config_import_invalid_item, key)
                    else options.keys.forEach { field ->
                        note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, "$key.$field")
                    }
                }
                else -> note(ConfigIssueGroup.Skipped, R.string.config_import_type_skipped, key)
            }
        }
        val committed = updated.withCanonicalManagedTagReferences().withSettledConfigRestart(snapshot)
        return ConfigImportPlan(
            snapshot, committed, listOf(
                nodes.size, endpoints.size, importedSelectors.size, routeRules?.first?.size ?: 0,
                importedFiles.size, dnsObjects?.servers?.size ?: 0, dnsRules?.first?.size ?: 0,
            ), issues, omitted, files.drop(snapshot.customResourceFiles.size),
        )
    }

    internal fun kept(field: String) = note(ConfigIssueGroup.Adjusted, R.string.config_import_kept, field)
}
