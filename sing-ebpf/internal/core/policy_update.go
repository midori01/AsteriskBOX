//go:build with_ebpf && (linux || android)

package core

import (
	"cmp"
	"errors"
	"net/netip"
	"slices"

	E "github.com/sagernet/sing/common/exceptions"

	CiliumEBPF "github.com/cilium/ebpf"
	"golang.org/x/sys/unix"
)

var (
	// ErrImmutablePolicy is returned when a runtime policy update attempts to
	// modify startup-fixed fields such as UID policy, shared default action, or
	// active ICMP echo-reply prefixes.
	ErrImmutablePolicy = errors.New("eBPF policy field cannot be updated at runtime")
	// ErrPolicyCapacity is returned when a runtime policy exceeds kernel map
	// capacity for one of its dimensions.
	ErrPolicyCapacity = errors.New("eBPF policy exceeds map capacity")
	// ErrUnsupportedPolicy is returned when a backend cannot represent a
	// requested runtime decision (such as selected port drops on cgroup).
	ErrUnsupportedPolicy = errors.New("unsupported eBPF runtime policy")
)

const (
	MaxSourceCIDRPolicyEntries      = maxSharedSourceCIDRPolicyEntries
	MaxSourceMACPolicyEntries       = maxSharedSourceMACPolicyEntries
	MaxDestinationCIDRPolicyEntries = maxDestinationCIDRPolicyEntries
)

// policyMapOps abstracts low-level map and control writes so UpdatePolicy
// transaction and rollback paths can be fault-injected per backend instance
// without mutable package globals.
type policyMapOps struct {
	updatePort     func(mapInst *CiliumEBPF.Map, key tcPortKey, action uint8) error
	deletePort     func(mapInst *CiliumEBPF.Map, key tcPortKey) error
	updateMAC      func(mapInst *CiliumEBPF.Map, key any) error
	deleteMAC      func(mapInst *CiliumEBPF.Map, key any) error
	replaceCIDR    func(mapInst *CiliumEBPF.Map, current, next []netip.Prefix, capacity uint32, label string) error
	checkLPMCompat func(scope string, entries int) error
	updateControl  func() error
}

func (o *policyMapOps) doUpdatePort(mapInst *CiliumEBPF.Map, key tcPortKey, action uint8) error {
	if o != nil && o.updatePort != nil {
		return o.updatePort(mapInst, key, action)
	}
	if mapInst == nil {
		return errBackendClosed
	}
	return mapInst.Update(&key, &action, CiliumEBPF.UpdateAny)
}

func (o *policyMapOps) doDeletePort(mapInst *CiliumEBPF.Map, key tcPortKey) error {
	if o != nil && o.deletePort != nil {
		return o.deletePort(mapInst, key)
	}
	if mapInst == nil {
		return errBackendClosed
	}
	return mapInst.Delete(&key)
}

func (o *policyMapOps) doUpdateMAC(mapInst *CiliumEBPF.Map, key any) error {
	if o != nil && o.updateMAC != nil {
		return o.updateMAC(mapInst, key)
	}
	if mapInst == nil {
		return errBackendClosed
	}
	value := uint8(1)
	return mapInst.Update(key, &value, CiliumEBPF.UpdateAny)
}

func (o *policyMapOps) doDeleteMAC(mapInst *CiliumEBPF.Map, key any) error {
	if o != nil && o.deleteMAC != nil {
		return o.deleteMAC(mapInst, key)
	}
	if mapInst == nil {
		return errBackendClosed
	}
	return mapInst.Delete(key)
}

func (o *policyMapOps) doReplaceCIDR(
	mapInst *CiliumEBPF.Map,
	current, next []netip.Prefix,
	capacity uint32,
	label string,
) error {
	if o != nil && o.replaceCIDR != nil {
		return o.replaceCIDR(mapInst, current, next, capacity, label)
	}
	if capacity == 0 && mapInst != nil {
		capacity = mapInst.MaxEntries()
	}
	return replaceCIDRPolicyMapWithCapacity(mapInst, current, next, capacity)
}

func (o *policyMapOps) doCheckLPMCompat(scope string, entries int) error {
	if o != nil && o.checkLPMCompat != nil {
		return o.checkLPMCompat(scope, entries)
	}
	return checkLPMTriePolicyCompatibility(scope, entries)
}

type portPolicyUpdate struct {
	key       tcPortKey
	oldAction uint8
	newAction uint8
}

func diffPortPolicy(current, next []compiledPortDecision) (added []compiledPortDecision, updated []portPolicyUpdate, removed []compiledPortDecision) {
	currentMap := make(map[tcPortKey]uint8, len(current))
	for _, entry := range current {
		currentMap[entry.key] = entry.action
	}
	nextMap := make(map[tcPortKey]uint8, len(next))
	for _, entry := range next {
		nextMap[entry.key] = entry.action
		oldAction, exists := currentMap[entry.key]
		if !exists {
			added = append(added, entry)
		} else if oldAction != entry.action {
			updated = append(updated, portPolicyUpdate{
				key:       entry.key,
				oldAction: oldAction,
				newAction: entry.action,
			})
		}
	}
	for _, entry := range current {
		if _, exists := nextMap[entry.key]; !exists {
			removed = append(removed, entry)
		}
	}
	return added, updated, removed
}

func replacePortPolicyMap(
	mapInst *CiliumEBPF.Map,
	current, next []compiledPortDecision,
	capacity uint32,
	ops *policyMapOps,
) (bool, error) {
	added, updated, removed := diffPortPolicy(current, next)
	if len(added) == 0 && len(updated) == 0 && len(removed) == 0 {
		return false, nil
	}
	if ops == nil && mapInst == nil {
		return false, errBackendClosed
	}
	if capacity == 0 && mapInst != nil {
		capacity = mapInst.MaxEntries()
	}
	preDeleteCount := 0
	if capacity > 0 && len(current)+len(added) > int(capacity) {
		preDeleteCount = min(len(current)+len(added)-int(capacity), len(removed))
	}
	preRemoved := removed[:preDeleteCount]
	postRemoved := removed[preDeleteCount:]

	rollback := func(appliedAdded []compiledPortDecision, appliedUpdated []portPolicyUpdate, appliedPostRemoved, appliedPreRemoved []compiledPortDecision) error {
		var rollbackErr error
		for i := len(appliedUpdated) - 1; i >= 0; i-- {
			entry := appliedUpdated[i]
			if err := ops.doUpdatePort(mapInst, entry.key, entry.oldAction); err != nil {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		// Delete added keys before re-inserting removed keys so rollback never
		// exceeds map capacity when replacing keys at or near full occupancy.
		for i := len(appliedAdded) - 1; i >= 0; i-- {
			entry := appliedAdded[i]
			if err := ops.doDeletePort(mapInst, entry.key); err != nil && !isMapKeyNotExist(err) {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		for i := len(appliedPostRemoved) - 1; i >= 0; i-- {
			entry := appliedPostRemoved[i]
			if err := ops.doUpdatePort(mapInst, entry.key, entry.action); err != nil {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		for i := len(appliedPreRemoved) - 1; i >= 0; i-- {
			entry := appliedPreRemoved[i]
			if err := ops.doUpdatePort(mapInst, entry.key, entry.action); err != nil {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		return rollbackErr
	}

	for i, entry := range preRemoved {
		if err := ops.doDeletePort(mapInst, entry.key); err != nil && !isMapKeyNotExist(err) {
			return false, policyUpdateError(err, rollback(nil, nil, nil, preRemoved[:i]))
		}
	}
	for i, entry := range added {
		if err := ops.doUpdatePort(mapInst, entry.key, entry.action); err != nil {
			return false, policyUpdateError(err, rollback(added[:i], nil, nil, preRemoved))
		}
	}
	for i, entry := range updated {
		if err := ops.doUpdatePort(mapInst, entry.key, entry.newAction); err != nil {
			return false, policyUpdateError(err, rollback(added, updated[:i], nil, preRemoved))
		}
	}
	for i, entry := range postRemoved {
		if err := ops.doDeletePort(mapInst, entry.key); err != nil && !isMapKeyNotExist(err) {
			return false, policyUpdateError(err, rollback(added, updated, postRemoved[:i], preRemoved))
		}
	}
	return true, nil
}

func replaceMACPolicyMap[K comparable](
	mapInst *CiliumEBPF.Map,
	makeKey func(MACAddress) K,
	current, next []MACAddress,
	capacity uint32,
	ops *policyMapOps,
) (bool, error) {
	currentSet := make(map[MACAddress]struct{}, len(current))
	for _, address := range current {
		currentSet[address] = struct{}{}
	}
	nextSet := make(map[MACAddress]struct{}, len(next))
	var added []MACAddress
	for _, address := range next {
		if _, seen := nextSet[address]; seen {
			continue
		}
		nextSet[address] = struct{}{}
		if _, exists := currentSet[address]; !exists {
			added = append(added, address)
		}
	}
	var removed []MACAddress
	for _, address := range current {
		if _, exists := nextSet[address]; !exists {
			removed = append(removed, address)
		}
	}
	if len(added) == 0 && len(removed) == 0 {
		return false, nil
	}
	if ops == nil && mapInst == nil {
		return false, errBackendClosed
	}
	if capacity == 0 && mapInst != nil {
		capacity = mapInst.MaxEntries()
	}
	preDeleteCount := 0
	if capacity > 0 && len(current)+len(added) > int(capacity) {
		preDeleteCount = min(len(current)+len(added)-int(capacity), len(removed))
	}
	preRemoved := removed[:preDeleteCount]
	postRemoved := removed[preDeleteCount:]

	rollback := func(appliedAdded, appliedPostRemoved, appliedPreRemoved []MACAddress) error {
		var rollbackErr error
		// Delete added keys first so rollback stays within map capacity.
		for i := len(appliedAdded) - 1; i >= 0; i-- {
			key := makeKey(appliedAdded[i])
			if err := ops.doDeleteMAC(mapInst, &key); err != nil && !isMapKeyNotExist(err) {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		for i := len(appliedPostRemoved) - 1; i >= 0; i-- {
			key := makeKey(appliedPostRemoved[i])
			if err := ops.doUpdateMAC(mapInst, &key); err != nil {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		for i := len(appliedPreRemoved) - 1; i >= 0; i-- {
			key := makeKey(appliedPreRemoved[i])
			if err := ops.doUpdateMAC(mapInst, &key); err != nil {
				rollbackErr = E.Errors(rollbackErr, err)
			}
		}
		return rollbackErr
	}

	for i, address := range preRemoved {
		key := makeKey(address)
		if err := ops.doDeleteMAC(mapInst, &key); err != nil && !isMapKeyNotExist(err) {
			return false, policyUpdateError(err, rollback(nil, nil, preRemoved[:i]))
		}
	}
	for i, address := range added {
		key := makeKey(address)
		if err := ops.doUpdateMAC(mapInst, &key); err != nil {
			return false, policyUpdateError(err, rollback(added[:i], nil, preRemoved))
		}
	}
	for i, address := range postRemoved {
		key := makeKey(address)
		if err := ops.doDeleteMAC(mapInst, &key); err != nil && !isMapKeyNotExist(err) {
			return false, policyUpdateError(err, rollback(added, postRemoved[:i], preRemoved))
		}
	}
	return true, nil
}

func isMapKeyNotExist(err error) bool {
	return errors.Is(err, unix.ENOENT) || errors.Is(err, CiliumEBPF.ErrKeyNotExist)
}

type policyTransaction struct {
	undos []func() error
}

func (tx *policyTransaction) run(do func() error, undo func() error) error {
	if err := do(); err != nil {
		undoErr := tx.rollbackAll()
		if policyRollbackFailed(err) {
			if undoErr != nil {
				return policyUpdateError(err, undoErr)
			}
			return err
		}
		if undoErr != nil {
			return policyUpdateError(err, undoErr)
		}
		return err
	}
	if undo != nil {
		tx.undos = append(tx.undos, undo)
	}
	return nil
}

func (tx *policyTransaction) rollbackAll() error {
	var rollbackErr error
	for i := len(tx.undos) - 1; i >= 0; i-- {
		if err := tx.undos[i](); err != nil {
			rollbackErr = E.Errors(rollbackErr, err)
		}
	}
	return rollbackErr
}

func (tx *policyTransaction) applyCIDRMap(
	ops *policyMapOps,
	mapInst *CiliumEBPF.Map,
	current, next []netip.Prefix,
	capacity uint32,
	label string,
) error {
	if slices.Equal(current, next) {
		return nil
	}
	return tx.run(
		func() error {
			if err := ops.doReplaceCIDR(mapInst, current, next, capacity, label); err != nil {
				return E.Cause(err, "update ", label)
			}
			return nil
		},
		func() error {
			if err := ops.doReplaceCIDR(mapInst, next, current, capacity, label+" rollback"); err != nil {
				return E.Cause(err, "rollback ", label)
			}
			return nil
		},
	)
}

func (tx *policyTransaction) applyDualStackCIDR(
	ops *policyMapOps,
	ipv4Map, ipv6Map *CiliumEBPF.Map,
	current, next dualStackCIDRPrefixes,
	capacity uint32,
	scope, policyName string,
) error {
	// Register IPv6 and IPv4 as separate transaction steps so rollback executes
	// in strict per-map LIFO order (IPv4 before IPv6) and attempts every undo
	// step independently even if one fails.
	if err := tx.applyCIDRMap(ops, ipv6Map, current.ipv6, next.ipv6, capacity, scope+"IPv6 "+policyName+" map"); err != nil {
		return err
	}
	return tx.applyCIDRMap(ops, ipv4Map, current.ipv4, next.ipv4, capacity, scope+"IPv4 "+policyName+" map")
}

func (tx *policyTransaction) applyPortPolicy(
	ops *policyMapOps,
	mapInst *CiliumEBPF.Map,
	current, next []compiledPortDecision,
	capacity uint32,
	label string,
) error {
	if slices.Equal(current, next) {
		return nil
	}
	return tx.run(
		func() error {
			_, err := replacePortPolicyMap(mapInst, current, next, capacity, ops)
			if err != nil {
				return E.Cause(err, "update ", label)
			}
			return nil
		},
		func() error {
			_, err := replacePortPolicyMap(mapInst, next, current, capacity, ops)
			if err != nil {
				return E.Cause(err, "rollback ", label)
			}
			return nil
		},
	)
}

func applyMACPolicyStep[K comparable](
	tx *policyTransaction,
	ops *policyMapOps,
	mapInst *CiliumEBPF.Map,
	makeKey func(MACAddress) K,
	current, next []MACAddress,
	capacity uint32,
	label string,
) error {
	if slices.Equal(current, next) {
		return nil
	}
	return tx.run(
		func() error {
			_, err := replaceMACPolicyMap(mapInst, makeKey, current, next, capacity, ops)
			if err != nil {
				return E.Cause(err, "update ", label)
			}
			return nil
		},
		func() error {
			_, err := replaceMACPolicyMap(mapInst, makeKey, next, current, capacity, ops)
			if err != nil {
				return E.Cause(err, "rollback ", label)
			}
			return nil
		},
	)
}

func checkDualStackCapacity(scope, dimension string, prefixes dualStackCIDRPrefixes, limit uint32) error {
	if uint32(len(prefixes.ipv4)) > limit {
		return E.Cause(ErrPolicyCapacity, scope, " IPv4 ", dimension, " (", len(prefixes.ipv4), " > ", limit, ")")
	}
	if uint32(len(prefixes.ipv6)) > limit {
		return E.Cause(ErrPolicyCapacity, scope, " IPv6 ", dimension, " (", len(prefixes.ipv6), " > ", limit, ")")
	}
	return nil
}

func checkChangedLPMCompat(ops *policyMapOps, scope string, current, next dualStackCIDRPrefixes) error {
	if current.equal(next) {
		return nil
	}
	count := len(next.ipv4) + len(next.ipv6)
	if count == 0 {
		return nil
	}
	return ops.doCheckLPMCompat(scope, count)
}

const tcDynamicPolicyFlags uint32 = (1 << 8) | (1 << 9) |
	(1 << 10) | (1 << 11) |
	(1 << 12) | (1 << 13) |
	(1 << 14) | (1 << 15) |
	tcFlagLocalBypassPort | tcFlagSharedBypassPort |
	tcFlagSharedBypassIPv4 | tcFlagSharedBypassIPv6

func (b *TCBackend) effectiveCapacitiesLocked() (localPort, sharedPort, sourceCIDR, sourceMAC uint32) {
	localPort = cmp.Or(b.localPortCap, TCPolicyPortCapacity)
	sharedPort = cmp.Or(b.sharedPortCap, TCPolicyPortCapacity)
	sourceCIDR = cmp.Or(b.sourceCIDRCap, maxSharedSourceCIDRPolicyEntries)
	sourceMAC = cmp.Or(b.sourceMACCap, maxSharedSourceMACPolicyEntries)
	return
}

// UpdatePolicy applies a newly compiled runtime policy across all mutable TC
// policy maps (force-intercept CIDRs, source CIDRs/MACs, destination bypass
// CIDRs, destination ports, and gating control flags) with per-map LIFO
// reverse rollback on error and backend invalidation if rollback fails.
// Enabling shared source MAC matching requires Ethernet framing on shared
// interfaces; raw-IP shared interfaces bypass shared selection when MAC flags
// are set, so callers must enforce framing eligibility before enabling MAC
// policy.
func (b *TCBackend) UpdatePolicy(next CompiledPolicy) (bool, error) {
	if b == nil {
		return false, errBackendClosed
	}
	b.access.Lock()
	defer b.access.Unlock()
	if err := b.requireUsableLocked(); err != nil {
		return false, err
	}
	enableLocal := b.enableLocal
	enableShared := b.enableShared
	if !enableLocal && !enableShared {
		enableLocal = true
		enableShared = true
	}

	current := b.policy
	effectiveNext := current.clone()
	if enableLocal {
		if current.uidDefaultBypass != next.uidDefaultBypass || !slices.Equal(current.uidEntries, next.uidEntries) {
			return false, E.Cause(ErrImmutablePolicy, "TC local UID policy")
		}
		if b.icmpEchoReply != nil && !current.echoReplyPolicy().localForce.equal(next.echoReplyPolicy().localForce) {
			return false, E.Cause(ErrImmutablePolicy, "TC local ICMP echo reply prefixes")
		}
		effectiveNext.localForce = next.localForce.clone()
		effectiveNext.localEchoReply = next.localEchoReply.clone()
		effectiveNext.localInitialBypass = next.localInitialBypass.clone()
		effectiveNext.localBypassPortEntries = slices.Clone(next.localBypassPortEntries)
	}
	if enableShared {
		if current.sharedDefaultBypass != next.sharedDefaultBypass {
			return false, E.Cause(ErrImmutablePolicy, "TC shared default decision")
		}
		if b.icmpEchoReply != nil && !current.echoReplyPolicy().sharedForce.equal(next.echoReplyPolicy().sharedForce) {
			return false, E.Cause(ErrImmutablePolicy, "TC shared ICMP echo reply prefixes")
		}
		effectiveNext.sharedForce = next.sharedForce.clone()
		effectiveNext.sharedEchoReply = next.sharedEchoReply.clone()
		effectiveNext.includeSource = next.includeSource.clone()
		effectiveNext.excludeSource = next.excludeSource.clone()
		effectiveNext.includeSourceMAC = canonicalizeMACAddresses(slices.Clone(next.includeSourceMAC))
		effectiveNext.excludeSourceMAC = canonicalizeMACAddresses(slices.Clone(next.excludeSourceMAC))
		effectiveNext.sharedInitialBypass = next.sharedInitialBypass.clone()
		effectiveNext.sharedBypassPortEntries = slices.Clone(next.sharedBypassPortEntries)
	}

	localPortCap, sharedPortCap, sourceCIDRCap, sourceMACCap := b.effectiveCapacitiesLocked()
	if enableLocal {
		if uint32(len(effectiveNext.localBypassPortEntries)) > localPortCap {
			return false, E.Cause(ErrPolicyCapacity, "TC local ports (", len(effectiveNext.localBypassPortEntries), " > ", localPortCap, ")")
		}
		if err := checkDualStackCapacity("TC local", "force CIDR", effectiveNext.localForce, maxDestinationCIDRPolicyEntries); err != nil {
			return false, err
		}
		if err := checkDualStackCapacity("TC local", "bypass CIDR", effectiveNext.localInitialBypass, maxDestinationCIDRPolicyEntries); err != nil {
			return false, err
		}
	}
	if enableShared {
		if uint32(len(effectiveNext.sharedBypassPortEntries)) > sharedPortCap {
			return false, E.Cause(ErrPolicyCapacity, "TC shared ports (", len(effectiveNext.sharedBypassPortEntries), " > ", sharedPortCap, ")")
		}
		if err := checkDualStackCapacity("TC shared", "include source CIDR", effectiveNext.includeSource, sourceCIDRCap); err != nil {
			return false, err
		}
		if err := checkDualStackCapacity("TC shared", "exclude source CIDR", effectiveNext.excludeSource, sourceCIDRCap); err != nil {
			return false, err
		}
		if uint32(len(effectiveNext.includeSourceMAC)) > sourceMACCap {
			return false, E.Cause(ErrPolicyCapacity, "TC shared include source MAC (", len(effectiveNext.includeSourceMAC), " > ", sourceMACCap, ")")
		}
		if uint32(len(effectiveNext.excludeSourceMAC)) > sourceMACCap {
			return false, E.Cause(ErrPolicyCapacity, "TC shared exclude source MAC (", len(effectiveNext.excludeSourceMAC), " > ", sourceMACCap, ")")
		}
		if err := checkDualStackCapacity("TC shared", "force CIDR", effectiveNext.sharedForce, maxDestinationCIDRPolicyEntries); err != nil {
			return false, err
		}
		if err := checkDualStackCapacity("TC shared", "bypass CIDR", effectiveNext.sharedInitialBypass, maxDestinationCIDRPolicyEntries); err != nil {
			return false, err
		}
	}

	changed := !current.localForce.equal(effectiveNext.localForce) ||
		!current.localInitialBypass.equal(effectiveNext.localInitialBypass) ||
		!slices.Equal(current.localBypassPortEntries, effectiveNext.localBypassPortEntries) ||
		!current.sharedForce.equal(effectiveNext.sharedForce) ||
		!current.includeSource.equal(effectiveNext.includeSource) ||
		!current.excludeSource.equal(effectiveNext.excludeSource) ||
		!slices.Equal(current.includeSourceMAC, effectiveNext.includeSourceMAC) ||
		!slices.Equal(current.excludeSourceMAC, effectiveNext.excludeSourceMAC) ||
		!current.sharedInitialBypass.equal(effectiveNext.sharedInitialBypass) ||
		!slices.Equal(current.sharedBypassPortEntries, effectiveNext.sharedBypassPortEntries)
	if !changed {
		return false, nil
	}

	ops := b.policyOps
	for _, check := range []struct {
		scope   string
		current dualStackCIDRPrefixes
		next    dualStackCIDRPrefixes
	}{
		{"TC local force CIDR", current.localForce, effectiveNext.localForce},
		{"TC shared force CIDR", current.sharedForce, effectiveNext.sharedForce},
		{"TC include source CIDR", current.includeSource, effectiveNext.includeSource},
		{"TC exclude source CIDR", current.excludeSource, effectiveNext.excludeSource},
		{"TC local bypass CIDR", current.localInitialBypass, effectiveNext.localInitialBypass},
		{"TC shared bypass CIDR", current.sharedInitialBypass, effectiveNext.sharedInitialBypass},
	} {
		if err := checkChangedLPMCompat(ops, check.scope, check.current, check.next); err != nil {
			return false, err
		}
	}

	var tx policyTransaction
	maps := b.runtime.maps
	fail := func(err error) (bool, error) {
		if policyRollbackFailed(err) {
			return false, b.invalidateLocked("compiled policy", err)
		}
		return false, err
	}

	if enableLocal {
		if err := tx.applyDualStackCIDR(ops, maps["tc_local_force4"], maps["tc_local_force6"], current.localForce, effectiveNext.localForce, maxDestinationCIDRPolicyEntries, "TC ", "local force CIDR"); err != nil {
			return fail(err)
		}
	}
	if enableShared {
		if err := tx.applyDualStackCIDR(ops, maps["tc_shared_force4"], maps["tc_shared_force6"], current.sharedForce, effectiveNext.sharedForce, maxDestinationCIDRPolicyEntries, "TC ", "shared force CIDR"); err != nil {
			return fail(err)
		}
		if err := tx.applyDualStackCIDR(ops, maps["tc_include_source_ipv4"], maps["tc_include_source_ipv6"], current.includeSource, effectiveNext.includeSource, sourceCIDRCap, "TC ", "include source CIDR"); err != nil {
			return fail(err)
		}
		if err := tx.applyDualStackCIDR(ops, maps["tc_exclude_source_ipv4"], maps["tc_exclude_source_ipv6"], current.excludeSource, effectiveNext.excludeSource, sourceCIDRCap, "TC ", "exclude source CIDR"); err != nil {
			return fail(err)
		}
		makeTCMACKey := func(address MACAddress) tcMACKey { return tcMACKey{Address: address} }
		if err := applyMACPolicyStep(&tx, ops, maps["tc_include_source_mac"], makeTCMACKey, current.includeSourceMAC, effectiveNext.includeSourceMAC, sourceMACCap, "TC include source MAC policy"); err != nil {
			return fail(err)
		}
		if err := applyMACPolicyStep(&tx, ops, maps["tc_exclude_source_mac"], makeTCMACKey, current.excludeSourceMAC, effectiveNext.excludeSourceMAC, sourceMACCap, "TC exclude source MAC policy"); err != nil {
			return fail(err)
		}
	}
	if enableLocal {
		if err := tx.applyDualStackCIDR(ops, maps["tc_local_bypass_ipv4"], maps["tc_local_bypass_ipv6"], current.localInitialBypass, effectiveNext.localInitialBypass, maxDestinationCIDRPolicyEntries, "TC ", "local bypass CIDR"); err != nil {
			return fail(err)
		}
		if err := tx.applyPortPolicy(ops, maps["tc_local_bypass_port"], current.localBypassPortEntries, effectiveNext.localBypassPortEntries, localPortCap, "TC local port policy"); err != nil {
			return fail(err)
		}
	}
	if enableShared {
		if err := tx.applyDualStackCIDR(ops, maps["tc_shared_bypass_ipv4"], maps["tc_shared_bypass_ipv6"], current.sharedInitialBypass, effectiveNext.sharedInitialBypass, maxDestinationCIDRPolicyEntries, "TC ", "shared bypass CIDR"); err != nil {
			return fail(err)
		}
		if err := tx.applyPortPolicy(ops, maps["tc_shared_bypass_port"], current.sharedBypassPortEntries, effectiveNext.sharedBypassPortEntries, sharedPortCap, "TC shared port policy"); err != nil {
			return fail(err)
		}
	}

	previousFlags := b.control.Flags
	nextFlags := previousFlags &^ tcDynamicPolicyFlags
	nextFlags |= policyVector{
		LocalBypassPort:    len(effectiveNext.localBypassPortEntries) > 0,
		SharedBypassPort:   len(effectiveNext.sharedBypassPortEntries) > 0,
		BypassIPv4:         len(effectiveNext.localInitialBypass.ipv4) > 0,
		BypassIPv6:         len(effectiveNext.localInitialBypass.ipv6) > 0,
		SharedBypassIPv4:   len(effectiveNext.sharedInitialBypass.ipv4) > 0,
		SharedBypassIPv6:   len(effectiveNext.sharedInitialBypass.ipv6) > 0,
		ForceInterceptIPv4: len(effectiveNext.localForce.ipv4)+len(effectiveNext.sharedForce.ipv4) > 0,
		ForceInterceptIPv6: len(effectiveNext.localForce.ipv6)+len(effectiveNext.sharedForce.ipv6) > 0,
		IncludeSource:      len(effectiveNext.includeSource.ipv4)+len(effectiveNext.includeSource.ipv6) > 0,
		ExcludeSource:      len(effectiveNext.excludeSource.ipv4)+len(effectiveNext.excludeSource.ipv6) > 0,
		IncludeSourceMAC:   len(effectiveNext.includeSourceMAC) > 0,
		ExcludeSourceMAC:   len(effectiveNext.excludeSourceMAC) > 0,
	}.tcFlags() & tcDynamicPolicyFlags

	if nextFlags != previousFlags {
		b.control.Flags = nextFlags
		updateControl := b.updateControlLocked
		if ops != nil && ops.updateControl != nil {
			updateControl = ops.updateControl
		}
		if err := updateControl(); err != nil {
			b.control.Flags = previousFlags
			if rollbackErr := tx.rollbackAll(); rollbackErr != nil {
				return false, b.invalidateLocked("compiled policy", policyUpdateError(err, rollbackErr))
			}
			return false, err
		}
	}

	b.policy = effectiveNext
	b.bypassIPv4 = slices.Clone(effectiveNext.localInitialBypass.ipv4)
	b.bypassIPv6 = slices.Clone(effectiveNext.localInitialBypass.ipv6)
	b.sharedBypassIPv4 = slices.Clone(effectiveNext.sharedInitialBypass.ipv4)
	b.sharedBypassIPv6 = slices.Clone(effectiveNext.sharedInitialBypass.ipv6)
	return true, nil
}

// UpdatePolicy applies a newly compiled runtime policy across all mutable
// cgroup local policy maps (force-intercept CIDRs, destination bypass CIDRs,
// destination ports, and control flags) with reverse rollback on error and
// backend invalidation if rollback fails.
func (b *CgroupBackend) UpdatePolicy(next CompiledPolicy) (bool, error) {
	if b == nil {
		return false, errBackendClosed
	}
	b.access.Lock()
	defer b.access.Unlock()
	if err := b.health.requireUsable(b.runtime != nil); err != nil {
		return false, err
	}

	current := b.policy
	if current.uidDefaultBypass != next.uidDefaultBypass || !slices.Equal(current.uidEntries, next.uidEntries) {
		return false, E.Cause(ErrImmutablePolicy, "cgroup UID policy")
	}
	for _, entry := range next.localBypassPortEntries {
		if entry.action == portActionDropSelected {
			return false, E.Cause(ErrUnsupportedPolicy, "selected port drop requires a TC local data plane")
		}
	}
	portCap := cmp.Or(b.portCapacity, TCPolicyPortCapacity)
	if uint32(len(next.localBypassPortEntries)) > portCap {
		return false, E.Cause(ErrPolicyCapacity, "cgroup local ports (", len(next.localBypassPortEntries), " > ", portCap, ")")
	}
	if err := checkDualStackCapacity("cgroup local", "force CIDR", next.localForce, maxDestinationCIDRPolicyEntries); err != nil {
		return false, err
	}
	if err := checkDualStackCapacity("cgroup local", "bypass CIDR", next.localInitialBypass, maxDestinationCIDRPolicyEntries); err != nil {
		return false, err
	}

	effectiveNext := current.clone()
	effectiveNext.localForce = next.localForce.clone()
	effectiveNext.localInitialBypass = next.localInitialBypass.clone()
	effectiveNext.localBypassPortEntries = slices.Clone(next.localBypassPortEntries)

	changed := !current.localForce.equal(effectiveNext.localForce) ||
		!current.localInitialBypass.equal(effectiveNext.localInitialBypass) ||
		!slices.Equal(current.localBypassPortEntries, effectiveNext.localBypassPortEntries)
	if !changed {
		return false, nil
	}

	ops := b.policyOps
	if err := checkChangedLPMCompat(ops, "eBPF cgroup force CIDR", current.localForce, effectiveNext.localForce); err != nil {
		return false, err
	}
	if err := checkChangedLPMCompat(ops, "eBPF cgroup bypass CIDR", current.localInitialBypass, effectiveNext.localInitialBypass); err != nil {
		return false, err
	}

	var tx policyTransaction
	maps := b.runtime.maps
	fail := func(err error) (bool, error) {
		if policyRollbackFailed(err) {
			return false, b.invalidateLocked("compiled policy", err)
		}
		return false, err
	}

	if err := tx.applyDualStackCIDR(ops, maps["cgroup_force4"], maps["cgroup_force6"], current.localForce, effectiveNext.localForce, maxDestinationCIDRPolicyEntries, "eBPF cgroup ", "force CIDR"); err != nil {
		return fail(err)
	}
	if err := tx.applyDualStackCIDR(ops, maps["cgroup_bypass_ipv4"], maps["cgroup_bypass_ipv6"], current.localInitialBypass, effectiveNext.localInitialBypass, maxDestinationCIDRPolicyEntries, "eBPF cgroup ", "bypass CIDR"); err != nil {
		return fail(err)
	}
	if err := tx.applyPortPolicy(ops, maps["cgroup_bypass_port"], current.localBypassPortEntries, effectiveNext.localBypassPortEntries, portCap, "eBPF cgroup port policy"); err != nil {
		return fail(err)
	}

	prevForceIPv4, prevForceIPv6 := b.forceIPv4, b.forceIPv6
	prevBypassIPv4, prevBypassIPv6 := b.runtime.bypass_ipv4_policy, b.runtime.bypass_ipv6_policy
	prevBypassPort := b.runtime.bypass_port_policy
	b.forceIPv4 = len(effectiveNext.localForce.ipv4) > 0
	b.forceIPv6 = len(effectiveNext.localForce.ipv6) > 0
	b.runtime.bypass_ipv4_policy = len(effectiveNext.localInitialBypass.ipv4) > 0
	b.runtime.bypass_ipv6_policy = len(effectiveNext.localInitialBypass.ipv6) > 0
	b.runtime.bypass_port_policy = len(effectiveNext.localBypassPortEntries) > 0

	flagsChanged := prevForceIPv4 != b.forceIPv4 ||
		prevForceIPv6 != b.forceIPv6 ||
		prevBypassIPv4 != b.runtime.bypass_ipv4_policy ||
		prevBypassIPv6 != b.runtime.bypass_ipv6_policy ||
		prevBypassPort != b.runtime.bypass_port_policy

	if flagsChanged {
		updateControl := func() error { return b.updateCgroupControl(b.listenerPort) }
		if ops != nil && ops.updateControl != nil {
			updateControl = ops.updateControl
		}
		if err := updateControl(); err != nil {
			b.forceIPv4, b.forceIPv6 = prevForceIPv4, prevForceIPv6
			b.runtime.bypass_ipv4_policy, b.runtime.bypass_ipv6_policy = prevBypassIPv4, prevBypassIPv6
			b.runtime.bypass_port_policy = prevBypassPort
			if rollbackErr := tx.rollbackAll(); rollbackErr != nil {
				return false, b.invalidateLocked("compiled policy", policyUpdateError(err, rollbackErr))
			}
			return false, err
		}
	}

	b.policy = effectiveNext
	b.bypassIPv4CIDR = slices.Clone(effectiveNext.localInitialBypass.ipv4)
	b.bypassIPv6CIDR = slices.Clone(effectiveNext.localInitialBypass.ipv6)
	return true, nil
}

// UpdatePolicy applies a newly compiled runtime policy across all mutable
// shared packet-rewrite policy maps (force-intercept CIDRs, source CIDRs/MACs,
// destination bypass CIDRs, destination ports, and policy flags including
// sticky bypass-flow-cache retention) with reverse rollback on error and
// backend invalidation if rollback fails.
func (b *SharedPacketRewriteBackend) UpdatePolicy(next CompiledPolicy) (bool, error) {
	if b == nil {
		return false, errBackendClosed
	}
	b.access.Lock()
	defer b.access.Unlock()
	if err := b.requireUsableLocked(); err != nil {
		return false, err
	}

	current := b.policy
	if current.sharedDefaultBypass != next.sharedDefaultBypass {
		return false, E.Cause(ErrImmutablePolicy, "shared-network default decision")
	}
	if b.icmpEchoReply != nil && !current.echoReplyPolicy().sharedForce.equal(next.echoReplyPolicy().sharedForce) {
		return false, E.Cause(ErrImmutablePolicy, "shared-network ICMP echo reply prefixes")
	}

	portCap := cmp.Or(b.portCapacity, TCPolicyPortCapacity)
	sourceMACCap := cmp.Or(b.sourceMACCap, maxSharedSourceMACPolicyEntries)
	effectiveNext := current.clone()
	effectiveNext.sharedForce = next.sharedForce.clone()
	effectiveNext.sharedEchoReply = next.sharedEchoReply.clone()
	effectiveNext.includeSource = next.includeSource.clone()
	effectiveNext.excludeSource = next.excludeSource.clone()
	effectiveNext.includeSourceMAC = canonicalizeMACAddresses(slices.Clone(next.includeSourceMAC))
	effectiveNext.excludeSourceMAC = canonicalizeMACAddresses(slices.Clone(next.excludeSourceMAC))
	effectiveNext.sharedInitialBypass = next.sharedInitialBypass.clone()
	effectiveNext.sharedBypassPortEntries = slices.Clone(next.sharedBypassPortEntries)

	if uint32(len(effectiveNext.sharedBypassPortEntries)) > portCap {
		return false, E.Cause(ErrPolicyCapacity, "shared-network ports (", len(effectiveNext.sharedBypassPortEntries), " > ", portCap, ")")
	}
	if err := checkDualStackCapacity("shared-network", "include source CIDR", effectiveNext.includeSource, maxSharedSourceCIDRPolicyEntries); err != nil {
		return false, err
	}
	if err := checkDualStackCapacity("shared-network", "exclude source CIDR", effectiveNext.excludeSource, maxSharedSourceCIDRPolicyEntries); err != nil {
		return false, err
	}
	if uint32(len(effectiveNext.includeSourceMAC)) > sourceMACCap {
		return false, E.Cause(ErrPolicyCapacity, "shared-network include source MAC (", len(effectiveNext.includeSourceMAC), " > ", sourceMACCap, ")")
	}
	if uint32(len(effectiveNext.excludeSourceMAC)) > sourceMACCap {
		return false, E.Cause(ErrPolicyCapacity, "shared-network exclude source MAC (", len(effectiveNext.excludeSourceMAC), " > ", sourceMACCap, ")")
	}
	if err := checkDualStackCapacity("shared-network", "force CIDR", effectiveNext.sharedForce, maxDestinationCIDRPolicyEntries); err != nil {
		return false, err
	}
	if err := checkDualStackCapacity("shared-network", "bypass CIDR", effectiveNext.sharedInitialBypass, maxDestinationCIDRPolicyEntries); err != nil {
		return false, err
	}

	changed := !current.sharedForce.equal(effectiveNext.sharedForce) ||
		!current.includeSource.equal(effectiveNext.includeSource) ||
		!current.excludeSource.equal(effectiveNext.excludeSource) ||
		!slices.Equal(current.includeSourceMAC, effectiveNext.includeSourceMAC) ||
		!slices.Equal(current.excludeSourceMAC, effectiveNext.excludeSourceMAC) ||
		!current.sharedInitialBypass.equal(effectiveNext.sharedInitialBypass) ||
		!slices.Equal(current.sharedBypassPortEntries, effectiveNext.sharedBypassPortEntries)
	if !changed {
		return false, nil
	}

	ops := b.policyOps
	for _, check := range []struct {
		scope   string
		current dualStackCIDRPrefixes
		next    dualStackCIDRPrefixes
	}{
		{"shared-network force CIDR", current.sharedForce, effectiveNext.sharedForce},
		{"shared-network include source CIDR", current.includeSource, effectiveNext.includeSource},
		{"shared-network exclude source CIDR", current.excludeSource, effectiveNext.excludeSource},
		{"shared-network bypass CIDR", current.sharedInitialBypass, effectiveNext.sharedInitialBypass},
	} {
		if err := checkChangedLPMCompat(ops, check.scope, check.current, check.next); err != nil {
			return false, err
		}
	}

	var tx policyTransaction
	maps := b.runtime.maps
	fail := func(err error) (bool, error) {
		if policyRollbackFailed(err) {
			return false, b.invalidateLocked("compiled policy", err)
		}
		return false, err
	}

	if err := tx.applyDualStackCIDR(ops, maps["shared_force4"], maps["shared_force6"], current.sharedForce, effectiveNext.sharedForce, maxDestinationCIDRPolicyEntries, "shared-network ", "force CIDR"); err != nil {
		return fail(err)
	}
	if err := tx.applyDualStackCIDR(ops, maps["shared_include_source_ipv4"], maps["shared_include_source_ipv6"], current.includeSource, effectiveNext.includeSource, maxSharedSourceCIDRPolicyEntries, "shared-network ", "include source CIDR"); err != nil {
		return fail(err)
	}
	if err := tx.applyDualStackCIDR(ops, maps["shared_exclude_source_ipv4"], maps["shared_exclude_source_ipv6"], current.excludeSource, effectiveNext.excludeSource, maxSharedSourceCIDRPolicyEntries, "shared-network ", "exclude source CIDR"); err != nil {
		return fail(err)
	}
	makeSharedMACKey := func(address MACAddress) sharedNetworkMACKey { return sharedNetworkMACKey{Address: address} }
	if err := applyMACPolicyStep(&tx, ops, maps["shared_include_source_mac"], makeSharedMACKey, current.includeSourceMAC, effectiveNext.includeSourceMAC, sourceMACCap, "shared-network include source MAC policy"); err != nil {
		return fail(err)
	}
	if err := applyMACPolicyStep(&tx, ops, maps["shared_exclude_source_mac"], makeSharedMACKey, current.excludeSourceMAC, effectiveNext.excludeSourceMAC, sourceMACCap, "shared-network exclude source MAC policy"); err != nil {
		return fail(err)
	}
	if err := tx.applyDualStackCIDR(ops, b.bypassIPv4Map, b.bypassIPv6Map, current.sharedInitialBypass, effectiveNext.sharedInitialBypass, maxDestinationCIDRPolicyEntries, "shared-network ", "bypass CIDR"); err != nil {
		return fail(err)
	}
	if err := tx.applyPortPolicy(ops, maps["shared_bypass_port"], current.sharedBypassPortEntries, effectiveNext.sharedBypassPortEntries, portCap, "shared-network port policy"); err != nil {
		return fail(err)
	}

	prevPolicy := b.policy
	prevIPv4, prevIPv6 := b.bypassIPv4CIDR, b.bypassIPv6CIDR
	prevIPv4Count, prevIPv6Count := b.bypassIPv4Count, b.bypassIPv6Count
	prevInc4, prevInc6 := b.includeSourceIPv4, b.includeSourceIPv6
	prevExc4, prevExc6 := b.excludeSourceIPv4, b.excludeSourceIPv6
	prevIncMAC, prevExcMAC := b.includeSourceMAC, b.excludeSourceMAC
	prevFlags := b.control.Flags

	b.policy = effectiveNext
	b.bypassIPv4CIDR = slices.Clone(effectiveNext.sharedInitialBypass.ipv4)
	b.bypassIPv6CIDR = slices.Clone(effectiveNext.sharedInitialBypass.ipv6)
	b.bypassIPv4Count = len(b.bypassIPv4CIDR)
	b.bypassIPv6Count = len(b.bypassIPv6CIDR)
	b.includeSourceIPv4 = slices.Clone(effectiveNext.includeSource.ipv4)
	b.includeSourceIPv6 = slices.Clone(effectiveNext.includeSource.ipv6)
	b.excludeSourceIPv4 = slices.Clone(effectiveNext.excludeSource.ipv4)
	b.excludeSourceIPv6 = slices.Clone(effectiveNext.excludeSource.ipv6)
	b.includeSourceMAC = slices.Clone(effectiveNext.includeSourceMAC)
	b.excludeSourceMAC = slices.Clone(effectiveNext.excludeSourceMAC)

	updateFlags := b.updatePolicyFlagsLocked
	if ops != nil && ops.updateControl != nil {
		b.applyPolicyFlagsToControlLocked()
		updateFlags = ops.updateControl
	}
	if err := updateFlags(); err != nil {
		b.policy = prevPolicy
		b.bypassIPv4CIDR, b.bypassIPv6CIDR = prevIPv4, prevIPv6
		b.bypassIPv4Count, b.bypassIPv6Count = prevIPv4Count, prevIPv6Count
		b.includeSourceIPv4, b.includeSourceIPv6 = prevInc4, prevInc6
		b.excludeSourceIPv4, b.excludeSourceIPv6 = prevExc4, prevExc6
		b.includeSourceMAC, b.excludeSourceMAC = prevIncMAC, prevExcMAC
		b.control.Flags = prevFlags
		if rollbackErr := tx.rollbackAll(); rollbackErr != nil {
			return false, b.invalidateLocked("compiled policy", policyUpdateError(err, rollbackErr))
		}
		return false, err
	}
	return true, nil
}
