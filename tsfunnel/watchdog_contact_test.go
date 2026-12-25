package main

import (
	"context"
	"net/http"
	"testing"
	"time"

	"tailscale.com/ipn/ipnstate"
)

// The node counts as offline when only the coordination server is away. The
// process is not restarted while clients still get through, but it is once
// nobody has for as long as an outage may last.
func TestWatchdogDoesNotRestartWhileClientsGetThrough(t *testing.T) {
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	rebinds, restarts := 0, 0
	wd := newTSWatchdog(clock.now, nil,
		func(context.Context, string) (bool, error) { rebinds++; return true, nil }, nil,
		func(string) { restarts++ })
	contact := clock.t.Add(-time.Second) // before the outage: proves nothing
	wd.lastContact = func() time.Time { return contact }
	offline := &ipnstate.Status{BackendState: "Running", Self: &ipnstate.PeerStatus{}}
	poll := func(after time.Duration) {
		clock.t = clock.t.Add(after)
		wd.observeStatus(context.Background(), offline, nil)
	}
	poll(0)
	for range 20 { // ten minutes in which a client connects now and then
		poll(watchdogPollInterval)
		if clock.t.Sub(contact) >= 2*time.Minute {
			contact = clock.t
		}
	}
	if rebinds != 1 || restarts != 0 {
		t.Fatalf("while clients get through: rebinds=%d restarts=%d, want 1/0", rebinds, restarts)
	}
	contact = clock.t
	poll(watchdogRestartAfter - time.Second)
	if restarts != 0 {
		t.Fatal("restart less than three minutes after the last client")
	}
	poll(time.Second)
	if restarts != 1 {
		t.Fatal("no restart although nobody gets through any more")
	}

	// A client from before the outage does not put the restart off.
	wd = newTSWatchdog(clock.now, nil, nil, nil, func(string) { restarts++ })
	contact = clock.t
	wd.lastContact = func() time.Time { return contact }
	poll(time.Second)
	poll(watchdogRestartAfter)
	if restarts != 2 {
		t.Fatal("no restart after three minutes without a client")
	}
}

func TestLastContactIsAHandshakeOrARequest(t *testing.T) {
	client, base, stats := testTransport(t, http.NotFoundHandler(), true)
	if !stats.lastContact().IsZero() {
		t.Fatal("contact before anybody connected")
	}
	stats.handshake(handshakeTiming{}, time.Second, false, context.DeadlineExceeded)
	if !stats.lastContact().IsZero() {
		t.Fatal("a failed handshake counts as contact")
	}
	var last time.Time
	for i := range 2 { // the second request needs no handshake
		time.Sleep(2 * time.Millisecond)
		resp, err := client.Get(base)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if at := stats.lastContact(); !at.After(last) {
			t.Fatalf("request %d is no contact", i+1)
		} else {
			last = at
		}
	}
	if w := stats.take(); w.ok != 1 || w.reused != 1 {
		t.Fatalf("not one connection: %+v", w)
	}
}
