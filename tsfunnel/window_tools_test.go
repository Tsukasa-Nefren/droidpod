package main

import (
	"context"
	"reflect"
	"regexp"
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
		"top_left", "top_right", "bottom_left", "bottom_right", map[string]any{"slot": "bottom_right"},
		float64(7), map[string]any{"id": float64(3)}, map[string]any{"slot": "right"},
		map[string]any{"package": "com.example.app"}, map[string]any{"id": float64(2), "slot": "left", "package": "a.b"}}
	for _, w := range okWindows {
		if !validArgs(t, "phone_get_tree", map[string]any{"window": w}) {
			t.Errorf("window %v should be valid", w)
		}
	}
	badWindows := []any{"", "   ", "middle", "left half", "top_middle", "left_top", "nodot", float64(-1),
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
		case "window left":
			seenLeft = true
			if lk["mine"] != false || lk["owner"] != "Alpha" {
				t.Errorf("left lock entry: %v", lk)
			}
		case "window right":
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
	if acq["locked"] != true || acq["scope"] != "window left" || acq["label"] != "farm-A" {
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
	if st["scope"] != "window left" || st["held"] != nil {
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
	if text, isErr := callTool(t, app, ctxB, "phone_open_app", map[string]any{"app": "Notes"}); isErr {
		t.Fatalf("B opens an app after release: %s", text)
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

// A dark screen has no colour to wait for: waitPixel says so at once.
func TestWaitPixelStopsOnADarkScreen(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "get_pixels" {
			return map[string]any{"error_code": "screen_off", "error": "The screen is off."}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `return waitPixel(10, 20, "#FF0000", {interval_ms: 50, timeout_ms: 2000});`, nil)
	if h, _ := out["hint"].(string); out["error_code"] != "screen_off" || !strings.Contains(h, "wake") || b.count("get_pixels") != 1 {
		t.Errorf("waitPixel with the screen off = %v after %d looks", out, b.count("get_pixels"))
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
				map[string]any{"x": x, "y": 20, "hex": hex, "r": r, "g": g, "b": bl, "a": 255},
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
		return {p1: p1.hex, px: p1.x, mp: mp, wp: wp.matched, gone: wp.present, ex1: ex1, ex2: ex2, wg: wg, tmo: tmo};
	`, nil)
	if out["ok"] != true {
		t.Fatalf("script = %v", out)
	}
	res := out["result"].(map[string]any)
	if res["p1"] != "#000000" || res["px"] != float64(10) || res["mp"] != true || res["wp"] != true || res["gone"] != true ||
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

// dismissAd presses what closes the advert: not a button of the page that the advert lies on, and it calls the advert
// gone only when what it pressed is gone.
// foundOnPhone answers a find as Selector.java does: a text or desc also finds what only contains it, unless
// something is called exactly that.
func foundOnPhone(p map[string]any, nodes []any) []any {
	exact, part := []any{}, []any{}
	for _, x := range nodes {
		n := x.(map[string]any)
		text, _ := n["text"].(string)
		desc, _ := n["desc"].(string)
		shown := []string{desc}
		if p["text"] != nil {
			shown = append(shown, text)
		}
		word, _ := p["text"].(string)
		if word == "" {
			word, _ = p["desc"].(string)
		}
		word = strings.ToLower(word)
		rx, _ := p["text_regex"].(string)
		id, _ := p["res_id"].(string)
		is, has := id != "" && id == n["res_id"], false
		for _, s := range shown {
			s = strings.ToLower(strings.TrimSpace(s))
			is = is || word != "" && s == word
			has = has || word != "" && strings.Contains(s, word)
		}
		if rx != "" {
			re := regexp.MustCompile(rx)
			is = re.MatchString(text) || re.MatchString(desc)
		}
		if is {
			exact = append(exact, x)
		} else if has {
			part = append(part, x)
		}
	}
	if len(exact) > 0 {
		return exact
	}
	return part
}

func TestScriptDismissAdNodeAndCorner(t *testing.T) {
	node := func(id int, name string, bounds ...any) map[string]any {
		return map[string]any{"node_id": id, "class": "Button", "text": "", "desc": name, "res_id": "", "clickable": true, "bounds": bounds}
	}
	form, advert, cross := node(11, "Close", 10, 20, 150, 60), node(12, "Buy now", 0, 40, 320, 470), node(13, "Close", 290, 5, 320, 35)
	hidden := map[string]any{"node_id": 14, "class": "Button", "desc": "Close", "clickable": true, "bounds": []any{}, "offscreen": true}
	for _, c := range []struct {
		name         string
		before, then []any // the nodes of the window, and those after a click
		opts         string
		clicked      []any // the node_id, or the place
		want         map[string]any
	}{
		{"the cross comes last", []any{form, advert, cross, hidden}, []any{form}, "", []any{13.0},
			map[string]any{"dismissed": true, "method": "node", "attempts": 1.0}},
		{"the cross stays", []any{form, advert, cross}, []any{form, advert, cross}, "", []any{13.0},
			map[string]any{"dismissed": false, "method": "node", "attempts": 1.0}},
		{"only the form can be closed by name", []any{form, advert}, []any{form, advert}, "", []any{302.0, 23.0},
			map[string]any{"dismissed": false, "method": "corner", "attempts": 7.0, "x": 302.0, "y": 23.0}},
		{"the corner changed something", []any{advert}, []any{form}, "", []any{302.0, 23.0},
			map[string]any{"dismissed": nil, "method": "corner", "attempts": 7.0, "x": 302.0, "y": 23.0}},
		{"no corner", []any{form, advert}, nil, ", allow_corner: false", nil,
			map[string]any{"dismissed": false, "method": nil, "attempts": 6.0}},
	} {
		now := c.before
		app, b := newScriptApp(t, func(req bridgeRequest) any {
			switch req.Action {
			case "find":
				found := foundOnPhone(req.Params, now)
				return map[string]any{"count": len(found), "matches": found}
			case "get_tree":
				return map[string]any{"format": "json", "package": "com.example", "node_count": len(now), "nodes": now,
					"window": map[string]any{"id": 2, "slot": "right", "package": "com.example", "bounds": []any{160, 5, 320, 475}}}
			case "click":
				now = c.then
				return map[string]any{"outcome": outcomeSent, "method": "accessibility_action"}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, `return dismissAd({window: "right"`+c.opts+`});`, nil)
		res, _ := out["result"].(map[string]any)
		if match, _ := res["match"].(map[string]any); (match["node_id"] == 13.0) != (c.want["method"] == "node") {
			t.Errorf("%s: match = %v", c.name, match)
		}
		delete(res, "match")
		if out["ok"] != true || !reflect.DeepEqual(res, c.want) {
			t.Errorf("%s: %v, want %v", c.name, out, c.want)
		}
		var clicked []any
		for i, a := range b.list() {
			p := b.params[i]
			if p["window"] != "right" {
				t.Errorf("%s: %s in window %v", c.name, a, p["window"])
			}
			if a != "click" {
				continue
			}
			for _, k := range []string{"node_id", "x", "y"} {
				if p[k] != nil {
					clicked = append(clicked, p[k])
				}
			}
			if p["settle"] != "fast" {
				t.Errorf("%s: settle = %v", c.name, p["settle"])
			}
		}
		if !reflect.DeepEqual(clicked, c.clicked) {
			t.Errorf("%s: clicked %v, want %v", c.name, clicked, c.clicked)
		}
		// On an ordinary dialog "Done" confirms, so it is no close button.
		for _, p := range b.params {
			if rx, _ := p["text_regex"].(string); strings.Contains(rx, "done") {
				t.Errorf("close words = %s", rx)
			}
		}
	}
}

// A control that only has a close word in its name is no advert's button, such as the close button of a browser tab.
func TestScriptDismissAdWantsTheWholeName(t *testing.T) {
	named := func(id int, text, desc, res string) map[string]any {
		return map[string]any{"node_id": id, "class": "Button", "text": text, "desc": desc, "res_id": res, "clickable": true, "bounds": []any{100, id * 40, 220, id*40 + 30}}
	}
	for _, c := range []struct {
		name  string
		nodes []any
		want  []any
	}{
		{"browser tabs", []any{named(1, "", "Close Inbox tab", ""), named(2, "", "Close Bank tab", "")}, nil},
		{"one browser tab", []any{named(1, "", "Close Inbox tab", "")}, nil},
		{"Korean settings", []any{named(1, "탭 닫기 설정", "", ""), named(2, "나중에 볼 동영상", "", "")}, nil},
		{"a link of the page", []any{named(1, "Skip to content", "", ""), named(2, "Close account", "", "")}, nil},
		{"a cross beside tabs", []any{named(1, "", "Close Inbox tab", ""), named(2, "", "CLOSE", ""), named(3, "", "Close Bank tab", "")}, []any{2.0}},
		{"named as an advert's", []any{named(1, "", "Close this ad", "")}, []any{1.0}},
		{"an advert library's", []any{named(1, "", "Interstitial close button", "")}, []any{1.0}},
		{"with a blank", []any{named(1, "Skip Ad ", "", "")}, []any{1.0}},
		{"Korean advert", []any{named(1, "", "광고 닫기", "")}, []any{1.0}},
		{"by its id", []any{named(1, "", "", "ad_close")}, []any{1.0}},
	} {
		var clicked []any
		app, _ := newScriptApp(t, func(req bridgeRequest) any {
			switch req.Action {
			case "find":
				found := foundOnPhone(req.Params, c.nodes)
				return map[string]any{"count": len(found), "matches": found}
			case "get_tree":
				return map[string]any{"format": "json", "package": "com.example", "node_count": len(c.nodes), "nodes": c.nodes}
			case "click":
				clicked = append(clicked, req.Params["node_id"])
				return map[string]any{"outcome": outcomeSent}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, `return dismissAd({allow_corner: false, max_rounds: 1});`, nil)
		if out["ok"] != true || !reflect.DeepEqual(clicked, c.want) {
			t.Errorf("%s: clicked %v, want %v: %v", c.name, clicked, c.want, out)
		}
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

// Two agents type, press keys and read lists side by side: each call needs its own window only.
func TestTypingAndListsNeedOnlyTheirWindow(t *testing.T) {
	var mu sync.Mutex
	windows := map[string]any{}
	app, _ := newLeasedBridgeApp(t, func(req bridgeRequest) any {
		mu.Lock()
		windows[req.Action] = req.Params["window"]
		mu.Unlock()
		return map[string]any{"outcome": "sent", "items": []any{}}
	})
	ctxA := withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Alpha", Scope: scopeFull})
	ctxB := withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Beta", Scope: scopeFull})
	if text, isErr := callTool(t, app, ctxB, "phone_click", map[string]any{"window": "right", "x": 1, "y": 1}); isErr {
		t.Fatalf("B click right: %s", text)
	}
	for tool, args := range map[string]map[string]any{
		"phone_type":      {"text": "hi", "window": "left"},
		"phone_key":       {"key": "backspace", "window": "left"},
		"phone_read_list": {"window": "left"},
	} {
		if text, isErr := callTool(t, app, ctxA, tool, args); isErr {
			t.Errorf("%s in A's half beside B's: %s", tool, text)
		}
		args["window"] = "right"
		if text, isErr := callTool(t, app, ctxA, tool, args); !isErr || decode(t, text)["error_code"] != "busy" {
			t.Errorf("%s in B's half should be busy: %s", tool, text)
		}
		delete(args, "window")
		if text, isErr := callTool(t, app, ctxA, tool, args); !isErr || decode(t, text)["error_code"] != "busy" {
			t.Errorf("%s without a window should be busy: %s", tool, text)
		}
	}
	if windows["type"] != "left" || windows["key"] != "left" || windows["read_list"] != "left" {
		t.Errorf("the phone was sent the windows %v", windows)
	}
	// dpad_center clicks what has the focus on the whole screen.
	if text, isErr := callTool(t, app, ctxA, "phone_key", map[string]any{"key": "dpad_center", "window": "left"}); !isErr || decode(t, text)["error_code"] != "invalid_args" {
		t.Errorf("dpad_center in a window: %s", text)
	}
}

func TestScriptWindowReachesTypeKeyAndReadList(t *testing.T) {
	app, b := newScriptApp(t, nil)
	text, isErr := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script", map[string]any{
		"window": "left", "timeout_ms": 5000, "code": `type("hi"); readList(); type("ho", {window: "right"}); key("enter"); key("tab", {window: "right"}); key("dpad_center"); key("dpad_up");`})
	if isErr {
		t.Fatalf("script: %s", text)
	}
	want := []struct {
		action string
		window any
	}{{"type", "left"}, {"read_list", "left"}, {"type", "right"}, {"key", "left"}, {"key", "right"}, {"key", nil}, {"key", nil}}
	if n := len(b.list()); n < len(want) {
		t.Fatalf("%d steps, want %d", n, len(want))
	}
	for i, a := range b.list() {
		if i < len(want) && (a != want[i].action || b.params[i]["window"] != want[i].window) {
			t.Errorf("step %d = %s in window %v, want %v", i, a, b.params[i]["window"], want[i])
		}
	}
}

// Beside another client a key stays in the script's window, and only the d-pad leaves it. The guide says the same.
func TestScriptKeysBesideAnotherClient(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	for code, busy := range map[string]bool{`key("enter")`: false, `key("backspace", {window: "left"})`: false, `key("dpad_up", {window: "left"})`: false, `key("dpad_up")`: true} {
		text, _ := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "timeout_ms": 5000, "code": code})
		if got := decode(t, text)["error_code"] == "busy"; got != busy {
			t.Errorf("%s: busy = %v, want %v: %s", code, got, busy, text)
		}
	}

	actions := map[string]string{"key": "key", "globalAction": "global_action", "openApp": "open_app", "openUrl": "open_url"}
	m := regexp.MustCompile("(?m)^- Every step that works in one window accepts .*?; (`.*?) do not").FindStringSubmatch(guideResourceText)
	if m == nil {
		t.Fatal("the guide no longer names the steps without window")
	}
	for _, name := range regexp.MustCompile("`(\\w+)`").FindAllStringSubmatch(m[1], -1) {
		if action, ok := actions[name[1]]; !ok || takesWindow(action) {
			t.Errorf("the guide says %s takes no window", name[1])
		}
	}
	if strings.Contains(guideResourceText, "(a key, opening an app") {
		t.Error("the guide says every key leaves the script's window")
	}
}

// The advice for an unknown argument fits the argument.
func TestUnknownArgumentAdvice(t *testing.T) {
	for _, c := range []struct {
		tool, key, want, not string
	}{
		{"phone_type", "hint", "inside target", "window"},
		{"phone_type", "colour", "Unknown argument for phone_type: colour.", "target"},
		{"phone_open_app", "window", "takes no window", "target"},
		{"phone_scroll", "within", "Name the list with node_id, or leave it out to scroll the largest one.", "target"},
	} {
		args := map[string]any{"text": "A", c.key: "left"}
		if c.tool == "phone_open_app" {
			args = map[string]any{"app": "Maps", c.key: "left"}
		}
		if c.tool == "phone_scroll" {
			args = map[string]any{"direction": "down", c.key: "#list"}
		}
		pe := validateToolArgs(c.tool, args)
		if pe == nil || !strings.Contains(pe.Msg, c.want) || strings.Contains(pe.Msg, c.not) {
			t.Errorf("%s with %s: %v", c.tool, c.key, pe)
		}
	}
}
