package main

import (
	"context"
	"crypto/tls"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"runtime"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
)

// publicPhone is a phone whose way in from outside the test controls.
type publicPhone struct {
	*publicCheck
	clock    *fakeClock
	slept    time.Duration
	net      uint64
	up       bool
	busy     bool
	last     time.Time
	arrival  time.Time
	result   publicResult
	during   func() // happens while a check runs
	probes   int
	rebinds  int
	restarts int
}

func newPublicPhone(path string) *publicPhone {
	p := &publicPhone{clock: &fakeClock{t: time.Unix(1_800_000_000, 0)}, up: true, result: publicUnreachable}
	p.publicCheck = &publicCheck{
		now: p.clock.now, asleep: func() time.Duration { return p.slept },
		usable:  func() (uint64, bool) { return p.net, p.up },
		outside: func() time.Time { return p.last },
		probe: func(context.Context) publicResult {
			p.probes++
			if p.during != nil {
				p.during()
			}
			return p.result
		},
		arrived: func() time.Time { return p.arrival },
		contact: func() time.Time { return p.last },
		serving: func() bool { return p.busy },
		rebind:  func(context.Context) { p.rebinds++ },
		restart: func(string) { p.restarts++ },
		pause:   loadRestartPause(path, p.clock.now),
	}
	return p
}

// awake lets time pass, with a look every five seconds as in the watchdog.
func (p *publicPhone) awake(d time.Duration) {
	for end := p.clock.t.Add(d); p.clock.t.Before(end); {
		p.clock.t = p.clock.t.Add(watchdogLookInterval)
		p.look(context.Background())
	}
}

func (p *publicPhone) want(t *testing.T, what string, probes, restarts int) {
	t.Helper()
	if p.probes != probes || p.restarts != restarts {
		t.Fatalf("%s: %d checks and %d restarts, want %d and %d", what, p.probes, p.restarts, probes, restarts)
	}
}

func restartsFile(t *testing.T) string { return filepath.Join(t.TempDir(), funnelRestartsFile) }

func TestPublicPathIsCheckedWhenNobodyCameIn(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.result = publicReached
	p.awake(publicCheckEvery)
	p.want(t, "in the first quarter of an hour", 0, 0)
	p.awake(time.Minute)
	p.want(t, "after it", 1, 0)
	p.awake(publicCheckEvery - 2*time.Minute)
	p.want(t, "a good result holds as long", 1, 0)
	p.awake(2 * time.Minute)
	p.want(t, "the next check", 2, 0)
	for range 20 { // somebody connects every ten minutes
		p.awake(10 * time.Minute)
		p.last = p.clock.t
	}
	p.want(t, "while clients come in", 2, 0)
	p.slept += 12 * time.Hour
	p.awake(time.Minute)
	p.want(t, "time asleep does not count", 2, 0)
}

func TestUnreachableTwiceInARowRestarts(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.awake(publicCheckEvery + 30*time.Second)
	p.want(t, "one bad result", 1, 0)
	if p.rebinds != 1 {
		t.Fatalf("%d rebinds after the first bad result", p.rebinds)
	}
	p.awake(20 * time.Second)
	p.want(t, "less than a minute later", 1, 0)
	p.awake(30 * time.Second)
	p.want(t, "two bad results", 2, 1)
	if p.rebinds != 1 {
		t.Fatalf("%d rebinds", p.rebinds)
	}
}

func TestOneBadResultAloneDoesNotRestart(t *testing.T) {
	for name, second := range map[string]func(*publicPhone){
		"then good":                   func(p *publicPhone) { p.result = publicReached },
		"then unknown":                func(p *publicPhone) { p.result = publicUnknown },
		"then a client comes in":      func(p *publicPhone) { p.last = p.clock.t.Add(time.Second) },
		"then the node is offline":    func(p *publicPhone) { p.up = false },
		"then the network changes":    func(p *publicPhone) { p.net++ },
		"the network changes in it":   func(p *publicPhone) { p.during = func() { p.net++ } },
		"the node goes offline in it": func(p *publicPhone) { p.during = func() { p.up = false } },
		"the phone sleeps in it":      func(p *publicPhone) { p.during = func() { p.slept += 5 * time.Second } },
	} {
		t.Run(name, func(t *testing.T) {
			p := newPublicPhone(restartsFile(t))
			p.awake(publicCheckEvery + 30*time.Second)
			p.want(t, "the first", 1, 0)
			second(p)
			p.awake(5 * time.Minute)
			if p.restarts != 0 || p.probes > 2 {
				t.Fatalf("%d restarts, %d checks", p.restarts, p.probes)
			}
			// From here on it is bad again: that takes two results of its own.
			p.during, p.up, p.result, p.probes = nil, true, publicUnreachable, 0
			for p.probes == 0 {
				p.awake(watchdogLookInterval)
			}
			p.want(t, "bad again, once", 1, 0)
			p.awake(2 * time.Minute)
			p.want(t, "bad again, twice", 2, 1)
		})
	}
}

func TestNothingHappensWithoutAWayToTell(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.up = false // certificate not there yet, no network, or node offline
	p.awake(3 * time.Hour)
	p.want(t, "not ready", 0, 0)
	p.up = true
	p.awake(publicSteady)
	p.want(t, "just ready", 0, 0)

	p = newPublicPhone(restartsFile(t))
	p.result = publicUnknown // the name does not resolve, or no relay answers
	p.awake(24 * time.Hour)
	if p.restarts != 0 || p.rebinds != 0 || p.probes < 90 || p.probes > 96 {
		t.Fatalf("unknown all day: %d restarts, %d rebinds, %d checks", p.restarts, p.rebinds, p.probes)
	}

	p = newPublicPhone(restartsFile(t))
	for range 200 { // on the move: another network every two minutes
		p.awake(2 * time.Minute)
		p.net++
	}
	p.want(t, "no steady network", 0, 0)
	p.awake(publicSteady)
	p.want(t, "steady for too short a time", 0, 0)
	p.awake(time.Minute)
	p.want(t, "steady", 1, 0)
}

func TestRestartWaitsForTheRunningRequest(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.busy = true
	p.awake(publicCheckEvery + 10*time.Minute)
	if p.restarts != 0 || p.probes < 8 || p.probes > 11 {
		t.Fatalf("during a request: %d restarts, %d checks", p.restarts, p.probes)
	}
	p.busy = false
	p.awake(65 * time.Second)
	if p.restarts != 1 {
		t.Fatal("no restart after the request")
	}
	if _, err := os.Stat(p.pause.path); err != nil {
		t.Fatal(err)
	}
}

func TestOwnersCheckOnlyDelaysTheNextOne(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.result = publicYielded
	p.awake(publicCheckEvery + 30*time.Second)
	p.want(t, "the owner checks", 1, 0)
	p.result = publicUnreachable
	p.awake(time.Minute)
	p.want(t, "a minute later", 2, 0)
	p.awake(time.Minute)
	p.want(t, "and confirmed", 3, 1)
}

// A fault on Tailscale's side: every restart is a new process that knows of
// the earlier ones from the file alone.
func TestRestartsForThePublicPathGetRarer(t *testing.T) {
	path := restartsFile(t)
	at := time.Unix(1_800_000_000, 0)
	var restarts []time.Duration
	run := func(until time.Duration) {
		start := time.Unix(1_800_000_000, 0)
		for at.Sub(start) < until {
			p := newPublicPhone(path)
			p.clock.t = at
			for p.restarts == 0 && p.clock.t.Sub(start) < until {
				p.awake(watchdogLookInterval)
			}
			at = p.clock.t
			if p.restarts == 1 {
				restarts = append(restarts, at.Sub(start))
			}
		}
	}
	run(48 * time.Hour)
	if len(restarts) < 8 || len(restarts) > 10 {
		t.Fatalf("%d restarts in two days: %v", len(restarts), restarts)
	}
	for i := 1; i < len(restarts); i++ {
		pause := publicRestartPauses[min(i, len(publicRestartPauses))-1]
		if gap := restarts[i] - restarts[i-1]; gap < pause || gap > pause+20*time.Minute {
			t.Errorf("restart %d came %v after the one before, want %v", i+1, gap, pause)
		}
	}
	if fi, err := os.Stat(path); err != nil || runtime.GOOS != "windows" && fi.Mode().Perm() != 0600 {
		t.Fatalf("%v %v", fi, err)
	}

	// It works again: the next fault starts from the beginning.
	p := newPublicPhone(path)
	p.clock.t = at
	p.result = publicReached
	p.awake(publicCheckEvery + 10*time.Second)
	if _, err := os.Stat(path); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("still noted after a good result: %v", err)
	}
	p.result = publicUnreachable
	p.awake(publicCheckEvery + 90*time.Second)
	if p.restarts != 1 {
		t.Fatal("the first restart of a new fault had to wait")
	}
}

func TestOnlyAGoodCheckEndsThePauses(t *testing.T) {
	path := restartsFile(t)
	p := newPublicPhone(path)
	p.awake(publicCheckEvery + 90*time.Second)
	p.want(t, "the first fault", 2, 1)
	p.last = p.clock.t
	p.awake(time.Minute)
	if _, err := os.Stat(path); err != nil {
		t.Fatal("a client that came in ended the pauses")
	}
	p.result = publicReached
	p.awake(publicCheckEvery)
	if _, err := os.Stat(path); err == nil {
		t.Fatal("still noted after a good check")
	}
}

func TestRestartPauseFile(t *testing.T) {
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	path := restartsFile(t)
	for _, broken := range []string{"", "{", "null", "[]", `{"restarts":-1,"last_at":1}`, `{"restarts":3}`, `{"restarts":"3","last_at":1800000000000}`} {
		if err := os.WriteFile(path, []byte(broken), 0600); err != nil {
			t.Fatal(err)
		}
		if p := loadRestartPause(path, clock.now); p.last != (funnelRestarts{}) || !p.begin() {
			t.Errorf("%q does not count as none", broken)
		}
	}
	// Set back, the clock says nothing about the pause: it starts again, and
	// does not last until the old time comes round.
	if !loadRestartPause(restartsFile(t), clock.now).begin() {
		t.Fatal("the first restart had to wait")
	}
	clock.t = clock.t.AddDate(-5, 0, 0)
	if loadRestartPause(path, clock.now).begin() {
		t.Fatal("no pause after the clock was set back")
	}
	clock.t = clock.t.Add(publicRestartPauses[0] - time.Second)
	if loadRestartPause(path, clock.now).begin() {
		t.Fatal("the pause was cut short")
	}
	clock.t = clock.t.Add(time.Second)
	if !loadRestartPause(path, clock.now).begin() {
		t.Fatal("waiting for a time years away")
	}
	// What cannot be noted would be repeated without a pause.
	p := loadRestartPause(filepath.Join(t.TempDir(), "missing", funnelRestartsFile), clock.now)
	if p.begin() {
		t.Fatal("a restart nothing remembers")
	}
}

func TestEveryPublicAddressIsTried(t *testing.T) {
	addrs := []netip.Addr{netip.MustParseAddr("203.0.113.1"), netip.MustParseAddr("203.0.113.2"), netip.MustParseAddr("2001:db8::1")}
	ok, tcp, tlsErr, httpErr, other := funnelResult{Result: "ok"}, funnelResult{Result: "tcp"}, funnelResult{Result: "tls"}, funnelResult{Result: "http"}, funnelResult{Result: "tls", foreign: true}
	for name, tc := range map[string]struct {
		results [3]funnelResult
		want    publicResult
	}{
		"all good":                     {[3]funnelResult{ok, ok, ok}, publicReached},
		"one relay down":               {[3]funnelResult{tlsErr, ok, tcp}, publicReached},
		"only the last one works":      {[3]funnelResult{tlsErr, httpErr, ok}, publicReached},
		"nothing takes the connection": {[3]funnelResult{tcp, tcp, tcp}, publicUnknown},
		"no IPv6, handshakes fail":     {[3]funnelResult{tlsErr, tlsErr, tcp}, publicUnreachable},
		"one relay answers, badly":     {[3]funnelResult{tcp, tlsErr, tcp}, publicUnreachable},
		"no valid answer":              {[3]funnelResult{httpErr, tcp, tcp}, publicUnreachable},
		"a captive portal":             {[3]funnelResult{other, other, tcp}, publicUnknown},
		"a portal for some":            {[3]funnelResult{tlsErr, other, tlsErr}, publicUnknown},
	} {
		var asked atomic.Int32
		got := probeEveryAddress(t.Context(), func(context.Context) ([]netip.Addr, error) { return addrs, nil },
			func(ctx context.Context, ip netip.Addr) funnelResult {
				asked.Add(1)
				for i, a := range addrs {
					if a == ip {
						if tc.results[i].Result == "ok" {
							time.Sleep(20 * time.Millisecond) // the bad ones come first
						}
						return tc.results[i]
					}
				}
				return ok
			})
		if got != tc.want || asked.Load() != 3 {
			t.Errorf("%s: %v after %d addresses, want %v", name, got, asked.Load(), tc.want)
		}
	}
	never := func(context.Context, netip.Addr) funnelResult { t.Error("checked without an address"); return ok }
	if got := probeEveryAddress(t.Context(), func(context.Context) ([]netip.Addr, error) { return nil, errors.New("no such host") }, never); got != publicUnknown {
		t.Errorf("lookup failed: %v", got)
	}
	if got := probeEveryAddress(t.Context(), func(context.Context) ([]netip.Addr, error) { return nil, nil }, never); got != publicUnknown {
		t.Errorf("no address: %v", got)
	}
}

// Somebody else's answer is told from a relay that hangs up.
func TestForeignAnswersAreKnown(t *testing.T) {
	stranger := httptest.NewTLSServer(http.NotFoundHandler())
	defer stranger.Close()
	plain := httptest.NewServer(http.NotFoundHandler())
	defer plain.Close()
	relay, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer relay.Close()
	go func() {
		for {
			c, err := relay.Accept()
			if err != nil {
				return
			}
			io.ReadFull(c, make([]byte, 100))
			c.Close()
		}
	}()
	for addr, foreign := range map[string]bool{stranger.Listener.Addr().String(): true, plain.Listener.Addr().String(): true, relay.Addr().String(): false} {
		if got := checkFunnel(t.Context(), &http.Transport{}, "https://"+addr+"/health"); got.Result != "tls" || got.foreign != foreign {
			t.Errorf("%+v, want foreign=%v", got, foreign)
		}
	}
}

func TestChecksOfThePublicPathTakeTurns(t *testing.T) {
	app, _, _ := newTestApp(t)
	app.funnelMode, app.publicBase = true, "https://node.invalid.ts.net"
	app.transport.Store(&transportStats{})

	// Another check is running: the watchdog's does not start.
	app.probing.Lock()
	if got := app.probePublicPath(t.Context()); got != publicYielded {
		t.Fatalf("beside another check: %v", got)
	}
	app.probing.Unlock()
	app.checkingFunnel.Store(true)
	if got := app.probePublicPath(t.Context()); got != publicYielded {
		t.Fatalf("the owner's check was about to start: %v", got)
	}
	app.checkingFunnel.Store(false)

	// The watchdog's is running: the owner's ends it and is made all the same.
	ctx, cancel := context.WithCancel(t.Context())
	app.probing.Lock()
	app.stopProbing.Store(&cancel)
	go func() {
		<-ctx.Done()
		app.stopProbing.Store(nil)
		app.probing.Unlock()
	}()
	old := net.DefaultResolver
	net.DefaultResolver = &net.Resolver{PreferGo: true, Dial: func(context.Context, string, string) (net.Conn, error) { return nil, errors.New("no network") }}
	defer func() { net.DefaultResolver = old }()
	status, out := control(t, newControlServer(t, app), "secret", "POST", "/control/funnel-check", `{}`)
	if status != http.StatusOK || out["result"] != "dns" || len(out) != 4 {
		t.Fatalf("the owner's check: %d %v", status, out)
	}
	if ctx.Err() == nil {
		t.Fatal("the watchdog's check was not ended")
	}
}

func TestPublicCheckWatchesTheRightThings(t *testing.T) {
	app, clock, _ := newTestApp(t)
	var ready atomic.Bool
	stats := &transportStats{}
	reasons := []string{}
	w := newTSWatchdog(clock.now, app.net.isOnline, nil, nil, func(reason string) { reasons = append(reasons, reason) })
	make := func() *publicCheck { return newPublicCheck(app, w, stats, &ready, restartsFile(t)) }
	app.publicBase = "https://node.test.ts.net"
	if make() != nil {
		t.Fatal("a public check in Tailnet Only mode")
	}
	app.funnelMode = true
	p := make()
	status := func(state string, online bool) {
		w.observeStatus(t.Context(), &ipnstate.Status{BackendState: state, Self: &ipnstate.PeerStatus{Online: online}}, nil)
	}
	expect := func(want bool, what string) {
		t.Helper()
		if _, ok := p.usable(); ok != want {
			t.Errorf("%s: usable=%v", what, ok)
		}
	}
	ready.Store(true)
	expect(false, "no status yet")
	status("Running", true)
	expect(true, "all is up")
	ready.Store(false)
	expect(false, "no certificate yet")
	ready.Store(true)
	status("Running", false)
	expect(false, "node offline")
	status("NeedsLogin", true)
	expect(false, "signed out")
	status("Running", true)
	before, _ := p.usable()
	app.net.applyUpdate(t.Context(), "wlan0=192.0.2.7/24", "wlan0", "", true, "")
	after, ok := p.usable()
	app.net.applyUpdate(t.Context(), "wlan0=192.0.2.7/24", "wlan0", "", true, "")
	if same, _ := p.usable(); !ok || before == after || same != after {
		t.Errorf("network %d, %d after a change, %d without one", before, after, same)
	}
	app.net.applyUpdate(t.Context(), "", "", "", false, "")
	expect(false, "phone without network")

	stats.serving.Store(2)
	app.eventStreams.Store(2)
	if p.serving() {
		t.Error("event streams count as requests")
	}
	stats.serving.Store(3)
	if !p.serving() {
		t.Error("a request beside event streams is not seen")
	}
	p.restart("once")
	p.restart("twice")
	if len(reasons) != 1 || reasons[0] != "once" {
		t.Errorf("restarts: %q", reasons)
	}
}

// funnelListener hands out connections the way tsnet does for the Funnel.
type funnelListener struct{ net.Listener }

func (l funnelListener) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if err != nil {
		return nil, err
	}
	return &ipn.FunnelConn{Conn: c}, nil
}

// A device of the tailnet says nothing about the way in from outside. The
// requests of both count while they run.
func TestOnlyTheFunnelProvesTheWayFromOutside(t *testing.T) {
	seed := httptest.NewTLSServer(http.NotFoundHandler())
	defer seed.Close()
	for _, funnel := range []bool{false, true} {
		raw, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		inner := net.Listener(raw)
		if funnel {
			inner = funnelListener{raw}
		}
		public := limitListener(tls.NewListener(inner, funnelTLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) {
			return &seed.TLS.Certificates[0], nil
		})), 2)
		var serving atomic.Int32
		srv := newPublicServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { serving.Store(public.stats.serving.Load()) }))
		go srv.Serve(public)
		resp, err := seed.Client().Get("https://" + raw.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		srv.Close()
		if serving.Load() != 1 {
			t.Errorf("%d requests running during one", serving.Load())
		}
		if got := !public.stats.lastOutside().IsZero(); got != funnel || public.stats.lastContact().IsZero() {
			t.Errorf("through the Funnel %v, from outside %v", funnel, got)
		}
	}
}

func TestPausedServerStillAnswersTheCheck(t *testing.T) {
	app, _, _ := newTestApp(t)
	client, base, _ := testTransport(t, app, true)
	app.setPaused(true)
	if got := checkFunnel(t.Context(), client.Transport, base+"/health"); got.Result != "ok" {
		t.Fatalf("paused: %+v", got)
	}
}

func TestWatchdogRunsThePublicCheck(t *testing.T) {
	w := newTSWatchdog(nil, nil, nil, nil, nil)
	looked := make(chan struct{}, 1)
	w.public = &publicCheck{now: time.Now, usable: func() (uint64, bool) {
		select {
		case looked <- struct{}{}:
		default:
		}
		return 0, false
	}}
	w.lookEvery = time.Millisecond
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	go w.run(ctx, &local.Client{Dial: func(context.Context, string, string) (net.Conn, error) { return nil, errors.New("no node") }}, time.Hour)
	select {
	case <-looked:
	case <-time.After(5 * time.Second):
		t.Fatal("the watchdog never looks")
	}
}

// The phone's own check fails for a reason of its own (a VPN app, a network
// that cuts the phone's way to its own name) while clients from outside get
// through now and then. Their coming in must not bring back the short pauses:
// the restarts have to get rarer all the same.
func TestClientsFromOutsideDoNotBringBackTheRestarts(t *testing.T) {
	path := restartsFile(t)
	start := time.Unix(1_800_000_000, 0)
	at, restarts := start, 0
	for at.Sub(start) < 24*time.Hour {
		p := newPublicPhone(path) // a new process after each restart
		p.clock.t = at
		for p.restarts == 0 && p.clock.t.Sub(start) < 24*time.Hour {
			p.awake(watchdogLookInterval)
			if since := p.clock.t.Sub(start); since%time.Hour == 0 {
				p.last = p.clock.t // a client comes in every hour
			}
		}
		at = p.clock.t
		restarts += p.restarts
	}
	if restarts > 6 {
		t.Fatalf("%d restarts in a day although clients got through every hour", restarts)
	}
}

// The relay led to this phone, and the TLS handshake failed here, because the
// certificate could not be had. To register anew does not help against that.
func TestAFaultOnThePhoneItselfDoesNotRestart(t *testing.T) {
	seed := httptest.NewTLSServer(http.NotFoundHandler())
	defer seed.Close()
	raw, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	public := limitListener(tls.NewListener(funnelListener{raw}, funnelTLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) {
		return nil, errors.New("no certificate")
	})), 2)
	srv := newPublicServer(http.NotFoundHandler())
	go srv.Serve(public)
	defer srv.Close()

	app, _, _ := newTestApp(t)
	app.funnelMode, app.publicBase = true, "https://node.test.ts.net"
	restarts := 0
	w := newTSWatchdog(nil, nil, nil, nil, func(string) { restarts++ })
	p := newPublicCheck(app, w, &public.stats, new(atomic.Bool), restartsFile(t))
	p.usable = func() (uint64, bool) { return 1, true }
	probes := 0
	p.probe = func(ctx context.Context) publicResult {
		return probeEveryAddress(ctx,
			func(context.Context) ([]netip.Addr, error) {
				return []netip.Addr{netip.MustParseAddr("192.0.2.1")}, nil
			},
			func(ctx context.Context, _ netip.Addr) funnelResult {
				probes++
				got := checkFunnel(ctx, seed.Client().Transport, "https://"+raw.Addr().String()+"/health")
				if got.Result != "tls" {
					t.Errorf("the check says %+v", got)
				}
				return got
			})
	}
	p.look(t.Context())
	for range 4 {
		p.steady, p.checked = time.Now().Add(-time.Hour), time.Now().Add(-time.Hour)
		p.look(t.Context())
	}
	if probes != 4 || restarts != 0 {
		t.Fatalf("%d checks, %d restarts", probes, restarts)
	}
}

// An agent makes one call after the other on the connection it has. A restart
// between two of them would cut it off, so it has to wait for a pause; but a
// client that never makes one cannot keep all the others out for good.
func TestRestartWaitsForAPauseInTheWork(t *testing.T) {
	app, _, _ := newTestApp(t)
	app.funnelMode, app.publicBase = true, "https://node.test.ts.net"
	stats := &transportStats{}
	restarts := 0
	w := newTSWatchdog(nil, nil, nil, nil, func(string) { restarts++ })
	p := newPublicCheck(app, w, stats, new(atomic.Bool), restartsFile(t))
	p.usable = func() (uint64, bool) { return 1, true }
	p.probe = func(context.Context) publicResult { return publicUnreachable }
	p.look(t.Context())
	check := func() {
		p.steady, p.checked = time.Now().Add(-time.Hour), time.Now().Add(-time.Hour)
		p.look(t.Context())
	}
	for range 10 {
		stats.request(true, 2, true, false)
		check()
	}
	if restarts != 0 {
		t.Fatal("restarted between two calls")
	}
	for range 30 {
		stats.request(true, 2, true, false)
		check()
	}
	if restarts != 1 {
		t.Fatalf("%d restarts although nobody else can come in", restarts)
	}
}

// Where the phone's own check can never succeed (an app that takes every
// connection on the phone, a network that blocks the relays by name) nothing
// but a rare look may remain of it.
func TestNoRebindsWhileNoRestartMayHappen(t *testing.T) {
	p := newPublicPhone(restartsFile(t))
	p.awake(48 * time.Hour)
	if p.restarts > 10 || p.rebinds > p.restarts+1 || p.probes > 48*4+2*p.restarts {
		t.Fatalf("in two days: %d restarts, %d rebinds, %d checks", p.restarts, p.rebinds, p.probes)
	}
}

func TestCheckAsksAFewAddressesOnly(t *testing.T) {
	var asked atomic.Int32
	got := probeEveryAddress(t.Context(),
		func(context.Context) ([]netip.Addr, error) { return make([]netip.Addr, 4000), nil }, // a hostile DNS server
		func(context.Context, netip.Addr) funnelResult {
			asked.Add(1)
			return funnelResult{Result: "tcp"}
		})
	if got != publicUnknown || asked.Load() != maxPublicAddresses {
		t.Fatalf("%v after %d addresses", got, asked.Load())
	}
}
