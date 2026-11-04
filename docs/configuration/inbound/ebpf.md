---
icon: material/memory
---

# eBPF

!!! question "Since sing-box 1.15.0"

    Experimental. Available on Linux and Android with the `with_ebpf` build tag.

The eBPF inbound transparently intercepts selected local or downstream TCP/UDP
traffic. It does not use [Listen Fields](/configuration/shared/listen/).

### Structure

```json
{
  "type": "ebpf",
  "tag": "ebpf-in",
  "network": ["tcp", "udp"],
  "udp_timeout": "5m",
  "udp_fragment": false,
  "tc_priority": 1,
  "fakeip_icmp": "off",
  "local": {
    "enabled": true,
    "data_plane": "cgroup",
    "cgroup_path": "",
    "netns_filter": false,
    "dns_mode": "respect_policy",
    "ipv6": true,
    "bypass_mark": [],
    "bypass_private_address": true,
    "bypass_exclude": [],
    "bypass_rule_set": [],
    "include_uid": [],
    "include_uid_range": [],
    "exclude_uid": [],
    "exclude_uid_range": [],
    "include_android_user": [],
    "include_package": [],
    "exclude_package": [],
    "bypass_port": [],
    "bypass_port_range": []
  },
  "shared": {
    "enabled": true,
    "default_interface": false,
    "data_plane": "packet_rewrite",
    "dns_mode": "respect_policy",
    "interface": ["br-lan"],
    "ipv6": true,
    "bypass_private_address": true,
    "bypass_exclude": [],
    "bypass_rule_set": [],
    "include_source_cidr": [],
    "exclude_source_cidr": [],
    "include_mac_address": [],
    "exclude_mac_address": [],
    "bypass_port": [],
    "bypass_port_range": []
  }
}
```

The structure illustrates both scopes. Replace `br-lan` with the client-facing
interface. To disable a scope, omit its options and set only `enabled: false`;
options for disabled paths are rejected.

### Data planes

| Scope | Value | Behavior |
| --- | --- | --- |
| Local | `cgroup` (default) | Intercepts socket operations in a cgroup v2 subtree. |
| Local | `socket_assign` | Intercepts packets on the current default interface without changing IP addresses or ports. |
| Shared | `packet_rewrite` (default) | Rewrites client packets on Ethernet-framed downstream interfaces and restores replies. |
| Shared | `socket_assign` | Intercepts client packets without changing IP addresses or ports; also supports selected raw-IP and tunnel links. |

Either scope can run alone. All local/shared combinations are supported, with
independent IPv6 and bypass policies. `cgroup` and `packet_rewrite` prioritize
compatibility; `socket_assign` requires additional kernel facilities and remains
experimental. Missing required capabilities cause startup to fail rather than
silently changing the configured data plane.

See [Kernel requirements](/manual/misc/ebpf-kernel-requirements/) before deployment.

### Fields

#### network

Enabled protocols: `tcp`, `udp`, or both. Both are enabled by default.

#### udp_timeout

UDP idle timeout. `5m` is used by default.

Duration strings and legacy numbers in seconds are accepted. The minimum is
`5s`; the kernel timeout is rounded up to whole seconds.

#### udp_fragment

Allow oversized UDP replies to fragment. Disabled by default.

This applies to generated replies. It does not enable interception of already
fragmented packets at TC hooks.

#### tc_priority

TC priority, from `1` through `65535`. `1` is used by default.

TCX is preferred when available at any priority; otherwise clsact is used.
Change the priority only when coordinating with other TC programs.

#### fakeip_icmp

| Value | Behavior |
| --- | --- |
| `off` | Do not answer FakeIP ICMP Echo Requests. Default. |
| `reply` | Answer safe, unfragmented Echo Requests to configured FakeIP prefixes locally. |

Requires a configured FakeIP range and local `socket_assign` or an enabled shared
path. Local `cgroup` cannot answer ICMP. With local cgroup and a shared path, only
the shared path answers. A reply measures this host, not the mapped destination.

#### local

Local interception options.

#### local.enabled

Intercept traffic generated on this host.

If neither scope has an explicit `enabled`, local is enabled and shared is
disabled. Once either is explicit, only explicitly enabled scopes run.
At least one scope must be enabled.

Only one inbound per sing-box instance can enable local interception. Additional
eBPF inbounds must be shared-only.

#### local.data_plane

`cgroup` or `socket_assign`. `cgroup` is used by default.

The cgroup path follows a cgroup v2 subtree; socket assignment follows the
current default network interface.

When `local.endpoint_connected_bypass.enabled` is `true`, omitting
`local.data_plane` selects `socket_assign` automatically. Explicit `cgroup` and
`local.cgroup_path` are incompatible with this socket assignment policy.

#### local.cgroup_path

Absolute cgroup v2 subtree to intercept. Requires `local.data_plane: cgroup`.

When empty, the visible cgroup v2 root and its descendants are used.

#### local.netns_filter

Restrict local interception to sockets in the same network namespace as the
inbound's regular listeners. Disabled by default. Supported with `cgroup` and
`socket_assign`; the private TC delivery namespace is not used for comparison.

Enabling this option requires `bpf_get_netns_cookie` for the selected hook
(`cgroup` socket-address or TC classifier) and `SO_NETNS_COOKIE` support (Linux
5.7 or a kernel with the corresponding backport). If either capability is
unavailable, startup fails rather than applying interception without the
namespace filter.

#### local.dns_mode

Behavior for destination port 53:

| Value | Behavior |
| --- | --- |
| `hijack` | Intercept before UID/package selection. |
| `respect_policy` | Apply UID/package selection, then intercept. Default. |
| `off` | Bypass. |

Only enabled TCP/UDP protocols are affected. This does not detect DoH or DoT.
Selected DNS is intercepted before destination-address bypass. Service/safety
bypasses and force-intercept prefixes retain their precedence.

For example, `hijack` with `include_package` intercepts all eligible port-53
traffic, while the package list still selects ordinary traffic. UID policy
matches the socket owner; DNS delegated to a system resolver may belong to
the resolver's UID.

#### local.ipv6

Intercept local IPv6 traffic. Enabled by default.

#### local.bypass_private_address

Bypass private and special-use destinations. Enabled by default.

#### local.bypass_exclude

Destination CIDR prefixes to force-intercept before UID, port and destination
bypass policy. Multiple IPv4 and IPv6 prefixes are supported.

Safety, service-traffic and self-bypass checks still apply. Local and shared
prefix sets are independent. For example, `100.64.0.0/10` can keep tailnet traffic
in the routing pipeline instead of bypassing to the operating system.

#### local.bypass_rule_set

Rule sets whose destination IP CIDRs bypass local interception. Non-IP rules
are ignored. Updates apply to the local path independently of shared policy.

#### local.bypass_ip_cidr

Destination IP CIDRs that bypass local eBPF interception directly in the kernel data plane.

#### local.include_uid

UIDs to intercept. Any include UID, range, Android user or package selection
makes unmatched UIDs bypass.

#### local.include_uid_range

UID ranges to intercept, in inclusive `start:end` form.

#### local.exclude_uid

UIDs to bypass. Excludes take precedence over includes at the selector stage.

#### local.exclude_uid_range

UID ranges to bypass, in inclusive `start:end` form.

#### local.include_android_user

Android user IDs to intercept. Android only.

#### local.include_package

Android packages whose UIDs are intercepted. Android only.

#### local.exclude_package

Android packages whose UIDs bypass interception. Android only.

Packages sharing a UID cannot be distinguished. Work delegated to another UID
is matched under that UID.

#### local.bypass_port

Destination ports to bypass. Force-intercept prefixes and DNS interception take
precedence; a conflicting port-53 bypass produces a warning.

#### local.bypass_port_range

Destination port ranges to bypass, in inclusive `start:end` form.

#### local.bypass_mark

Bypass local flows whose packet mark matches `(mark & mask) == mark`. Specify a
list of objects with 32-bit `mark` and non-zero `mask` values; hexadecimal
strings are accepted. This policy runs before the regular local interception
policy and applies to both `cgroup` (`SO_MARK`) and `socket_assign` (TC skb
mark). It does not apply to shared/forwarded traffic. Use a mask to avoid
colliding with unrelated routing or firewall mark bits; mark allocation remains
the operator's responsibility. The cgroup path requires `bpf_getsockopt` for
socket-address programs (Linux 5.8 or a kernel with the corresponding backport);
if unavailable, startup fails only when this option is configured. TC reads the
existing skb mark and adds no helper requirement.

#### local.endpoint_connected_bypass

One local VPN endpoint policy configuration group is supported.

This policy is implemented only by the local socket assignment data plane. Enabling it selects
`socket_assign` when `local.data_plane` is omitted; it cannot be combined with an explicit
local `cgroup` data plane or `local.cgroup_path`.

For example:

```json
{
  "local": {
    "endpoint_connected_bypass": {
      "enabled": true,
      "network": ["udp"],
      "ip_cidr": [
        "162.120.128.0/17",
        "162.159.193.0/24",
        "2606:4700:100::/48"
      ],
      "port": [
        500,
        2408,
        4500
      ]
    }
  }
}
```

When enabled, `ip_cidr` and `port` are required. `network` accepts only `udp`
and defaults to it: the decision is re-evaluated for every packet, so a READY
transition would move an established TCP connection to a path that never saw
its handshake and reset it. A local flow must
match the selected network, a destination CIDR, and a destination port. While
no matching VPN interface is ready, matching traffic is forced through this
inbound, even if ordinary UID/package, bypass-port, host, private, or
destination-CIDR policy would bypass it. Routing then follows the normal
sing-box Router, `route.rules`, `clash_mode`, and default outbound.

Candidates are UP `tun*` or `ipsec*` interfaces with a global-unicast address,
excluding registered sing-box-owned names from `MyInterfaces()`. This excludes
registered self interfaces only; it cannot identify every unrelated third-party
TUN. An ordinary TUN's first successful packet-counter sample only establishes
the RX/TX baseline; read or parse failures do not update that baseline. A later
sample must observe RX or TX growth. An
active `ipsec*` interface becomes ready when it has a non-local-table unicast
default route. While ready, matching endpoint traffic native-bypasses TC.

Ordinary TUN READY is latched only for the same eligible `(ifindex, name)`, even
if counters stop increasing or regress. Disappearance, identity change, or
becoming sing-box-owned removes its baseline and latch; a replacement must
establish a new baseline. IPsec READY is not latched: its qualifying default
route must exist in the current sample. Global desired READY is the logical OR
of currently eligible per-interface readiness, not the previous global value.
All candidates are sampled. Boolean transitions are committed only after a
successful TC control write; failures preserve committed state and retry later.
A ready-source change alone does not rewrite TC control.
There is no grace or debounce period. The endpoint decision is tri-state: an
unmatched flow keeps the original local policy; a matched flow while NOT READY is forced through the
inbound; and a matched flow while READY native-bypasses TC. FakeIP and DNS
mandatory interception precedence is unchanged. If this object is absent or
`enabled` is `false`, the original local policy applies. This option affects
only local traffic; shared traffic is completely unchanged.

#### shared

Downstream interception options.

#### shared.enabled

Intercept traffic arriving from configured client interfaces.

This does not enable operating-system forwarding, NAT, DHCP, IPv6 router
advertisements or hotspot services.

#### shared.default_interface

Allow a configured shared interface to remain eligible when it is also the
current default upstream interface. Disabled by default.

Enable this for a single-interface gateway where clients and the upstream
router share a network. Clients use this host as their gateway and DNS server.
You must still list the interface in `shared.interface`; this option does not
automatically select it. Local traffic remains governed by `local`.

Configure forwarding and firewall rules separately. Bypassed IPv4 traffic
normally needs SNAT/masquerade so replies return through this host. The access
point must permit communication between clients.

A hotspot using `wlan0` with a cellular upstream is an ordinary downstream path,
as is a separate `wlan2`/`wlan3` hotspot interface. Neither needs this option
merely because of its name.

#### shared.data_plane

`packet_rewrite` or `socket_assign`. `packet_rewrite` is used by default.

Packet rewrite requires Ethernet framing. Socket assignment also accepts
supported raw-IP, PPP and tunnel links and requires namespace permissions.
The local and shared choices are independent.

#### shared.dns_mode

Uses the same values as `local.dns_mode`. `respect_policy` applies source CIDR/MAC
selection before intercepting port 53.

#### shared.interface

==Required when shared interception is enabled==

Client-facing interface names. Multiple names are accepted; loopback is rejected.

Missing interfaces are retried. A configured interface is excluded while it is
the default upstream unless `shared.default_interface` is enabled.

#### shared.ipv6

Intercept shared IPv6 traffic. Enabled by default.

Client addressing, forwarding and upstream IPv6 routes must be configured
separately.

#### shared.bypass_private_address

Bypass private and special-use destinations. Enabled by default.

#### shared.bypass_ip_cidr

Destination IP CIDRs that bypass shared eBPF interception directly in the kernel data plane.

#### shared.bypass_exclude

Like `local.bypass_exclude`, for shared traffic. Independent of the local set.

#### shared.bypass_rule_set

Rule sets whose destination IP CIDRs bypass shared interception. Non-IP rules
are ignored. Updates are independent of local policy.

#### shared.include_source_cidr

Client source CIDRs to intercept. If a CIDR or MAC include list is configured,
a match in either list selects the client; unmatched clients bypass.

#### shared.exclude_source_cidr

Client source CIDRs to bypass. A matching CIDR or MAC exclude wins at the
selector stage.

#### shared.include_mac_address

48-bit client source MAC addresses to intercept. Requires Ethernet framing.

MAC and CIDR include lists are alternatives, not a combined requirement.

#### shared.exclude_mac_address

48-bit client source MAC addresses to bypass. Requires Ethernet framing.
Excludes take precedence over includes at the selector stage.

#### shared.bypass_port

Destination ports to bypass. Force-intercept and DNS precedence is the same as
for local traffic.

#### shared.bypass_port_range

Destination port ranges to bypass, in inclusive `start:end` form.

### Diagnostics

Use `sing-box tools ebpf status` for non-attaching capability and object-load
checks, and `sing-box api ebpf` for the running instance. The latter requires
the [sing-box API service](/configuration/service/api/).

See [Troubleshooting](/manual/misc/ebpf-troubleshooting/) for commands, operational
states and report collection.
