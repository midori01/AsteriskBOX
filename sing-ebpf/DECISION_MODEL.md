# Decision model

sing-ebpf accepts final actions:

- `DecisionPass` leaves the operation untouched.
- `DecisionIntercept` redirects or assigns it to the consumer's listener.

The consumer interprets configuration and compiles application policy into
`ActionPolicy`. The library validates generic match/action inputs and compiles
them into the native map ABI. It does not interpret DNS modes, address mappings,
rule sets, private-address policy or package names.

## Policy inputs

The public types and `CompileActionPolicy` are exposed by `api.go`; their
implementation is in `internal/core/decision.go` and
`internal/core/policy_compiler.go`.

| Scope | Match primitives |
| --- | --- |
| Local | UID range, destination CIDR, protocol and destination port |
| Shared | Source CIDR, source MAC, destination CIDR, protocol and destination port |

Local source selectors and shared UID selectors are rejected. Protocol and
address-family enablement belong to backend configuration. A consumer must not
pass disabled-scope policy into an unrelated path.

`ActionScope.Default` is the unmatched UID/source action. Its zero value is
`DecisionPass`. Adding an intercept rule does not implicitly change the default.
For example, an allow-list consumer uses a pass default and explicit intercept
ranges; a deny-list consumer uses an intercept default and explicit pass ranges.

## Precedence

Path-specific protocol, address-family, fragment, service-traffic and safety
gates apply before policy. Self-bypass is part of those gates.

Within the eligible traffic:

1. Destination intercept prefixes force interception.
2. Priority port actions apply.
3. UID or shared source decisions apply.
4. Port actions with `AfterSelectors` apply.
5. Destination pass prefixes apply.
6. A TC port with `DropIfSelected` drops the remaining selected traffic
   before assignment or rewrite. It uses the existing protocol/port map.
   Local cgroup preparation rejects this option because a socket error
   would have different semantics from silent packet loss.

Matching UID pass ranges subtract from intercept ranges. Shared source CIDR and
MAC intercept matches are alternatives: a match in either dimension selects
the packet, but a matching pass decision in either dimension wins at the
selector stage. Destination interception and priority port actions precede that
stage.

Local and shared destination sets are independent and support multiple prefixes
per address family. Port 53 has no special meaning in native code.

For an enabled ICMP echo responder, `CIDRDecision.EchoReply` limits answers to
intercept destination prefixes carrying that flag. If none of a scope's
intercept prefixes for an address family carries it, all intercept prefixes
of that family are eligible. It is invalid on source or pass decisions.

## Runtime updates

Startup-fixed inputs cannot change at runtime: local UID policy, shared default
action (`Default`), and the effective ICMP echo-reply prefix set when an ICMP
echo responder is attached. Changing those inputs requires replacing the
backend.

Each data-plane backend exposes `UpdatePolicy(CompiledPolicy) (bool, error)` to
apply a newly compiled runtime policy across its mutable dimensions (force
CIDRs, destination pass CIDRs, destination ports, and — for shared backends —
source CIDRs and source MACs) along with the corresponding control flags:

| Backend | Full policy update | Destination-pass-only update |
| --- | --- | --- |
| Cgroup | `UpdatePolicy` | `UpdateDestinationDecisions` |
| Local / shared TC | `UpdatePolicy` | `UpdateLocalDestinationDecisions` / `UpdateSharedDestinationDecisions` |
| Shared packet rewrite | `UpdatePolicy` | `UpdateDestinationDecisions` |

Capacity limits enforced for runtime updates are 4096 unique `(protocol, port)`
entries per port map, 4096 prefixes per source CIDR map, 1024 entries per
source MAC map, and 65536 prefixes per destination/force CIDR map. On TC,
enabling shared source MAC matching requires Ethernet framing on shared
interfaces; callers must not enable MAC matching for raw-IP shared backends.

The destination-only methods remain supported and replace only the destination
**pass** set: supply the complete replacement set, including any static pass
prefixes that must remain. Intercept entries are rejected. An empty set clears
the mutable pass policy; it does not remove force-intercept prefixes.

`UpdatePolicy` performs in-place map updates under the backend mutex without
reloading BPF programs: during an update across multiple maps, concurrent
packets may briefly observe intermediate map states, and existing sockets,
tokens, or flow-cache entries follow their existing lifetime rather than being
flushed. The library checks immutability, capacity, and LPM-update safety
before mutating maps and performs per-map LIFO reverse rollback on failure. A
failed rollback invalidates the backend (`RequiresRebuild() == true`) and
disables new interception until rebuilt. A consumer updating multiple backends
owns coordination across those backends; one backend's successful update does
not prove that the whole consumer policy has been applied.

Topology/host-address reconciliation, listener registration and flow lifecycle
operations are separate mechanism APIs, not general policy mutation.
Process tracking likewise receives final UID actions rather than application
configuration.

## Ownership

| Concern | Consumer | sing-ebpf |
| --- | --- | --- |
| Configuration defaults and application meaning | Owns | Does not interpret |
| Translation to final match/action inputs | Owns | Validates inputs |
| Compilation into BPF map ABI | Supplies inputs | Owns |
| Programs, maps, attachment and kernel fallback | Uses lifecycle owners | Owns |
| Listeners, routing decisions and application sessions | Owns | Supplies mechanism operations |
| Map metadata and resource diagnostics | Presents results | Owns measurements and semantics |

See [Architecture](ARCHITECTURE.md) for lifecycle requirements and
[Data paths](docs/data-paths.md) for delivery behavior.
