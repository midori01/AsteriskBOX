// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.root.mode

import app.AppState
import engine.network.NetworkCidrAddress
import engine.network.parseCidrAddressOrNull
import utils.toIntInRangeOrDefault

internal val defaultIpv4TunAddress = TunDefaults.IPV4_CIDR.toNetworkCidrAddress()
internal val defaultIpv6TunAddress = TunDefaults.IPV6_CIDR.toNetworkCidrAddress()

internal data class TunOptions(
    val mtu: Int,
    val ipv4Address: NetworkCidrAddress,
    val ipv6Address: NetworkCidrAddress,
)

internal fun AppState.toTunOptions(): TunOptions {
    return TunOptions(
        mtu = tunMtuValue(),
        ipv4Address = tunIpv4Address(),
        ipv6Address = tunIpv6Address(),
    )
}

private fun AppState.tunMtuValue(): Int {
    return tunMtu.toIntInRangeOrDefault(TunDefaults.MTU_MIN..TunDefaults.MTU_MAX, default = TunDefaults.MTU)
}

private fun AppState.tunIpv4Address(): NetworkCidrAddress {
    return parseCidrAddressOrNull(tunIpv4Cidr)
        ?.takeIf { address -> !address.address.contains(":") }
        ?: defaultIpv4TunAddress
}

private fun AppState.tunIpv6Address(): NetworkCidrAddress {
    return parseCidrAddressOrNull(tunIpv6Cidr)
        ?.takeIf { address -> address.address.contains(":") }
        ?: defaultIpv6TunAddress
}

private fun String.toNetworkCidrAddress(): NetworkCidrAddress {
    return parseCidrAddressOrNull(this) ?: error("Invalid TUN CIDR: $this")
}

