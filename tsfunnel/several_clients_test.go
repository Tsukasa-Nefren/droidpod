package main

import (
	"context"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// Two agents on one connection are one client. The second one to lock a window
// learns that the first one has it.
func TestARenewedLockNamesTheOtherLabel(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	lock := func(ctx context.Context, label string) map[string]any {
		t.Helper()
		return mustCall(t, app, ctx, "phone_lock", map[string]any{"action": "acquire", "window": "left", "label": label})
	}
	for i, step := range []struct {
		label    string
		previous any
	}{{"one", nil}, {"one", nil}, {"two", "one"}, {"two", nil}, {"", nil}, {"one", "two"}} {
		m := lock(ctxAlpha, step.label)
		if m["locked"] != true || m["mine"] != true || m["previous_label"] != step.previous || (m["renewed"] == true) != (step.previous != nil) {
			t.Errorf("acquire %d with label %q: %v", i+1, step.label, m)
		}
	}
	if m := mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "status", "window": "left"}); strings.Contains(string(compactJSON(m)), "previous_label") {
		t.Errorf("status tells it too: %v", m)
	}
	// Another client neither gets the lock nor hears of the labels.
	mustBeBusy(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "left", "label": "three"})
	mustCall(t, app, ctxAlpha, "phone_release", map[string]any{})
	if m := lock(ctxBeta, "three"); m["renewed"] != nil || m["previous_label"] != nil {
		t.Errorf("a new lock: %v", m)
	}
}

// Only a read of the clipboard takes the focus, and with it the screen.
func TestAClipboardWriteLeavesTheScreenToOthers(t *testing.T) {
	var writeTTL atomic.Int64
	writeTTL.Store(-1)
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action != "clipboard" {
			return nil
		}
		if req.Params["action"] == "write" {
			writeTTL.Store(req.LeaseTTLMs)
		}
		return map[string]any{"outcome": outcomeSent}
	})
	write, read := map[string]any{"action": "write", "text": "hello"}, map[string]any{"action": "read"}
	click := map[string]any{"text": "OK", "window": "left"}

	if m := mustCall(t, app, ctxBeta, "phone_clipboard", write); m["outcome"] != outcomeSent || writeTTL.Load() != 0 {
		t.Errorf("write: %v, lease %d ms", m, writeTTL.Load())
	}
	if locks := app.lease.locksSnapshot(""); len(locks) != 0 {
		t.Errorf("a write holds %v", locks)
	}
	mustCall(t, app, ctxAlpha, "phone_click", click)
	mustCall(t, app, ctxBeta, "phone_clipboard", write)
	mustCall(t, app, ctxAlpha, "phone_click", click)
	mustBeBusy(t, app, ctxBeta, "phone_clipboard", read)
	if n := b.count("clipboard"); n != 2 {
		t.Errorf("%d clipboard calls reached the phone, want the two writes", n)
	}

	mustCall(t, app, ctxAlpha, "phone_release", map[string]any{})
	mustCall(t, app, ctxBeta, "phone_clipboard", read)
	mustBeBusy(t, app, ctxAlpha, "phone_click", click)
}

// darkApp is a split phone whose screen went off: everything but wake answers
// screen_off until somebody wakes it.
func darkApp(t *testing.T) (app *App, b *scriptBridge, dark *atomic.Bool, wakeTTL *atomic.Int64) {
	dark, wakeTTL = new(atomic.Bool), new(atomic.Int64)
	wakeTTL.Store(-1)
	app, b, _ = newSplitApp(t, func(req bridgeRequest) any {
		switch {
		case req.Action == "global_action" && req.Params["action"] == "wake":
			wakeTTL.Store(req.LeaseTTLMs)
			dark.Store(false)
			return map[string]any{"outcome": outcomeSent, "screen_on": true}
		case dark.Load() && req.Action != "release":
			return map[string]any{"outcome": outcomeNotSent, "error_code": "screen_off", "error": "The screen is off."}
		}
		return nil
	})
	return app, b, dark, wakeTTL
}

// A lit screen is what every client needs, so no lock of another one keeps it dark.
func TestAnyClientWakesTheScreenBesideTheLocksOfOthers(t *testing.T) {
	app, b, dark, wakeTTL := darkApp(t)
	wake := map[string]any{"action": "wake"}
	click := func(window string) map[string]any { return map[string]any{"text": "OK", "window": window} }
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.a", "ttl_ms": 600000})
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "com.b", "ttl_ms": 600000})
	for _, c := range []struct {
		ctx    context.Context
		window string
	}{{ctxAlpha, "com.a"}, {ctxBeta, "com.b"}} {
		dark.Store(true)
		text, _ := callTool(t, app, c.ctx, "phone_click", click(c.window))
		if m := decode(t, text); m["error_code"] != "screen_off" || !strings.Contains(m["hint"].(string), "wake") {
			t.Errorf("a click in the dark: %s", text)
		}
		if m := mustCall(t, app, c.ctx, "phone_global_action", wake); m["outcome"] != outcomeSent || wakeTTL.Load() != 0 {
			t.Errorf("wake: %v, lease %d ms", m, wakeTTL.Load())
		}
	}
	for _, l := range app.lease.locksSnapshot("") {
		if l["scope"] == "screen" {
			t.Errorf("wake holds the whole screen: %v", l)
		}
	}
	mustCall(t, app, ctxAlpha, "phone_click", click("com.a"))
	mustCall(t, app, ctxBeta, "phone_click", click("com.b"))
	// Nothing else that needs the whole screen gets past the locks.
	n := b.count("global_action")
	for _, action := range []string{"home", "back", "lock"} {
		mustBeBusy(t, app, ctxAlpha, "phone_global_action", map[string]any{"action": action})
	}
	mustBeBusy(t, app, ctxAlpha, "phone_open_app", map[string]any{"app": "Shop"})
	mustBeBusy(t, app, ctxAlpha, "phone_click", click("com.b"))
	if b.count("global_action") != n || b.count("open_app") != 0 {
		t.Error("a refused call reached the phone")
	}
}

func TestAScriptInItsWindowWakesTheScreen(t *testing.T) {
	app, b, dark, _ := darkApp(t)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	dark.Store(true)
	m := mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `globalAction("wake"); click("Play"); return 1`})
	if m["ok"] != true || b.count("click") != 1 {
		t.Errorf("wake and click in the own half: %v", m)
	}
	text, _ := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `globalAction("home")`})
	if m := decode(t, text); m["error_code"] != "busy" || b.count("global_action") != 1 {
		t.Errorf("home beside the lock of another client: %s", text)
	}
}

// A script holds what it built, and nothing that others did in the meantime.

const (
	untilStop  = `while (!status().stop) sleep(20); return "done"`
	buildArray = `const a = []; for (let i = 0; i < 4e6; i++) a.push({i: i, s: "x" + i}); return a.length`
)

// newMemoryApp is a split phone whose status answers stop and a long text.
func newMemoryApp(t *testing.T, stop *atomic.Bool, text string) (*App, *scriptBridge) {
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "status" {
			return map[string]any{"stop": stop.Load(), "text": text}
		}
		return nil
	})
	return app, b
}

func startScript(t *testing.T, app *App, ctx context.Context, args map[string]any) <-chan map[string]any {
	out := make(chan map[string]any, 1)
	args["timeout_ms"] = 60000
	go func() {
		text, _ := callTool(t, app, ctx, "phone_script", args)
		out <- decode(t, text)
	}()
	return out
}

func waitUntil(t *testing.T, what string, done func() bool) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); !done(); time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("still waiting for %s", what)
		}
	}
}

func moreCalls(t *testing.T, b *scriptBridge, action string, n int) {
	t.Helper()
	n += b.count(action)
	waitUntil(t, action, func() bool { return b.count(action) >= n })
}

func TestAScriptIsStoppedOnlyForItsOwnMemory(t *testing.T) {
	var stop atomic.Bool
	app, b := newMemoryApp(t, &stop, "")
	small := startScript(t, app, ctxAlpha, map[string]any{"window": "left", "code": untilStop})
	moreCalls(t, b, "status", 1)

	greedy := <-startScript(t, app, ctxBeta, map[string]any{"window": "right", "code": buildArray})
	if greedy["error_code"] != "script_memory_limit" || greedy["error"] != "the script used too much memory" {
		t.Errorf("a script that builds a big array: %v", greedy)
	}
	// Whatever else the server is busy with, such as files.
	kept := make([][]byte, 0, 110)
	for range cap(kept) {
		kept = append(kept, make([]byte, 1<<20))
		time.Sleep(time.Millisecond)
	}
	moreCalls(t, b, "status", 10)
	stop.Store(true)
	if m := <-small; m["result"] != "done" {
		t.Errorf("the small script beside them: %v", m)
	}
	runtime.KeepAlive(kept)
}

func TestWhatThePhoneAnswersCountsWhenTheScriptKeepsIt(t *testing.T) {
	var stop atomic.Bool
	app, _ := newMemoryApp(t, &stop, strings.Repeat("x", 1<<20))
	m := <-startScript(t, app, ctxAlpha, map[string]any{"code": `const a = []; for (let i = 0; i < 400; i++) a.push(status()); return a.length`})
	if m["error_code"] != "script_memory_limit" {
		t.Errorf("400 answers of 1 MiB kept: %v", m)
	}
	// More than a script may hold, and no more: the race detector takes a quarter of a second for each.
	m = <-startScript(t, app, ctxAlpha, map[string]any{"code": `let n = 0; for (let i = 0; i < 110; i++) n += status().text.length; return n`})
	if m["result"] != float64(110<<20) {
		t.Errorf("the same answers, not kept: %v", m)
	}
}

// Every script below its own limit, but too much together.
func TestManyScriptsDoNotFillTheServersMemory(t *testing.T) {
	var stop atomic.Bool
	app, b := newMemoryApp(t, &stop, "")
	runtime.GC()
	const scripts = 5
	ended := make(chan map[string]any, scripts)
	for range scripts {
		clicks, before := b.count("click"), len(ended)
		// Kept in globalThis: a local that is not read again could be collected.
		out := startScript(t, app, ctxAlpha, map[string]any{"code": `globalThis.a = [];
			for (let i = 0; i < 80; i++) a.push("x".repeat(1 << 20));
			click("ready"); while (!status().stop) sleep(20); return a.length`})
		go func() { ended <- <-out }()
		// Until it holds its share, or one of them had to go.
		waitUntil(t, "a script to build up", func() bool { return b.count("click") > clicks || len(ended) > before })
	}
	waitUntil(t, "the scripts to get below the limit", func() bool {
		runtime.GC()
		heap, _ := readHeap()
		return heap <= processHeapLimit
	})
	moreCalls(t, b, "status", 20)
	stop.Store(true)
	stopped := 0
	for range scripts {
		m := <-ended
		// Or for its own share: a script's count takes in what the rest of the process allocates while it runs, so one that
		// holds 80 MiB can come out over the 96 when other tests have left work behind.
		if m["error_code"] == "script_memory_limit" {
			stopped++
		} else if m["result"] != float64(80) {
			t.Errorf("a script ended with %v", m)
		}
	}
	if stopped == 0 || stopped > 3 {
		t.Errorf("%d of %d scripts were stopped", stopped, scripts)
	}
	t.Logf("%d of %d scripts stopped", stopped, scripts)
}

func TestAShortageEndsOneScriptAtATime(t *testing.T) {
	var s memoryShortage
	now := time.Now()
	if !s.turn(now) || s.turn(now) || s.turn(now.Add(scriptShortagePause-1)) || !s.turn(now.Add(scriptShortagePause)) {
		t.Error("two scripts were stopped for one shortage")
	}
}

func TestMemoryLimit(t *testing.T) {
	const mib = 1 << 20
	for _, c := range []struct {
		own, heap uint64
		stops     bool
	}{
		{0, 40 * mib, false}, {96 * mib, 130 * mib, false}, {97 * mib, 130 * mib, true},
		{0, 1000 * mib, false}, {23 * mib, 1000 * mib, false}, {24 * mib, 288 * mib, false}, {24 * mib, 289 * mib, true},
	} {
		if got := memoryLimit(c.own, c.heap); (got != "") != c.stops {
			t.Errorf("own %d MiB of %d MiB: %q", c.own>>20, c.heap>>20, got)
		}
	}
}
