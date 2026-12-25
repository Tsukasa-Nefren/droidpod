package main

import (
	"context"
	"encoding/json"
	"log"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync/atomic"
	"time"
)

const (
	// publicCheckEvery is how long nobody may have come in from outside before
	// the phone looks for itself. Awake time, like all of these.
	publicCheckEvery = 15 * time.Minute
	// publicCheckAgain is the time to the check that confirms a bad result.
	publicCheckAgain = time.Minute
	// publicSteady is how long the network and the node must have been up
	// without a change. A node that lost its way to the coordination server,
	// behind a captive portal for example, still counts as online for up to
	// two minutes.
	publicSteady = 3 * time.Minute
	// publicQuiet is how long no client may have asked for anything before a
	// restart, so that it does not come between two calls of an agent at work
	// on the connection it has. publicPatience is how many checks, a minute
	// apart, that may put it off: nobody else can connect meanwhile.
	publicQuiet    = 2 * time.Minute
	publicPatience = 30
	// maxPublicAddresses is far above what the name of a phone resolves to; the
	// DNS server of a foreign network could name any number.
	maxPublicAddresses = 16
	// funnelRestartsFile is next to the state file. A reset of the Tailscale
	// node deletes it, as it should: a new node starts from the beginning.
	funnelRestartsFile = "funnel-restarts.json"
)

// publicRestartPauses are the times between two restarts for the public path.
// When the fault is on Tailscale's side a restart does not help, and must not
// cost more than one every six hours.
var publicRestartPauses = []time.Duration{15 * time.Minute, time.Hour, 6 * time.Hour}

type publicResult int

const (
	publicUnknown     publicResult = iota // nothing can be said
	publicReached                         // one address led to this phone
	publicUnreachable                     // the relays answer, but none leads here
	publicYielded                         // the owner's own check took its turn
)

// publicCheck notices when the phone can no longer be reached from outside
// although its node is online. Tailscale's side can lose the registration for
// the Funnel; what repairs that is a new one, which a restart makes.
type publicCheck struct {
	now     func() time.Time
	asleep  func() time.Duration
	usable  func() (network uint64, ok bool)   // network differs after a network change
	outside func() time.Time                   // the last TLS handshake from outside
	probe   func(context.Context) publicResult // one check of every address
	arrived func() time.Time                   // the last ClientHello from outside
	contact func() time.Time                   // the last request of a client
	serving func() bool                        // a request other than an event stream
	rebind  func(context.Context)
	restart func(reason string)
	pause   *restartPause

	network uint64
	steady  time.Time // usable since, on this network; zero while it is not
	checked time.Time // the end of the last check, or the last proof without one
	failed  int       // bad results in a row
	again   bool      // the next check is due in a minute
}

// newPublicCheck returns nil when there is no public path to check.
func newPublicCheck(a *App, w *tsWatchdog, stats *transportStats, ready *atomic.Bool, path string) *publicCheck {
	if !a.funnelMode || !strings.HasSuffix(hostOnly(a.publicBase), ".ts.net") {
		return nil
	}
	return &publicCheck{
		now:     w.now,
		asleep:  w.asleep,
		usable:  func() (uint64, bool) { return a.net.changes.Load(), ready.Load() && w.serving() },
		outside: stats.lastOutside,
		probe:   a.probePublicPath,
		arrived: stats.lastArrival,
		contact: stats.lastContact,
		serving: func() bool { return stats.serving.Load() > a.eventStreams.Load() },
		rebind: func(ctx context.Context) {
			if w.rebind != nil {
				rctx, cancel := context.WithTimeout(ctx, 15*time.Second)
				_, _ = w.rebind(rctx, "public_check")
				cancel()
			}
		},
		restart: w.restartOnce,
		pause:   loadRestartPause(path, w.now),
	}
}

func (p *publicCheck) run(ctx context.Context, every time.Duration) {
	ticker := time.NewTicker(every)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			p.look(ctx)
		}
	}
}

func (p *publicCheck) look(ctx context.Context) {
	now := p.now()
	network, ok := p.usable()
	if !ok || p.steady.IsZero() || network != p.network {
		p.network, p.failed, p.again = network, 0, false
		p.steady = time.Time{}
		if ok {
			p.steady = now
			if p.checked.IsZero() {
				p.checked = now
			}
		}
		return
	}
	if at := p.outside(); at.After(p.checked) {
		// A client that came in puts off the next check, but does not end the
		// pauses between restarts: where the phone's own check fails for a
		// reason of its own, every such client would bring back the short ones.
		p.checked = at
		p.failed, p.again = 0, false
	}
	wait := publicCheckEvery
	if p.again {
		wait = publicCheckAgain
	}
	if now.Sub(p.checked) < wait || now.Sub(p.steady) < publicSteady {
		return
	}

	slept, began := p.asleep(), p.now()
	result := p.probe(ctx)
	p.checked, p.again = p.now(), false
	if result == publicUnreachable {
		// A check that the phone slept through, or during which the network
		// went away, fails for that reason. And when a relay did lead somebody
		// here meanwhile, the fault is on the phone, such as a certificate that
		// cannot be had: to register anew does not help against that.
		if after, ok := p.usable(); !ok || after != network || p.asleep() != slept || !p.arrived().Before(began) {
			result = publicUnknown
		}
	}
	switch result {
	case publicReached:
		p.reached()
	case publicUnknown:
		p.failed = 0
	case publicYielded:
		p.again = true
	case publicUnreachable:
		if p.pause.waiting() {
			p.failed = 0 // nothing can follow from a second look
			return
		}
		p.failed++
		if p.failed == 1 {
			// A dead relay connection can be the reason too, and that takes no restart.
			p.again = true
			p.rebind(ctx)
			return
		}
		if p.serving() || p.failed < publicPatience && p.now().Sub(p.contact()) < publicQuiet {
			p.again = true // a tailnet device, or a client on a connection it still has
			return
		}
		p.failed = 0
		if p.pause.begin() {
			p.restart("not reachable from outside")
		}
	}
}

func (p *publicCheck) reached() {
	p.failed, p.again = 0, false
	p.pause.clear()
}

// probePublicPath asks for /health at every public address of this phone.
func (a *App) probePublicPath(ctx context.Context) publicResult {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	if !a.probing.TryLock() {
		return publicYielded
	}
	defer a.probing.Unlock()
	a.stopProbing.Store(&cancel)
	defer a.stopProbing.Store(nil)
	if a.checkingFunnel.Load() { // it came between the two lines above
		return publicYielded
	}
	result := probeEveryAddress(ctx,
		func(ctx context.Context) ([]netip.Addr, error) {
			return net.DefaultResolver.LookupNetIP(ctx, "ip", hostOnly(a.publicBase))
		},
		func(ctx context.Context, ip netip.Addr) funnelResult {
			tr, target := a.funnelProbe(ip)
			return checkFunnel(ctx, tr, target)
		})
	if ctx.Err() != nil {
		return publicYielded
	}
	return result
}

// probeEveryAddress checks all addresses at once: one relay can be down while
// its neighbour works. Only a relay that takes the connection and then does
// not lead to this phone says something; no answer at all can be the network
// the phone is in.
func probeEveryAddress(ctx context.Context, lookup func(context.Context) ([]netip.Addr, error), check func(context.Context, netip.Addr) funnelResult) publicResult {
	lctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	ips, err := lookup(lctx)
	cancel()
	if err != nil {
		return publicUnknown
	}
	ips = ips[:min(len(ips), maxPublicAddresses)]
	ctx, cancel = context.WithCancel(ctx)
	defer cancel()
	results := make(chan funnelResult, len(ips))
	for _, ip := range ips {
		go func() { results <- check(ctx, ip) }()
	}
	verdict, foreign := publicUnknown, false
	for range ips {
		switch r := <-results; {
		case r.Result == "ok":
			return publicReached
		case r.foreign:
			foreign = true
		case r.Result == "tls" || r.Result == "http":
			verdict = publicUnreachable
		}
	}
	if foreign {
		return publicUnknown
	}
	return verdict
}

// restartPause remembers, across processes, when the last restart for the
// public path was and how many there have been since it last worked.
type restartPause struct {
	path string
	now  func() time.Time
	last funnelRestarts
}

type funnelRestarts struct {
	Count int   `json:"restarts"`
	At    int64 `json:"last_at"` // Unix milliseconds
}

// loadRestartPause takes a file that is missing or makes no sense for none.
func loadRestartPause(path string, now func() time.Time) *restartPause {
	p := &restartPause{path: path, now: now}
	raw, err := os.ReadFile(path)
	if err != nil || json.Unmarshal(raw, &p.last) != nil || p.last.Count < 0 || p.last.At <= 0 {
		p.last = funnelRestarts{}
	}
	return p
}

// waiting reports whether the last restart was too short a time ago for
// another one.
func (p *restartPause) waiting() bool {
	since := p.now().UnixMilli() - p.last.At
	return p.last.Count > 0 && since >= 0 &&
		since < publicRestartPauses[min(p.last.Count, len(publicRestartPauses))-1].Milliseconds()
}

// begin reports whether a restart may happen now, and if so has noted it. A
// restart that cannot be noted would be repeated without a pause, so it does
// not happen.
func (p *restartPause) begin() bool {
	now := p.now().UnixMilli()
	if p.last.Count > 0 && now < p.last.At {
		// The clock was set back. How much of the pause is over is not
		// known any more, so it starts again.
		_ = p.save(funnelRestarts{p.last.Count, now})
		return false
	}
	if p.waiting() {
		return false
	}
	if err := p.save(funnelRestarts{min(p.last.Count+1, len(publicRestartPauses)), now}); err != nil {
		log.Print("[Watchdog] No restart for the public path: it could not be noted")
		return false
	}
	return true
}

func (p *restartPause) save(r funnelRestarts) error {
	p.last = r
	raw, err := json.Marshal(r)
	if err != nil {
		return err
	}
	return writeFileAtomic(p.path, raw)
}

func (p *restartPause) clear() {
	if p.last == (funnelRestarts{}) {
		return
	}
	p.last = funnelRestarts{}
	_ = os.Remove(p.path)
}
