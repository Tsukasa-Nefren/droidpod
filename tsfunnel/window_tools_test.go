package main

import (
	"context"
	"strings"
	"sync"
	"testing"
	"time"
)

var (
	leftWin  = map[string]any{"window": "left"}
	rightWin = map[string]any{"window": "right"}
)

func validArgs(t *testing.T, tool string, args map[string]any) bool {
	t.Helper()
	return validateToolArgs(tool, args) == nil
}

func TestWindowArgumentValidation(t *testing.T) {
	okWindows := []any{"left", "right", "top", "bottom", "full", "floating", "com.example.app",
		float64(7), map[string]any{"id": float64(3)}, map[string]any{"slot": "right"},
		map[string]any{"package": "com.example.app"}, map[string]any{"id": float64(2), "slot": "left", "package": "a.b"}}
	for _, w := range okWindows {
		if !validArgs(t, "phone_get_tree", map[string]any{"window": w}) {
			t.Errorf("window %v should be valid", w)
		}
	}
	badWindows := []any{"", "   ", "middle", "left half", "nodot", float64(-1),
		map[string]any{}, map[string]any{"slot": "middle"}, map[string]any{"id": float64(-2)},
		map[string]any{"id": "3"}, map[string]any{"unknown": 1}, []any{"left"}, true}
	for _, w := range badWindows {
		if validArgs(t, "phone_get_tree", map[string]any{"window": w}) {
			t.Errorf("window %v should be invalid", w)
		}
	}
	if validArgs(t, "phone_get_tree", map[string]any{"window": nil}) {
		t.Error("null window should be invalid")
	}

	// coord_space "window" without a window is refused on every tool that takes it.
	for _, tool := range []string{"phone_click", "phone_scroll", "phone_drag", "phone_pinch", "phone_screenshot"} {
		args := map[string]any{"coord_space": "window"}
		switch tool {
		case "phone_click":
			args["x"], args["y"] = float64(1), float64(2)
		case "phone_scroll":
			args["x1"], args["y1"], args["x2"], args["y2"] = float64(1), float64(2), float64(3), float64(4)
		case "phone_drag":
			args["x1"], args["y1"], args["x2"], args["y2"] = float64(1), float64(2), float64(3), float64(4)
		case "phone_pinch":
			args["scale"], args["center_x"], args["center_y"] = 2.0, float64(10), float64(10)
		case "phone_screenshot":
			args["zoom"], args["center_x"], args["center_y"] = 2.0, float64(10), float64(10)
		}
		if validArgs(t, tool, args) {
			t.Errorf("%s: coord_space window without window should be invalid", tool)
		}
		args["window"] = "left"
		if !validArgs(t, tool, args) {
			t.Errorf("%s: coord_space window with window should be valid: %v", tool, validateToolArgs(tool, args))
		}
	}

	// wait: gone needs text/selector and excludes text_gone.
	if !validArgs(t, "phone_wait", map[string]any{"text": "Ad", "gone": true}) {
		t.Error("wait gone with text should be valid")
	}
	if validArgs(t, "phone_wait", map[string]any{"gone": true}) {
		t.Error("wait gone alone should be invalid")
	}
	if validArgs(t, "phone_wait", map[string]any{"text": "Ad", "text_gone": "Ad", "gone": true}) {
		t.Error("wait gone with text_gone should be invalid")
	}
	if !validArgs(t, "phone_wait", map[string]any{"text": "Ad", "text_gone": "Other"}) {
		t.Error("wait text_gone without gone should stay valid")
	}
}

func TestPixelAndOcrArgumentValidation(t *testing.T) {
	points := []any{map[string]any{"x": float64(1), "y": float64(2)}}
	region := map[string]any{"x": float64(0), "y": float64(0), "width": float64(10), "height": float64(10)}
	valid := []map[string]any{
		{"points": points},
		{"points": points, "window": "left"},
		{"region": region, "step": float64(4), "max_samples": float64(64)},
		{"region": region, "unique": true, "window": map[string]any{"slot": "right"}},
	}
	for _, a := range valid {
		if !validArgs(t, "phone_get_pixels", a) {
			t.Errorf("get_pixels %v should be valid: %v", a, validateToolArgs("phone_get_pixels", a))
		}
	}
	tooMany := make([]any, 65)
	for i := range tooMany {
		tooMany[i] = map[string]any{"x": float64(i), "y": float64(0)}
	}
	invalid := []map[string]any{
		{},
		{"points": points, "region": region},
		{"points": tooMany},
		{"points": []any{map[string]any{"x": float64(1)}}},
		{"points": []any{map[string]any{"x": float64(-1), "y": float64(0)}}},
		{"region": region, "step": float64(0)},
		{"region": region, "max_samples": float64(1025)},
		{"points": points, "unique": true},
		{"points": points, "coord_space": "window"},
		{"region": map[string]any{"x": float64(0), "y": float64(0), "width": float64(0), "height": float64(10)}},
	}
	for _, a := range invalid {
		if validArgs(t, "phone_get_pixels", a) {
			t.Errorf("get_pixels %v should be invalid", a)
		}
	}
	if !validArgs(t, "phone_ocr", map[string]any{"window": "right"}) {
		t.Error("ocr with window should be valid")
	}
	if !validArgs(t, "phone_ocr", map[string]any{"region": region, "coord_space": "screen"}) {
		t.Error("ocr region should be valid")
	}
	if validArgs(t, "phone_ocr", map[string]any{"region": region, "coord_space": "window"}) {
		t.Error("ocr coord_space window without window should be invalid")
	}
	if validArgs(t, "phone_ocr", map[string]any{"region": map[string]any{"x": float64(0)}}) {
		t.Error("ocr region without size should be invalid")
	}
}

func TestLockArgumentValidation(t *testing.T) {
	if !validArgs(t, "phone_lock", map[string]any{"action": "acquire"}) {
		t.Error("acquire should be valid")
	}
	if !validArgs(t, "phone_lock", map[string]any{"action": "acquire", "window": "left", "label": "farm-A", "ttl_ms": float64(5000)}) {
		t.Error("acquire with window/label/ttl should be valid")
	}
	if validArgs(t, "phone_lock", map[string]any{"action": "acquire", "ttl_ms": float64(500)}) {
		t.Error("ttl below 1000 should be invalid")
	}
	if validArgs(t, "phone_lock", map[string]any{"action": "release", "ttl_ms": float64(5000)}) {
		t.Error("ttl on release should be invalid")
	}
	if validArgs(t, "phone_lock", map[string]any{"action": "status", "label": "x"}) {
		t.Error("label on status should be invalid")
	}
	if validArgs(t, "phone_lock", map[string]any{"action": "hold"}) {
		t.Error("unknown action should be invalid")
	}
	if validArgs(t, "phone_lock", map[string]any{"action": "acquire", "window": "middle"}) {
		t.Error("bad window should be invalid")
	}
}

func TestWindowScopedLeasesAllowParallelWindows(t *testing.T) {
	var mu sync.Mutex
	var actions []string
	app, clock := newLeasedBridgeApp(t, func(req bridgeRequest) any {
		mu.Lock()
		actions = append(actions, req.Action)
		mu.Unlock()
		if req.Action == "status" {
			return map[string]any{"screen_on": true}
		}
		if req.Action == "get_tree" {
			return map[string]any{"format": "json", "package": "com.example", "node_count": 0, "nodes": []any{}}
		}
		return map[string]any{"outcome": "sent"}
	})
	ctxA := withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Alpha", Scope: scopeFull})
	ctxB := withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Beta", Scope: scopeFull})

	if text, isErr := callTool(t, app, ctxA, "phone_get_tree", map[string]any{"window": "left"}); isErr {
		t.Fatalf("A left tree: %s", text)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_get_tree", map[string]any{"window": "right"}); isErr {
		t.Fatalf("B right tree should be allowed beside A's left lease: %s", text)
	}
	// Same window and global scope conflict with A's window lease.
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "left", "x": 1, "y": 1}); !isErr ||
		decode(t, text)["error_code"] != "busy" {
		t.Fatalf("B click in A's left window should be busy: %s", text)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_get_tree", map[string]any{}); !isErr ||
		decode(t, text)["error_code"] != "busy" {
		t.Fatalf("B unscoped should be busy while A holds left: %s", text)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "right", "x": 1, "y": 1}); isErr {
		t.Fatalf("B click in right window: %s", text)
	}

	// phone_status lists both leases with scope and mine.
	text, _ := callTool(t, app, ctxB, "phone_status", map[string]any{})
	status := decode(t, text)
	locks, _ := status["locks"].([]any)
	seenLeft, seenRight := false, false
	for _, raw := range locks {
		lk, _ := raw.(map[string]any)
		switch lk["scope"] {
		case "window s:left":
			seenLeft = true
			if lk["mine"] != false || lk["owner"] != "Alpha" {
				t.Errorf("left lock entry: %v", lk)
			}
		case "window s:right":
			seenRight = true
			if lk["mine"] != true || lk["owner"] != "Beta" {
				t.Errorf("right lock entry: %v", lk)
			}
		}
	}
	if !seenLeft || !seenRight {
		t.Fatalf("locks = %v, want both window leases", locks)
	}
	clock.t = clock.t.Add(screenLeaseReadTTL + time.Second)
	if text, isErr := callTool(t, app, ctxB, "phone_get_tree", map[string]any{}); isErr {
		t.Fatalf("after leases expire a global call should work: %s", text)
	}
}

func TestPhoneLockSessionLock(t *testing.T) {
	app, clock := newLeasedBridgeApp(t, func(req bridgeRequest) any {
		if req.Action == "status" {
			return map[string]any{"screen_on": true}
		}
		if req.Action == "release" {
			return map[string]any{"released": true}
		}
		return map[string]any{"outcome": "sent"}
	})
	ctxA := withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Alpha", Scope: scopeFull})
	ctxB := withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Beta", Scope: scopeFull})

	text, isErr := callTool(t, app, ctxA, "phone_lock",
		map[string]any{"action": "acquire", "window": "left", "label": "farm-A", "ttl_ms": float64(5000)})
	if isErr {
		t.Fatalf("acquire: %s", text)
	}
	acq := decode(t, text)
	if acq["locked"] != true || acq["scope"] != "window s:left" || acq["label"] != "farm-A" {
		t.Fatalf("acquire result = %v", acq)
	}

	// B is blocked in left (and globally), free in right.
	busyText, busyErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "left", "x": 1, "y": 1})
	if !busyErr || decode(t, busyText)["error_code"] != "busy" {
		t.Fatalf("B click left under A's lock should be busy: %s", busyText)
	}
	if msg, _ := decode(t, busyText)["error"].(string); !strings.Contains(msg, "phone lock") {
		t.Errorf("busy error should mention the lock: %q", msg)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "right", "x": 1, "y": 1}); isErr {
		t.Fatalf("B click right should work: %s", text)
	}
	if text, isErr := callTool(t, app, ctxA, "phone_click", map[string]any{"window": "left", "x": 1, "y": 1}); isErr {
		t.Fatalf("A click in its own locked window: %s", text)
	}
	// Same client renews its lock.
	if text, isErr := callTool(t, app, ctxA, "phone_lock",
		map[string]any{"action": "acquire", "window": "left", "ttl_ms": float64(10000)}); isErr {
		t.Fatalf("renew: %s", text)
	}
	// B's status lists the lock, not as mine.
	stText, _ := callTool(t, app, ctxB, "phone_lock", map[string]any{"action": "status", "window": "left"})
	st := decode(t, stText)
	if st["scope"] != "window s:left" || st["held"] != nil {
		t.Errorf("B lock status = %v", st)
	}
	stA, _ := callTool(t, app, ctxA, "phone_lock", map[string]any{"action": "status", "window": "left"})
	held, _ := decode(t, stA)["held"].(map[string]any)
	if held == nil || held["label"] != "farm-A" || held["kind"] != "session" || held["mine"] != true {
		t.Errorf("A lock status = %s", stA)
	}

	// Releasing the lock hands the window back; the last call's 30 s lease is
	// given up separately (phone_release), as usual.
	relText, _ := callTool(t, app, ctxA, "phone_lock", map[string]any{"action": "release", "window": "left"})
	if decode(t, relText)["released"] != true {
		t.Fatalf("release = %s", relText)
	}
	if text, _ := callTool(t, app, ctxA, "phone_release", map[string]any{}); decode(t, text)["released"] != true {
		t.Fatalf("phone_release = %s", text)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "left", "x": 1, "y": 1}); isErr {
		t.Fatalf("B click left after release: %s", text)
	}
	if text, _ := callTool(t, app, ctxB, "phone_lock", map[string]any{"action": "release", "window": "left"}); decode(t, text)["released"] != false {
		t.Fatalf("B release without holding = %s", text)
	}

	// A global lock blocks any window until its TTL runs out. Let earlier leases expire first.
	clock.t = clock.t.Add(screenLeaseControlTTL + time.Second)
	if text, isErr := callTool(t, app, ctxA, "phone_lock", map[string]any{"action": "acquire", "ttl_ms": float64(3000)}); isErr || decode(t, text)["locked"] != true {
		t.Fatalf("global acquire: %s", text)
	}
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "right", "x": 1, "y": 1}); !isErr ||
		decode(t, text)["error_code"] != "busy" {
		t.Fatalf("B click right under A's global lock should be busy: %s", text)
	}
	clock.t = clock.t.Add(3001 * time.Millisecond)
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "right", "x": 1, "y": 1}); isErr {
		t.Fatalf("lock should expire by TTL: %s", text)
	}

	// The lock also conflicts in the other direction: a lease blocks acquire.
	callTool(t, app, ctxA, "phone_get_tree", map[string]any{"window": "left"})
	clock.t = clock.t.Add(100 * time.Millisecond)
	text, isErr = callTool(t, app, ctxB, "phone_lock", map[string]any{"action": "acquire", "window": "left", "ttl_ms": float64(2000)})
	if !isErr || decode(t, text)["error_code"] != "busy" {
		t.Fatalf("acquire while A holds the lease should be busy: %s", text)
	}
}

func TestScriptPixelHelpers(t *testing.T) {
	var mu sync.Mutex
	calls := map[int]int{}
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "get_pixels" {
			pts, _ := req.Params["points"].([]any)
			pt, _ := pts[0].(map[string]any)
			x, _ := pt["x"].(float64)
			mu.Lock()
			calls[int(x)]++
			n := calls[int(x)]
			mu.Unlock()
			r, g, bl := 0, 0, 0
			// x=11 is red at once; x=10 is black once, then red (for waitPixel).
			if int(x) == 11 || n >= 2 {
				r = 255
			}
			hex := "#000000"
			if r == 255 {
				hex = "#FF0000"
			}
			return map[string]any{"mode": "points", "colors": []any{
				map[string]any{"x": x, "y": 20, "window_x": x, "window_y": 20, "hex": hex, "r": r, "g": g, "b": bl, "a": 255},
			}}
		}
		if req.Action == "find" {
			if req.Params["text"] == "Present" {
				return map[string]any{"package": "com.example", "count": 1, "matches": []any{map[string]any{"node_id": 1001}}}
			}
			return map[string]any{"package": "com.example", "count": 0, "matches": []any{}}
		}
		if req.Action == "wait" {
			return map[string]any{"matched": true}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		var p1 = pixel(10, 20, {window: "left"});
		var mp = matchPixel(11, 20, "#FF0000", {tolerance: 2, window: "left"});
		var wp = waitPixel(10, 20, [255, 0, 0], {interval_ms: 50, timeout_ms: 2000, window: "left"});
		var ex1 = exists("Present", {window: "left"});
		var ex2 = exists("Missing", {window: "left"});
		var wg = waitGone("Gone", {window: "left", timeout_ms: 100});
		var tmo = false;
		try { waitPixel(11, 20, "#00FF00", {interval_ms: 50, timeout_ms: 100, window: "left"}); } catch (e) { tmo = e.code === "wait_timeout"; }
		return {p1: p1.hex, wx: p1.window_x, mp: mp, wp: wp.matched, gone: wp.present, ex1: ex1, ex2: ex2, wg: wg, tmo: tmo};
	`, nil)
	if out["ok"] != true {
		t.Fatalf("script = %v", out)
	}
	res := out["result"].(map[string]any)
	if res["p1"] != "#000000" || res["wx"] != float64(10) || res["mp"] != true || res["wp"] != true || res["gone"] != true ||
		res["ex1"] != true || res["ex2"] != false || res["wg"] != true || res["tmo"] != true {
		t.Fatalf("result = %v", res)
	}
	// Every call carried the window.
	for i, a := range b.list() {
		if a == "get_pixels" || a == "find" || a == "wait" {
			if b.params[i]["window"] != "left" {
				t.Errorf("%s params window = %v", a, b.params[i])
			}
		}
	}
	findCount := b.count("find")
	if findCount != 2 {
		t.Errorf("find calls = %d, want 2 (exists x2)", findCount)
	}
	if b.count("wait") != 1 {
		t.Errorf("wait calls = %d, want 1 (waitGone)", b.count("wait"))
	}
}

func TestScriptDismissAdNodeAndCorner(t *testing.T) {
	// Node path: the third candidate (desc "Close") succeeds.
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			if req.Params["desc"] == "Close" {
				return map[string]any{"outcome": outcomeSent, "method": "accessibility_action"}
			}
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `return dismissAd({window: "left"});`, nil)
	if out["ok"] != true || out["outcome"] != outcomeSent {
		t.Fatalf("script = %v", out)
	}
	res := out["result"].(map[string]any)
	if res["dismissed"] != true || res["method"] != "node" || res["attempts"] != float64(2) {
		t.Fatalf("result = %v", res)
	}
	for i, a := range b.list() {
		if a == "click" && b.params[i]["window"] != "left" {
			t.Errorf("click without window: %v", b.params[i])
		}
		if a == "click" && b.params[i]["settle"] != "fast" {
			t.Errorf("click settle = %v", b.params[i]["settle"])
		}
	}

	// Corner path: all selectors miss, read gives the window bounds, corner tap succeeds.
	app2, b2 := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			if _, hasText := req.Params["text"]; hasText {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
			}
			if _, hasDesc := req.Params["desc"]; hasDesc {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
			}
			if _, hasRegex := req.Params["text_regex"]; hasRegex {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
			}
			if _, hasID := req.Params["res_id"]; hasID {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
			}
			return map[string]any{"outcome": outcomeSent, "method": "gesture_xy"}
		}
		if req.Action == "get_tree" {
			return map[string]any{"format": "json", "package": "com.example", "node_count": 0, "nodes": []any{},
				"window": map[string]any{"id": 2, "slot": "left", "package": "com.example", "bounds": []any{0, 0, 160, 470}}}
		}
		return nil
	})
	out2 := runTestScript(t, app2, fullCaller, `return dismissAd({window: "left"});`, nil)
	res2 := out2["result"].(map[string]any)
	if out2["ok"] != true || res2["dismissed"] != true || res2["method"] != "corner" {
		t.Fatalf("corner result = %v (out=%v)", res2, out2)
	}
	foundCorner := false
	for i, a := range b2.list() {
		if a == "get_tree" && b2.params[i]["window"] != "left" {
			t.Errorf("read window = %v", b2.params[i])
		}
		if a == "click" {
			if x, ok := b2.params[i]["x"]; ok && x == float64(142) && b2.params[i]["y"] == float64(18) &&
				b2.params[i]["window"] == "left" {
				foundCorner = true
			}
		}
	}
	if !foundCorner {
		t.Errorf("corner click at window (142,18) not found; actions=%v params=%v", b2.list(), b2.params)
	}

	// allow_corner:false gives up after the selectors.
	out3 := runTestScript(t, app2, fullCaller, `return dismissAd({window: "left", allow_corner: false, max_rounds: 1});`, nil)
	res3 := out3["result"].(map[string]any)
	if out3["ok"] != true || res3["dismissed"] != false || res3["method"] != nil {
		t.Fatalf("no-corner result = %v", res3)
	}
}

func TestScriptWindowOptionFlowsIntoSteps(t *testing.T) {
	app, b := newScriptApp(t, nil)
	// Per-step window.
	out := runTestScript(t, app, fullCaller, `click({text: "Play", window: "right", return_tree: false}); return wait({text: "Done", window: "right"});`, nil)
	if out["ok"] != true || out["outcome"] != outcomeSent {
		t.Fatalf("script = %v", out)
	}
	for i, a := range b.list() {
		if a == "click" || a == "wait" {
			if b.params[i]["window"] != "right" {
				t.Errorf("%s window = %v", a, b.params[i]["window"])
			}
		}
	}
	// Top-level window becomes the default for steps that accept window, and a
	// step's own window overrides it.
	text, isErr := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script", map[string]any{
		"window":     "left",
		"timeout_ms": 5000,
		"code":       `var a = click({text: "Play", return_tree: false}); var b = click({text: "X", window: "right", return_tree: false}); var c = pixels({points: [{x: 1, y: 1}]}); return [a.outcome, b.outcome, typeof c];`,
	})
	if isErr {
		t.Fatalf("script with top window: %s", text)
	}
	res := decode(t, text)["result"].([]any)
	if res[0] != outcomeSent || res[1] != outcomeSent || res[2] != "object" {
		t.Fatalf("result = %v", res)
	}
	// The last three actions: click (window left), click (window right), pixels (window left).
	list, params := b.list(), b.params
	n := len(list)
	if list[n-3] != "click" || params[n-3]["window"] != "left" {
		t.Errorf("step window not inherited: %v %v", list[n-3], params[n-3])
	}
	if list[n-2] != "click" || params[n-2]["window"] != "right" {
		t.Errorf("step window override: %v %v", list[n-2], params[n-2])
	}
	if list[n-1] != "get_pixels" || params[n-1]["window"] != "left" {
		t.Errorf("pixels window inherits: %v %v", list[n-1], params[n-1])
	}
}
