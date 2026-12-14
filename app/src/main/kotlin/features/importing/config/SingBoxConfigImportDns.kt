package features.importing.config

import app.AppState
import app.ManagedDirectOutboundTag
import app.ManagedTagKind
import app.R
import app.SingBoxDnsRuleState
import app.SingBoxDnsServerState
import app.SingBoxDnsServerTypes
import app.effectiveLocalDnsEnabled
import app.withRemovedManagedDnsServers
import engine.network.DefaultFakeIpIpv4Pool
import engine.network.isCidrAddress
import engine.network.isIpAddress
import engine.network.isValidFakeIpIpv4Pool
import engine.singbox.DefaultSingBoxDnsTimeout
import engine.singbox.isNonNegativeSingBoxDuration
import engine.singbox.isSingBoxUnsigned32
import engine.singbox.config.sanitized
import features.dns.ManagedFakeIpDnsTag
import java.net.URI
import kotlinx.serialization.json.JsonObject

private val DnsTlsTypes = setOf("tls", "quic", "https", "h3")
private val DnsHttpTypes = setOf("https", "h3")
private val DnsNetworkTypes = setOf("udp", "tcp") + DnsTlsTypes
private val DnsEndpointTypes = setOf("tailscale", "openconnect", "openvpn", "ikev2")
private val DnsScalars = setOf(
    "final", "strategy", "cache_capacity", "optimistic", "disable_cache", "disable_expire", "timeout", "client_subnet",
)

internal data class ConfigDnsServers(
    val servers: List<SingBoxDnsServerState>,
    val nextId: Int,
    val fakeIp: Boolean,
    val fakeIpRange: String,
)

internal fun SingBoxConfigImporter.importDnsServers(
    dns: JsonObject,
    candidates: List<ConfigImportItem>,
    state: AppState,
    legacyDefault: String,
): ConfigDnsServers? {
    val ids = ConfigImportIds(state.nextDnsServerId, state.dnsServers.map(SingBoxDnsServerState::id))
    val parsed = mutableListOf<Pair<ConfigImportItem, SingBoxDnsServerState>>()
    var fakeIp = false
    var fakeIpRange = DefaultFakeIpIpv4Pool
    var effectiveFakeIp = state.enableFakeIp

    fun readFakeIp(label: String, json: JsonObject) {
        val range = json.text("inet4_range").ifBlank { DefaultFakeIpIpv4Pool }
        if (!isValidFakeIpIpv4Pool(range)) throw ConfigImportField("inet4_range")
        if (json.text("inet6_range").isNotEmpty()) {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, label, "inet6_range")
        }
        if (fakeIp && fakeIpRange != range) throw ConfigImportField("inet4_range")
        fakeIp = true
        fakeIpRange = range
        if (replace) effectiveFakeIp = true else kept("$label (FakeIP)")
        note(ConfigIssueGroup.Adjusted, R.string.config_import_fakeip, label)
    }
    val legacy = dns.section("fakeip")
    legacy?.let {
        item("dns.fakeip") {
            unsupportedFields("dns.fakeip", it, setOf("enabled", "inet4_range", "inet6_range"))
            if (it.flag("enabled")) readFakeIp("dns.fakeip", it)
        }
    }
    candidates.forEach { source ->
        item(source.label) {
            val json = source.json
            val type = json.text("type")
            val address = json.text("address")
            if (type == "fakeip" || (type.isEmpty() && address == "fakeip")) return@item
            val server = if (type.isEmpty() && address.isNotEmpty()) {
                legacyDnsServer(source, address, ids.allocate(), legacyDefault)
            } else {
                dnsServer(source, ids.allocate())
            }
            if (register(source, server.tag)) parsed += source to server
        }
    }
    val dnsKinds = setOf(ManagedTagKind.DNS_SERVER)
    val groupTags = parsed.filter { (_, server) -> server.type == "group" }.map { (_, server) -> server.tag }.toSet()
    val accepted = parsed.mapNotNull { (source, server) ->
        if (server.type !in DnsEndpointTypes) return@mapNotNull source to server
        val endpoint = item(source.label) {
            requiredReference("endpoint", server.endpoint) { reference(it, setOf(ManagedTagKind.ENDPOINT)) }
        }
        if (endpoint != null) return@mapNotNull source to server.copy(endpoint = endpoint)
        forget(server.tag)
        null
    }.mapNotNull { (source, server) ->
        if (server.type != "group") return@mapNotNull source to server
        val members = server.servers.map { tag ->
            optionalReference(source.label, "servers", tag) {
                reference(it, dnsKinds)?.takeUnless(groupTags::contains)
            }
        }.filter(String::isNotEmpty).distinct()
        if (members.isNotEmpty()) return@mapNotNull source to server.copy(servers = members)
        note(ConfigIssueGroup.Skipped, R.string.config_import_empty_members, source.label)
        forget(server.tag)
        null
    }
    val availableServers = accepted.map { (source, server) ->
        server.copy(
            domainResolver = optionalReference(source.label, "domain_resolver", server.domainResolver) {
                reference(it, dnsKinds)?.takeUnless(server.tag::equals)
            },
            detour = dialDetour(source.label, server.detour),
        ).sanitized()
    }
    if (availableServers.isEmpty()) {
        candidates.filter { it.json["type"].importString() == "fakeip" || it.json["address"].importString() == "fakeip" }
            .forEach { note(ConfigIssueGroup.Skipped, R.string.config_import_invalid_item, it.label) }
        items(dns, "rules", "dns.rules").forEach { source ->
            note(ConfigIssueGroup.Skipped, R.string.config_import_dns_no_servers, source.label)
        }
        unsupportedFields("dns", dns, DnsScalars + setOf("servers", "rules", "fakeip"))
        dns.keys.filter(DnsScalars::contains).forEach { kept("dns.$it") }
        note(ConfigIssueGroup.Adjusted, R.string.config_import_dns_no_servers, "dns")
        return null
    }

    candidates.forEach { source ->
        item(source.label) {
            val json = source.json
            val type = json.text("type")
            val legacyFake = type.isEmpty() && json.text("address") == "fakeip"
            if (type != "fakeip" && !legacyFake) return@item
            if (rejectAmbiguousTag(ConfigTagNamespace.Dns, source)) return@item
            if (!legacyFake) {
                unsupportedFields(source.label, json, setOf("tag", "type", "inet4_range", "inet6_range"))
                readFakeIp(source.label, json)
            } else {
                unsupportedFields(source.label, json, setOf("tag", "address"))
                if (!fakeIp) throw ConfigImportField("dns.fakeip")
            }
            if (!effectiveFakeIp) throw ConfigImportField("FakeIP")
            register(source, ManagedFakeIpDnsTag)
        }
    }
    if (!state.effectiveLocalDnsEnabled && !replace) {
        note(ConfigIssueGroup.Adjusted, R.string.config_import_dns_disabled)
    }
    return ConfigDnsServers(availableServers, ids.next, fakeIp, fakeIpRange)
}

private fun SingBoxConfigImporter.legacyDnsServer(
    source: ConfigImportItem,
    address: String,
    id: Int,
    legacyDefault: String,
): SingBoxDnsServerState {
    val json = source.json
    unsupportedFields(source.label, json, setOf("tag", "address", "address_resolver", "detour"))
    val state = SingBoxDnsServerState(id = id, remarks = source.sourceTag.ifBlank { source.label })
    val resolver = json.text("address_resolver")
    val detour = json.text("detour")
    if (address == "local") {
        if (resolver.isNotEmpty()) {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, source.label, "address_resolver")
        }
        if (detour.isNotEmpty() && outboundReference(detour) != ManagedDirectOutboundTag) {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, source.label, "detour")
        }
        return state
    }
    val legacyDetour = detour.ifBlank { legacyDefault }
    if (isIpAddress(address)) return state.copy(type = "udp", server = address, domainResolver = resolver, detour = legacyDetour)
    val uri = runCatching { URI(address) }.getOrNull() ?: throw ConfigImportField("address")
    val type = uri.scheme.orEmpty()
    if (type == "dhcp") {
        val interfaceName = uri.rawAuthority?.takeIf(String::isNotBlank) ?: throw ConfigImportField("address")
        return state.copy(type = type, interfaceName = interfaceName.takeUnless { it == "auto" }.orEmpty(), detour = legacyDetour, domainResolver = resolver)
    }
    if (type !in DnsNetworkTypes) throw ConfigImportField("address ($type)")
    val server = uri.host?.removeSurrounding("[", "]") ?: throw ConfigImportField("address")
    if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) throw ConfigImportField("address")
    if (type !in DnsHttpTypes && !uri.rawPath.isNullOrEmpty()) throw ConfigImportField("address")
    if (uri.port != -1 && uri.port !in 1..65535) throw ConfigImportField("address")
    return state.copy(
        type = type, server = server, serverPort = uri.port.takeIf { it != -1 }?.toString().orEmpty(),
        path = if (type in DnsHttpTypes) uri.rawPath.orEmpty() else "",
        domainResolver = resolver, detour = legacyDetour,
    )
}

private fun SingBoxConfigImporter.dnsServer(
    source: ConfigImportItem,
    id: Int,
): SingBoxDnsServerState {
    val json = source.json
    val type = json.text("type")
    if (type !in SingBoxDnsServerTypes) throw ConfigImportField("type ($type)")
    val state = SingBoxDnsServerState(id = id, remarks = source.sourceTag.ifBlank { source.label }, type = type)
    val fields = when (type) {
        "local" -> setOf("prefer_go", "neighbor_domain")
        "hosts" -> setOf("predefined")
        "group" -> setOf("servers")
        "dhcp" -> setOf("interface", "detour", "domain_resolver")
        "mdns" -> setOf("interface", "detour", "domain_resolver")
        "resolved" -> setOf("service", "accept_default_resolvers")
        in DnsEndpointTypes -> setOf("endpoint", "accept_default_resolvers", "accept_search_domain")
        else -> setOf("server", "server_port", "detour", "domain_resolver") +
            (if (type in DnsTlsTypes) setOf("tls") else emptySet()) +
            (if (type in DnsHttpTypes) setOf("path") else emptySet())
    }
    val directDetour = outboundReference(json["detour"].importString().orEmpty()) == ManagedDirectOutboundTag
    unsupportedFields(source.label, json, fields + setOf("tag", "type") + if (directDetour) setOf("detour") else emptySet())
    fun text(field: String): String = if (field in fields) json.text(field) else ""
    val domainResolver = if ("domain_resolver" in fields) {
        val value = json["domain_resolver"]
        if (value is JsonObject) {
            unsupportedFields(source.label, value, setOf("server"))
            value.text("server")
        } else text("domain_resolver")
    } else ""
    val tls = if ("tls" in fields) json.section("tls") else null
    val ech = tls?.section("ech")
    if (tls != null) {
        unsupportedFields(source.label, tls, setOf("enabled", "server_name", "insecure", "ech"))
        if ("enabled" in tls && !tls.flag("enabled")) {
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, source.label, "tls.enabled=false")
        }
    }
    if (ech != null) unsupportedFields(source.label, ech, setOf("enabled", "config", "config_path", "query_server_name"))
    val server = text("server")
    if (type in DnsNetworkTypes && server.isEmpty()) throw ConfigImportField("server")
    val port = if (type in DnsNetworkTypes) json.number("server_port") else ""
    if (port.isNotEmpty() && port.toIntOrNull() !in 0..65535) throw ConfigImportField("server_port")
    val hosts = if (type == "hosts") {
        json.section("predefined")?.map { (domain, addresses) ->
            val ips = importValues(addresses, "predefined") { it.importString()?.takeIf(::isIpAddress) }
            if (domain.isBlank() || '=' in domain) throw ConfigImportField("predefined")
            "$domain=${ips.joinToString(",")}"
        }.orEmpty()
    } else emptyList()
    return state.copy(
        server = server, serverPort = port.takeUnless { it == "0" }.orEmpty(), path = text("path"),
        preferGo = type == "local" && json.flag("prefer_go"),
        neighborDomain = if (type == "local") json.members("neighbor_domain") else emptyList(),
        predefinedHosts = hosts, servers = if (type == "group") json.members("servers") else emptyList(),
        interfaceName = if (type == "dhcp") text("interface") else "",
        interfaceNames = if (type == "mdns") json.members("interface") else emptyList(),
        endpoint = text("endpoint"),
        acceptDefaultResolvers = "accept_default_resolvers" in fields && json.flag("accept_default_resolvers"),
        acceptSearchDomain = "accept_search_domain" in fields && json.flag("accept_search_domain"),
        service = text("service"), domainResolver = domainResolver, detour = text("detour"),
        tlsServerName = tls?.text("server_name").orEmpty(), tlsInsecure = tls?.flag("insecure") == true,
        tlsEchEnabled = ech?.flag("enabled") == true,
        tlsEchConfig = ech?.members("config").orEmpty().flatMap { it.lines() },
        tlsEchConfigPath = ech?.text("config_path").orEmpty(),
        tlsEchQueryServerName = ech?.text("query_server_name").orEmpty(),
    )
}

internal fun SingBoxConfigImporter.applyDns(
    dns: JsonObject,
    objects: ConfigDnsServers,
    imported: Pair<List<SingBoxDnsRuleState>, Int>,
    state: AppState,
): AppState {
    val (rules, nextId) = imported
    unsupportedFields("dns", dns, DnsScalars + setOf("servers", "rules", "fakeip"))
    val merged = state.copy(
        dnsServers = state.dnsServers + objects.servers,
        nextDnsServerId = objects.nextId,
        dnsRules = state.dnsRules.takeUnless { replace }.orEmpty() + rules,
        nextDnsRuleId = if (rules.isNotEmpty()) nextId else state.nextDnsRuleId,
    )
    if (!replace) {
        dns.keys.filter(DnsScalars::contains).forEach { kept("dns.$it") }
        return merged
    }
    val withoutOldServers = protectExistingRules(
        merged,
        merged.withRemovedManagedDnsServers(state.dnsServers.mapTo(mutableSetOf(), SingBoxDnsServerState::tag)),
    )
    val optimistic = item("dns") {
        val setting = dns["optimistic"]
        if (setting is JsonObject) {
            unsupportedFields("dns.optimistic", setting, setOf("enabled"))
            setting.flag("enabled")
        } else dns.flag("optimistic")
    } ?: false
    if (optimistic) {
        listOf("disable_cache", "disable_expire").filter(dns::containsKey).forEach { field ->
            note(ConfigIssueGroup.Adjusted, R.string.config_import_field_ignored, "dns", field)
        }
    }
    if (dns["strategy"].importString().isNullOrBlank()) kept("dns.strategy")
    val preferIpv6 = item("dns") {
        when (val strategy = dns.text("strategy")) {
            "prefer_ipv6" -> true
            "ipv4_only" -> false
            "" -> state.enableIpv6Prefer
            else -> throw ConfigImportField("strategy ($strategy)")
        }
    } ?: state.enableIpv6Prefer
    val final = item("dns") {
        optionalReference("dns", "final", dns.text("final")) {
            reference(it, setOf(ManagedTagKind.DNS_SERVER))
        }
    }.orEmpty().ifEmpty { objects.servers.first().tag }
    return withoutOldServers.copy(
        enableLocalDns = true, dnsFinal = final, enableIpv6Prefer = preferIpv6,
        dnsOptimisticCache = optimistic,
        dnsDisableCache = !optimistic && (item("dns") { dns.flag("disable_cache") } ?: false),
        dnsDisableExpire = !optimistic && (item("dns") { dns.flag("disable_expire") } ?: false),
        dnsCacheCapacity = item("dns") {
            dns.number("cache_capacity").also { value ->
                if (value.isNotEmpty() && !isSingBoxUnsigned32(value)) throw ConfigImportField("cache_capacity")
            }
        }.orEmpty(),
        dnsTimeout = item("dns") {
            dns.text("timeout").ifBlank { DefaultSingBoxDnsTimeout }.also { value ->
                if (!isNonNegativeSingBoxDuration(value)) throw ConfigImportField("timeout")
            }
        } ?: DefaultSingBoxDnsTimeout,
        dnsClientSubnet = item("dns") {
            dns.text("client_subnet").also { value ->
                if (value.isNotEmpty() && !isIpAddress(value) && !isCidrAddress(value)) throw ConfigImportField("client_subnet")
            }
        }.orEmpty(),
        enableFakeIp = objects.fakeIp, dnsFakeIpRange = objects.fakeIpRange,
    )
}
