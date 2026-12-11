package features.importing.config

import app.AppState
import app.ManagedTagKind
import app.R
import app.SingBoxDnsRuleActions
import app.SingBoxDnsRuleMatchState
import app.SingBoxDnsRuleMatchers
import app.SingBoxDnsRuleState
import app.SingBoxRouteNetworkStrategies
import app.SingBoxRouteNetworkTypes
import app.SingBoxRouteRuleState
import engine.network.isCidrAddress
import engine.network.isIpAddress
import engine.singbox.isNonNegativeSingBoxDuration
import engine.singbox.isSingBoxDnsRCode
import engine.singbox.isSingBoxUnsigned32
import engine.singbox.singBoxRuleMatcherValueError
import engine.singbox.config.DnsConfigurationMatchFields
import engine.singbox.config.DnsRuleBooleanMatchers
import engine.singbox.config.hasValidDnsRuleStructure
import engine.singbox.config.sanitized
import features.dns.ManagedFakeIpDnsTag
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val RouteListMatchers = setOf(
    "process_name",
    "process_path",
    "process_path_regex",
    "user",
    "user_id",
    "auth_user",
    "client",
    "package_name_regex",
    "network_interface_address",
    "source_mac_address",
    "source_hostname",
    "preferred_by",
    "network",
    "protocol",
    "domain",
    "domain_suffix",
    "domain_keyword",
    "domain_regex",
    "source_ip_cidr",
    "ip_cidr",
    "source_port",
    "source_port_range",
    "port",
    "port_range",
    "package_name",
    "network_type",
    "wifi_ssid",
    "wifi_bssid",
    "dns_server_address",
    "dns_search_domain",
    "rule_set",
)
private val RouteBooleanMatchers = setOf("ip_is_private", "source_ip_is_private", "network_is_expensive")
private val NumericMatchers = setOf("source_port", "port", "user_id")
private val LogicalFields = setOf("type", "mode", "rules", "invert")
private val CommonRuleFields = setOf("type", "ip_version", "network", "invert")
private val RouteScalars = setOf(
    "final", "auto_detect_interface", "override_android_vpn", "default_domain_resolver", "find_process",
    "default_network_strategy", "default_network_type", "default_fallback_network_type", "default_fallback_delay",
)
private val DnsRouteOptions = setOf("disable_cache", "rewrite_ttl", "timeout", "client_subnet", "remove_client_subnet")

private fun JsonElement.importInteger(): String? =
    (this as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.content?.takeIf { it.toIntOrNull() != null }

private fun SingBoxConfigImporter.matcher(
    field: String,
    value: JsonElement,
    dns: Boolean,
): List<String> {
    val values = when (field) {
        "network_interface_address", in DnsConfigurationMatchFields -> {
            val entries = value as? JsonObject ?: throw ConfigImportField(field)
            if (entries.isEmpty()) throw ConfigImportField(field)
            entries.map { (key, addresses) ->
                val mapped = if (field in DnsConfigurationMatchFields) {
                    requiredReference(field, key) {
                        reference(it, setOf(ManagedTagKind.DNS_SERVER))?.takeIf(configurationTags::contains)
                    }
                } else key
                "$mapped=${importValues(addresses, field) { it.importString() }.joinToString(",")}"
            }
        }
        in NumericMatchers -> importValues(value, field, JsonElement::importInteger)
        "query_type" -> importValues(value, field) { it.importString() ?: it.importInteger() }
        "response_rcode" -> listOf(value.importString() ?: value.importInteger() ?: throw ConfigImportField(field))
        else -> importValues(value, field) { it.importString() }
    }
    if (values.any { it != it.trim() || singBoxRuleMatcherValueError(field, it, "invalid") != null }) {
        throw ConfigImportField(field)
    }
    return when (field) {
        "rule_set" -> values.map { source ->
            requiredReference(field, source) { reference(it, setOf(ManagedTagKind.CUSTOM_RULE_SET)) }
        }
        "inbound" -> values.map { source ->
            requiredReference(field, source) {
                reference(it, setOf(ManagedTagKind.LOCAL_INBOUND, ManagedTagKind.ROOT_INBOUND, ManagedTagKind.TUN_INBOUND))
            }
        }
        "preferred_by" -> values.map { source ->
            requiredReference(field, source) {
                reference(it, setOf(if (dns) ManagedTagKind.DNS_SERVER else ManagedTagKind.ENDPOINT))
                    ?.takeIf { tag -> tag in (if (dns) dnsPreferredByTags else routePreferredByTags) }
            }
        }
        else -> values
    }
}

private fun JsonObject.ipVersion(): Int =
    number("ip_version", "0").toIntOrNull()?.takeIf { it in setOf(0, 4, 6) }
        ?: throw ConfigImportField("ip_version")

private fun JsonObject.logicalMode(): String =
    text("mode").takeIf { it == "and" || it == "or" } ?: throw ConfigImportField("mode")

private fun JsonObject.rejectMethod(dns: Boolean): String =
    text("method", "default").takeIf { it == "default" || it == "drop" || (!dns && it == "reply") }
        ?: throw ConfigImportField("method")

internal fun SingBoxConfigImporter.importRouteRules(
    route: JsonObject,
    state: AppState,
): Pair<List<SingBoxRouteRuleState>, Int> {
    val ids = ConfigImportIds(state.nextRouteRuleId, state.routeRules.map(SingBoxRouteRuleState::id))
    val rules = items(route, "rules", "route.rules").mapNotNull { source ->
        item(source.label) {
            val json = source.json
            val action = json.text("action").ifBlank { "route" }
            val target = json.text("outbound")
            if (action in setOf("sniff", "hijack-dns") || "clash_mode" in json ||
                (action == "route" && isDnsOutbound(target))
            ) {
                note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, source.label)
                return@item null
            }
            if (action !in setOf("route", "reject")) throw ConfigImportField("action ($action)")
            val block = action == "route" && isBlock(target)
            val head = routeMatch(
                json, ids.allocate(), source.label,
                setOf("action") + if (action == "route") setOf("outbound") else setOf("method", "no_drop"),
            )
            when {
                block -> {
                    note(ConfigIssueGroup.Adjusted, R.string.config_import_reject, source.label, target)
                    head.copy(action = "reject", remarks = "${head.remarks} ($target)")
                }
                action == "reject" -> head.copy(
                    action = "reject", rejectMethod = json.rejectMethod(dns = false), rejectNoDrop = json.flag("no_drop"),
                )
                else -> head.copy(
                    outbound = requiredReference("outbound", target, ::outboundReference),
                    remarks = "${head.remarks} ($target)",
                )
            }
        }
    }
    return rules to ids.next
}

private fun SingBoxConfigImporter.routeMatch(
    rule: JsonObject,
    id: Int,
    remarks: String,
    actionFields: Set<String> = emptySet(),
): SingBoxRouteRuleState {
    val type = rule.text("type").ifBlank { "default" }
    if (type == "logical") {
        rule.only(LogicalFields + actionFields)
        val children = rule.entries("rules").mapIndexed { index, value ->
            routeMatch(value as? JsonObject ?: throw ConfigImportField("rules"), index + 1, "")
        }
        if (children.isEmpty()) throw ConfigImportField("rules")
        return SingBoxRouteRuleState(
            id = id, remarks = remarks, type = type, logicalMode = rule.logicalMode(),
            logicalRules = children, invert = rule.flag("invert"),
        )
    }
    if (type != "default") throw ConfigImportField("type ($type)")
    rule.only(CommonRuleFields + RouteListMatchers + RouteBooleanMatchers + actionFields)
    val match = rule.filterKeys(RouteListMatchers::contains).mapValues { (field, value) -> matcher(field, value, dns = false) }
    return SingBoxRouteRuleState(
        id = id,
        remarks = remarks,
        ipVersion = rule.ipVersion(),
        invert = rule.flag("invert"),
        network = match["network"].orEmpty(),
        ipIsPrivate = rule.flag("ip_is_private"),
        sourceIpIsPrivate = rule.flag("source_ip_is_private"),
        networkIsExpensive = rule.flag("network_is_expensive"),
        processName = match["process_name"].orEmpty(),
        processPath = match["process_path"].orEmpty(),
        processPathRegex = match["process_path_regex"].orEmpty(),
        user = match["user"].orEmpty(),
        userId = match["user_id"].orEmpty(),
        authUser = match["auth_user"].orEmpty(),
        client = match["client"].orEmpty(),
        packageNameRegex = match["package_name_regex"].orEmpty(),
        networkInterfaceAddress = match["network_interface_address"].orEmpty(),
        sourceMacAddress = match["source_mac_address"].orEmpty(),
        sourceHostname = match["source_hostname"].orEmpty(),
        preferredBy = match["preferred_by"].orEmpty(),
        protocol = match["protocol"].orEmpty(),
        domain = match["domain"].orEmpty(),
        domainSuffix = match["domain_suffix"].orEmpty(),
        domainKeyword = match["domain_keyword"].orEmpty(),
        domainRegex = match["domain_regex"].orEmpty(),
        sourceIpCidr = match["source_ip_cidr"].orEmpty(),
        ipCidr = match["ip_cidr"].orEmpty(),
        sourcePort = match["source_port"].orEmpty(),
        sourcePortRange = match["source_port_range"].orEmpty(),
        port = match["port"].orEmpty(),
        portRange = match["port_range"].orEmpty(),
        packageName = match["package_name"].orEmpty(),
        networkType = match["network_type"].orEmpty(),
        wifiSsid = match["wifi_ssid"].orEmpty(),
        wifiBssid = match["wifi_bssid"].orEmpty(),
        dnsServerAddress = match["dns_server_address"].orEmpty(),
        dnsSearchDomain = match["dns_search_domain"].orEmpty(),
        ruleSet = match["rule_set"].orEmpty(),
    )
}

internal fun SingBoxConfigImporter.applyRoute(
    route: JsonObject,
    imported: Pair<List<SingBoxRouteRuleState>, Int>,
    state: AppState,
): AppState {
    val (rules, nextId) = imported
    val updated = state.copy(
        routeRules = state.routeRules.takeUnless { replace }.orEmpty() + rules,
        nextRouteRuleId = if (rules.isNotEmpty()) nextId else state.nextRouteRuleId,
    )
    unsupportedFields("route", route, RouteScalars + setOf("rules", "rule_set"))
    if (!replace) {
        route.keys.filter(RouteScalars::contains).forEach { kept("route.$it") }
        return updated
    }
    val resolver = item("route.default_domain_resolver") {
        val value = route["default_domain_resolver"]
        val source = if (value is JsonObject) {
            unsupportedFields("route.default_domain_resolver", value, setOf("server"))
            value.text("server")
        } else route.text("default_domain_resolver")
        optionalReference("route", "default_domain_resolver", source) {
            reference(it, setOf(ManagedTagKind.DNS_SERVER))
        }
    }.orEmpty()
    val autoDetect = item("route") { route.flag("auto_detect_interface") } ?: state.routeAutoDetectInterface
    val strategy = item("route") {
        route.text("default_network_strategy").also { value ->
            if (value.isNotEmpty() && value !in SingBoxRouteNetworkStrategies) {
                throw ConfigImportField("default_network_strategy")
            }
        }
    }.orEmpty()
    fun networkTypes(field: String): List<String> =
        item("route") {
            route.members(field).also { values ->
                if (values.any { it !in SingBoxRouteNetworkTypes }) throw ConfigImportField(field)
            }
        }.orEmpty()
    val managedOnly = listOf("override_android_vpn", "default_network_strategy", "default_network_type")
    val fallbackOnly = listOf("default_fallback_network_type", "default_fallback_delay")
    val inactive = if (!autoDetect) managedOnly + fallbackOnly else if (strategy != "fallback") fallbackOnly else emptyList()
    inactive.filter(route::containsKey).forEach { field ->
        note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, "route", field)
    }
    val final = item("route") { route.text("final") }.orEmpty()
    if (final.isEmpty()) note(ConfigIssueGroup.Adjusted, R.string.config_import_default_final)
    return updated.copy(
        routeFinal = optionalReference("route", "final", final, ::outboundReference),
        routeAutoDetectInterface = autoDetect,
        routeOverrideAndroidVpn = item("route") { route.flag("override_android_vpn") } ?: false,
        routeDefaultDomainResolver = resolver,
        routeFindProcess = item("route") { route.flag("find_process") } ?: state.routeFindProcess,
        routeDefaultNetworkStrategy = strategy,
        routeDefaultNetworkTypes = networkTypes("default_network_type"),
        routeDefaultFallbackNetworkTypes = networkTypes("default_fallback_network_type"),
        routeDefaultFallbackDelay = item("route") {
            route.text("default_fallback_delay").also { value ->
                if (value.isNotEmpty() && !isNonNegativeSingBoxDuration(value)) throw ConfigImportField("default_fallback_delay")
            }
        }.orEmpty(),
    )
}

internal fun SingBoxConfigImporter.importDnsRules(
    dns: JsonObject,
    state: AppState,
): Pair<List<SingBoxDnsRuleState>, Int> {
    val ids = ConfigImportIds(state.nextDnsRuleId, state.dnsRules.map(SingBoxDnsRuleState::id))
    val evaluated = mutableSetOf<String>()
    val anonymous = mutableListOf<String>()
    val rules = items(dns, "rules", "dns.rules").mapNotNull { source ->
        item(source.label) {
            val json = source.json
            val action = json.text("action").ifBlank { "route" }
            if ("clash_mode" in json) {
                note(ConfigIssueGroup.Automatic, R.string.config_import_item_automatic, source.label)
                return@item null
            }
            if (action !in SingBoxDnsRuleActions) throw ConfigImportField("action ($action)")
            val actionFields = when (action) {
                "route" -> DnsRouteOptions + "server"
                "evaluate" -> DnsRouteOptions + setOf("server", "tag")
                "route-options" -> DnsRouteOptions
                "reject" -> setOf("method", "no_drop")
                "predefined" -> setOf("rcode", "answer", "ns", "extra")
                else -> emptySet()
            } + "action"
            fun response(tag: String?): String =
                if (tag == null) {
                    anonymous.singleOrNull() ?: throw ConfigImportField("match_response", missing = true)
                } else {
                    requiredReference("match_response", tag) {
                        reference(it, setOf(ManagedTagKind.DNS_EVALUATION))?.takeIf(evaluated::contains)
                    }
                }
            val server = if (action == "route" || action == "evaluate") {
                requiredReference("server", json.text("server")) { reference(it, ImportDnsKinds) }
            } else ""
            val remove = json.flag("remove_client_subnet")
            val subnet = json.text("client_subnet")
            if (subnet.isNotEmpty() && (remove || (!isIpAddress(subnet) && !isCidrAddress(subnet)))) {
                throw ConfigImportField("client_subnet")
            }
            val timeout = json.text("timeout")
            if (timeout.isNotEmpty() && !isNonNegativeSingBoxDuration(timeout)) throw ConfigImportField("timeout")
            val ttl = json.number("rewrite_ttl")
            if (ttl.isNotEmpty() && !isSingBoxUnsigned32(ttl)) throw ConfigImportField("rewrite_ttl")
            val rcode = json["rcode"]?.takeUnless { it === JsonNull }?.let {
                (it.importString() ?: it.importInteger())?.takeIf(::isSingBoxDnsRCode) ?: throw ConfigImportField("rcode")
            }.orEmpty()
            val match = dnsMatch(json, ids.allocate(), source.label, actionFields, ::response)
            if (action == "respond" && match.matches.none { it.field == "match_response" }) {
                throw ConfigImportField("respond (match_response)", missing = true)
            }
            val rule = match.copy(
                action = action, server = server, disableCache = json.flag("disable_cache"), rewriteTtl = ttl,
                timeout = timeout, clientSubnet = subnet, removeClientSubnet = remove,
                rejectMethod = if (action == "reject") json.rejectMethod(dns = true) else "default",
                noDrop = json.flag("no_drop"), rcode = rcode, answer = json.members("answer"),
                ns = json.members("ns"), extra = json.members("extra"),
            ).sanitized()
            if (!rule.hasValidDnsRuleStructure()) throw ConfigImportField("matchers")
            if (action == "evaluate") {
                if (!register(source, rule.evaluationTag)) return@item null
                evaluated += rule.evaluationTag
                if (source.sourceTag.isEmpty()) anonymous += rule.evaluationTag
            }
            if (server == ManagedFakeIpDnsTag) {
                note(ConfigIssueGroup.Adjusted, R.string.config_import_fakeip_rule, source.label)
            }
            rule
        }
    }
    return rules to ids.next
}

private fun SingBoxConfigImporter.dnsMatch(
    rule: JsonObject,
    id: Int,
    remarks: String,
    actionFields: Set<String>,
    response: (String?) -> String,
): SingBoxDnsRuleState {
    val type = rule.text("type").ifBlank { "default" }
    if (type == "logical") {
        rule.only(LogicalFields + actionFields)
        val children = rule.entries("rules").mapIndexed { index, value ->
            dnsMatch(value as? JsonObject ?: throw ConfigImportField("rules"), index + 1, "", emptySet(), response)
        }
        if (children.isEmpty()) throw ConfigImportField("rules")
        return SingBoxDnsRuleState(
            id = id, remarks = remarks, type = type, logicalMode = rule.logicalMode(),
            logicalRules = children, invert = rule.flag("invert"),
        )
    }
    if (type != "default") throw ConfigImportField("type ($type)")
    val fields = SingBoxDnsRuleMatchers.toSet()
    rule.only(CommonRuleFields + fields + actionFields)
    val matches = rule.filterKeys(fields::contains).mapNotNull { (field, value) ->
        when (field) {
            in DnsRuleBooleanMatchers -> if (rule.flag(field)) SingBoxDnsRuleMatchState(field, listOf("true")) else null
            "match_response" -> {
                val tag = value.importString()
                if (tag != null || rule.flag(field)) {
                    SingBoxDnsRuleMatchState(field, listOf(response(tag)), encodeAsString = true)
                } else null
            }
            else -> SingBoxDnsRuleMatchState(field, matcher(field, value, dns = true))
        }
    }
    val network = rule.members("network")
    if (network.any { it !in setOf("tcp", "udp") }) throw ConfigImportField("network")
    return SingBoxDnsRuleState(
        id = id, remarks = remarks, ipVersion = rule.ipVersion().takeIf { it != 0 }?.toString().orEmpty(),
        network = network, invert = rule.flag("invert"), matches = matches,
    )
}
