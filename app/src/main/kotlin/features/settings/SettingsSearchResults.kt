// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.ProjectInfo
import app.R
import ui.components.IconAccent
import ui.icons.AsteriskIcons as Icons

internal data class SettingsSearchEntry(
    val title: String,
    val parent: String,
    val icon: ImageVector,
    val accent: IconAccent,
    val onClick: () -> Unit,
)

@Composable
internal fun personalizationSearchTerms(): String = listOf(
    stringResource(R.string.settings_personalization_summary),
    stringResource(R.string.settings_color_mode),
    stringResource(R.string.settings_theme_color),
    stringResource(R.string.settings_network_activity_style),
    stringResource(R.string.settings_navigation_bar_style),
    stringResource(R.string.settings_glass_effect),
    stringResource(R.string.settings_glass_effect_summary),
    stringResource(R.string.settings_auto_hide_navigation_bar),
    stringResource(R.string.settings_auto_hide_navigation_bar_summary),
).joinToString("\n")

@Composable
internal fun settingsTopLevelSearchItems(
    showEbpfOptions: Boolean,
    showTunOptions: Boolean,
    ebpfLocalDataPlane: String,
    enableIpv6: Boolean,
    enableLocalDns: Boolean,
    snifferSummary: String,
    localProxySummary: String,
    tunSummary: String,
    tunBypassRuleSetsSummary: String,
    ebpfEndpointConnectedBypassSummary: String,
    tunSharedNetworkSummary: String,
): List<SettingsSearchItem> {
    return listOfNotNull(
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_personalization),
            personalizationSearchTerms(),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_language),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_resource_management),
            stringResource(R.string.settings_resource_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.proxy_app_list_title),
            stringResource(R.string.settings_app_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_dns_management),
            stringResource(R.string.settings_dns_summary),
        ),
        SettingsSearchItem(SettingsSectionId.Core, stringResource(R.string.settings_sniffer), snifferSummary),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_outbound_management),
            stringResource(R.string.settings_outbound_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_endpoint_management),
            stringResource(R.string.settings_endpoint_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_selector_management),
            stringResource(R.string.settings_selector_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_routing_management),
            stringResource(R.string.settings_routing_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.connection_test_settings_title),
            stringResource(R.string.connection_test_settings_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_log_level),
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.settings_broadcast_control),
            stringResource(R.string.settings_broadcast_control_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.common_ipv6),
            stringResource(R.string.settings_ipv6_summary),
        ),
        if (enableIpv6) SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.settings_ipv6_prefer),
            stringResource(R.string.settings_ipv6_prefer_summary),
        ) else null,
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.singbox_override_script_title),
            stringResource(R.string.singbox_override_script_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.settings_run_mode),
        ),
        SettingsSearchItem(SettingsSectionId.Tproxy, stringResource(R.string.settings_local_proxy), localProxySummary),
        if (showTunOptions) {
            SettingsSearchItem(SettingsSectionId.Tproxy, stringResource(R.string.settings_tun), tunSummary)
        } else {
            null
        },
        SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_service_control),
            stringResource(R.string.settings_service_control_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_traffic_stats_notification),
            stringResource(R.string.settings_traffic_stats_notification_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_start_on_boot),
            stringResource(R.string.settings_root_boot_script_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_root_ebpf_bypass_direct_cidrs),
            tunBypassRuleSetsSummary,
        ),
        if (showEbpfOptions) SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_ebpf_endpoint_connected_bypass),
            if (ebpfLocalDataPlane == "cgroup") {
                stringResource(R.string.settings_ebpf_endpoint_connected_bypass_requires_tc)
            } else {
                ebpfEndpointConnectedBypassSummary
            },
        ) else null,
        SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_tun_shared_network),
            tunSharedNetworkSummary,
        ),
        if (showEbpfOptions) SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_ebpf_data_plane),
            summary = stringResource(R.string.settings_ebpf_local_data_plane_summary),
        ) else null,
        if (showEbpfOptions) SettingsSearchItem(
            SettingsSectionId.Tproxy,
            stringResource(R.string.settings_ebpf_dns_mode),
            summary = stringResource(
                if (enableLocalDns) R.string.settings_ebpf_local_dns_mode_summary
                else R.string.settings_ebpf_dns_disabled,
            ),
        ) else null,
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_network_quality_test),
            stringResource(R.string.settings_network_quality_test_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_config_preview),
            stringResource(R.string.settings_config_preview_summary),
        ),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.core_logs_title)),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.settings_logcat)),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_backup_user_data),
            stringResource(R.string.settings_backup_user_data_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_restore_user_data),
            stringResource(R.string.settings_restore_user_data_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.config_import_title),
            stringResource(R.string.config_import_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Updates,
            stringResource(R.string.settings_check_update),
            "v${ProjectInfo.VERSION_NAME} (${ProjectInfo.VERSION_CODE})",
        ),
        SettingsSearchItem(
            SettingsSectionId.Updates,
            stringResource(R.string.settings_auto_check_update_title),
            stringResource(R.string.settings_auto_check_update_summary),
        ),
        SettingsSearchItem(SettingsSectionId.About, stringResource(R.string.settings_about_project)),
        SettingsSearchItem(SettingsSectionId.About, stringResource(R.string.settings_open_source_licenses)),
    )
}

@Composable
internal fun SettingsNestedSearchResults(
    query: String,
    entries: List<SettingsSearchEntry>,
) {
    val results = entries.filter { matchesSettingsQuery(it.title, it.parent, query) }
    if (results.isEmpty()) return
    SmallTitle(text = stringResource(R.string.settings_search_results))
    SettingsSectionCard {
        results.forEach { entry ->
            SettingsActionRow(
                title = entry.title,
                summary = entry.parent,
                icon = entry.icon,
                accent = entry.accent,
                onClick = entry.onClick,
            )
        }
    }
}

@Composable
internal fun settingsNestedSearchEntries(
    showEbpfOptions: Boolean,
    showTunOptions: Boolean,
    onOpenDns: () -> Unit,
    onOpenSniffer: () -> Unit,
    onOpenLocalProxy: () -> Unit,
    onOpenTun: () -> Unit,
    onOpenTunSharedNetwork: () -> Unit,
): List<SettingsSearchEntry> {
    val dns = stringResource(R.string.settings_dns)
    val sniffer = stringResource(R.string.settings_sniffer)
    val localProxy = stringResource(R.string.settings_local_proxy)
    val tun = stringResource(R.string.settings_tun)
    val tunSharedNetwork = stringResource(R.string.settings_tun_shared_network)

    val dnsItems = listOf(
        stringResource(R.string.settings_dns_hijacking),
        stringResource(R.string.settings_dns_final),
        stringResource(R.string.settings_dns_default_domain_resolver),
        stringResource(R.string.settings_dns_cache_capacity),
        stringResource(R.string.settings_dns_optimistic_cache),
        stringResource(R.string.settings_dns_disable_cache),
        stringResource(R.string.settings_dns_disable_expire),
        stringResource(R.string.settings_dns_timeout),
        stringResource(R.string.settings_dns_section_servers),
    )
    val snifferItems = listOf(
        stringResource(R.string.settings_sniffer_enable),
        stringResource(R.string.settings_sniffer_protocols),
        stringResource(R.string.settings_sniffer_timeout),
    )
    val localProxyItems = listOf(
        stringResource(R.string.settings_local_proxy_port),
        stringResource(R.string.settings_local_proxy_dynamic_port),
        stringResource(R.string.settings_local_proxy_listen_all_interfaces),
        stringResource(R.string.settings_local_proxy_username),
        stringResource(R.string.settings_local_proxy_password),
    )
    val tunItems = listOf(
        stringResource(R.string.settings_tun_mtu),
        stringResource(R.string.settings_tun_ipv4_cidr),
        stringResource(R.string.settings_tun_ipv6_cidr),
    )

    val tunSharedNetworkItems = listOf(
        stringResource(R.string.settings_tun_shared_network_input),
        stringResource(R.string.settings_tun_shared_network_description),
    )

    val ebpfDataPlane = stringResource(R.string.settings_ebpf_data_plane)
    val ebpfDnsMode = stringResource(R.string.settings_ebpf_dns_mode)
    return buildList {
        if (showEbpfOptions) {
            add(SettingsSearchEntry(ebpfDataPlane, tunSharedNetwork, Icons.Rounded.AccountTree, IconAccent.MaskPurple, onOpenTunSharedNetwork))
            add(SettingsSearchEntry(ebpfDnsMode, tunSharedNetwork, Icons.Rounded.Dns, IconAccent.MaskBlueVariant, onOpenTunSharedNetwork))
        }
        dnsItems.forEach { add(SettingsSearchEntry(it, dns, Icons.Rounded.Dns, IconAccent.MaskBlueVariant, onOpenDns)) }
        snifferItems.forEach { add(SettingsSearchEntry(it, sniffer, Icons.Rounded.TravelExplore, IconAccent.MaskGreen, onOpenSniffer)) }
        localProxyItems.forEach { add(SettingsSearchEntry(it, localProxy, Icons.Rounded.Router, IconAccent.MaskBlue, onOpenLocalProxy)) }
        if (showTunOptions) tunItems.forEach { add(SettingsSearchEntry(it, tun, Icons.Rounded.SettingsInputComponent, IconAccent.MaskBlueVariant, onOpenTun)) }
        tunSharedNetworkItems.forEach { add(SettingsSearchEntry(it, tunSharedNetwork, Icons.Rounded.Cable, IconAccent.MaskGrey, onOpenTunSharedNetwork)) }
    }
}
