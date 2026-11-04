---
icon: material/memory
---

# eBPF

!!! question "自 sing-box 1.15.0 起"

    实验性功能。在带有 `with_ebpf` 编译标签的 Linux 和 Android 构建中可用。

eBPF 入站透明接管选中的本机或下游 TCP/UDP 流量。
不使用[监听字段](/zh/configuration/shared/listen/)。

### 结构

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

以上结构展示两个范围，用面向客户端的接口替换 `br-lan`。
禁用范围时应省略其选项，仅设置 `enabled: false`；为禁用路径设置选项会被拒绝。

### 数据面

| 范围 | 值 | 行为 |
| --- | --- | --- |
| 本机 | `cgroup`（默认） | 在 cgroup v2 子树接管 socket 操作。 |
| 本机 | `socket_assign` | 在当前默认接口接管报文，不改变 IP 地址或端口。 |
| 下游 | `packet_rewrite`（默认） | 在以太网帧下游接口改写客户端报文并恢复回复。 |
| 下游 | `socket_assign` | 接管客户端报文，不改变 IP 地址或端口；也支持部分 raw-IP 和隧道链路。 |

可以仅启用任一范围，也可以任意组合 local/shared 数据面。IPv6 和绕过策略相互独立。
`cgroup` 与 `packet_rewrite` 优先考虑兼容性；`socket_assign` 需要更多内核能力，
仍属实验性路径。缺少必需能力时启动失败，不会静默更换配置的数据面。

部署前参阅[内核要求](/zh/manual/misc/ebpf-kernel-requirements/)。

### 字段

#### network

启用的协议：`tcp`、`udp` 或两者，默认同时启用。

#### udp_timeout

UDP 空闲超时，默认 `5m`。

支持时长字符串和以秒为单位的旧式数字。最小值为 `5s`，内核超时向上取整到整秒。

#### udp_fragment

允许超大 UDP 回包分片，默认禁用。

仅作用于生成的回包，不会启用对 TC hook 上已分片报文的接管。

#### tc_priority

TC 优先级，范围 `1` 至 `65535`，默认 `1`。

任一优先级均优先使用可用的 TCX，否则使用 clsact。仅在需要与其他 TC 程序协调时修改。

#### fakeip_icmp

| 值 | 行为 |
| --- | --- |
| `off` | 不响应 FakeIP ICMP Echo Request。默认值。 |
| `reply` | 在本机响应发往已配置 FakeIP 前缀的安全、未分片 Echo Request。 |

需要配置 FakeIP 范围，并启用 local `socket_assign` 或 shared 路径。
local `cgroup` 无法响应 ICMP；与 shared 组合时仅 shared 路径响应。
回复测量的是本机，而不是映射目标。

#### local

本机接管选项。

#### local.enabled

接管本机产生的流量。

两个范围均未显式指定 `enabled` 时，启用 local、禁用 shared。
一旦任一字段显式指定，仅运行显式启用的范围。至少启用一个范围。

同一 sing-box 实例仅允许一个入站启用 local 接管，其他 eBPF 入站必须仅启用 shared。

#### local.data_plane

`cgroup` 或 `socket_assign`，默认 `cgroup`。

cgroup 路径跟随 cgroup v2 子树，socket assignment 跟随当前默认网络接口。

当 `local.endpoint_connected_bypass.enabled` 为 `true` 时，省略
`local.data_plane` 会自动选择 `socket_assign`。该策略不能与显式 `cgroup` 或
`local.cgroup_path` 同时使用。

#### local.cgroup_path

需要接管的绝对 cgroup v2 子树路径，要求 `local.data_plane: cgroup`。

留空时使用可见的 cgroup v2 根层级及其子层级。

#### local.netns_filter

将本机接管限制在与入站常规监听器处于相同网络命名空间的 socket。默认关闭，
`cgroup` 和 `socket_assign` 均支持；比较时不会使用私有 TC delivery 命名空间。

启用后需要所选 hook 支持 `bpf_get_netns_cookie`（cgroup socket-address 或 TC classifier），
并支持 `SO_NETNS_COOKIE`（Linux 5.7 或包含相应回移的内核）。若能力不可用，启动会失败，
不会在过滤未生效的情况下继续接管。

#### local.dns_mode

对目标端口 53 的行为：

| 值 | 行为 |
| --- | --- |
| `hijack` | 在 UID/包名筛选前接管。 |
| `respect_policy` | 应用 UID/包名筛选后接管。默认值。 |
| `off` | 绕过。 |

仅影响已启用的 TCP/UDP 协议，不识别 DoH 或 DoT。
选中的 DNS 优先于目标地址绕过规则；服务与安全绕过、强制接管前缀仍保留各自优先级。

例如，`hijack` 与 `include_package` 组合会接管所有符合条件的端口 53 流量，
包名列表仍用于筛选普通流量。UID 策略匹配 socket 所有者；
委托系统解析器发送的 DNS 可能属于解析器 UID。

#### local.ipv6

接管本机 IPv6 流量，默认启用。

#### local.bypass_private_address

绕过私有和特殊用途目标地址，默认启用。

#### local.bypass_exclude

需要在 UID、端口和目标地址绕过策略前强制接管的目标 CIDR 前缀。
支持多个 IPv4 和 IPv6 前缀。

安全、服务流量和自身绕过检查仍然生效。local/shared 前缀集合相互独立。
例如，`100.64.0.0/10` 可让 tailnet 流量进入路由流程，而非交给操作系统直连。

#### local.bypass_rule_set

目标 IP CIDR 命中这些规则集时绕过本机接管，非 IP 规则会被忽略。
更新仅作用于本机路径，与 shared 策略独立。

#### local.bypass_ip_cidr

直接在内核数据面绕过本地 eBPF 拦截的目标 IP CIDR 列表。

#### local.include_uid

需要接管的 UID。配置任一 include UID、范围、Android 用户或包名筛选后，
未匹配的 UID 绕过。

#### local.include_uid_range

需要接管的 UID 范围，格式为包含两端的 `start:end`。

#### local.exclude_uid

需要绕过的 UID，在筛选阶段 exclude 优先于 include。

#### local.exclude_uid_range

需要绕过的 UID 范围，格式为包含两端的 `start:end`。

#### local.include_android_user

需要接管的 Android 用户 ID，仅 Android。

#### local.include_package

UID 需要接管的 Android 包名，仅 Android。

#### local.exclude_package

UID 需要绕过的 Android 包名，仅 Android。

无法区分共用 UID 的包。委托其他 UID 完成的操作按该 UID 匹配。

#### local.bypass_port

需要绕过的目标端口。强制接管前缀和 DNS 接管优先；
与端口 53 的接管冲突时会产生告警。

#### local.bypass_port_range

需要绕过的目标端口范围，格式为包含两端的 `start:end`。

#### local.bypass_mark

当报文标记匹配 `(mark & mask) == mark` 时绕过本机接管。配置为对象列表，
每项包含 32 位 `mark` 和非零 `mask`，支持十六进制字符串。该策略优先于普通本机接管策略，
同时适用于 `cgroup`（`SO_MARK`）和 `socket_assign`（TC skb mark），不作用于 shared/转发流量。
建议使用掩码避免与其他路由或防火墙标记位冲突；标记值由操作者负责协调。
cgroup 路径需要 socket-address 程序支持 `bpf_getsockopt`（Linux 5.8 或包含相应回移的内核）；
仅在配置此选项且 helper 不可用时启动失败。TC 直接读取现有 skb mark，不增加 helper 要求。

#### local.endpoint_connected_bypass

仅支持一个 `endpoint_connected_bypass` 配置组。

该策略只由 local socket assignment 数据面实现。启用后，如果省略 `local.data_plane`，会自动选择
`socket_assign`；不能与显式 local `cgroup` 数据面或 `local.cgroup_path` 同时使用。

例如：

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

启用后必须同时配置非空的 `ip_cidr` 和 `port`。`network` 仅支持 `udp`，
省略时默认为 `udp`：判定按每个数据包实时进行，READY 切换时已建立的 TCP 连接会被改到
未见过其握手的路径而被重置。只有网络协议、目标 IP `ip_cidr` 与目标端口
`port` 同时匹配的本机流量才会匹配 endpoint。配置缺失或 `enabled` 为 `false` 时，
保持原有的 local 策略；endpoint 未匹配时也保持原有的 local 策略。此功能只作用于
local 路径，shared 路径完全不受影响。

匹配 endpoint 且 VPN 尚未 READY 时，流量会被明确强制接管（FORCE INTERCEPT），继续
进入 unified TC/eBPF-in。强制接管只负责让流量进入 eBPF-in，不指定任何 outbound；进入
sing-box 后由正常的 Router、`route.rules`、`clash_mode` 和默认 outbound 决定路由。

匹配 endpoint 且 VPN 已 READY 时，流量执行 native bypass，不再进入 eBPF-in 或 Router。
VPN 断开并回到 READY=false 后，匹配流量会自动恢复 FORCE INTERCEPT，再次进入正常的
sing-box 路由流程。FakeIP 和 DNS 的强制接管优先级保持不变。

候选 `tun*` 和 `ipsec*` 接口必须处于 UP 状态并拥有 global-unicast 地址，并排除
`MyInterfaces()` 中已登记的 sing-box 自有接口。该机制仅排除已登记的自有接口，无法
识别所有无关的第三方 TUN。

普通 TUN 第一次成功的 RX/TX 采样只建立计数基线；读取或解析失败不更新该基线。
后续采样观察到 RX 或 TX 严格增长后，
仅对同一个符合候选条件的 `(ifindex, name)` 锁存 READY。流量静默或计数回退不清除该锁存；
接口消失、身份变化或成为自有接口时清除基线和锁存，重建接口必须重新建立基线。
IPsec 不锁存 READY：当前采样存在符合条件的非 local table、`RTN_UNICAST` 默认路由时
才 READY，路由消失即不再 READY。全局期望 READY 是当前各合格接口 READY 的逻辑或，
不会仅因另一个未就绪接口仍 active 就继承旧全局值。

每轮采样所有候选接口。READY 布尔值变化仅在 TC control 写入成功后提交；失败时保留此前
已提交的状态并在后续采样重试。只有 READY 来源变化时不重复写入 TC control。

启用此功能时，现有接口 worker 每秒进行一次 readiness sampling，接口或网络事件也可
立即触发采样。READY 状态变化只更新 dynamic TC control flag，不会重建 backend、TC
attachment 或静态 endpoint maps。

#### shared

下游接管选项。

#### shared.enabled

接管从配置的客户端接口进入的流量。

不会启用操作系统的转发、NAT、DHCP、IPv6 路由器通告或热点服务。

#### shared.default_interface

允许配置的 shared 接口在同时成为当前默认上游接口时继续接管，默认禁用。

客户端与上游路由器位于同一网络的单接口旁路网关可启用本选项，
客户端将网关和 DNS 指向本机。仍须在 `shared.interface` 中列出接口，
本选项不会自动选择接口。本机流量仍由 `local` 管理。

转发和防火墙规则需单独配置。绕过的 IPv4 流量通常需要 SNAT/masquerade，
以确保回包经过本机。无线接入点必须允许客户端之间通信。

以蜂窝网络为上游的 `wlan0` 热点属于普通下游路径，
独立的 `wlan2`/`wlan3` 热点接口也是如此，无需仅因接口名称而启用本选项。

#### shared.data_plane

`packet_rewrite` 或 `socket_assign`，默认 `packet_rewrite`。

packet rewrite 要求以太网帧。socket assignment 还接受受支持的 raw-IP、
PPP 和隧道链路，且需要命名空间权限。local/shared 可以独立选择数据面。

#### shared.dns_mode

取值与 `local.dns_mode` 相同。
`respect_policy` 先应用来源 CIDR/MAC 筛选，再接管端口 53。

#### shared.interface

==启用 shared 接管时必填==

面向客户端的接口名称，支持多个，不接受 loopback。

暂不存在的接口会重试。接口成为默认上游时暂时排除，
除非启用 `shared.default_interface`。

#### shared.ipv6

接管下游 IPv6 流量，默认启用。

客户端地址、转发和上游 IPv6 路由需要单独配置。

#### shared.bypass_private_address

绕过私有和特殊用途目标地址，默认启用。

#### shared.bypass_ip_cidr

直接在内核数据面绕过共享 eBPF 拦截的目标 IP CIDR 列表。

#### shared.bypass_exclude

同 `local.bypass_exclude`，但作用于下游流量，与 local 集合独立。

#### shared.bypass_rule_set

目标 IP CIDR 命中这些规则集时绕过下游接管，非 IP 规则会被忽略。
更新与 local 策略独立。

#### shared.include_source_cidr

需要接管的客户端来源 CIDR。配置 CIDR 或 MAC include 列表时，
命中任一列表即可选中客户端，均未匹配时绕过。

#### shared.exclude_source_cidr

需要绕过的客户端来源 CIDR。筛选阶段命中 CIDR 或 MAC exclude 均优先绕过。

#### shared.include_mac_address

需要接管的 48 位客户端来源 MAC 地址，要求以太网帧。

MAC 与 CIDR include 列表为或关系，无需同时满足。

#### shared.exclude_mac_address

需要绕过的 48 位客户端来源 MAC 地址，要求以太网帧。
筛选阶段 exclude 优先于 include。

#### shared.bypass_port

需要绕过的目标端口。强制接管和 DNS 优先级与本机路径相同。

#### shared.bypass_port_range

需要绕过的目标端口范围，格式为包含两端的 `start:end`。

### 诊断

使用 `sing-box tools ebpf status` 执行不挂载的能力和对象加载检查，
使用 `sing-box api ebpf` 查询运行实例。
后者需要启用 [sing-box API 服务](/zh/configuration/service/api/)。

命令、运行状态和报告采集方式参阅[问题排查](/zh/manual/misc/ebpf-troubleshooting/)。
