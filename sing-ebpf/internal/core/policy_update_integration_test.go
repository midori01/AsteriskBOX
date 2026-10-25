//go:build with_ebpf && linux && ebpf_integration

package core

import (
	"bytes"
	"errors"
	"net/netip"
	"testing"
	"time"
)

func TestTCUpdatePolicyLiveIntegration(t *testing.T) {
	requireEBPFIntegration(t, "exercise live TC UpdatePolicy across ports, source CIDR/MAC, bypass CIDR, and FakeIP force")
	requireTCSocketAssignment(t)

	// Include an initial destination bypass CIDR so we also verify that the
	// initial startup policy snapshot is tracked and can be withdrawn cleanly.
	startupPolicy, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("203.0.113.0/24"), Action: DecisionPass},
			},
		},
		Shared: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("203.0.113.0/24"), Action: DecisionPass},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}

	tc, err := PrepareTC(TCConfig{
		DeliveryInterface: 1,
		ListenerPort:      65531,
		EnableLocal:       true,
		EnableShared:      true,
		EnableIPv4:        true,
		EnableLocalIPv6:   true,
		EnableSharedIPv6:  true,
		EnableTCP:         true,
		EnableUDP:         true,
		Policy:            startupPolicy,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = tc.Close() })
	if err = tc.Enable(); err != nil {
		t.Fatal(err)
	}

	sharedProg := tc.runtime.programs[tcProgramSharedIngressEthernet]
	localProg := tc.runtime.programs[tcProgramLocalEgressEthernet]
	clientA := netip.MustParseAddr("192.0.2.10")
	clientB := netip.MustParseAddr("192.0.2.150")
	localClient := netip.MustParseAddr("192.0.2.20")
	remote := netip.MustParseAddr("198.51.100.10")
	startupBypassDest := netip.MustParseAddr("203.0.113.5")
	fakeIP := netip.MustParseAddr("198.18.0.5")

	// Initially: startupBypassDest is bypassed; remote:443 & remote:8443 are redirected.
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, startupBypassDest, 41001, 443)); action != testTCActUnspec {
		t.Fatalf("startup local bypass CIDR action = %d, want %d", action, testTCActUnspec)
	}
	if action, _ := runTCProgram(t, sharedProg, testIPv4TCPPacket(clientA, remote, 41002, 8443)); action != testTCActRedirect {
		t.Fatalf("startup shared non-bypass action = %d, want %d", action, testTCActRedirect)
	}

	// Step 1: Dynamically replace startup bypass CIDR (203.0.113.0/24 -> 203.0.114.0/24 so the
	// BypassIPv4 control flag stays enabled and stale kernel map entries would still match!) AND
	// add 2+ ports (Pass + DropSelected), source CIDR/MAC exclude, and FakeIP force-intercept.
	// testIPv4TCPPacket sets Ethernet source MAC to 02:00:00:00:00:01.
	excludedMAC := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x01}
	replacementBypassDest := netip.MustParseAddr("203.0.114.5")
	phase1, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("203.0.114.0/24"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionPass},
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
				{Protocol: ProtocolTCP, Port: 9443, Action: DecisionPass},
			},
		},
		Shared: ActionScope{
			Default:    DecisionIntercept,
			SourceCIDR: []CIDRDecision{{Prefix: netip.MustParsePrefix("192.0.2.128/25"), Action: DecisionPass}},
			SourceMAC:  []MACDecision{{Address: excludedMAC, Action: DecisionPass}},
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("203.0.114.0/24"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionPass},
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
				{Protocol: ProtocolTCP, Port: 9443, Action: DecisionPass},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	changed, err := tc.UpdatePolicy(phase1)
	if err != nil || !changed {
		t.Fatalf("phase1 UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}

	// Withdrawn startup bypass CIDR must now be intercepted even while the replacement CIDR keeps BypassIPv4 enabled!
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, startupBypassDest, 41010, 443)); action != testTCActRedirect {
		t.Fatalf("withdrawn startup local bypass CIDR action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, replacementBypassDest, 41017, 443)); action != testTCActUnspec {
		t.Fatalf("phase1 replacement local bypass CIDR action = %d, want %d", action, testTCActUnspec)
	}
	// Newly added ports (TCP 8443 & 9443 Pass, UDP 443 DropSelected) take effect live.
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, remote, 41011, 8443)); action != testTCActUnspec {
		t.Fatalf("phase1 local port 8443 pass action = %d, want %d", action, testTCActUnspec)
	}
	if action, _ := runTCProgram(t, localProg, checksumTestUDPPacket(localClient, remote, 41012, 443, false)); action != testTCActShot {
		t.Fatalf("phase1 local UDP 443 drop action = %d, want %d", action, testTCActShot)
	}
	// FakeIP force-intercept overrides both port Pass and port DropSelected.
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, fakeIP, 41013, 8443)); action != testTCActRedirect {
		t.Fatalf("phase1 FakeIP force over port pass action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, localProg, checksumTestUDPPacket(localClient, fakeIP, 41014, 443, false)); action != testTCActRedirect {
		t.Fatalf("phase1 FakeIP force over port drop action = %d, want %d", action, testTCActRedirect)
	}
	// Shared source CIDR exclude takes effect live (use a non-excluded srcMAC so MAC exclusion cannot mask CIDR exclusion).
	withSrcMAC := func(pkt []byte, mac MACAddress) []byte {
		copy(pkt[6:12], mac[:])
		return pkt
	}
	otherMAC := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x09}
	if action, _ := runTCProgram(t, sharedProg, withSrcMAC(testIPv4TCPPacket(clientB, remote, 41015, 443), otherMAC)); action != testTCActUnspec {
		t.Fatalf("phase1 shared excluded source CIDR action = %d, want %d", action, testTCActUnspec)
	}
	// Non-excluded source IP + non-excluded MAC must still be intercepted.
	if action, _ := runTCProgram(t, sharedProg, withSrcMAC(testIPv4TCPPacket(clientA, remote, 41019, 443), otherMAC)); action != testTCActRedirect {
		t.Fatalf("phase1 shared normal client with otherMAC action = %d, want %d", action, testTCActRedirect)
	}
	// Shared source MAC exclude takes effect live (testIPv4TCPPacket uses srcMAC 02:00:00:00:00:01).
	if action, _ := runTCProgram(t, sharedProg, testIPv4TCPPacket(clientA, remote, 41016, 443)); action != testTCActUnspec {
		t.Fatalf("phase1 shared excluded source MAC action = %d, want %d", action, testTCActUnspec)
	}

	// Verify actual kernel map capacities and BPF_F_NO_PREALLOC flags for dynamic policy maps.
	for _, spec := range []struct {
		name    string
		wantCap uint32
	}{
		{"tc_local_bypass_port", TCPolicyPortCapacity},
		{"tc_shared_bypass_port", TCPolicyPortCapacity},
		{"tc_include_source_ipv4", maxSharedSourceCIDRPolicyEntries},
		{"tc_exclude_source_ipv4", maxSharedSourceCIDRPolicyEntries},
		{"tc_include_source_mac", maxSharedSourceMACPolicyEntries},
		{"tc_exclude_source_mac", maxSharedSourceMACPolicyEntries},
		{"tc_local_force4", maxDestinationCIDRPolicyEntries},
		{"tc_shared_force4", maxDestinationCIDRPolicyEntries},
	} {
		info, err := tc.runtime.maps[spec.name].Info()
		if err != nil {
			t.Fatalf("map %s Info: %v", spec.name, err)
		}
		if info.MaxEntries != spec.wantCap {
			t.Fatalf("map %s MaxEntries = %d, want %d", spec.name, info.MaxEntries, spec.wantCap)
		}
		if info.Flags&bpfFlagNoPrealloc == 0 {
			t.Fatalf("map %s missing BPF_F_NO_PREALLOC: flags=%#x", spec.name, info.Flags)
		}
	}

	// Step 2: Flip same port TCP 8443 from Pass -> DropSelected, and clear source MAC exclude.
	phase2, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
		Shared: ActionScope{
			Default: DecisionIntercept,
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := tc.UpdatePolicy(phase2); err != nil || !changed {
		t.Fatalf("phase2 UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, remote, 41020, 8443)); action != testTCActShot {
		t.Fatalf("phase2 local port 8443 flipped to drop action = %d, want %d", action, testTCActShot)
	}
	if action, _ := runTCProgram(t, sharedProg, testIPv4TCPPacket(clientA, remote, 41021, 8443)); action != testTCActShot {
		t.Fatalf("phase2 shared port 8443 flipped to drop action = %d, want %d", action, testTCActShot)
	}
	if action, _ := runTCProgram(t, sharedProg, testIPv4TCPPacket(clientA, remote, 41022, 443)); action != testTCActRedirect {
		t.Fatalf("phase2 cleared source MAC exclude action = %d, want %d", action, testTCActRedirect)
	}

	// Step 3: Alternate legacy UpdateLocalDestinationDecisions with UpdatePolicy to confirm snapshot stays synced.
	if changed, err := tc.UpdateLocalDestinationDecisions([]CIDRDecision{{Prefix: netip.MustParsePrefix("203.0.113.0/24"), Action: DecisionPass}}); err != nil || !changed {
		t.Fatalf("legacy UpdateLocalDestinationDecisions = (%v, %v), want (true, nil)", changed, err)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, startupBypassDest, 41025, 443)); action != testTCActUnspec {
		t.Fatalf("legacy local destination pass action = %d, want %d", action, testTCActUnspec)
	}

	// Step 4: Clear everything back to default intercept (must also withdraw the legacy destination pass).
	empty, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := tc.UpdatePolicy(empty); err != nil || !changed {
		t.Fatalf("clear UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, startupBypassDest, 41026, 443)); action != testTCActRedirect {
		t.Fatalf("cleared legacy local destination pass action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, remote, 41030, 8443)); action != testTCActRedirect {
		t.Fatalf("cleared local port 8443 action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, sharedProg, testIPv4TCPPacket(clientA, remote, 41031, 8443)); action != testTCActRedirect {
		t.Fatalf("cleared shared port 8443 action = %d, want %d", action, testTCActRedirect)
	}
}

func TestTCUpdatePolicyFullCapacitySwapIntegration(t *testing.T) {
	requireEBPFIntegration(t, "exercise live full-capacity port and MAC replacement in TC kernel maps")
	requireTCSocketAssignment(t)

	initial, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	tc, err := PrepareTC(TCConfig{
		DeliveryInterface: 1,
		ListenerPort:      65531,
		EnableLocal:       true,
		EnableShared:      true,
		EnableIPv4:        true,
		EnableLocalIPv6:   true,
		EnableSharedIPv6:  true,
		EnableTCP:         true,
		EnableUDP:         true,
		Policy:            initial,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = tc.Close() })
	if err = tc.Enable(); err != nil {
		t.Fatal(err)
	}

	makePorts := func(start uint16, count int) []PortDecision {
		out := make([]PortDecision, count)
		for i := range count {
			out[i] = PortDecision{Protocol: ProtocolTCP, Port: start + uint16(i), Action: DecisionPass}
		}
		return out
	}
	makeMACs := func(start uint16, count int) []MACDecision {
		out := make([]MACDecision, count)
		for i := range count {
			v := start + uint16(i)
			out[i] = MACDecision{
				Address: MACAddress{0x02, 0x00, 0x00, 0x01, byte(v >> 8), byte(v)},
				Action:  DecisionPass,
			}
		}
		return out
	}

	full1, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept, DestinationPort: makePorts(1000, TCPolicyPortCapacity)},
		Shared: ActionScope{Default: DecisionIntercept, SourceMAC: makeMACs(0, maxSharedSourceMACPolicyEntries)},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := tc.UpdatePolicy(full1); err != nil || !changed {
		t.Fatalf("fill full1 = (%v, %v), want (true, nil)", changed, err)
	}

	// Swap at exact full capacity: replace port 1000 with port 1000+4096 and MAC 0 with MAC 1024.
	full2, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept, DestinationPort: makePorts(1001, TCPolicyPortCapacity)},
		Shared: ActionScope{Default: DecisionIntercept, SourceMAC: makeMACs(1, maxSharedSourceMACPolicyEntries)},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := tc.UpdatePolicy(full2); err != nil || !changed {
		t.Fatalf("full-capacity swap full1->full2 = (%v, %v), want (true, nil)", changed, err)
	}

	localProg := tc.runtime.programs[tcProgramLocalEgressEthernet]
	sharedProg := tc.runtime.programs[tcProgramSharedIngressEthernet]
	localClient := netip.MustParseAddr("192.0.2.1")
	clientA := netip.MustParseAddr("192.0.2.10")
	remote := netip.MustParseAddr("198.51.100.10")

	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, remote, 43001, 1000)); action != testTCActRedirect {
		t.Fatalf("evicted port 1000 action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, localProg, testIPv4TCPPacket(localClient, remote, 43002, 1000+TCPolicyPortCapacity)); action != testTCActUnspec {
		t.Fatalf("newly inserted port %d action = %d, want %d", 1000+TCPolicyPortCapacity, action, testTCActUnspec)
	}
	withMAC := func(pkt []byte, mac MACAddress) []byte {
		copy(pkt[6:12], mac[:])
		return pkt
	}
	evictedMAC := MACAddress{0x02, 0x00, 0x00, 0x01, 0x00, 0x00}
	insertedMAC := MACAddress{0x02, 0x00, 0x00, 0x01, byte(maxSharedSourceMACPolicyEntries >> 8), byte(maxSharedSourceMACPolicyEntries & 0xff)}
	if action, _ := runTCProgram(t, sharedProg, withMAC(testIPv4TCPPacket(clientA, remote, 43003, 443), evictedMAC)); action != testTCActRedirect {
		t.Fatalf("evicted MAC action = %d, want %d", action, testTCActRedirect)
	}
	if action, _ := runTCProgram(t, sharedProg, withMAC(testIPv4TCPPacket(clientA, remote, 43004, 443), insertedMAC)); action != testTCActUnspec {
		t.Fatalf("inserted MAC action = %d, want %d", action, testTCActUnspec)
	}
}

func TestSharedPacketRewriteUpdatePolicyLiveIntegration(t *testing.T) {
	requireEBPFIntegration(t, "exercise live SharedPacketRewrite UpdatePolicy across ports, source CIDR/MAC, bypass CIDR, and FakeIP force")

	empty, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	config := newTestSharedPacketRewriteConfig(empty, false)
	config.EnableUDP = true
	rewrite, err := PrepareSharedPacketRewrite(config)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = rewrite.Close() })
	if err = rewrite.Enable(); err != nil {
		t.Fatal(err)
	}

	prog := rewrite.runtime.programs[sharedNetworkProgramIngress]
	clientA := netip.MustParseAddr("192.0.2.10")
	clientB := netip.MustParseAddr("192.0.2.150")
	remote := netip.MustParseAddr("198.51.100.10")
	fakeIP := netip.MustParseAddr("198.18.0.5")

	// Initially rewritten.
	pkt0 := testIPv4TCPPacket(clientA, remote, 42001, 8443)
	if action, out := runTCProgram(t, prog, pkt0); action == testTCActShot || bytes.Equal(pkt0, out) {
		t.Fatalf("initial shared rewrite failed: action=%d", action)
	}

	// Phase 1: dynamically add 2+ ports (TCP 8443 Pass, UDP 443 Drop), source CIDR + MAC exclude, FakeIP force.
	excludedMAC := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x01}
	phase1, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{
			Default:    DecisionIntercept,
			SourceCIDR: []CIDRDecision{{Prefix: netip.MustParsePrefix("192.0.2.128/25"), Action: DecisionPass}},
			SourceMAC:  []MACDecision{{Address: excludedMAC, Action: DecisionPass}},
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionPass},
				{Protocol: ProtocolUDP, Port: 443, Action: DecisionIntercept, DropIfSelected: true},
				{Protocol: ProtocolTCP, Port: 9443, Action: DecisionPass},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := rewrite.UpdatePolicy(phase1); err != nil || !changed {
		t.Fatalf("shared phase1 UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	// Source MAC exclude passes traffic from srcMAC 02:00:00:00:00:01 even on non-bypass port 443.
	pktMACEx := testIPv4TCPPacket(clientA, remote, 42002, 443)
	if action, out := runTCProgram(t, prog, pktMACEx); action != testTCActUnspec || !bytes.Equal(pktMACEx, out) {
		t.Fatalf("shared phase1 excluded source MAC failed: action=%d", action)
	}
	// Use a different non-excluded source MAC for port/source-CIDR/FakeIP assertions.
	withSrcMAC := func(pkt []byte, mac MACAddress) []byte {
		copy(pkt[6:12], mac[:])
		return pkt
	}
	otherMAC := MACAddress{0x02, 0x00, 0x00, 0x00, 0x00, 0x09}
	pktPass := withSrcMAC(testIPv4TCPPacket(clientA, remote, 42003, 8443), otherMAC)
	if action, out := runTCProgram(t, prog, pktPass); action != testTCActUnspec || !bytes.Equal(pktPass, out) {
		t.Fatalf("shared phase1 port 8443 pass failed: action=%d", action)
	}
	if action, _ := runTCProgram(t, prog, withSrcMAC(checksumTestUDPPacket(clientA, remote, 42004, 443, false), otherMAC)); action != testTCActShot {
		t.Fatalf("shared phase1 UDP 443 drop action = %d, want %d", action, testTCActShot)
	}
	pktFake := withSrcMAC(testIPv4TCPPacket(clientA, fakeIP, 42005, 8443), otherMAC)
	if action, out := runTCProgram(t, prog, pktFake); action == testTCActShot || bytes.Equal(pktFake, out) {
		t.Fatalf("shared phase1 FakeIP force over port pass failed: action=%d", action)
	}
	pktSrcEx := withSrcMAC(testIPv4TCPPacket(clientB, remote, 42006, 443), otherMAC)
	if action, out := runTCProgram(t, prog, pktSrcEx); action != testTCActUnspec || !bytes.Equal(pktSrcEx, out) {
		t.Fatalf("shared phase1 excluded source CIDR failed: action=%d", action)
	}

	// Phase 2: flip TCP 8443 from Pass -> DropSelected, clear source exclude.
	phase2, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{
			Default: DecisionIntercept,
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 8443, Action: DecisionIntercept, DropIfSelected: true},
			},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := rewrite.UpdatePolicy(phase2); err != nil || !changed {
		t.Fatalf("shared phase2 UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if action, _ := runTCProgram(t, prog, testIPv4TCPPacket(clientA, remote, 42006, 8443)); action != testTCActShot {
		t.Fatalf("shared phase2 TCP 8443 flipped to drop action = %d, want %d", action, testTCActShot)
	}
	// BypassFlowCache bit must remain sticky even after clearing source exclude.
	if rewrite.control.Flags&sharedPacketRewriteFlagBypassFlowCache == 0 {
		t.Fatalf("BypassFlowCache sticky flag lost after UpdatePolicy: %#x", rewrite.control.Flags)
	}
}

func TestCgroupUpdatePolicyLiveIntegration(t *testing.T) {
	requireEBPFIntegration(t, "exercise live CgroupBackend UpdatePolicy map and control updates")

	selfBypass, err := NewSelfBypass()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = selfBypass.Close() })
	selfMap, err := selfBypass.PreparedMap()
	if err != nil {
		t.Fatal(err)
	}
	cgroupPath, err := DetectProcessCgroup2Path()
	if err != nil {
		t.Skip("cgroup v2 path unavailable: ", err)
	}
	empty, err := CompileActionPolicy(ActionPolicy{
		Local:  ActionScope{Default: DecisionIntercept},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	backend, err := PrepareCgroup(CgroupConfig{
		Path:          cgroupPath,
		EnableTCP:     true,
		EnableUDP:     true,
		EnableIPv6:    true,
		RedirectIPv4:  netip.MustParsePrefix("127.192.0.0/10"),
		RedirectIPv6:  netip.MustParsePrefix("fd53:696e:672d:626f::/64"),
		MapCapacity:   DefaultCgroupMapCapacity(),
		UDPTimeout:    30 * time.Second,
		Policy:        empty,
		SelfBypassMap: selfMap,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = backend.Close() })
	if err := backend.LoadPrograms(65531); err != nil {
		t.Fatal(err)
	}

	// Add 2+ ports, bypass CIDR, and FakeIP force-intercept starting from empty maps.
	phase1, err := CompileActionPolicy(ActionPolicy{
		Local: ActionScope{
			Default: DecisionIntercept,
			DestinationCIDR: []CIDRDecision{
				{Prefix: netip.MustParsePrefix("198.18.0.0/15"), Action: DecisionIntercept},
				{Prefix: netip.MustParsePrefix("198.51.100.0/24"), Action: DecisionPass},
			},
			DestinationPort: []PortDecision{
				{Protocol: ProtocolTCP, Port: 443, Action: DecisionPass},
				{Protocol: ProtocolUDP, Port: 8443, Action: DecisionIntercept, AfterSelectors: true},
			},
		},
		Shared: ActionScope{Default: DecisionIntercept},
	})
	if err != nil {
		t.Fatal(err)
	}
	if changed, err := backend.UpdatePolicy(phase1); err != nil || !changed {
		t.Fatalf("cgroup phase1 UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}

	// Verify real kernel maps contain both ports and control map flags are set.
	var action uint8
	portKey := tcPortKey{Protocol: ProtocolTCP, Port: 443}
	if err := backend.runtime.maps["cgroup_bypass_port"].Lookup(&portKey, &action); err != nil || action != portActionPass {
		t.Fatalf("cgroup port 443 lookup = (%d, %v), want (%d, nil)", action, err, portActionPass)
	}
	portKey2 := tcPortKey{Protocol: ProtocolUDP, Port: 8443}
	if err := backend.runtime.maps["cgroup_bypass_port"].Lookup(&portKey2, &action); err != nil || action != (portActionIntercept|portActionAfterSelectors) {
		t.Fatalf("cgroup port 8443 lookup = (%d, %v), want (%d, nil)", action, err, portActionIntercept|portActionAfterSelectors)
	}
	var ctrl cgroupControl
	key0 := uint32(0)
	if err := backend.runtime.maps["cgroup_control"].Lookup(&key0, &ctrl); err != nil {
		t.Fatal(err)
	}
	wantFlags := uint32(cgroupFlagBypassPort | cgroupFlagBypassIPv4 | cgroupFlagForceInterceptIPv4)
	if ctrl.Flags&wantFlags != wantFlags {
		t.Fatalf("cgroup control flags = %#x, missing %#x", ctrl.Flags, wantFlags)
	}

	// Unsupported selected port drop rejected without mutating live maps.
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
		t.Fatalf("cgroup DropSelected err = %v, want ErrUnsupportedPolicy", err)
	}
	if err := backend.runtime.maps["cgroup_bypass_port"].Lookup(&portKey, &action); err != nil || action != portActionPass {
		t.Fatalf("rejected DropSelected altered live port map: (%d, %v)", action, err)
	}

	// Clear back to empty and verify kernel map entries & control flags are withdrawn.
	if changed, err := backend.UpdatePolicy(empty); err != nil || !changed {
		t.Fatalf("cgroup clear UpdatePolicy = (%v, %v), want (true, nil)", changed, err)
	}
	if err := backend.runtime.maps["cgroup_bypass_port"].Lookup(&portKey, &action); err == nil {
		t.Fatalf("port 443 remained in kernel map after clear: action=%d", action)
	}
	if err := backend.runtime.maps["cgroup_control"].Lookup(&key0, &ctrl); err != nil {
		t.Fatal(err)
	}
	if ctrl.Flags&wantFlags != 0 {
		t.Fatalf("cgroup control flags still set after clear: %#x", ctrl.Flags)
	}

	// Verify invalidation clears TCP/UDP connect/sendmsg bits in the live kernel control map
	// while keeping IPv4/IPv6 flags, listenerPort, and runtime capability flags intact.
	backend.access.Lock()
	_ = backend.invalidateLocked("test", errBackendClosed)
	backend.access.Unlock()
	if !backend.RequiresRebuild() {
		t.Fatal("expected RequiresRebuild after invalidation")
	}
	if !backend.runtime.enable_tcp || !backend.runtime.enable_udp {
		t.Fatalf("expected runtime startup capability flags to remain true after invalidation: tcp=%v udp=%v",
			backend.runtime.enable_tcp, backend.runtime.enable_udp)
	}
	if err := backend.runtime.maps["cgroup_control"].Lookup(&key0, &ctrl); err != nil {
		t.Fatal(err)
	}
	if ctrl.Flags&(cgroupFlagTCP|cgroupFlagUDP) != 0 {
		t.Fatalf("invalidated cgroup control still has TCP/UDP flags set: %#x", ctrl.Flags)
	}
	if ctrl.ListenerPort != 65531 || ctrl.Flags&cgroupFlagIPv4 == 0 || ctrl.Flags&cgroupFlagIPv6 == 0 {
		t.Fatalf("invalidated cgroup control lost socket restoration fields: port=%d flags=%#x", ctrl.ListenerPort, ctrl.Flags)
	}
}
