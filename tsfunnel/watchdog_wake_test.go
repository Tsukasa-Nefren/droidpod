package main

import (
	"context"
	"errors"
	"net"
	"testing"
	"time"

	"tailscale.com/client/local"
)

// wakeWatchdog is a watchdog on a phone that sleeps when the test says so.
type wakeWatchdog struct {
	*tsWatchdog
	clock   *fakeClock
	slept   time.Duration
	online  bool
	reasons []string
}

func newWakeWatchdog() *wakeWatchdog {
	p := &wakeWatchdog{clock: &fakeClock{t: time.Unix(1_800_000_000, 0)}, online: true}
	p.tsWatchdog = newTSWatchdog(p.clock.now, func() bool { return p.online },
		func(_ context.Context, reason string) (bool, error) {
			p.reasons = append(p.reasons, reason)
			return true, nil
		}, nil, nil)
	p.asleep = func() time.Duration { return p.slept }
	return p
}

// after lets the phone sleep, then be awake, and looks once.
func (p *wakeWatchdog) after(asleep, awake time.Duration) int {
	p.slept += asleep
	p.clock.t = p.clock.t.Add(awake)
	p.lookForWake(context.Background())
	return len(p.reasons)
}

func TestWakingFromALongSleepRebindsOnce(t *testing.T) {
	p := newWakeWatchdog()
	for range 200 {
		if p.after(0, watchdogLookInterval) != 0 {
			t.Fatal("rebind on a phone that did not sleep")
		}
	}
	if p.after(time.Minute, time.Second) != 0 {
		t.Fatal("rebind after a sleep of only a minute")
	}
	if p.after(61*time.Second, time.Second) != 1 || p.reasons[0] != "woke_up" {
		t.Fatalf("after a long sleep: %q", p.reasons)
	}
	if len(p.recheck) != 1 {
		t.Error("the status is not read again soon")
	}
	for range 200 {
		if p.after(0, watchdogLookInterval) != 1 {
			t.Fatal("one sleep gave more than one rebind")
		}
	}
}

func TestWakeRebindsAreFiveMinutesApart(t *testing.T) {
	p := newWakeWatchdog()
	p.after(2*time.Minute, time.Second)
	// Doze: awake for a moment every 90 seconds. The time asleep counts.
	for i, want := range []int{1, 1, 1, 2, 2, 2, 2, 3} {
		if got := p.after(89*time.Second, time.Second); got != want {
			t.Fatalf("%d s after the first rebind there were %d, want %d", (i+1)*90, got, want)
		}
	}
	// A wake that came too early is made up for once the five minutes are over.
	p = newWakeWatchdog()
	p.after(2*time.Minute, time.Second)
	if p.after(2*time.Minute, time.Second) != 1 || p.after(0, 178*time.Second) != 1 {
		t.Fatal("a second rebind within five minutes")
	}
	if p.after(0, 2*time.Second) != 2 {
		t.Fatal("the second wake was forgotten")
	}
}

func TestWakingWithoutNetworkDoesNotRebind(t *testing.T) {
	p := newWakeWatchdog()
	p.online = false
	p.after(time.Hour, time.Second)
	p.online = true // Android reports this, and applyUpdate rebinds
	if p.after(0, time.Second) != 0 {
		t.Fatal("rebind besides the one the network's return makes")
	}
	if p.after(time.Hour, time.Second) != 1 {
		t.Fatal("the wake without network used up the next one")
	}
}

func TestWatchdogLooksForWakesBetweenPolls(t *testing.T) {
	rebound := make(chan string, 8)
	w := newTSWatchdog(nil, nil, func(_ context.Context, reason string) (bool, error) { rebound <- reason; return true, nil }, nil, nil)
	slept := 10 * time.Hour // before the watchdog started: not a wake
	looks := 0
	w.asleep = func() time.Duration {
		if looks++; looks == 5 {
			slept += 2 * time.Minute
		}
		return slept
	}
	w.lookEvery = time.Millisecond
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan struct{})
	lc := &local.Client{Dial: func(context.Context, string, string) (net.Conn, error) { return nil, errors.New("no node") }}
	go func() { w.run(ctx, lc, time.Hour); close(done) }()
	defer func() { cancel(); <-done }()
	select {
	case reason := <-rebound:
		if reason != "woke_up" {
			t.Fatalf("rebind for %q", reason)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no rebind after a sleep")
	}
}
