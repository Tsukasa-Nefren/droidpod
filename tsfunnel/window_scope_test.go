package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

var (
	ctxAlpha = withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Alpha", Scope: scopeFull})
	ctxBeta  = withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Beta", Scope: scopeFull})
)

// splitPhone answers same_window for a split screen: com.a (window 51, with the
// page 53) on the left, com.b (window 52, with the dialog 60) on the right.
func splitPhone(req bridgeRequest) any {
	if req.Action != "same_window" {
		return nil
	}
	part := func(ref any) string {
		w, _ := ref.(map[string]any)
		for _, name := range []any{w["id"], w["slot"], w["package"]} {
			switch name {
			case float64(51), float64(53), "left", "com.a":
				return "left"
			case float64(52), float64(60), "right", "floating", "com.b":
				return "right"
			}
		}
		return ""
	}
	own := part(req.Params["window"])
	if own == "" {
		m := map[string]any{"outcome": outcomeNotSent, "error_code": "window_not_found", "error": "No window matches the requested window.",
			"windows": []any{map[string]any{"id": 51, "slot": "left"}}}
		if fmt.Sprint(req.Params["window"]) == "map[package:com.hidden]" {
			m["hint"] = "Close the shade."
		}
		return m
	}
	same := []any{}
	for _, o := range req.Params["others"].([]any) {
		p := part(o)
		same = append(same, p == "" || p == own)
	}
	return map[string]any{"same": same, "id": map[string]int{"left": 51, "right": 52}[own]}
}

func newSplitApp(t *testing.T, answer func(req bridgeRequest) any) (*App, *scriptBridge, *fakeClock) {
	t.Helper()
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if answer != nil {
			if out := answer(req); out != nil {
				return out
			}
		}
		if req.Action == "release" {
			return map[string]any{"released": true}
		}
		return splitPhone(req)
	})
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	app.now = clock.now
	return app, b, clock
}

func mustCall(t *testing.T, app *App, ctx context.Context, tool string, args map[string]any) map[string]any {
	t.Helper()
	text, isErr := callTool(t, app, ctx, tool, args)
	if isErr {
		t.Fatalf("%s %v: %s", tool, args, text)
	}
	return decode(t, text)
}

func mustBeBusy(t *testing.T, app *App, ctx context.Context, tool string, args map[string]any) map[string]any {
	t.Helper()
	text, isErr := callTool(t, app, ctx, tool, args)
	m := decode(t, text)
	if !isErr || m["error_code"] != "busy" {
		t.Fatalf("%s %v should be busy: %s", tool, args, text)
	}
	return m
}

// The phone waits 5 s for the client's own app when that hangs, longer than it has for the question.
func TestAHangingAppIsNoBrokenBridge(t *testing.T) {
	var hangs atomic.Bool
	app, _, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action != "same_window" || !hangs.Load() {
			return nil
		}
		time.Sleep(sameWindowBudget + 500*time.Millisecond)
		return map[string]any{"error_code": "app_slow", "error": "An app on the screen does not answer."}
	})
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "B", "window": "com.b"})
	hangs.Store(true)
	text, isErr := callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "A", "window": "com.a"})
	m := decode(t, text)
	if !isErr || m["error_code"] != "app_slow" || m["outcome"] != outcomeNotSent || m["hint"] != appSlowHint {
		t.Fatalf("got %s", text)
	}
}

func TestScriptStepsStayOutOfAnotherClientsWindow(t *testing.T) {
	app, b, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	steps := []string{
		`type("LEAK", {window: "right"})`, `type("LEAK", {window: 52, target: {hint: "Name"}})`, `key("enter", {window: "right"})`, `key("dpad_down")`, `readList({window: "com.b"})`, `globalAction("home")`,
		`openApp("Shop")`, `openUrl("https://example.com")`, `click({text: "Bravo", window: "right"})`,
		`click({text: "Bravo", window: 52})`, `read({window: "com.b"})`,
	}
	for _, step := range steps {
		// Caught, the script goes on in its own window.
		text, isErr := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "timeout_ms": 5000,
			"code": `var e1; try { ` + step + `; } catch (e) { e1 = {code: e.code, outcome: e.outcome, ms: e.result.retry_after_ms}; } click("Play"); return e1;`})
		out := decode(t, text)
		got, _ := out["result"].(map[string]any)
		if isErr || got["code"] != "busy" || got["ms"] != float64(120_000) {
			t.Errorf("%s with the lock of another client on that window = %s", step, text)
		}
		if !strings.HasPrefix(step, "read(") && got["outcome"] != outcomeNotSent {
			t.Errorf("%s: outcome = %v, want not_sent", step, got["outcome"])
		}
	}
	for i, action := range b.list() {
		if action != "same_window" && (action != "click" || b.params[i]["window"] != "left") {
			t.Errorf("%s %v reached the phone", action, b.params[i])
		}
	}

	// Uncaught, the script says how long to wait.
	text, isErr := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `globalAction("home")`})
	if m := decode(t, text); !isErr || m["error_code"] != "busy" || m["outcome"] != outcomeNotSent || m["retry_after_ms"] != float64(120_000) {
		t.Errorf("uncaught = %s", text)
	}
	// Text without a window goes to the script's own.
	mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `type("mine"); readList();`})
	for i, action := range b.list() {
		if (action == "type" || action == "read_list") && b.params[i]["window"] != "left" {
			t.Errorf("%s went to %v", action, b.params[i]["window"])
		}
	}
	// The other window's name is no way around it for the lock's owner either way.
	mustCall(t, app, ctxBeta, "phone_script", map[string]any{"window": "right", "code": `click("Bravo")`})
}

func TestScriptStepHoldsTheRestOfTheScreenOnlyWhileItRuns(t *testing.T) {
	var app *App
	var during map[string]any
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "global_action" {
			during = mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
		}
		return nil
	})
	text, isErr := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left",
		"code": `click({text: "Bravo", window: "right"}); globalAction("home"); return click("Play").outcome;`})
	if isErr || decode(t, text)["result"] != outcomeSent {
		t.Fatalf("nobody else is there: %s", text)
	}
	if during["in_flight"] != true || during["retry_after_ms"] != float64(stepRetryMs) {
		t.Errorf("busy during the step = %v, want a short wait", during)
	}
	if n := b.count("click"); n != 2 {
		t.Errorf("clicks = %d, want 2", n)
	}
	// Only the script's own window stays with it.
	locks := mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "status"})["locks"].([]any)
	if len(locks) != 1 || locks[0].(map[string]any)["scope"] != "window left" {
		t.Errorf("leases after the script = %v", locks)
	}
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})

	// A lease the client had before the step keeps its own end.
	lease := newScreenLease((&fakeClock{t: time.Unix(1_800_000_000, 0)}).now)
	alpha := rpcCaller{ClientID: "client_a"}
	end, _, _ := lease.acquire(alpha, "phone_get_tree", screenRead)
	end()
	endStep, _, _ := lease.acquireScope(alpha, "phone_script", screenControl, "", true, nil)
	endStep(true)
	if snap := lease.snapshot(""); snap == nil || snap.InFlight || *snap.ExpiresInMs != screenLeaseReadTTL.Milliseconds() {
		t.Errorf("lease after a step = %+v", snap)
	}
}

func TestFailedWindowScriptShowsOnlyItsWindow(t *testing.T) {
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "get_tree" {
			return map[string]any{"screen": map[string]any{"package": "com.a", "tree": "[1] Button \"Play\""}}
		}
		return nil
	})
	text, _ := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `click("Play"); throw Error("stop");`})
	if sum, _ := decode(t, text)["screen_summary"].(string); !strings.Contains(sum, "Play") {
		t.Fatalf("no screen: %s", text)
	}
	if last := b.params[len(b.params)-1]; last["window"] != "left" {
		t.Errorf("the screen after the failure was read with %v", last)
	}
}

func TestEqualWindowNamesAreOneScope(t *testing.T) {
	for want, spellings := range map[string][]any{
		"window left":       {"left", " left ", map[string]any{"slot": "left"}, map[string]any{"slot": " left"}},
		"window id 7":       {7, int64(7), float64(7), json.Number("7"), json.Number("7.0"), json.Number("70e-1"), map[string]any{"id": json.Number("7")}, map[string]any{"id": 7, "slot": "left"}},
		"window com.x":      {"com.x", map[string]any{"package": "com.x"}},
		"window left com.x": {map[string]any{"package": "com.x", "slot": "left"}},
	} {
		for _, w := range spellings {
			if got := windowScope(w); got != want {
				t.Errorf("windowScope(%#v) = %q, want %q", w, got, want)
			}
		}
		if got := windowScope(scopeWindow(want)); got != want {
			t.Errorf("the reference of %q names %q", want, got)
		}
	}
	if got := scopeFromArgs(nil) + scopeFromArgs(map[string]any{"text": "OK"}); got != "" {
		t.Errorf("scope without a window = %q", got)
	}
	for _, c := range []struct {
		a, b  string
		apart bool
	}{
		{"left", "right", true}, {"top", "bottom", true}, {"left", "top_right", true}, {"top_right", "bottom_right", true},
		{"left", "top_left", false}, {"right", "top_right", false}, {"left", "top", false}, {"left", "full", false}, {"floating", "right", false},
	} {
		if got := slotsApart(windowScope(c.a), windowScope(c.b)); got != c.apart {
			t.Errorf("slotsApart(%s, %s) = %v", c.a, c.b, got)
		}
	}
	if slotsApart("window id 7", "window id 8") || slotsApart("window com.a", "window com.b") {
		t.Error("only the phone can tell ids and packages apart")
	}
}

// Waiting is no use against a client that keeps working in its own window, so busy says that naming one helps.
func TestBusyNamesTheWindowInUse(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "right"})
	for tool, args := range map[string]map[string]any{"phone_get_tree": {}, "phone_click": {"text": "Alpha"}, "phone_script": {"code": "return 1"}} {
		m := mustBeBusy(t, app, ctxAlpha, tool, args)
		if hint, _ := m["hint"].(string); m["busy_scope"] != "window right" || !strings.Contains(hint, "name the one you work in") {
			t.Errorf("%s = %v", tool, m)
		}
	}
	m := mustBeBusy(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Bravo", "window": "right"})
	if hint, _ := m["hint"].(string); m["busy_scope"] != "window right" || !strings.Contains(hint, "Wait briefly") {
		t.Errorf("the same window = %v", m)
	}
	mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Alpha", "window": "left"})
	m = mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `try { globalAction("home") } catch (e) { return [e.code, e.hint] }`})
	if got := fmt.Sprint(m["result"]); !strings.Contains(got, "needs the whole screen") {
		t.Errorf("a step of a script = %v", m)
	}
	app, _, _ = newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo"})
	if m := mustBeBusy(t, app, ctxAlpha, "phone_get_tree", map[string]any{"window": "left"}); m["busy_scope"] != nil {
		t.Errorf("the whole screen is in use: %v", m)
	}
}

func TestLockHoldsUnderEveryNameOfTheWindow(t *testing.T) {
	app, b, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	names := []any{"right", map[string]any{"slot": "right"}, float64(52), map[string]any{"id": float64(52)}, "com.b",
		float64(60), "floating"}
	for _, name := range names {
		if m := mustBeBusy(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Bravo", "window": name}); m["busy_by"] != "Beta" || m["outcome"] != outcomeNotSent {
			t.Errorf("click in %v = %v", name, m)
		}
		mustBeBusy(t, app, ctxAlpha, "phone_get_tree", map[string]any{"window": name})
		mustBeBusy(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": name})
		mustBeBusy(t, app, ctxAlpha, "phone_script", map[string]any{"code": "return 1", "window": name})
	}
	if n := b.count("click") + b.count("get_tree"); n != 0 {
		t.Errorf("%d calls got through the lock", n)
	}
	// The other half is free under all of its names, also for a lock.
	for _, name := range []any{"left", float64(51), "com.a"} {
		mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Alpha", "window": name})
	}
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.a"})
	mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "Alpha", "window": float64(51)})
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": float64(52)})

	// What the phone says about the caller's own window is the answer.
	text, isErr := callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "com.gone"})
	m := decode(t, text)
	if !isErr || m["error_code"] != "window_not_found" || m["outcome"] != outcomeNotSent || m["windows"] == nil || m["hint"] != pickWindowHint {
		t.Errorf("a window that is not there = %s", text)
	}

	text, _ = callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "com.hidden"})
	if m := decode(t, text); m["error_code"] != "window_not_found" || m["hint"] != "Close the shade." {
		t.Errorf("a window under the shade = %s", text)
	}

	// The owner finds and frees its lock under an equal spelling.
	if m := mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "status", "window": map[string]any{"slot": "right"}}); m["held"] == nil {
		t.Errorf("status = %v", m)
	}
	if m := mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "release", "window": float64(52)}); m["released"] != false ||
		fmt.Sprint(m["your_locks"]) != "[window right]" {
		t.Errorf("release under another name = %v", m)
	}
	if m := mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "release", "window": map[string]any{"slot": "right"}}); m["released"] != true {
		t.Errorf("release = %v", m)
	}
}

// Whoever names a window that is not there holds nothing, or the other half of the screen would wait for it.
func TestAMissingWindowIsNotHeld(t *testing.T) {
	missing := func(code string) map[string]any {
		return map[string]any{"error_code": code, "error": "No window matches the requested window."}
	}
	var closed atomic.Bool
	app, _, clock := newSplitApp(t, func(req bridgeRequest) any {
		if closed.Load() {
			return missing("window_not_found")
		}
		switch req.Params["window"] {
		case "com.closed":
			return missing("window_not_found")
		case "com.twice":
			return missing("ambiguous_window")
		}
		return nil
	})
	calls := []struct {
		tool string
		args map[string]any
	}{
		{"phone_click", map[string]any{"text": "OK"}},
		{"phone_type", map[string]any{"text": "OK"}},
		{"phone_get_tree", map[string]any{}},
		{"phone_screenshot", map[string]any{}},
		{"phone_script", map[string]any{"code": `try { click("OK"); } catch (e) {} return 1;`}},
		{"phone_script", map[string]any{"code": `click("OK")`}},
	}
	for _, c := range calls {
		for _, w := range []string{"com.closed", "com.twice"} {
			c.args["window"] = w
			callTool(t, app, ctxAlpha, c.tool, c.args)
			if held := app.lease.locksSnapshot("client_b"); len(held) != 0 {
				t.Errorf("%s in %s left a hold: %v", c.tool, w, held)
			}
			mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
			mustCall(t, app, ctxBeta, "phone_release", nil)
		}
	}
	// A hold from before keeps its end, and is not renewed.
	mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
	clock.t = clock.t.Add(20 * time.Second)
	closed.Store(true)
	callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
	if held := app.lease.locksSnapshot(""); len(held) != 1 || held[0]["expires_in_ms"] != int64(10_000) {
		t.Errorf("the earlier hold = %v", held)
	}
}

func TestLockNeedsAWindowThatIsThere(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	text, isErr := callTool(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.gone"})
	m := decode(t, text)
	if !isErr || m["error_code"] != "window_not_found" || m["outcome"] != outcomeNotSent || m["windows"] == nil {
		t.Errorf("lock on a window that is not there = %s", text)
	}
	if held := app.lease.locksSnapshot("client_a"); len(held) != 0 {
		t.Errorf("held %v", held)
	}
	// It can be renewed while the app shows a dialog in place of the window.
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": float64(51)})
	app.localRPCURL = "http://127.0.0.1:1/rpc"
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": float64(51)})
	// A phone that does not answer is no reason to refuse.
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "release", "window": float64(51)})
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
}

func TestBusySaysHowLongForAllThatIsHeld(t *testing.T) {
	// Beta holds the right half with a lock about to end and with the lease of a call just made.
	app, _, clock := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right", "ttl_ms": float64(5000)})
	clock.t = clock.t.Add(4900 * time.Millisecond)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	for range 20 {
		if m := mustBeBusy(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "right"}); m["retry_after_ms"] != float64(30_000) {
			t.Fatalf("busy = %v", m)
		}
	}
	clock.t = clock.t.Add(30 * time.Second)
	mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "right"})
}

func TestReleaseNamesTheLocksThatStay(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": float64(51)})
	if m := mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "release", "window": float64(51)}); m["released"] != true ||
		fmt.Sprint(m["your_locks"]) != "[window left]" {
		t.Errorf("release = %v", m)
	}
	if m := mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "release", "window": "left"}); m["released"] != true || m["your_locks"] != nil {
		t.Errorf("release = %v", m)
	}
}

func TestDismissAdSaysThatAnotherClientHoldsTheWindow(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	text, isErr := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `return dismissAd({window: "right"})`})
	if m := decode(t, text); !isErr || m["error_code"] != "busy" {
		t.Errorf("dismissAd in a locked window = %s", text)
	}
}

func TestReturnedScreenshotShowsTheWindowOfTheAction(t *testing.T) {
	app, b, _ := newSplitApp(t, nil)
	for _, window := range []any{nil, "left"} {
		args := map[string]any{"text": "OK", "return_screenshot": true}
		if window != nil {
			args["window"] = window
		}
		callTool(t, app, ctxAlpha, "phone_click", args)
		list := b.list()
		if last := len(list) - 1; list[last] != "screenshot" || b.params[last]["window"] != window {
			t.Errorf("window %v: %s %v", window, list[last], b.params[last])
		}
	}
}

// An input can close the window it names: a menu, a dialog, a page. Then the picture is of the window its app has
// there now, by the phone's word or, without settling, by its list of windows. Another client's is not shown.
func TestReturnedScreenshotShowsWhereTheActionLed(t *testing.T) {
	win := func(id int, pkg string, bounds ...int) map[string]any {
		return map[string]any{"id": id, "type": "app", "slot": "left", "package": pkg, "bounds": bounds}
	}
	menu, page, full := win(51, "com.a", 700, 70, 1060, 320), win(53, "com.a", 0, 0, 1067, 1856), win(60, "com.a", 0, 0, 2160, 1856)
	other := win(52, "com.b", 1093, 0, 2160, 1856)
	sent := func(more map[string]any) map[string]any {
		m := map[string]any{"outcome": "sent"}
		mergeInto(m, more)
		return m
	}
	tree := func(w any) map[string]any { return map[string]any{"tree": "", "window": w} }
	list := func(ws ...any) []any { return ws }
	for _, tc := range []struct {
		name   string
		answer map[string]any
		lists  [][]any // of the phone, each time the picture fails; the last one stays
		beside bool
		want   any  // the window in the picture, nil for the full screen, "none" without a picture
		named  bool // the answer names that window
	}{
		{"the tree tells", sent(map[string]any{"window_gone": true, "screen": tree(page)}), [][]any{list(page, other)}, true, 53, false},
		{"no tree was asked for", sent(map[string]any{"window_gone": true, "window": page}), [][]any{list(page, other)}, true, 53, true},
		{"the menu closed after the answer", sent(map[string]any{"window": menu}), [][]any{list(page, other)}, true, 53, true},
		{"and the next page takes its time", sent(map[string]any{"window": menu}), [][]any{list(other), list(page, other)}, true, 53, true},
		{"the same with a tree", sent(map[string]any{"screen": tree(menu)}), [][]any{list(page, other)}, true, 53, false},
		{"its app has a window where nobody is", sent(map[string]any{"window_gone": true, "window": full}), [][]any{list(full)}, false, 60, true},
		{"another client works in that one", sent(map[string]any{"window_gone": true, "window": full}), [][]any{list(full)}, true, "none", false},
		{"which only the list shows", sent(map[string]any{"window": menu}), [][]any{list(full)}, true, "none", false},
		{"nothing is there", sent(map[string]any{"window_gone": true}), [][]any{list(other)}, false, nil, false},
		{"nothing comes", sent(map[string]any{"window": menu}), [][]any{list(other)}, false, nil, false},
		{"and another client works beside", sent(map[string]any{"window_gone": true}), [][]any{list(other)}, true, "none", false},
		{"nothing comes beside another client", sent(map[string]any{"window": menu}), [][]any{list(other)}, true, "none", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			failed := 0
			app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
				switch {
				case req.Action == "click":
					return tc.answer
				case req.Action != "screenshot":
					return nil
				}
				if w, _ := req.Params["window"].(map[string]any); w["id"] == float64(51) {
					failed++
					return map[string]any{"error_code": "window_not_found", "outcome": outcomeNotSent, "error": "gone",
						"windows": tc.lists[min(failed, len(tc.lists))-1]}
				}
				return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
			})
			if tc.beside {
				mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
			}
			text, isErr := callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": map[string]any{"id": 51}, "return_screenshot": true})
			line, _, _ := strings.Cut(text, "\n") // the tree follows as text
			m := decode(t, line)
			if isErr || m["outcome"] != "sent" || (m["screenshot_error"] != nil) != (tc.want == "none") {
				t.Fatal(text)
			}
			if named, _ := m["window"].(map[string]any); (named != nil) != tc.named || tc.named && fmt.Sprint(named["id"]) != fmt.Sprint(tc.want) {
				t.Errorf("named %v: %s", named, text)
			}
			if tc.answer["screen"] == nil && m["window_gone"] != true {
				t.Errorf("the window is gone: %s", text)
			}
			if tc.want == "none" {
				if n := b.count("screenshot"); n != failed || m["screenshot_error"] != "window_not_found" {
					t.Errorf("%d pictures, %d failed: %s", n, failed, text)
				}
			} else if last := b.params[len(b.params)-1]; tc.want == nil && last["window"] != nil ||
				tc.want != nil && fmt.Sprint(last["window"]) != fmt.Sprint(map[string]any{"id": tc.want}) {
				t.Errorf("the picture shows %v, want %v", last["window"], tc.want)
			}
			if tc.beside {
				mustCall(t, app, ctxBeta, "phone_type", map[string]any{"text": "OK", "window": "right"}) // the whole screen is not kept
			}
		})
	}
}

// Right after an input a half of the screen can be empty, or its window close while the picture is taken. A name that
// answers again is not gone.
func TestReturnedScreenshotWaitsForTheWindowThatFollows(t *testing.T) {
	win := func(id int, bounds ...int) map[string]any {
		return map[string]any{"id": id, "type": "app", "slot": "left", "package": "com.a", "bounds": bounds}
	}
	menu, page := win(51, 700, 70, 1060, 320), win(53, 0, 0, 1067, 1856)
	fail := func(code string, ws ...any) any {
		return map[string]any{"outcome": outcomeNotSent, "error_code": code, "error": "no", "windows": ws}
	}
	const missing, stale = "window_not_found", "stale_screenshot"
	for _, tc := range []struct {
		name   string
		window any
		answer map[string]any // of the click
		fails  []any          // of the pictures, before one succeeds
		gone   bool
	}{
		{"the half fills again", "left", map[string]any{"window_gone": true}, nil, false},
		{"with the next page", "left", map[string]any{"window_gone": true, "window": page}, nil, false},
		{"after another page came and went", "left", map[string]any{"window": menu}, []any{fail(missing, page), fail(missing), fail(missing)}, false},
		{"it closed during the picture", map[string]any{"id": 51}, map[string]any{"window": menu}, []any{fail(stale), fail(missing, page)}, true},
		{"the next one too", map[string]any{"id": 51}, map[string]any{"window": menu}, []any{fail(missing, page), fail(stale), fail(missing, page)}, true},
		{"the half stays empty for a while", map[string]any{"id": 51}, map[string]any{"window": menu},
			[]any{fail(missing), fail(missing), fail(missing), fail(missing), fail(missing, page)}, true},
		{"nothing is known of the window", "left", map[string]any{"window_gone": true, "window_changed": true, "app_changed": true, "windows": []any{}},
			[]any{fail(missing)}, false},
		{"nor of the next", "left", map[string]any{"window_gone": true, "window_changed": true, "windows": []any{}}, []any{fail(missing), fail(missing)}, false},
		{"for a while", "com.a", map[string]any{"window_gone": true, "window_changed": true, "windows": []any{}},
			[]any{fail(missing), fail(missing), fail(missing), fail(missing)}, false},
	} {
		shots := 0
		app, _, _ := newSplitApp(t, func(req bridgeRequest) any {
			switch {
			case req.Action == "click":
				tc.answer["outcome"] = "sent"
				return tc.answer
			case req.Action != "screenshot":
				return nil
			}
			if shots++; shots <= len(tc.fails) {
				return tc.fails[shots-1]
			}
			return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
		})
		mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
		text, _ := callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": tc.window, "return_screenshot": true, "return_tree": false})
		m := decode(t, text)
		if m["screenshot"] == nil || (m["window_gone"] == true) != tc.gone || (m["window"] != nil) != tc.gone || (m["hint"] != nil) != tc.gone ||
			m["windows"] != nil || m["app_changed"] != nil && !tc.gone || m["window_changed"] != nil && !tc.gone {
			t.Errorf("%s: %s", tc.name, text)
		}
	}
}

// The answer stays as it was when the picture is of the window that was named, and when the phone was paused meanwhile.
func TestReturnedScreenshotOfTheNamedWindowSaysNoMore(t *testing.T) {
	var app *App
	pause := false
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "click":
			app.paused.Store(pause)
			return map[string]any{"outcome": "sent", "window": map[string]any{"id": 51, "slot": "left", "package": "com.a", "bounds": []int{0, 0, 10, 10}}}
		case "screenshot":
			return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
		}
		return nil
	})
	args := map[string]any{"text": "OK", "window": "left", "return_screenshot": true, "return_tree": false}
	for _, pause = range []bool{false, true} {
		text, _ := callTool(t, app, ctxAlpha, "phone_click", args)
		if m := decode(t, text); m["window"] != nil || m["window_gone"] != nil || (m["screenshot"] != nil) == pause {
			t.Errorf("paused %v: %s", pause, text)
		}
	}
}

// A window that is gone or ambiguous could be any: the phone answers same.
func TestHeldWindowThePhoneCannotPlaceKeepsOthersOut(t *testing.T) {
	app, _, clock := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "com.gone"})
	mustBeBusy(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
	clock.t = clock.t.Add(screenLeaseControlTTL)
	mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})

	// Without an answer from the phone nothing is sent.
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	app.localRPCURL = "http://127.0.0.1:1/rpc"
	text, isErr := callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": float64(51)})
	if m := decode(t, text); !isErr || m["error_code"] != "bridge_unreachable" || m["outcome"] != outcomeNotSent {
		t.Errorf("without the phone = %s", text)
	}
}

func TestPhoneIsAskedAboutWindowsOnlyWhenOthersHoldThem(t *testing.T) {
	app, b, _ := newSplitApp(t, nil)
	for _, name := range []any{"left", float64(51), "com.a"} {
		mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": name})
	}
	mustCall(t, app, ctxAlpha, "phone_release", nil)
	for range 2 {
		mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
		mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	}
	mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": map[string]any{"slot": "left"}})
	if n := b.count("same_window"); n != 0 {
		t.Errorf("the phone was asked %d times", n)
	}
	// For the whole screen it is asked once whether the window that Alpha has is still there.
	mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK"})
	if n := b.count("same_window"); n != 1 {
		t.Errorf("the phone was asked %d times about the whole screen", n)
	}
}

// Beta has a lock on the right half. Then com.a fills the screen: what Beta
// locked is no longer there, and keeps nobody from using the phone.
func TestLockOnAWindowThatIsGoneDoesNotHoldTheScreen(t *testing.T) {
	gone, silent := false, false
	var during func()
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action != "same_window" {
			if during != nil {
				during()
			}
			return nil
		}
		if silent {
			return map[string]any{"outcome": outcomeUnknown, "error_code": "internal", "error": "none"}
		}
		if req.Params["window"] == nil {
			answer := []any{}
			for range req.Params["others"].([]any) {
				answer = append(answer, gone)
			}
			return map[string]any{"gone": answer}
		}
		if w, _ := req.Params["window"].(map[string]any); gone && w["package"] == "com.b" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "window_not_found", "error": "none"}
		}
		return nil
	})
	inB := map[string]any{"text": "Bravo", "window": "com.b"}
	back := map[string]any{"action": "back"}
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "com.b", "ttl_ms": 600000})
	whole := []struct {
		tool string
		args map[string]any
	}{{"phone_global_action", back}, {"phone_open_app", map[string]any{"app": "Shop"}}, {"phone_open_url", map[string]any{"url": "https://example.com"}},
		{"phone_clipboard", map[string]any{"action": "read"}}, {"phone_get_tree", nil}, {"phone_script", map[string]any{"code": `globalAction("back")`}}}
	for _, c := range whole {
		mustBeBusy(t, app, ctxAlpha, c.tool, c.args)
	}
	gone = true
	for _, c := range whole {
		mustCall(t, app, ctxAlpha, c.tool, c.args)
	}
	silent = true
	mustBeBusy(t, app, ctxAlpha, "phone_global_action", back)
	silent = false
	// Two locks for one place would not add up.
	mustBeBusy(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire"})

	// Beta's window is back: it is Beta's at once, not Alpha's for as long as a call holds the screen after it.
	mustCall(t, app, ctxAlpha, "phone_global_action", back)
	gone = false
	mustCall(t, app, ctxBeta, "phone_click", inB)
	mustBeBusy(t, app, ctxAlpha, "phone_global_action", back)

	// A call of Beta that still runs keeps the screen, wherever its window went.
	during = func() {
		during, gone = nil, true
		mustBeBusy(t, app, ctxAlpha, "phone_global_action", back)
	}
	n := b.count("global_action")
	mustCall(t, app, ctxBeta, "phone_click", inB)
	if during != nil || b.count("global_action") != n {
		t.Errorf("a call in the middle of Beta's: %v", b.list())
	}

	// Without a lock, what Beta just did in the window that is gone holds nothing either.
	mustCall(t, app, ctxBeta, "phone_release", nil)
	gone = false
	mustCall(t, app, ctxBeta, "phone_click", inB)
	mustBeBusy(t, app, ctxAlpha, "phone_global_action", back)
	gone = true
	mustCall(t, app, ctxAlpha, "phone_open_app", map[string]any{"app": "Shop"})
}

func TestWindowLockGivesUpTheWholeScreen(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxAlpha, "phone_open_app", map[string]any{"app": "Shop"})
	mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "left"})

	// A call that still runs keeps it.
	lease := newScreenLease((&fakeClock{t: time.Unix(1_800_000_000, 0)}).now)
	alpha := rpcCaller{ClientID: "client_a"}
	end, _, _ := lease.acquire(alpha, "phone_open_app", screenControl)
	if _, c := lease.acquireSessionLock(alpha, "window left", "", 0, nil); c != nil {
		t.Fatalf("lock = %+v", c)
	}
	if snap := lease.snapshot("client_a"); snap == nil || !snap.InFlight {
		t.Errorf("the running call lost the screen: %+v", snap)
	}
	end()
}

func TestOwnLockIsNotAnotherClients(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire"})
	m := mustBeBusy(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
	if m["error"] != "You already hold a phone lock on the whole screen; release it first." || m["busy_by"] != nil || m["retry_after_ms"] != nil {
		t.Errorf("own whole-screen lock in the way = %v", m)
	}
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "release"})
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
	m = mustBeBusy(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire"})
	if m["error"] != "You already hold a phone lock on window left; release it first." {
		t.Errorf("own window lock in the way = %v", m)
	}
}

// A client that goes while the phone is asked about a window gets no lock: nobody would give it up again.
func TestAClientThatGoesMeanwhileGetsNoLock(t *testing.T) {
	for says, stop := range map[string]func(app *App, cancel context.CancelFunc){
		"revoked":           func(app *App, _ context.CancelFunc) { app.revokeClient("client_a") },
		"request_cancelled": func(_ *App, cancel context.CancelFunc) { cancel() },
	} {
		var app *App
		ctx, cancel := context.WithCancel(ctxAlpha)
		app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
			if req.Action == "same_window" && req.CallerID == "client_a" {
				stop(app, cancel)
			}
			return nil
		})
		run, untrack := app.trackRun(ctx, "client_a")
		text, _ := callTool(t, app, run, "phone_lock", map[string]any{"action": "acquire", "window": "left", "ttl_ms": 600000})
		if m := decode(t, text); m["error_code"] != says || m["outcome"] != outcomeNotSent {
			t.Errorf("%s: %s", says, text)
		}
		if h := held(app, "client_a"); h != "" {
			t.Errorf("%s: it holds %s", says, h)
		}
		mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "left"})
		untrack()
		cancel()
	}
}

// Whatever a call takes in the moment its client is revoked goes back at once, but a client whose token was only
// replaced keeps what it has.
func TestARevokeInTheMomentACallTakesTheScreen(t *testing.T) {
	for name, tc := range map[string]struct {
		stop func(app *App, cancel context.CancelFunc)
		kept string
	}{
		"revoked":                  {func(app *App, _ context.CancelFunc) { app.revokeClient("client_a") }, ""},
		"revoked after it hung up": {func(app *App, cancel context.CancelFunc) { cancel(); app.revokeClient("client_a") }, ""},
		"all revoked":              {func(app *App, _ context.CancelFunc) { app.revokeAll() }, ""},
		"hung up with an old token": {func(app *App, cancel context.CancelFunc) {
			delete(app.state.Tokens, tokenHash("tok_client_a"))
			cancel()
		}, "window left 30000"},
		"nothing happened meanwhile": {func(*App, context.CancelFunc) {}, "window left 30000"},
	} {
		app, _, _ := newSplitApp(t, nil)
		caller := rpcCaller{ClientID: "client_a", Scope: scopeFull, TokenHash: tokenHash(seedToken(app, "client_a", "Alpha", scopeFull)), AuthGen: app.authGen.Load()}
		ctx, cancel := context.WithCancel(context.Background())
		ctx, untrack := app.trackRun(ctx, "client_a")
		conflict, err := app.settleScope(ctx, caller, "window left", time.Time{}, func(apart map[string]bool) *leaseConflict {
			tc.stop(app, cancel)
			end, _, c := app.lease.acquireScope(caller, "phone_click", screenControl, "window left", false, apart)
			end(true)
			return c
		})
		var pe *phoneError
		if errors.As(err, &pe) != (tc.kept == "") || pe != nil && (pe.Code != "revoked" || pe.Outcome != outcomeNotSent) || conflict != nil {
			t.Errorf("%s: %v %v", name, conflict, err)
		}
		if h := held(app, "client_a"); h != tc.kept {
			t.Errorf("%s: it holds %q, want %q", name, h, tc.kept)
		}
		untrack()
		cancel()
	}
}

func TestReleaseDoesNotMindOtherClients(t *testing.T) {
	var app *App
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "release" {
			// Beta starts and ends a call while Alpha's release is on its way.
			mustCall(t, app, ctxBeta, "phone_wait", map[string]any{"text": "OK", "window": "right"})
		}
		return nil
	})
	mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
	if m := mustCall(t, app, ctxAlpha, "phone_release", nil); m["released"] != true {
		t.Errorf("release = %v", m)
	}
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "left"})
}
