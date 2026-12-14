// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.endpoint.editor

import androidx.annotation.StringRes
import app.R

internal enum class EndpointFieldKind {
    TEXT,
    INTEGER,
    BOOLEAN,
    SELECT,
    MULTI_SELECT,
    REFERENCE,
    TEXT_LIST,
    KEY_VALUE,
    MULTILINE,
    DURATION,
    OBJECT_LIST,
}

internal data class EndpointFieldSpec(
    val path: String,
    @param:StringRes val labelRes: Int,
    val kind: EndpointFieldKind = EndpointFieldKind.TEXT,
    val required: Boolean = false,
    val options: List<String> = emptyList(),
    val signed: Boolean = false,
    val maximum: ULong = UInt.MAX_VALUE.toULong(),
    val arrayOnly: Boolean = false,
    val children: List<EndpointFieldSpec> = emptyList(),
) {
    fun matchesOption(value: String, option: String): Boolean =
        value.equals(option, ignoreCase = path == "tls.curve_preferences" || path == "redirect_gateway_flags")
}

internal data class EndpointSectionSpec(
    @param:StringRes val titleRes: Int,
    val fields: List<EndpointFieldSpec>,
    val expanded: Boolean = false,
)

private val interfaceSection = EndpointSectionSpec(
    R.string.endpoint_section_interface,
    listOf(
        EndpointFieldSpec("system", R.string.endpoint_field_system, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec("name", R.string.endpoint_field_name),
        EndpointFieldSpec("mtu", R.string.endpoint_field_mtu, EndpointFieldKind.INTEGER),
        EndpointFieldSpec("gso", R.string.endpoint_field_gso, EndpointFieldKind.BOOLEAN),
    ),
)

private val udpNatSection = EndpointSectionSpec(
    R.string.endpoint_section_udp_nat,
    listOf(
        EndpointFieldSpec("udp_timeout", R.string.endpoint_field_udp_timeout, EndpointFieldKind.DURATION),
        EndpointFieldSpec(
            "udp_mapping",
            R.string.endpoint_field_udp_mapping,
            EndpointFieldKind.SELECT,
            options = listOf("endpoint_independent", "address_dependent", "address_and_port_dependent"),
        ),
        EndpointFieldSpec(
            "udp_filtering",
            R.string.endpoint_field_udp_filtering,
            EndpointFieldKind.SELECT,
            options = listOf("endpoint_independent", "address_dependent", "address_and_port_dependent"),
        ),
        EndpointFieldSpec("udp_nat_max", R.string.endpoint_field_udp_nat_max, EndpointFieldKind.INTEGER),
    ),
)

private val dialSection = EndpointSectionSpec(
    R.string.endpoint_section_dial,
    listOf(
        EndpointFieldSpec("detour", R.string.endpoint_editor_detour, EndpointFieldKind.REFERENCE),
        EndpointFieldSpec("bind_interface", R.string.outbound_field_bind_interface),
        EndpointFieldSpec("inet4_bind_address", R.string.outbound_field_ipv4_bind_address),
        EndpointFieldSpec("inet6_bind_address", R.string.outbound_field_ipv6_bind_address),
        EndpointFieldSpec(
            "bind_address_no_port",
            R.string.outbound_field_bind_address_without_port,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec("protect_path", R.string.endpoint_field_protect_path),
        EndpointFieldSpec("routing_mark", R.string.outbound_field_routing_mark),
        EndpointFieldSpec("reuse_addr", R.string.outbound_field_reuse_address, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec("netns", R.string.endpoint_field_netns),
        EndpointFieldSpec("connect_timeout", R.string.outbound_field_connect_timeout, EndpointFieldKind.DURATION),
        EndpointFieldSpec("tcp_fast_open", R.string.outbound_field_tcp_fast_open, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec("tcp_multi_path", R.string.outbound_field_tcp_multipath, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec(
            "disable_tcp_keep_alive",
            R.string.outbound_field_disable_tcp_keep_alive,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec("tcp_keep_alive", R.string.outbound_field_tcp_keep_alive, EndpointFieldKind.DURATION),
        EndpointFieldSpec(
            "tcp_keep_alive_interval",
            R.string.outbound_field_tcp_keep_alive_interval,
            EndpointFieldKind.DURATION,
        ),
        EndpointFieldSpec(
            "tcp_keep_alive_count",
            R.string.endpoint_field_tcp_keep_alive_count,
            EndpointFieldKind.INTEGER,
            signed = true,
        ),
        EndpointFieldSpec("udp_gso", R.string.endpoint_field_udp_gso, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec("udp_fragment", R.string.outbound_field_udp_fragmentation, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec("domain_resolver", R.string.endpoint_editor_domain_resolver, EndpointFieldKind.REFERENCE),
        EndpointFieldSpec(
            "domain_resolver.server",
            R.string.endpoint_editor_domain_resolver,
            EndpointFieldKind.REFERENCE,
        ),
        EndpointFieldSpec(
            "domain_resolver.timeout",
            R.string.endpoint_field_domain_resolver_timeout,
            EndpointFieldKind.DURATION,
        ),
        EndpointFieldSpec(
            "domain_resolver.strategy",
            R.string.endpoint_field_domain_resolver_strategy,
            EndpointFieldKind.SELECT,
            options = listOf("as_is", "prefer_ipv4", "prefer_ipv6", "ipv4_only", "ipv6_only"),
        ),
        EndpointFieldSpec(
            "domain_resolver.disable_cache",
            R.string.endpoint_field_domain_resolver_disable_cache,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec(
            "domain_resolver.disable_optimistic_cache",
            R.string.endpoint_field_domain_resolver_disable_optimistic_cache,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec(
            "domain_resolver.rewrite_ttl",
            R.string.endpoint_field_domain_resolver_rewrite_ttl,
            EndpointFieldKind.INTEGER,
        ),
        EndpointFieldSpec("domain_resolver.client_subnet", R.string.endpoint_field_domain_resolver_client_subnet),
        EndpointFieldSpec("fallback_delay", R.string.outbound_field_fallback_delay, EndpointFieldKind.DURATION),
    ),
)

private val advancedSection = EndpointSectionSpec(
    R.string.endpoint_section_advanced,
    listOf(
        EndpointFieldSpec("on_demand", R.string.endpoint_field_on_demand, EndpointFieldKind.BOOLEAN),
        EndpointFieldSpec(
            "tcp_congestion_control",
            R.string.endpoint_field_tcp_congestion_control,
            EndpointFieldKind.SELECT,
            options = listOf("reno", "cubic", "bbr"),
        ),
        EndpointFieldSpec(
            "inner_domain_resolver",
            R.string.endpoint_field_inner_domain_resolver,
            EndpointFieldKind.REFERENCE,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.server",
            R.string.endpoint_field_inner_domain_resolver_server,
            EndpointFieldKind.REFERENCE,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.timeout",
            R.string.endpoint_field_inner_domain_resolver_timeout,
            EndpointFieldKind.DURATION,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.strategy",
            R.string.endpoint_field_inner_domain_resolver_strategy,
            EndpointFieldKind.SELECT,
            options = listOf("as_is", "prefer_ipv4", "prefer_ipv6", "ipv4_only", "ipv6_only"),
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.disable_cache",
            R.string.endpoint_field_inner_domain_resolver_disable_cache,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.disable_optimistic_cache",
            R.string.endpoint_field_inner_domain_resolver_disable_optimistic_cache,
            EndpointFieldKind.BOOLEAN,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.rewrite_ttl",
            R.string.endpoint_field_inner_domain_resolver_rewrite_ttl,
            EndpointFieldKind.INTEGER,
        ),
        EndpointFieldSpec(
            "inner_domain_resolver.client_subnet",
            R.string.endpoint_field_inner_domain_resolver_client_subnet,
        ),
    ),
)

private val wireGuardSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_connection,
        listOf(
            EndpointFieldSpec("address", R.string.endpoint_field_address, EndpointFieldKind.TEXT_LIST, required = true),
            EndpointFieldSpec("private_key", R.string.outbound_field_private_key, required = true),
            EndpointFieldSpec(
                "listen_port",
                R.string.endpoint_field_listen_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_peers,
        listOf(
            EndpointFieldSpec(
                "peers",
                R.string.endpoint_field_peers,
                EndpointFieldKind.OBJECT_LIST,
                children = listOf(
                    EndpointFieldSpec("address", R.string.endpoint_field_address),
                    EndpointFieldSpec(
                        "port",
                        R.string.endpoint_field_port,
                        EndpointFieldKind.INTEGER,
                        maximum = 65535uL,
                    ),
                    EndpointFieldSpec("public_key", R.string.endpoint_field_public_key, required = true),
                    EndpointFieldSpec("pre_shared_key", R.string.outbound_field_pre_shared_key),
                    EndpointFieldSpec(
                        "allowed_ips",
                        R.string.endpoint_field_allowed_ips,
                        EndpointFieldKind.TEXT_LIST,
                        required = true,
                    ),
                    EndpointFieldSpec(
                        "persistent_keepalive_interval",
                        R.string.endpoint_field_persistent_keepalive_interval,
                        EndpointFieldKind.INTEGER,
                        maximum = 65535uL,
                    ),
                    EndpointFieldSpec(
                        "reserved",
                        R.string.endpoint_field_reserved,
                        EndpointFieldKind.TEXT_LIST,
                    ),
                ),
            ),
        ),
        expanded = true,
    ),
    interfaceSection.copy(
        fields = interfaceSection.fields + EndpointFieldSpec(
            "workers",
            R.string.endpoint_field_workers,
            EndpointFieldKind.INTEGER,
        ),
    ),
    udpNatSection,
    dialSection,
    advancedSection,
)

private val tailscaleSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_node,
        listOf(
            EndpointFieldSpec("hostname", R.string.endpoint_field_hostname),
            EndpointFieldSpec("auth_key", R.string.endpoint_field_auth_key),
            EndpointFieldSpec("control_url", R.string.endpoint_field_control_url),
            EndpointFieldSpec("ephemeral", R.string.endpoint_field_ephemeral, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("state_directory", R.string.endpoint_field_state_directory),
            EndpointFieldSpec("taildrop_directory", R.string.endpoint_field_taildrop_directory),
            EndpointFieldSpec(
                "listen_port",
                R.string.endpoint_field_listen_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "relay_server_port",
                R.string.endpoint_field_relay_server_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "relay_server_static_endpoints",
                R.string.endpoint_field_relay_server_static_endpoints,
                EndpointFieldKind.TEXT_LIST,
                arrayOnly = true,
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_routing,
        listOf(
            EndpointFieldSpec("accept_routes", R.string.endpoint_field_accept_routes, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("exit_node", R.string.endpoint_field_exit_node),
            EndpointFieldSpec(
                "exit_node_allow_lan_access",
                R.string.endpoint_field_exit_node_allow_lan_access,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "advertise_routes",
                R.string.endpoint_field_advertise_routes,
                EndpointFieldKind.TEXT_LIST,
                arrayOnly = true,
            ),
            EndpointFieldSpec(
                "advertise_exit_node",
                R.string.endpoint_field_advertise_exit_node,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec("advertise_tags", R.string.endpoint_field_advertise_tags, EndpointFieldKind.TEXT_LIST),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_interface,
        listOf(
            EndpointFieldSpec("system_interface", R.string.endpoint_field_system_interface, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("system_interface_name", R.string.endpoint_field_system_interface_name),
            EndpointFieldSpec(
                "system_interface_mtu",
                R.string.endpoint_field_system_interface_mtu,
                EndpointFieldKind.INTEGER,
            ),
            EndpointFieldSpec(
                "system_interface_gso",
                R.string.endpoint_field_system_interface_gso,
                EndpointFieldKind.BOOLEAN,
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_udp_nat,
        listOf(
            EndpointFieldSpec("udp_timeout", R.string.endpoint_field_udp_timeout, EndpointFieldKind.DURATION),
        ),
    ),
    dialSection,
    advancedSection,
)

private val masqueClientSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_connection,
        listOf(
            EndpointFieldSpec("server", R.string.outbound_field_server, required = true),
            EndpointFieldSpec(
                "server_port",
                R.string.outbound_field_server_port,
                EndpointFieldKind.INTEGER,
                required = true,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "version",
                R.string.outbound_field_http_version,
                EndpointFieldKind.SELECT,
                options = listOf("0", "1", "2", "3"),
            ),
            EndpointFieldSpec("protocol", R.string.endpoint_field_protocol),
            EndpointFieldSpec("path", R.string.outbound_field_path),
            EndpointFieldSpec("headers", R.string.outbound_field_headers, EndpointFieldKind.KEY_VALUE),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_authentication,
        listOf(
            EndpointFieldSpec("username", R.string.outbound_field_username),
            EndpointFieldSpec("password", R.string.outbound_field_password),
            EndpointFieldSpec("warp.enabled", R.string.endpoint_field_warp_enabled, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("warp.private_key", R.string.endpoint_field_warp_private_key),
            EndpointFieldSpec("warp.peer_public_key", R.string.endpoint_field_warp_peer_public_key),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_tls,
        listOf(
            EndpointFieldSpec("tls.enabled", R.string.outbound_field_tls, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "tls.engine",
                R.string.endpoint_field_engine,
                EndpointFieldKind.SELECT,
                options = listOf("go"),
            ),
            EndpointFieldSpec("tls.disable_sni", R.string.outbound_field_disable_sni, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("tls.server_name", R.string.outbound_field_server_name),
            EndpointFieldSpec("tls.certificate_server_name", R.string.endpoint_field_certificate_server_name),
            EndpointFieldSpec("tls.insecure", R.string.outbound_field_allow_insecure, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("tls.alpn", R.string.outbound_field_alpn, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec(
                "tls.min_version",
                R.string.outbound_field_minimum_tls_version,
                EndpointFieldKind.SELECT,
                options = listOf("1.0", "1.1", "1.2", "1.3"),
            ),
            EndpointFieldSpec(
                "tls.max_version",
                R.string.outbound_field_maximum_tls_version,
                EndpointFieldKind.SELECT,
                options = listOf("1.0", "1.1", "1.2", "1.3"),
            ),
            EndpointFieldSpec("tls.cipher_suites", R.string.outbound_field_cipher_suites, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec(
                "tls.curve_preferences",
                R.string.outbound_field_curve_preferences,
                EndpointFieldKind.MULTI_SELECT,
                options = listOf("P256", "P384", "P521", "X25519", "X25519MLKEM768"),
            ),
            EndpointFieldSpec("tls.certificate_path", R.string.outbound_field_ca_certificate_path),
            EndpointFieldSpec("tls.certificate", R.string.outbound_field_ca_certificate, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec(
                "tls.certificate_sha256",
                R.string.endpoint_field_certificate_sha256,
                EndpointFieldKind.TEXT_LIST,
            ),
            EndpointFieldSpec(
                "tls.certificate_public_key_sha256",
                R.string.outbound_field_certificate_public_key_sha256,
                EndpointFieldKind.TEXT_LIST,
            ),
            EndpointFieldSpec("tls.certificate_pin_sha256", R.string.endpoint_field_certificate_pin_sha256),
            EndpointFieldSpec("tls.client_certificate_path", R.string.outbound_field_client_certificate_path),
            EndpointFieldSpec(
                "tls.client_certificate",
                R.string.outbound_field_client_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.client_key_path", R.string.outbound_field_client_key_path),
            EndpointFieldSpec("tls.client_key", R.string.outbound_field_client_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec(
                "tls.fragment",
                R.string.outbound_field_tls_fragmentation,
                EndpointFieldKind.SELECT,
                options = listOf("segment", "disorder", "record"),
            ),
            EndpointFieldSpec(
                "tls.fragment_fallback_delay",
                R.string.outbound_field_tls_fragment_fallback_delay,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec("tls.spoof", R.string.endpoint_field_spoof),
            EndpointFieldSpec(
                "tls.spoof_method",
                R.string.endpoint_field_spoof_method,
                EndpointFieldKind.SELECT,
                options = listOf("wrong-sequence", "wrong-checksum", "wrong-ack", "wrong-md5", "wrong-timestamp"),
            ),
            EndpointFieldSpec("tls.kernel_tx", R.string.endpoint_field_kernel_tx, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("tls.kernel_rx", R.string.endpoint_field_kernel_rx, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "tls.handshake_timeout",
                R.string.outbound_field_tls_handshake_timeout,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec("tls.ech.enabled", R.string.outbound_field_ech, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("tls.ech.config_path", R.string.outbound_field_ech_config_path),
            EndpointFieldSpec("tls.ech.config", R.string.outbound_field_ech_config, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("tls.ech.query_server_name", R.string.outbound_field_ech_query_server_name),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_http,
        listOf(
            EndpointFieldSpec(
                "disable_version_fallback",
                R.string.outbound_field_http_disable_version_fallback,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "http2_connect_mode",
                R.string.endpoint_field_http2_connect_mode,
                EndpointFieldKind.SELECT,
                options = listOf("extended", "plain"),
            ),
            EndpointFieldSpec(
                "capsule_include_context_id",
                R.string.endpoint_field_capsule_include_context_id,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec("idle_timeout", R.string.outbound_field_idle_timeout, EndpointFieldKind.DURATION),
            EndpointFieldSpec(
                "keep_alive_period",
                R.string.outbound_field_keep_alive_period,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec("stream_receive_window", R.string.outbound_field_stream_receive_window),
            EndpointFieldSpec("connection_receive_window", R.string.outbound_field_connection_receive_window),
            EndpointFieldSpec(
                "max_concurrent_streams",
                R.string.outbound_field_maximum_concurrent_streams,
                EndpointFieldKind.INTEGER,
                signed = true,
            ),
            EndpointFieldSpec(
                "initial_packet_size",
                R.string.outbound_field_initial_packet_size,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "disable_path_mtu_discovery",
                R.string.outbound_field_disable_path_mtu_discovery,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "h3_congestion_control",
                R.string.outbound_field_quic_congestion_control,
                EndpointFieldKind.SELECT,
                options = listOf("new_reno", "cubic", "bbr", "none"),
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_routing,
        listOf(
            EndpointFieldSpec("address", R.string.endpoint_field_address, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec(
                "address_mode",
                R.string.endpoint_field_address_mode,
                EndpointFieldKind.SELECT,
                options = listOf("static", "request"),
            ),
            EndpointFieldSpec(
                "advertise_routes",
                R.string.endpoint_field_advertise_routes,
                EndpointFieldKind.TEXT_LIST,
                arrayOnly = true,
            ),
        ),
    ),
    interfaceSection,
    udpNatSection,
    dialSection,
    advancedSection,
)

private val openConnectSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_connection,
        listOf(
            EndpointFieldSpec("server", R.string.outbound_field_server, required = true),
            EndpointFieldSpec(
                "flavor",
                R.string.endpoint_field_flavor,
                EndpointFieldKind.SELECT,
                options = listOf("anyconnect", "gp", "fortinet", "f5", "pulse", "nc"),
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_authentication,
        listOf(
            EndpointFieldSpec("username", R.string.outbound_field_username),
            EndpointFieldSpec("password", R.string.outbound_field_password),
            EndpointFieldSpec("auth_group", R.string.endpoint_field_auth_group),
            EndpointFieldSpec("cookie", R.string.endpoint_field_cookie),
            EndpointFieldSpec(
                "form_entries",
                R.string.endpoint_field_form_entries,
                EndpointFieldKind.OBJECT_LIST,
                children = listOf(
                    EndpointFieldSpec("form_id", R.string.endpoint_field_form_id),
                    EndpointFieldSpec("submission_key", R.string.endpoint_field_submission_key),
                    EndpointFieldSpec("name", R.string.endpoint_field_field_name),
                    EndpointFieldSpec("value", R.string.endpoint_field_value),
                    EndpointFieldSpec("promote", R.string.endpoint_field_promote, EndpointFieldKind.BOOLEAN),
                ),
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_token,
        listOf(
            EndpointFieldSpec(
                "token.mode",
                R.string.endpoint_field_mode,
                EndpointFieldKind.SELECT,
                options = listOf("totp", "hotp", "stoken", "oidc"),
            ),
            EndpointFieldSpec("token.secret", R.string.endpoint_field_secret),
            EndpointFieldSpec("token.secret_path", R.string.endpoint_field_secret_path),
            EndpointFieldSpec("token.pin", R.string.endpoint_field_pin),
            EndpointFieldSpec("token.password", R.string.outbound_field_password),
            EndpointFieldSpec("token.device_id", R.string.endpoint_field_device_id),
            EndpointFieldSpec(
                "token.counter",
                R.string.endpoint_field_counter,
                EndpointFieldKind.INTEGER,
                maximum = ULong.MAX_VALUE,
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_tls,
        listOf(
            EndpointFieldSpec("tls.insecure", R.string.outbound_field_allow_insecure, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("tls.server_name", R.string.outbound_field_server_name),
            EndpointFieldSpec(
                "tls.peer_fingerprint",
                R.string.endpoint_field_peer_fingerprint,
                EndpointFieldKind.TEXT_LIST,
            ),
            EndpointFieldSpec(
                "tls.system_trust_disabled",
                R.string.endpoint_field_system_trust_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "tls.certificate_authority",
                R.string.outbound_field_ca_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.certificate_authority_path", R.string.outbound_field_ca_certificate_path),
            EndpointFieldSpec(
                "tls.client_certificate",
                R.string.outbound_field_client_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.client_certificate_path", R.string.outbound_field_client_certificate_path),
            EndpointFieldSpec("tls.client_key", R.string.outbound_field_client_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("tls.client_key_path", R.string.outbound_field_client_key_path),
            EndpointFieldSpec("tls.client_key_password", R.string.endpoint_field_client_key_password),
            EndpointFieldSpec(
                "tls.mca_certificate",
                R.string.endpoint_field_mca_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.mca_certificate_path", R.string.endpoint_field_mca_certificate_path),
            EndpointFieldSpec("tls.mca_key", R.string.endpoint_field_mca_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("tls.mca_key_path", R.string.endpoint_field_mca_key_path),
            EndpointFieldSpec("tls.mca_key_password", R.string.endpoint_field_mca_key_password),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_device,
        listOf(
            EndpointFieldSpec(
                "reported_os",
                R.string.endpoint_field_reported_os,
                EndpointFieldKind.SELECT,
                options = listOf("linux", "linux-64", "win", "mac-intel", "android", "apple-ios"),
            ),
            EndpointFieldSpec("user_agent", R.string.endpoint_field_user_agent),
            EndpointFieldSpec("version", R.string.endpoint_field_version),
            EndpointFieldSpec("local_hostname", R.string.endpoint_field_local_hostname),
            EndpointFieldSpec("mobile.platform_version", R.string.endpoint_field_platform_version),
            EndpointFieldSpec("mobile.device_type", R.string.endpoint_field_device_type),
            EndpointFieldSpec("mobile.device_unique_id", R.string.endpoint_field_device_unique_id),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_host_checks,
        listOf(
            EndpointFieldSpec("csd.wrapper_path", R.string.endpoint_field_csd_wrapper_path),
            EndpointFieldSpec("hip.wrapper_path", R.string.endpoint_field_hip_wrapper_path),
            EndpointFieldSpec("tncc.wrapper_path", R.string.endpoint_field_tncc_wrapper_path),
            EndpointFieldSpec("tncc.device_id", R.string.endpoint_field_tncc_device_id),
            EndpointFieldSpec("tncc.user_agent", R.string.endpoint_field_tncc_user_agent),
            EndpointFieldSpec(
                "tncc.machine_identification_enabled",
                R.string.endpoint_field_tncc_machine_identification_enabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "tncc.certificates",
                R.string.endpoint_field_tncc_certificates,
                EndpointFieldKind.OBJECT_LIST,
                children = listOf(
                    EndpointFieldSpec(
                        "certificate",
                        R.string.endpoint_field_machine_certificate,
                        EndpointFieldKind.MULTILINE,
                    ),
                    EndpointFieldSpec("certificate_path", R.string.endpoint_field_machine_certificate_path),
                ),
            ),
            EndpointFieldSpec("fortinet_host_check.hostcheck", R.string.endpoint_field_hostcheck),
            EndpointFieldSpec(
                "fortinet_host_check.check_virtual_desktop",
                R.string.endpoint_field_check_virtual_desktop,
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_channel,
        listOf(
            EndpointFieldSpec("no_udp", R.string.endpoint_field_no_udp, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "dtls_local_port",
                R.string.endpoint_field_dtls_local_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "compression_disabled",
                R.string.endpoint_field_compression_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "compression_mode",
                R.string.endpoint_field_compression_mode,
                EndpointFieldKind.SELECT,
                options = listOf("stateless", "all"),
            ),
            EndpointFieldSpec("ipv6_disabled", R.string.endpoint_field_ipv6_disabled, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "http_keepalive_disabled",
                R.string.endpoint_field_http_keepalive_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "xml_post_disabled",
                R.string.endpoint_field_xml_post_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "external_auth_disabled",
                R.string.endpoint_field_external_auth_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "password_authentication_disabled",
                R.string.endpoint_field_password_authentication_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "tcp_keep_alive_enabled",
                R.string.endpoint_field_tcp_keep_alive_enabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec("pfs", R.string.endpoint_field_pfs, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("queue_length", R.string.endpoint_field_queue_length, EndpointFieldKind.INTEGER),
            EndpointFieldSpec(
                "allow_insecure_crypto",
                R.string.endpoint_field_allow_insecure_crypto,
                EndpointFieldKind.BOOLEAN,
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_keepalive,
        listOf(
            EndpointFieldSpec("dpd_interval", R.string.endpoint_field_dpd_interval, EndpointFieldKind.DURATION),
            EndpointFieldSpec(
                "reconnect_timeout",
                R.string.endpoint_field_reconnect_timeout,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec("trojan_interval", R.string.endpoint_field_trojan_interval, EndpointFieldKind.DURATION),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_interface,
        listOf(
            EndpointFieldSpec("system", R.string.endpoint_field_system, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("name", R.string.endpoint_field_name),
            EndpointFieldSpec("mtu", R.string.endpoint_field_mtu, EndpointFieldKind.INTEGER, maximum = 65535uL),
            EndpointFieldSpec(
                "base_mtu",
                R.string.endpoint_field_base_mtu,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec("gso", R.string.endpoint_field_gso, EndpointFieldKind.BOOLEAN),
        ),
    ),
    udpNatSection,
    dialSection,
    advancedSection,
)

private val openVpnClientSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_connection,
        listOf(
            EndpointFieldSpec(
                "mode",
                R.string.endpoint_field_mode,
                EndpointFieldKind.SELECT,
                options = listOf("tls", "static_key"),
            ),
            EndpointFieldSpec("server", R.string.outbound_field_server),
            EndpointFieldSpec(
                "server_port",
                R.string.outbound_field_server_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "network",
                R.string.outbound_field_network,
                EndpointFieldKind.SELECT,
                options = listOf("udp", "udp4", "udp6", "tcp", "tcp4", "tcp6"),
            ),
            EndpointFieldSpec(
                "servers",
                R.string.endpoint_field_servers,
                EndpointFieldKind.OBJECT_LIST,
                children = listOf(
                    EndpointFieldSpec("server", R.string.outbound_field_server, required = true),
                    EndpointFieldSpec(
                        "server_port",
                        R.string.outbound_field_server_port,
                        EndpointFieldKind.INTEGER,
                        required = true,
                        maximum = 65535uL,
                    ),
                    EndpointFieldSpec(
                        "network",
                        R.string.outbound_field_network,
                        EndpointFieldKind.SELECT,
                        options = listOf("udp", "udp4", "udp6", "tcp", "tcp4", "tcp6"),
                    ),
                ),
            ),
            EndpointFieldSpec("remote_random", R.string.endpoint_field_remote_random, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("address", R.string.endpoint_field_address, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec("peer_address", R.string.endpoint_field_peer_address),
            EndpointFieldSpec("peer_address_ipv6", R.string.endpoint_field_peer_address_ipv6),
            EndpointFieldSpec(
                "topology",
                R.string.endpoint_field_topology,
                EndpointFieldKind.SELECT,
                options = listOf("net30", "p2p", "subnet"),
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_authentication,
        listOf(
            EndpointFieldSpec("username", R.string.outbound_field_username),
            EndpointFieldSpec("password", R.string.outbound_field_password),
            EndpointFieldSpec(
                "auth_retry",
                R.string.endpoint_field_auth_retry,
                EndpointFieldKind.SELECT,
                options = listOf("none", "nointeract", "interact"),
            ),
            EndpointFieldSpec("static_challenge", R.string.endpoint_field_static_challenge),
            EndpointFieldSpec(
                "static_challenge_echo",
                R.string.endpoint_field_static_challenge_echo,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec("static_key", R.string.endpoint_field_static_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("static_key_path", R.string.endpoint_field_static_key_path),
            EndpointFieldSpec(
                "key_direction",
                R.string.endpoint_field_key_direction,
                EndpointFieldKind.SELECT,
                options = listOf("server", "client"),
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_tls,
        listOf(
            EndpointFieldSpec("tls.server_name", R.string.outbound_field_server_name),
            EndpointFieldSpec(
                "tls.server_name_type",
                R.string.endpoint_field_server_name_type,
                EndpointFieldKind.SELECT,
                options = listOf("subject", "name", "name-prefix"),
            ),
            EndpointFieldSpec("tls.certificate", R.string.outbound_field_ca_certificate, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("tls.certificate_path", R.string.outbound_field_ca_certificate_path),
            EndpointFieldSpec(
                "tls.client_certificate",
                R.string.outbound_field_client_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.client_certificate_path", R.string.outbound_field_client_certificate_path),
            EndpointFieldSpec("tls.client_key", R.string.outbound_field_client_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("tls.client_key_path", R.string.outbound_field_client_key_path),
            EndpointFieldSpec(
                "tls.peer_fingerprint",
                R.string.endpoint_field_peer_fingerprint,
                EndpointFieldKind.TEXT_LIST,
            ),
            EndpointFieldSpec("tls.crl_path", R.string.endpoint_field_crl_path),
            EndpointFieldSpec(
                "tls.remote_certificate_ku",
                R.string.endpoint_field_remote_certificate_ku,
                EndpointFieldKind.TEXT_LIST,
            ),
            EndpointFieldSpec("tls.remote_certificate_eku", R.string.endpoint_field_remote_certificate_eku),
            EndpointFieldSpec(
                "tls.remote_certificate_tls",
                R.string.endpoint_field_remote_certificate_tls,
                EndpointFieldKind.SELECT,
                options = listOf("server", "client", "none"),
            ),
            EndpointFieldSpec(
                "tls.certificate_profile",
                R.string.endpoint_field_certificate_profile,
                EndpointFieldKind.SELECT,
                options = listOf("legacy", "preferred", "insecure", "suiteb"),
            ),
            EndpointFieldSpec(
                "tls.ns_certificate_type",
                R.string.endpoint_field_ns_certificate_type,
                EndpointFieldKind.SELECT,
                options = listOf("server", "client"),
            ),
            EndpointFieldSpec(
                "tls.version_min",
                R.string.outbound_field_minimum_tls_version,
                EndpointFieldKind.SELECT,
                options = listOf("1.0", "1.1", "1.2", "1.3"),
            ),
            EndpointFieldSpec(
                "tls.version_max",
                R.string.outbound_field_maximum_tls_version,
                EndpointFieldKind.SELECT,
                options = listOf("1.0", "1.1", "1.2", "1.3"),
            ),
            EndpointFieldSpec("tls.cipher", R.string.endpoint_field_tls_cipher),
            EndpointFieldSpec("tls.groups", R.string.endpoint_field_groups),
            EndpointFieldSpec(
                "tls.control_wrap.type",
                R.string.endpoint_field_control_wrap_type,
                EndpointFieldKind.SELECT,
                options = listOf("tls_auth", "tls_crypt", "tls_crypt_v2"),
            ),
            EndpointFieldSpec(
                "tls.control_wrap.key",
                R.string.endpoint_field_control_wrap_key,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("tls.control_wrap.key_path", R.string.endpoint_field_control_wrap_key_path),
            EndpointFieldSpec(
                "tls.control_wrap.direction",
                R.string.endpoint_field_control_wrap_direction,
                EndpointFieldKind.SELECT,
                options = listOf("server", "client"),
            ),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_channel,
        listOf(
            EndpointFieldSpec("cipher", R.string.endpoint_field_cipher),
            EndpointFieldSpec("data_ciphers", R.string.endpoint_field_data_ciphers, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec("data_ciphers_fallback", R.string.endpoint_field_data_ciphers_fallback),
            EndpointFieldSpec("auth", R.string.endpoint_field_auth),
            EndpointFieldSpec("mss_fix", R.string.endpoint_field_mss_fix, EndpointFieldKind.INTEGER),
            EndpointFieldSpec("mss_fix_disabled", R.string.endpoint_field_mss_fix_disabled, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "mss_fix_mode",
                R.string.endpoint_field_mss_fix_mode,
                EndpointFieldKind.SELECT,
                options = listOf("mtu", "fixed"),
            ),
            EndpointFieldSpec("fragment", R.string.endpoint_field_fragment, EndpointFieldKind.INTEGER),
            EndpointFieldSpec(
                "replay_window",
                R.string.endpoint_field_replay_window,
                EndpointFieldKind.INTEGER,
                maximum = 65536uL,
            ),
            EndpointFieldSpec(
                "replay_window_time",
                R.string.endpoint_field_replay_window_time,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec(
                "compression",
                R.string.endpoint_field_compression,
                EndpointFieldKind.SELECT,
                options = listOf("none", "no", "lzo", "migrate", "lz4", "lz4-v2", "stub", "stub-v2", "disabled", "off"),
            ),
            EndpointFieldSpec(
                "compression_lzo",
                R.string.endpoint_field_compression_lzo,
                EndpointFieldKind.SELECT,
                options = listOf("none", "no", "yes", "adaptive", "asym", "disabled", "off"),
            ),
            EndpointFieldSpec(
                "allow_compression",
                R.string.endpoint_field_allow_compression,
                EndpointFieldKind.SELECT,
                options = listOf("no", "asym", "yes"),
            ),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_routing,
        listOf(
            EndpointFieldSpec("route_no_pull", R.string.endpoint_field_route_no_pull, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "pull_filters",
                R.string.endpoint_field_pull_filters,
                EndpointFieldKind.OBJECT_LIST,
                children = listOf(
                    EndpointFieldSpec(
                        "action",
                        R.string.endpoint_field_action,
                        EndpointFieldKind.SELECT,
                        required = true,
                        options = listOf("accept", "ignore", "reject"),
                    ),
                    EndpointFieldSpec("text", R.string.endpoint_field_text, required = true),
                ),
            ),
            EndpointFieldSpec("routes", R.string.endpoint_field_routes, EndpointFieldKind.TEXT_LIST),
            EndpointFieldSpec("route_gateway", R.string.endpoint_field_route_gateway),
            EndpointFieldSpec(
                "route_metric",
                R.string.endpoint_field_route_metric,
                EndpointFieldKind.INTEGER,
                signed = true,
            ),
            EndpointFieldSpec("redirect_gateway", R.string.endpoint_field_redirect_gateway, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "redirect_gateway_flags",
                R.string.endpoint_field_redirect_gateway_flags,
                EndpointFieldKind.MULTI_SELECT,
                options = listOf("!ipv4", "def1", "ipv6", "local", "autolocal"),
            ),
            EndpointFieldSpec("redirect_private", R.string.endpoint_field_redirect_private, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec("block_ipv6", R.string.endpoint_field_block_ipv6, EndpointFieldKind.BOOLEAN),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_renegotiation,
        listOf(
            EndpointFieldSpec("ping_interval", R.string.endpoint_field_ping_interval, EndpointFieldKind.DURATION),
            EndpointFieldSpec("ping_restart", R.string.endpoint_field_ping_restart, EndpointFieldKind.DURATION),
            EndpointFieldSpec(
                "ping_restart_disabled",
                R.string.endpoint_field_ping_restart_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "renegotiate_interval",
                R.string.endpoint_field_renegotiate_interval,
                EndpointFieldKind.DURATION,
            ),
            EndpointFieldSpec(
                "renegotiate_disabled",
                R.string.endpoint_field_renegotiate_disabled,
                EndpointFieldKind.BOOLEAN,
            ),
            EndpointFieldSpec(
                "renegotiate_bytes",
                R.string.endpoint_field_renegotiate_bytes,
                EndpointFieldKind.INTEGER,
                maximum = ULong.MAX_VALUE,
            ),
            EndpointFieldSpec(
                "renegotiate_packets",
                R.string.endpoint_field_renegotiate_packets,
                EndpointFieldKind.INTEGER,
                maximum = ULong.MAX_VALUE,
            ),
            EndpointFieldSpec("tls_timeout", R.string.endpoint_field_tls_timeout, EndpointFieldKind.DURATION),
            EndpointFieldSpec("handshake_window", R.string.endpoint_field_handshake_window, EndpointFieldKind.DURATION),
            EndpointFieldSpec(
                "explicit_exit_notify",
                R.string.endpoint_field_explicit_exit_notify,
                EndpointFieldKind.INTEGER,
            ),
        ),
    ),
    interfaceSection,
    udpNatSection,
    dialSection,
    advancedSection,
)

private val ikev2ClientSections = listOf(
    EndpointSectionSpec(
        R.string.endpoint_section_connection,
        listOf(
            EndpointFieldSpec("server", R.string.outbound_field_server, required = true),
            EndpointFieldSpec(
                "server_port",
                R.string.outbound_field_server_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec(
                "transport",
                R.string.outbound_field_transport,
                EndpointFieldKind.SELECT,
                options = listOf("udp", "udp_encapsulation", "tcp"),
            ),
            EndpointFieldSpec(
                "nat_traversal_port",
                R.string.endpoint_field_nat_traversal_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec("tcp_fallback", R.string.endpoint_field_tcp_fallback, EndpointFieldKind.BOOLEAN),
            EndpointFieldSpec(
                "tcp_fallback_port",
                R.string.endpoint_field_tcp_fallback_port,
                EndpointFieldKind.INTEGER,
                maximum = 65535uL,
            ),
            EndpointFieldSpec("local_id", R.string.endpoint_field_local_id),
            EndpointFieldSpec("remote_id", R.string.endpoint_field_remote_id),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_authentication,
        listOf(
            EndpointFieldSpec("pre_shared_key", R.string.outbound_field_pre_shared_key),
            EndpointFieldSpec("username", R.string.outbound_field_username),
            EndpointFieldSpec("password", R.string.outbound_field_password),
            EndpointFieldSpec("certificate", R.string.outbound_field_ca_certificate, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("certificate_path", R.string.outbound_field_ca_certificate_path),
            EndpointFieldSpec(
                "client_certificate",
                R.string.outbound_field_client_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("client_certificate_path", R.string.outbound_field_client_certificate_path),
            EndpointFieldSpec("client_key", R.string.outbound_field_client_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("client_key_path", R.string.outbound_field_client_key_path),
        ),
        expanded = true,
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_eap_tls,
        listOf(
            EndpointFieldSpec("eap_tls.identity", R.string.endpoint_field_identity),
            EndpointFieldSpec("eap_tls.server_name", R.string.outbound_field_server_name),
            EndpointFieldSpec(
                "eap_tls.certificate",
                R.string.outbound_field_ca_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("eap_tls.certificate_path", R.string.outbound_field_ca_certificate_path),
            EndpointFieldSpec(
                "eap_tls.client_certificate",
                R.string.outbound_field_client_certificate,
                EndpointFieldKind.MULTILINE,
            ),
            EndpointFieldSpec("eap_tls.client_certificate_path", R.string.outbound_field_client_certificate_path),
            EndpointFieldSpec("eap_tls.client_key", R.string.outbound_field_client_key, EndpointFieldKind.MULTILINE),
            EndpointFieldSpec("eap_tls.client_key_path", R.string.outbound_field_client_key_path),
        ),
    ),
    EndpointSectionSpec(
        R.string.endpoint_section_proposals,
        listOf(
            EndpointFieldSpec(
                "ike_proposals",
                R.string.endpoint_field_ike_proposals,
                EndpointFieldKind.TEXT_LIST,
                arrayOnly = true,
            ),
            EndpointFieldSpec(
                "esp_proposals",
                R.string.endpoint_field_esp_proposals,
                EndpointFieldKind.TEXT_LIST,
                arrayOnly = true,
            ),
            EndpointFieldSpec(
                "post_quantum",
                R.string.endpoint_field_post_quantum,
                EndpointFieldKind.SELECT,
                options = listOf("preferred", "required"),
            ),
            EndpointFieldSpec("dpd_interval", R.string.endpoint_field_dpd_interval, EndpointFieldKind.DURATION),
            EndpointFieldSpec("ike_lifetime", R.string.endpoint_field_ike_lifetime, EndpointFieldKind.DURATION),
            EndpointFieldSpec("child_lifetime", R.string.endpoint_field_child_lifetime, EndpointFieldKind.DURATION),
        ),
    ),
    interfaceSection,
    udpNatSection,
    dialSection,
    advancedSection,
)

internal fun endpointSections(type: String): List<EndpointSectionSpec> = when (type) {
    "wireguard" -> wireGuardSections
    "tailscale" -> tailscaleSections
    "masque-client" -> masqueClientSections
    "openconnect" -> openConnectSections
    "openvpn-client" -> openVpnClientSections
    "ikev2-client" -> ikev2ClientSections
    else -> error("Unsupported endpoint type")
}
