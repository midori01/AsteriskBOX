//go:build with_ebpf && (linux || android)

package core

import (
	"errors"
	"net/netip"
	"slices"
	"strings"
	"testing"

	CiliumEBPF "github.com/cilium/ebpf"
	"golang.org/x/sys/unix"
)

type fakePolicyStore struct {
	ports        map[*CiliumEBPF.Map]map[tcPortKey]uint8
	macs         map[*CiliumEBPF.Map]map[MACAddress]struct{}
	cidrs        map[*CiliumEBPF.Map]map[netip.Prefix]struct{}
	capacities   map[*CiliumEBPF.Map]int
	opsLog       []string
	failPortAdd  *tcPortKey
	failPortUpd  *tcPortKey
	failPortDel  *tcPortKey
	failMACAdd   *MACAddress
	failCIDR     map[string]error
	failLPM      error
	failRollback bool
	failControl  bool
	controlCalls int
}

func newFakePolicyStore() *fakePolicyStore {
	return &fakePolicyStore{
		ports:      make(map[*CiliumEBPF.Map]map[tcPortKey]uint8),
		macs:       make(map[*CiliumEBPF.Map]map[MACAddress]struct{}),
		cidrs:      make(map[*CiliumEBPF.Map]map[netip.Prefix]struct{}),
		capacities: make(map[*CiliumEBPF.Map]int),
		failCIDR:   make(map[string]error),
	}
}

func (s *fakePolicyStore) portMap(m *CiliumEBPF.Map) map[tcPortKey]uint8 {
	bucket := s.ports[m]
	if bucket == nil {
		bucket = make(map[tcPortKey]uint8)
		s.ports[m] = bucket
	}
	return bucket
}

func (s *fakePolicyStore) macMap(m *CiliumEBPF.Map) map[MACAddress]struct{} {
	bucket := s.macs[m]
	if bucket == nil {
		bucket = make(map[MACAddress]struct{})
		s.macs[m] = bucket
	}
	return bucket
}

func (s *fakePolicyStore) cidrMap(m *CiliumEBPF.Map) map[netip.Prefix]struct{} {
	bucket := s.cidrs[m]
	if bucket == nil {
		bucket = make(map[netip.Prefix]struct{})
		s.cidrs[m] = bucket
	}
	return bucket
}

func (s *fakePolicyStore) ops() *policyMapOps {
	return &policyMapOps{
		updatePort: func(m *CiliumEBPF.Map, key tcPortKey, action uint8) error {
			bucket := s.portMap(m)
			if _, exists := bucket[key]; !exists {
				if s.failPortAdd != nil && *s.failPortAdd == key {
					return errors.New("injected port add failure")
				}
				if capLimit := s.capacities[m]; capLimit > 0 && len(bucket) >= capLimit {
					return unix.E2BIG
				}
			} else if s.failPortUpd != nil && *s.failPortUpd == key {
				if s.failRollback {
					return errors.New("injected port rollback failure")
				}
				return errors.New("injected port update failure")
			}
			bucket[key] = action
			return nil
		},
		deletePort: func(m *CiliumEBPF.Map, key tcPortKey) error {
			if s.failPortDel != nil && *s.failPortDel == key {
				return errors.New("injected port delete failure")
			}
			if s.failRollback {
				return errors.New("injected port delete rollback failure")
			}
			delete(s.portMap(m), key)
			return nil
		},
		updateMAC: func(m *CiliumEBPF.Map, key any) error {
			var addr MACAddress
			switch typed := key.(type) {
			case *tcMACKey:
				addr = typed.Address
			case *sharedNetworkMACKey:
				addr = typed.Address
			default:
				return errors.New("unexpected MAC key type")
			}
			bucket := s.macMap(m)
			if _, exists := bucket[addr]; !exists {
				if s.failMACAdd != nil && *s.failMACAdd == addr {
					return errors.New("injected MAC add failure")
				}
				if capLimit := s.capacities[m]; capLimit > 0 && len(bucket) >= capLimit {
					return unix.E2BIG
				}
			}
			bucket[addr] = struct{}{}
			return nil
		},
		deleteMAC: func(m *CiliumEBPF.Map, key any) error {
			if s.failRollback {
				return errors.New("injected MAC rollback failure")
			}
			var addr MACAddress
			switch typed := key.(type) {
			case *tcMACKey:
				addr = typed.Address
			case *sharedNetworkMACKey:
				addr = typed.Address
			default:
				return errors.New("unexpected MAC key type")
			}
			delete(s.macMap(m), addr)
			return nil
		},
		replaceCIDR: func(m *CiliumEBPF.Map, current, next []netip.Prefix, capacity uint32, label string) error {
			s.opsLog = append(s.opsLog, label)
			if err := s.failCIDR[label]; err != nil {
				return err
			}
			if strings.Contains(label, "rollback") && s.failRollback {
				return errors.New("injected CIDR rollback failure")
			}
			additions, removals := destinationCIDRPolicyDelta(current, next)
			bucket := s.cidrMap(m)
			capLimit := s.capacities[m]
			if capLimit == 0 && capacity > 0 {
				capLimit = int(capacity)
			}
			preDeleteCount := 0
			if capLimit > 0 && len(current)+len(additions) > capLimit {
				preDeleteCount = min(len(current)+len(additions)-capLimit, len(removals))
			}
			for _, p := range removals[:preDeleteCount] {
				delete(bucket, p)
			}
			for _, p := range additions {
				if _, exists := bucket[p]; !exists && capLimit > 0 && len(bucket) >= capLimit {
					return unix.E2BIG
				}
				bucket[p] = struct{}{}
			}
			for _, p := range removals[preDeleteCount:] {
				delete(bucket, p)
			}
			return nil
		},
		checkLPMCompat: func(string, int) error {
			return s.failLPM
		},
		updateControl: func() error {
			s.opsLog = append(s.opsLog, "control")
			s.controlCalls++
			if s.failControl {
				return errors.New("injected control update failure")
			}
			return nil
		},
	}
}

func makeTestMaps(names ...string) map[string]*CiliumEBPF.Map {
	out := make(map[string]*CiliumEBPF.Map, len(names))
	for _, name := range names {
		out[name] = new(CiliumEBPF.Map)
	}
	return out
}

func TestReplacePortPolicyMapDiffAndRollback(t *testing.T) {
	store := newFakePolicyStore()
	ops := store.ops()
	m := new(CiliumEBPF.Map)

	k80 := tcPortKey{Protocol: ProtocolTCP, Port: 80}
	k443 := tcPortKey{Protocol: ProtocolUDP, Port: 443}
	k8443 := tcPortKey{Protocol: ProtocolTCP, Port: 8443}

	initial := []compiledPortDecision{
		{key: k80, action: portActionPass},
		{key: k443, action: portActionPass},
	}
	changed, err := replacePortPolicyMap(m, nil, initial, 2, ops)
	if err != nil || !changed {
		t.Fatalf("initial replace = (%v, %v), want (true, nil)", changed, err)
	}
	if store.ports[m][k80] != portActionPass || store.ports[m][k443] != portActionPass {
		t.Fatalf("unexpected initial ports: %+v", store.ports[m])
	}

	// No-op returns changed=false.
	changed, err = replacePortPolicyMap(m, initial, initial, 2, ops)
	if err != nil || changed {
		t.Fatalf("no-op replace = (%v, %v), want (false, nil)", changed, err)
	}

	// Update same key (Pass -> DropSelected), add 8443, remove 80, but inject delete failure on 80 (unlimited cap so post-delete fails).
	next := []compiledPortDecision{
		{key: k443, action: portActionDropSelected},
		{key: k8443, action: portActionIntercept | portActionAfterSelectors},
	}
	store.failPortDel = &k80
	_, err = replacePortPolicyMap(m, initial, next, 16, ops)
	if err == nil {
		t.Fatal("expected injected port delete error")
	}
	if policyRollbackFailed(err) {
		t.Fatalf("expected clean rollback, got rollback failure: %v", err)
	}
	if len(store.ports[m]) != 2 || store.ports[m][k80] != portActionPass || store.ports[m][k443] != portActionPass {
		t.Fatalf("ports were not rolled back cleanly: %+v", store.ports[m])
	}

	// Full-capacity swap (capacity == 2, replacing k80 with k8443) must pre-delete k80 so kernel never sees >2 entries.
	store.failPortDel = nil
	store.capacities[m] = 2
	changed, err = replacePortPolicyMap(m, initial, next, 2, ops)
	if err != nil || !changed {
		t.Fatalf("full-capacity port swap = (%v, %v), want (true, nil)", changed, err)
	}
	if len(store.ports[m]) != 2 || store.ports[m][k443] != portActionDropSelected || store.ports[m][k8443] != (portActionIntercept|portActionAfterSelectors) {
		t.Fatalf("unexpected updated ports: %+v", store.ports[m])
	}

	// Full-capacity swap failure mid-add must cleanly roll back to pre-deleted state without exceeding capacity.
	k9443 := tcPortKey{Protocol: ProtocolTCP, Port: 9443}
	swapFail := []compiledPortDecision{
		{key: k443, action: portActionDropSelected},
		{key: k9443, action: portActionPass},
	}
	store.failPortAdd = &k9443
	_, err = replacePortPolicyMap(m, next, swapFail, 2, ops)
	if err == nil || policyRollbackFailed(err) {
		t.Fatalf("full-capacity port swap failure err = %v, want clean rollback error", err)
	}
	if len(store.ports[m]) != 2 || store.ports[m][k8443] != (portActionIntercept|portActionAfterSelectors) || store.ports[m][k443] != portActionDropSelected {
		t.Fatalf("full-capacity rollback corrupted ports: %+v", store.ports[m])
	}
}

func TestReplaceMACPolicyMapFullCapacitySwapAndRollback(t *testing.T) {
	store := newFakePolicyStore()
	ops := store.ops()
	m := new(CiliumEBPF.Map)
	store.capacities[m] = 2
	makeKey := func(a MACAddress) tcMACKey { return tcMACKey{Address: a} }

	mac1 := MACAddress{0x02, 0, 0, 0, 0, 1}
	mac2 := MACAddress{0x02, 0, 0, 0, 0, 2}
	mac3 := MACAddress{0x02, 0, 0, 0, 0, 3}
	mac4 := MACAddress{0x02, 0, 0, 0, 0, 4}

	if changed, err := replaceMACPolicyMap(m, makeKey, nil, []MACAddress{mac1, mac2}, 2, ops); err != nil || !changed {
		t.Fatalf("initial MAC replace = (%v, %v)", changed, err)
	}
	// Replace both MACs at exact capacity 2.
	if changed, err := replaceMACPolicyMap(m, makeKey, []MACAddress{mac1, mac2}, []MACAddress{mac3, mac4}, 2, ops); err != nil || !changed {
		t.Fatalf("full-capacity MAC swap = (%v, %v), want (true, nil)", changed, err)
	}
	if _, ok := store.macs[m][mac3]; !ok {
		t.Fatalf("mac3 missing after full-capacity swap: %+v", store.macs[m])
	}
	if _, ok := store.macs[m][mac4]; !ok {
		t.Fatalf("mac4 missing after full-capacity swap: %+v", store.macs[m])
	}

	// Failure on second add rolls back within capacity 2.
	store.failMACAdd = &mac2
	_, err := replaceMACPolicyMap(m, makeKey, []MACAddress{mac3, mac4}, []MACAddress{mac1, mac2}, 2, ops)
	if err == nil || policyRollbackFailed(err) {
		t.Fatalf("full-capacity MAC swap failure = %v, want clean rollback", err)
	}
	if len(store.macs[m]) != 2 {
		t.Fatalf("expected 2 MACs after rollback, got %+v", store.macs[m])
	}
	if _, ok := store.macs[m][mac3]; !ok {
		t.Fatalf("mac3 not restored: %+v", store.macs[m])
	}
	if _, ok := store.macs[m][mac4]; !ok {
		t.Fatalf("mac4 not restored: %+v", store.macs[m])
	}
}

func TestCompileActionPolicyCanonicalizesMACs(t *testing.T) {
	macB := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x02}
	macA := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x01}
	policy, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{
			Default: DecisionIntercept,
			SourceMAC: []MACDecision{
				{Address: macB, Action: DecisionPass},
				{Address: macA, Action: DecisionPass},
				{Address: macB, Action: DecisionPass},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	want := []MACAddress{macA, macB}
	if !slices.Equal(policy.excludeSourceMAC, want) {
		t.Fatalf("excludeSourceMAC = %v, want %v", policy.excludeSourceMAC, want)
	}
}

func TestTCBackendUpdatePolicyValidationRollbackAndInvalidation(t *testing.T) {
	initial, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default:         DecisionIntercept,
			UID:             []UIDDecision{{Start: 1000, End: 1000, Action: DecisionPass}},
			DestinationCIDR: []CIDRDecision{{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept}},
		},
		Shared: ActionScope{
			Default: DecisionIntercept,
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	store := newFakePolicyStore()
	tcMaps := makeTestMaps(
		"tc_local_force4", "tc_local_force6",
		"tc_shared_force4", "tc_shared_force6",
		"tc_include_source_ipv4", "tc_include_source_ipv6",
		"tc_exclude_source_ipv4", "tc_exclude_source_ipv6",
		"tc_include_source_mac", "tc_exclude_source_mac",
		"tc_local_bypass_ipv4", "tc_local_bypass_ipv6",
		"tc_local_bypass_port",
		"tc_shared_bypass_ipv4", "tc_shared_bypass_ipv6",
		"tc_shared_bypass_port",
	)
	backend := &TCBackend{
		runtime:      &tcRuntime{maps: tcMaps},
		controlMapFD: -1,
		control: tcControl{
			Enabled: 1,
			Flags:   tcFlagIPv4 | tcFlagTCP | tcFlagUDP | (1 << 4) | (1 << 10) | (1 << 16) | tcFlagPrivateLookup,
		},
		enableLocal:  true,
		enableShared: true,
		policy:       initial.clone(),
		policyOps:    store.ops(),
	}

	// Immutable UID change rejected without mutating state.
	badUID, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := backend.UpdatePolicy(badUID); !errors.Is(err, ErrImmutablePolicy) {
		t.Fatalf("UID change err = %v, want ErrImmutablePolicy", err)
	}

	// Immutable shared default change rejected.
	badSharedDefault, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept, UID: []UIDDecision{{Start: 1000, End: 1000, Action: DecisionPass}}},
		Shared: ActionScope{Default: DecisionPass},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := backend.UpdatePolicy(badSharedDefault); !errors.Is(err, ErrImmutablePolicy) {
		t.Fatalf("shared default change err = %v, want ErrImmutablePolicy", err)
	}

	// Capacity limit rejected cleanly.
	tooManyPorts := make([]PortDecision, TCPolicyPortCapacity+1)
	for i := range tooManyPorts {
		tooManyPorts[i] = PortDecision{Protocol: ProtocolTCP, Port: uint16(i + 1), Action: DecisionPass}
	}
	overCap, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default:         DecisionIntercept,
			UID:             []UIDDecision{{Start: 1000, End: 1000, Action: DecisionPass}},
			DestinationPort: tooManyPorts,
		},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := backend.UpdatePolicy(overCap); !errors.Is(err, ErrPolicyCapacity) {
		t.Fatalf("over-capacity ports err = %v, want ErrPolicyCapacity", err)
	}

	// LPM compatibility failure must abort before mutating any map.
	mac := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0xaa}
	next, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			UID:     []UIDDecision{{Start: 1000, End: 1000, Action: DecisionPass}},
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("fc00::/18"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("198.51.100.0/24"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
		Shared: ActionScope{
			Default:    DecisionIntercept,
			SourceCIDR: []CIDRDecision{{Prefix: netip.MustParsePrefix("192.0.2.0/24"), Action: DecisionPass}},
			SourceMAC:  []MACDecision{{Address: mac, Action: DecisionPass}},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionPass},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	store.failLPM = errors.New("injected LPM unsupported")
	if _, err := backend.UpdatePolicy(next); err == nil {
		t.Fatal("expected LPM compatibility error")
	}
	if len(store.opsLog) != 0 || len(store.ports[tcMaps["tc_local_bypass_port"]]) != 0 {
		t.Fatalf("LPM compat failure mutated maps: log=%v", store.opsLog)
	}
	store.failLPM = nil

	// Valid multi-dimension update populates distinct maps and preserves non-dynamic flags.
	changed, err := backend.UpdatePolicy(next)
	if err != nil || !changed {
		t.Fatalf("UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if len(store.ports[tcMaps["tc_local_bypass_port"]]) != 1 || len(store.ports[tcMaps["tc_shared_bypass_port"]]) != 1 {
		t.Fatalf("expected distinct local/shared port maps, got local=%v shared=%v",
			store.ports[tcMaps["tc_local_bypass_port"]], store.ports[tcMaps["tc_shared_bypass_port"]])
	}
	if len(store.macs[tcMaps["tc_exclude_source_mac"]]) != 1 || len(store.macs[tcMaps["tc_include_source_mac"]]) != 0 {
		t.Fatalf("expected MAC written only to exclude map, got inc=%v exc=%v",
			store.macs[tcMaps["tc_include_source_mac"]], store.macs[tcMaps["tc_exclude_source_mac"]])
	}
	if backend.control.Flags&(1<<16) == 0 || backend.control.Flags&tcFlagPrivateLookup == 0 || backend.control.Flags&(1<<4) == 0 {
		t.Fatalf("UpdatePolicy clobbered non-dynamic flags: %#x", backend.control.Flags)
	}
	if backend.control.Flags&tcFlagLocalBypassPort == 0 || backend.control.Flags&tcFlagSharedBypassPort == 0 ||
		backend.control.Flags&(1<<8) == 0 || backend.control.Flags&(1<<11) == 0 ||
		backend.control.Flags&(1<<13) == 0 || backend.control.Flags&(1<<15) == 0 {
		t.Fatalf("UpdatePolicy missed dynamic flags: %#x", backend.control.Flags)
	}

	// Control update failure rolls back maps in strict LIFO order (IPv4 before IPv6) without RequiresRebuild.
	store.opsLog = nil
	store.failControl = true
	_, err = backend.UpdatePolicy(initial)
	if err == nil {
		t.Fatal("expected control update failure")
	}
	if backend.RequiresRebuild() {
		t.Fatal("clean rollback on control failure must not set RequiresRebuild")
	}
	if len(store.ports[tcMaps["tc_local_bypass_port"]]) != 1 ||
		len(store.ports[tcMaps["tc_shared_bypass_port"]]) != 1 ||
		len(store.macs[tcMaps["tc_exclude_source_mac"]]) != 1 {
		t.Fatalf("rollback did not restore maps cleanly")
	}
	// Verify LIFO order: forward had IPv6 force before IPv4 bypass, so rollback must undo IPv4 bypass before IPv6 force.
	idxBypass4 := slices.Index(store.opsLog, "TC IPv4 local bypass CIDR map rollback")
	idxForce6 := slices.Index(store.opsLog, "TC IPv6 local force CIDR map rollback")
	if idxBypass4 < 0 || idxForce6 < 0 || idxBypass4 > idxForce6 {
		t.Fatalf("expected LIFO rollback (bypass4 before force6), got opsLog=%v", store.opsLog)
	}

	// Even when IPv4 rollback fails, IPv6 rollback must STILL be attempted independently.
	store.opsLog = nil
	store.failCIDR["TC IPv4 local bypass CIDR map rollback"] = errors.New("injected ipv4 rollback failure")
	_, err = backend.UpdatePolicy(initial)
	if err == nil {
		t.Fatal("expected rollback failure")
	}
	if !backend.RequiresRebuild() {
		t.Fatal("rollback failure must mark TCBackend RequiresRebuild")
	}
	if !slices.Contains(store.opsLog, "TC IPv6 local force CIDR map rollback") {
		t.Fatalf("IPv6 rollback was skipped after IPv4 rollback failure: opsLog=%v", store.opsLog)
	}
	if backend.control.Enabled != 0 {
		t.Fatalf("control.Enabled = %d after invalidation, want 0", backend.control.Enabled)
	}
	if _, err := backend.UpdatePolicy(initial); err == nil {
		t.Fatal("invalidated backend must refuse subsequent UpdatePolicy")
	}
}

func TestTCAndSharedEchoReplyConsecutiveUpdates(t *testing.T) {
	prefixA := netip.MustParsePrefix("198.18.0.0/16")
	prefixB := netip.MustParsePrefix("198.19.0.0/16")

	// Step 0: implicit EchoReply ({A} from force {A}).
	step0, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default:         DecisionIntercept,
			DestinationCIDR: []CIDRDecision{{Prefix: prefixA, Action: DecisionIntercept}},
		},
		Shared: ActionScope{
			Default:         DecisionIntercept,
			DestinationCIDR: []CIDRDecision{{Prefix: prefixA, Action: DecisionIntercept}},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	// Step 1: explicit EchoReply on A + extra non-echo force B -> effective echo set is still {A}.
	step1, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: prefixA, Action: DecisionIntercept, EchoReply: true},
				{Prefix: prefixB, Action: DecisionIntercept},
			},
		},
		Shared: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: prefixA, Action: DecisionIntercept, EchoReply: true},
				{Prefix: prefixB, Action: DecisionIntercept},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	// Step 3: implicit EchoReply with {A, B} -> effective echo set would widen to {A, B} -> MUST be rejected.
	stepBad, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: prefixA, Action: DecisionIntercept},
				{Prefix: prefixB, Action: DecisionIntercept},
			},
		},
		Shared: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: prefixA, Action: DecisionIntercept},
				{Prefix: prefixB, Action: DecisionIntercept},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}

	// Test TC local + shared.
	tcStore := newFakePolicyStore()
	tcBackend := &TCBackend{
		runtime:       &tcRuntime{maps: makeTestMaps("tc_local_force4", "tc_local_force6", "tc_shared_force4", "tc_shared_force6")},
		controlMapFD:  -1,
		control:       tcControl{Enabled: 1, Flags: tcFlagIPv4 | tcFlagTCP | tcFlagUDP | (1 << 10)},
		enableLocal:   true,
		enableShared:  true,
		icmpEchoReply: &ICMPEchoReplyBackend{},
		policy:        step0.clone(),
		policyOps:     tcStore.ops(),
	}
	if changed, err := tcBackend.UpdatePolicy(step1); err != nil || !changed {
		t.Fatalf("TC step1 = (%v, %v), want (true, nil)", changed, err)
	}
	// Idempotent resubmit of step1 must succeed with changed=false (previously falsely failed with ErrImmutablePolicy).
	if changed, err := tcBackend.UpdatePolicy(step1); err != nil || changed {
		t.Fatalf("TC step1 idempotent resubmit = (%v, %v), want (false, nil)", changed, err)
	}
	// Widening implicit EchoReply to {A, B} must be rejected.
	if _, err := tcBackend.UpdatePolicy(stepBad); !errors.Is(err, ErrImmutablePolicy) {
		t.Fatalf("TC stepBad = %v, want ErrImmutablePolicy", err)
	}

	// Test SharedPacketRewriteBackend.
	shStore := newFakePolicyStore()
	shBackend := &SharedPacketRewriteBackend{
		runtime:       &sharedPacketRewriteRuntime{maps: makeTestMaps("shared_force4", "shared_force6"), control_map_fd: -1},
		control:       sharedPacketRewriteControl{Enabled: 1, Flags: sharedPacketRewriteFlagIPv4 | sharedPacketRewriteFlagTCP | sharedPacketRewriteFlagUDP | sharedPacketRewriteFlagForceInterceptIPv4},
		icmpEchoReply: &ICMPEchoReplyBackend{},
		policy:        step0.clone(),
		policyOps:     shStore.ops(),
	}
	if changed, err := shBackend.UpdatePolicy(step1); err != nil || !changed {
		t.Fatalf("Shared step1 = (%v, %v), want (true, nil)", changed, err)
	}
	if changed, err := shBackend.UpdatePolicy(step1); err != nil || changed {
		t.Fatalf("Shared step1 idempotent resubmit = (%v, %v), want (false, nil)", changed, err)
	}
	if _, err := shBackend.UpdatePolicy(stepBad); !errors.Is(err, ErrImmutablePolicy) {
		t.Fatalf("Shared stepBad = %v, want ErrImmutablePolicy", err)
	}
}

func TestCgroupBackendUpdatePolicyValidationAndInvalidation(t *testing.T) {
	initial, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	store := newFakePolicyStore()
	cgMaps := makeTestMaps("cgroup_force4", "cgroup_force6", "cgroup_bypass_ipv4", "cgroup_bypass_ipv6", "cgroup_bypass_port")
	backend := &CgroupBackend{
		runtime: &cgroupRuntime{
			maps:           cgMaps,
			control_map_fd: -1,
			enable_tcp:     true,
			enable_udp:     true,
		},
		redirectIPv4: netip.MustParsePrefix("127.192.0.0/10"),
		enableIPv6:   true,
		listenerPort: 65531,
		policy:       initial.clone(),
		policyOps:    store.ops(),
	}

	// Reject selected port drop on cgroup.
	dropPolicy, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationPort: []PortDecision{
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := backend.UpdatePolicy(dropPolicy); !errors.Is(err, ErrUnsupportedPolicy) {
		t.Fatalf("cgroup drop err = %v, want ErrUnsupportedPolicy", err)
	}

	// Valid dynamic update (including IPv6).
	next, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("fc00::/18"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("198.51.100.0/24"), Action: DecisionPass},
				{Prefix: netip.MustParsePrefix("2001:db8::/32"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 443, Action: DecisionPass},
			},
		},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	changed, err := backend.UpdatePolicy(next)
	if err != nil || !changed {
		t.Fatalf("cgroup UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if !backend.forceIPv4 || !backend.forceIPv6 ||
		!backend.runtime.bypass_ipv4_policy || !backend.runtime.bypass_ipv6_policy ||
		!backend.runtime.bypass_port_policy {
		t.Fatalf("cgroup flags not updated: force4=%v force6=%v bypass4=%v bypass6=%v port=%v",
			backend.forceIPv4, backend.forceIPv6, backend.runtime.bypass_ipv4_policy, backend.runtime.bypass_ipv6_policy, backend.runtime.bypass_port_policy)
	}

	// Rollback failure invalidates cgroup while preserving runtime startup capabilities and listener/redirect metadata.
	store.failControl = true
	store.failRollback = true
	_, err = backend.UpdatePolicy(initial)
	if err == nil {
		t.Fatal("expected cgroup rollback failure")
	}
	if !backend.RequiresRebuild() {
		t.Fatal("cgroup rollback failure must set RequiresRebuild")
	}
	if !backend.runtime.enable_tcp || !backend.runtime.enable_udp {
		t.Fatalf("invalidated cgroup should keep startup enable_tcp/enable_udp capability metadata intact: tcp=%v udp=%v",
			backend.runtime.enable_tcp, backend.runtime.enable_udp)
	}
	if backend.listenerPort != 65531 || !backend.redirectIPv4.IsValid() || !backend.enableIPv6 {
		t.Fatal("invalidated cgroup clobbered socket restoration metadata")
	}
	if !strings.Contains(err.Error(), "disable unusable cgroup backend") {
		t.Fatalf("expected disable failure in error chain: %v", err)
	}
	if _, err := backend.UpdatePolicy(initial); err == nil {
		t.Fatal("invalidated cgroup must reject subsequent UpdatePolicy")
	}
}

func TestSharedPacketRewriteUpdatePolicyStickyCacheRollbackAndInvalidation(t *testing.T) {
	initial, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	store := newFakePolicyStore()
	shMaps := makeTestMaps(
		"shared_force4", "shared_force6",
		"shared_include_source_ipv4", "shared_include_source_ipv6",
		"shared_exclude_source_ipv4", "shared_exclude_source_ipv6",
		"shared_include_source_mac", "shared_exclude_source_mac",
		"shared_bypass_port",
	)
	bypass4 := new(CiliumEBPF.Map)
	bypass6 := new(CiliumEBPF.Map)
	backend := &SharedPacketRewriteBackend{
		runtime: &sharedPacketRewriteRuntime{
			maps:           shMaps,
			control_map_fd: -1,
		},
		bypassIPv4Map: bypass4,
		bypassIPv6Map: bypass6,
		control: sharedPacketRewriteControl{
			Enabled: 1,
			Flags:   sharedPacketRewriteFlagIPv4 | sharedPacketRewriteFlagTCP | sharedPacketRewriteFlagUDP,
		},
		policy:    initial.clone(),
		policyOps: store.ops(),
	}

	next, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{
			Default:    DecisionIntercept,
			SourceCIDR: []CIDRDecision{{Prefix: netip.MustParsePrefix("192.0.2.0/24"), Action: DecisionPass}},
			SourceMAC:  []MACDecision{{Address: MACAddress{0x02, 0, 0, 0, 0, 9}, Action: DecisionPass}},
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("198.51.100.0/24"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	changed, err := backend.UpdatePolicy(next)
	if err != nil || !changed {
		t.Fatalf("shared UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	wantSet := uint32(sharedPacketRewriteFlagBypassIPv4 |
		sharedPacketRewriteFlagExcludeSource |
		sharedPacketRewriteFlagExcludeSourceMAC |
		sharedPacketRewriteFlagBypassFlowCache |
		sharedPacketRewriteFlagForceInterceptIPv4)
	if backend.control.Flags&wantSet != wantSet {
		t.Fatalf("shared flags = %#x, missing expected bits %#x", backend.control.Flags, wantSet)
	}

	// Control update failure rolls back maps cleanly without setting RequiresRebuild.
	store.failControl = true
	if _, err := backend.UpdatePolicy(initial); err == nil {
		t.Fatal("expected shared control update failure")
	}
	if backend.RequiresRebuild() {
		t.Fatal("clean rollback on shared control failure must not set RequiresRebuild")
	}
	if len(store.ports[shMaps["shared_bypass_port"]]) != 1 || len(store.macs[shMaps["shared_exclude_source_mac"]]) != 1 {
		t.Fatalf("shared clean rollback did not restore maps")
	}

	// Clearing all dynamic policies succeeds once control failure clears, keeping BypassFlowCache sticky.
	store.failControl = false
	changed, err = backend.UpdatePolicy(initial)
	if err != nil || !changed {
		t.Fatalf("shared clear UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if backend.control.Flags&sharedPacketRewriteFlagBypassFlowCache == 0 {
		t.Fatalf("BypassFlowCache sticky bit was cleared: %#x", backend.control.Flags)
	}
	clearedBits := uint32(sharedPacketRewriteFlagBypassIPv4 |
		sharedPacketRewriteFlagExcludeSource |
		sharedPacketRewriteFlagExcludeSourceMAC |
		sharedPacketRewriteFlagForceInterceptIPv4)
	if backend.control.Flags&clearedBits != 0 {
		t.Fatalf("cleared policy bits remained set: %#x", backend.control.Flags)
	}

	// Rollback failure invalidates SharedPacketRewriteBackend and refuses future updates.
	store.failControl = true
	store.failRollback = true
	if _, err := backend.UpdatePolicy(next); err == nil {
		t.Fatal("expected shared rollback failure")
	}
	if !backend.RequiresRebuild() {
		t.Fatal("shared rollback failure must set RequiresRebuild")
	}
	if backend.control.Enabled != 0 {
		t.Fatalf("shared control.Enabled = %d after invalidation, want 0", backend.control.Enabled)
	}
	if _, err := backend.UpdatePolicy(next); err == nil {
		t.Fatal("invalidated shared backend must reject subsequent UpdatePolicy")
	}
}
