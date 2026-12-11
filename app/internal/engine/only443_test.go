package engine

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"clashvless/internal/store"
	"clashvless/internal/xray"
)

func mustVlessOB(t *testing.T, url, tag string) json.RawMessage {
	t.Helper()
	ob, err := xray.VlessToOutbound(url, tag)
	if err != nil {
		t.Fatalf("VlessToOutbound(%s): %v", url, err)
	}
	return ob
}

func TestOnly443Matrix(t *testing.T) {
	const (
		main443URL  = "vless://11111111-1111-1111-1111-111111111111@m443.example:443?security=reality&sni=m443.example&pbk=k&type=tcp#Main443"
		main8443URL = "vless://22222222-2222-2222-2222-222222222222@m8443.example:8443?security=reality&sni=m8443.example&pbk=k&type=tcp#Main8443"
		hop443URL   = "vless://33333333-3333-3333-3333-333333333333@h443.example:443?security=reality&sni=h443.example&pbk=k&type=tcp#Hop443"
		hop8443URL  = "vless://44444444-4444-4444-4444-444444444444@h8443.example:8443?security=reality&sni=h8443.example&pbk=k&type=tcp#Hop8443"
	)

	node443 := store.Node{Name: "Hop443", Server: "h443.example", Port: 443, Outbound: mustVlessOB(t, hop443URL, "entry")}
	node8443 := store.Node{Name: "Hop8443", Server: "h8443.example", Port: 8443, Outbound: mustVlessOB(t, hop8443URL, "entry")}
	// Node whose Port field is unset (0) must still be resolved from Outbound JSON.
	nodeNoPortField := store.Node{Name: "Hop8443NoPort", Server: "h8443.example", Port: 0, Outbound: mustVlessOB(t, hop8443URL, "entry")}

	alwaysOK := func(ctx context.Context, mainOB, entryOB json.RawMessage, timeout time.Duration) (time.Duration, bool) {
		return 15 * time.Millisecond, true
	}

	t.Run("T1 non-443 blocked when no 443 T2 available", func(t *testing.T) {
		st := &store.State{
			Only443: true,
			Slots: []store.Slot{{
				Name: "main", Port: 2084, Enabled: true,
				Mains: []store.Main{{Name: "Main8443", URL: main8443URL, Enabled: true, AllowNoHop: true}},
			}},
		}
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = alwaysOK
		sup.rankedCountry = []*store.Node{&node8443, &nodeNoPortField}
		r := &slotRunner{sup: sup, name: "main", mainPort: 2084}

		directOB := filterPort443(sup.namedOutbounds(st.Slots[0].DirectMains()))
		hopOB := sup.namedOutbounds(st.Slots[0].HopMains())
		if len(directOB) != 0 {
			t.Fatalf("expected non-443 direct main to be filtered out, got %d", len(directOB))
		}
		if p, ok := r.bestWorking(context.Background(), directOB, hopOB, 1, 3, true); ok {
			t.Fatalf("expected block when T1 is non-443 and all T2 hops are non-443, got %+v", p)
		}
	})

	t.Run("T1 non-443 blocked but T2 443 allowed", func(t *testing.T) {
		st := &store.State{
			Only443: true,
			Slots: []store.Slot{{
				Name: "main", Port: 2084, Enabled: true,
				Mains: []store.Main{{Name: "Main8443", URL: main8443URL, Enabled: true, AllowNoHop: true}},
			}},
		}
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = alwaysOK
		// Put non-443 hops ahead of the 443 hop (including > maxTryPerTier non-443 hops)
		// to verify non-443 hops are skipped without consuming maxTryPerTier.
		sup.rankedCountry = []*store.Node{&node8443, &nodeNoPortField, &node8443, &node8443, &node443}
		r := &slotRunner{sup: sup, name: "main", mainPort: 2084}

		directOB := filterPort443(sup.namedOutbounds(st.Slots[0].DirectMains()))
		hopOB := sup.namedOutbounds(st.Slots[0].HopMains())
		p, ok := r.bestWorking(context.Background(), directOB, hopOB, 1, 3, true)
		if !ok {
			t.Fatal("expected T2 with 443 hop + non-443 main to succeed")
		}
		if p.tier != 2 || p.entry == nil || p.entry.Name != "Hop443" || p.main != "Main8443" || p.firstHopPort != 443 {
			t.Fatalf("unexpected plan: tier=%d entry=%v main=%q firstHopPort=%d", p.tier, p.entry, p.main, p.firstHopPort)
		}
	})

	t.Run("T1 443 allowed", func(t *testing.T) {
		st := &store.State{
			Only443: true,
			Slots: []store.Slot{{
				Name: "main", Port: 2084, Enabled: true,
				Mains: []store.Main{
					{Name: "Main8443", URL: main8443URL, Enabled: true, AllowNoHop: true},
					{Name: "Main443", URL: main443URL, Enabled: true, AllowNoHop: true},
				},
			}},
		}
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = alwaysOK
		r := &slotRunner{sup: sup, name: "main", mainPort: 2084}

		directOB := filterPort443(sup.namedOutbounds(st.Slots[0].DirectMains()))
		hopOB := sup.namedOutbounds(st.Slots[0].HopMains())
		p, ok := r.bestWorking(context.Background(), directOB, hopOB, 1, 3, true)
		if !ok || p.tier != 1 || p.main != "Main443" || p.firstHopPort != 443 {
			t.Fatalf("expected T1 Main443, got ok=%v plan=%+v", ok, p)
		}
	})

	t.Run("Only443 off allows non-443 T1 and T2", func(t *testing.T) {
		st := &store.State{
			Only443: false,
			Slots: []store.Slot{{
				Name: "main", Port: 2084, Enabled: true,
				Mains: []store.Main{{Name: "Main8443", URL: main8443URL, Enabled: true, AllowNoHop: true}},
			}},
		}
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = alwaysOK
		sup.rankedCountry = []*store.Node{&node8443}
		r := &slotRunner{sup: sup, name: "main", mainPort: 2084}

		directOB := sup.namedOutbounds(st.Slots[0].DirectMains())
		hopOB := sup.namedOutbounds(st.Slots[0].HopMains())
		p, ok := r.bestWorking(context.Background(), directOB, hopOB, 1, 3, false)
		if !ok || p.tier != 1 || p.main != "Main8443" || p.firstHopPort != 8443 {
			t.Fatalf("expected T1 Main8443 when Only443 is off, got ok=%v plan=%+v", ok, p)
		}
		p2, ok := r.bestWorking(context.Background(), directOB, hopOB, 2, 3, false)
		if !ok || p2.tier != 2 || p2.entry == nil || p2.entry.Name != "Hop8443" || p2.firstHopPort != 8443 {
			t.Fatalf("expected T2 Hop8443 when Only443 is off, got ok=%v plan=%+v", ok, p2)
		}
	})

	t.Run("rankPool skips non-443 nodes when Only443 is on", func(t *testing.T) {
		st := &store.State{
			Only443: true,
			Subs: []store.Subscription{{
				Name:  "sub",
				Nodes: []store.Node{node8443, nodeNoPortField, node443},
			}},
		}
		var probed []int
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = func(ctx context.Context, mainOB, entryOB json.RawMessage, timeout time.Duration) (time.Duration, bool) {
			probed = append(probed, xray.OutboundPort(mainOB))
			return 10 * time.Millisecond, true
		}
		ranked := sup.rankPool(context.Background(), false, make(chan struct{}, 2))
		if len(ranked) != 1 || ranked[0].Name != "Hop443" {
			t.Fatalf("expected only Hop443 in ranked pool, got %+v", ranked)
		}
		if len(probed) != 1 || probed[0] != 443 {
			t.Fatalf("expected only port 443 to be probed, got %v", probed)
		}
	})

	t.Run("pinnedCycle blocks non-443 pinned entry", func(t *testing.T) {
		st := &store.State{
			Only443:  true,
			PinEntry: "Hop8443",
			Subs:     []store.Subscription{{Name: "sub", Nodes: []store.Node{node8443}}},
			Slots: []store.Slot{{
				Name: "main", Port: 2084, Enabled: true,
				Mains: []store.Main{{Name: "Main443", URL: main443URL, Enabled: true, AllowNoHop: true}},
			}},
		}
		sup := NewSupervisor(st, nil, nil)
		sup.probeFn = func(ctx context.Context, mainOB, entryOB json.RawMessage, timeout time.Duration) (time.Duration, bool) {
			t.Fatal("probe must not be called for a non-443 pinned entry")
			return 0, false
		}
		r := &slotRunner{sup: sup, name: "main", mainPort: 2084}
		r.pinnedCycle(context.Background(), sup.namedOutbounds(st.Slots[0].HopMains()), "Hop8443", true)
		ss := r.snapshot()
		if ss.Tier != 0 || !strings.Contains(ss.Err, "443-only") {
			t.Fatalf("expected blocked status for non-443 pin, got %+v", ss)
		}
	})
}
