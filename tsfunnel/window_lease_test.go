package main

import (
	"context"
	"fmt"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// held is what a client holds, as "scope ms" in the order of phone_status.locks.
func held(app *App, client string) string {
	var out []string
	all := app.lease.locksSnapshot("") // a client is not told when its own lease ends
	for i, l := range app.lease.locksSnapshot(client) {
		if l["mine"] == true {
			out = append(out, fmt.Sprint(l["scope"], " ", all[i]["expires_in_ms"]))
		}
	}
	return strings.Join(out, ", ")
}

var splitArgs = map[string]any{"app": "Shop", "beside": "Maps"}

func TestGoingOnInOneWindowFreesTheOther(t *testing.T) {
	left, right := map[string]any{"window": "left"}, map[string]any{"text": "OK", "window": "right"}
	for name, goOn := range map[string]func(t *testing.T, app *App){
		"a tree":       func(t *testing.T, app *App) { mustCall(t, app, ctxAlpha, "phone_get_tree", left) },
		"a screenshot": func(t *testing.T, app *App) { callTool(t, app, ctxAlpha, "phone_screenshot", left) },
		"a click": func(t *testing.T, app *App) {
			mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
		},
		"a script": func(t *testing.T, app *App) {
			mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `click("Play"); key("enter");`})
		},
	} {
		t.Run(name, func(t *testing.T) {
			app, _, clock := newSplitApp(t, nil)
			mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
			mustBeBusy(t, app, ctxBeta, "phone_click", right)
			clock.t = clock.t.Add(5 * time.Second)
			goOn(t, app)
			// The half it works in stays as long as the screen would have, also after a mere look.
			if got := held(app, "client_a"); got != "window left 30000" {
				t.Errorf("holds %q", got)
			}
			mustCall(t, app, ctxBeta, "phone_click", right)
			mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "left"})
			// Back on the whole screen, the first client has to wait for the second.
			mustBeBusy(t, app, ctxAlpha, "phone_open_app", splitArgs)
			goOn := mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "left"})
			if goOn["outcome"] != outcomeSent {
				t.Errorf("its own window = %v", goOn)
			}
			mustCall(t, app, ctxBeta, "phone_release", nil)
			mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
			mustBeBusy(t, app, ctxBeta, "phone_click", right)
		})
	}

	// Who only looked at the whole screen keeps the window as after a look.
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxAlpha, "phone_get_tree", nil)
	mustCall(t, app, ctxAlpha, "phone_get_tree", left)
	if got := held(app, "client_a"); got != "window left 10000" {
		t.Errorf("after two looks it holds %q", got)
	}
}

// The other half is free as soon as the call for the window starts, and stays with whoever came in.
func TestAnotherClientComesInWhileTheFirstGoesOn(t *testing.T) {
	var app *App
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "wait" {
			mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
			mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "left"})
			mustBeBusy(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK"})
		}
		return nil
	})
	mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
	mustCall(t, app, ctxAlpha, "phone_wait", map[string]any{"text": "OK", "window": "left"})
	if got := held(app, "client_a") + " / " + held(app, "client_b"); got != "window left 30000 / window right 30000" {
		t.Errorf("they hold %s", got)
	}
	if m := mustBeBusy(t, app, ctxAlpha, "phone_global_action", map[string]any{"action": "back"}); m["busy_scope"] != "window right" {
		t.Errorf("the whole screen = %v", m)
	}
}

func TestWholeScreenStaysWhileItIsUsed(t *testing.T) {
	left, right := map[string]any{"window": "left"}, map[string]any{"text": "OK", "window": "right"}

	// A call that still runs keeps it, and holds it afterwards, until the client goes on in a window.
	var app *App
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "open_app" {
			mustCall(t, app, ctxAlpha, "phone_get_tree", left)
			mustBeBusy(t, app, ctxBeta, "phone_click", right)
		}
		return nil
	})
	mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
	mustBeBusy(t, app, ctxBeta, "phone_click", right)
	mustCall(t, app, ctxAlpha, "phone_get_tree", left)
	mustCall(t, app, ctxBeta, "phone_click", right)

	// So does a script for the whole screen, whichever windows its steps name.
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "find" {
			mustBeBusy(t, app, ctxBeta, "phone_click", right)
		}
		return nil
	})
	mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"code": `click({text: "Play", window: "left"}); find({text: "Play", window: "left"});`})
	if got := held(app, "client_a"); got != "screen 30000" {
		t.Errorf("after the script it holds %q", got)
	}
	mustBeBusy(t, app, ctxBeta, "phone_click", right)

	// A step of a script is no sign that the client settles for its window.
	lease := newScreenLease((&fakeClock{t: time.Unix(1_800_000_000, 0)}).now)
	alpha := rpcCaller{ClientID: "client_a"}
	end, _, _ := lease.acquire(alpha, "phone_open_app", screenControl)
	end()
	step, _, _ := lease.acquireScope(alpha, "phone_script", screenControl, "window left", true, nil)
	step(true)
	if snap := lease.snapshot(""); snap == nil || *snap.ExpiresInMs != screenLeaseControlTTL.Milliseconds() {
		t.Errorf("the screen after a step = %+v", snap)
	}

	// A lock on the whole screen was asked for and stays.
	app, _, clock := newSplitApp(t, nil)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire"})
	mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
	mustCall(t, app, ctxAlpha, "phone_get_tree", left)
	clock.t = clock.t.Add(60 * time.Second)
	if m := mustBeBusy(t, app, ctxBeta, "phone_click", right); m["retry_after_ms"] != float64(60_000) || m["busy_scope"] != nil {
		t.Errorf("under the lock = %v", m)
	}
}

// A mistyped window is no window to go on in: the client has the whole screen back.
func TestWholeScreenIsNotLostToAWindowThatIsNotThere(t *testing.T) {
	var app *App
	var meanwhile func()
	var dark atomic.Bool
	app, _, clock := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action != "click" || req.Params["window"] != "com.gone" {
			return nil
		}
		meanwhile()
		code := "window_not_found"
		if dark.Load() {
			code = "screen_off"
		}
		return map[string]any{"outcome": outcomeNotSent, "error_code": code, "error": "no"}
	})
	typo := map[string]any{"text": "OK", "window": "com.gone"}
	for _, tc := range []struct {
		name      string
		dark      bool
		meanwhile func()
		alpha     string
	}{
		{"nobody else", false, func() {}, "screen 20000"},
		{"nobody else in the dark", true, func() {}, "screen 20000"},
		{"another client came in", false, func() {
			app.lease.acquireScope(rpcCaller{ClientID: "client_b"}, "phone_click", screenControl, "window right", false, map[string]bool{"window com.gone": true})
		}, ""},
		{"the client went on elsewhere", false, func() {
			mustCall(t, app, ctxAlpha, "phone_get_tree", map[string]any{"window": "left"})
		}, "window left 10000"},
		{"its access was revoked", false, func() { app.lease.clearOwner("client_a") }, ""},
	} {
		app.lease.clear()
		meanwhile = tc.meanwhile
		dark.Store(tc.dark)
		mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
		clock.t = clock.t.Add(10 * time.Second)
		if _, isErr := callTool(t, app, ctxAlpha, "phone_click", typo); !isErr {
			t.Fatalf("%s: the window was found", tc.name)
		}
		if got := held(app, "client_a"); got != tc.alpha {
			t.Errorf("%s: it holds %q, want %q", tc.name, got, tc.alpha)
		}
	}
}

// A script for a window that never used it leaves its client what it had. Its steps elsewhere leave nothing behind.
func TestWholeScreenComesBackAfterAScriptThatDidNotUseItsWindow(t *testing.T) {
	for code, want := range map[string]string{
		`return 1`:                          "screen 25000",
		`globalAction("home")`:              "screen 25000",
		`globalAction("home"); click("OK")`: "window left 30000",
		`globalAction("back")`:              "window left 30000",

		`globalAction("home"); try { click({text: "OK", window: "com.gone"}) } catch (e) {}`: "screen 25000",
	} {
		app, _, clock := newSplitApp(t, func(req bridgeRequest) any {
			if req.Action == "click" && req.Params["window"] == "com.gone" {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "window_not_found", "error": "no"}
			}
			return nil
		})
		mustCall(t, app, ctxAlpha, "phone_open_app", splitArgs)
		clock.t = clock.t.Add(5 * time.Second)
		mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": code})
		if got := held(app, "client_a"); got != want {
			t.Errorf("%s: it holds %q, want %q", code, got, want)
		}
	}
}

// In the dark the phone tells two apps apart by their names only (sameWindow in PhoneAccessibilityService). A script that
// waits for a notification needs no more; whatever uses the window is refused by the phone itself.
func TestTwoAppsSideBySideInTheDark(t *testing.T) {
	var dark atomic.Bool
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "get_notifications" {
			return map[string]any{"notifications": []any{}}
		}
		if !dark.Load() || req.Params["window"] == nil {
			return nil
		}
		if others, _ := req.Params["others"].([]any); len(others) > 0 {
			return map[string]any{"same": []any{false}}
		}
		return map[string]any{"outcome": outcomeNotSent, "error_code": "screen_off", "error": "The screen is off."}
	})
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.a"})
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "com.b"})
	dark.Store(true)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.a"}) // a renewal
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "release", "window": "com.b"})

	mustCall(t, app, ctxBeta, "phone_script", map[string]any{"window": "com.b", "code": `return notifications({package_filter: "com.b"})`})
	if b.count("get_notifications") != 1 {
		t.Errorf("the script read %d times", b.count("get_notifications"))
	}
	text, _ := callTool(t, app, ctxBeta, "phone_script", map[string]any{"window": "com.b", "code": `click("OK")`})
	if m := decode(t, text); m["error_code"] != "screen_off" || m["failed_call"] != "click" {
		t.Errorf("a click in the dark = %s", text)
	}
	text, _ = callTool(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "com.b"})
	if m := decode(t, text); m["error_code"] != "screen_off" {
		t.Errorf("a new lock in the dark = %s", text)
	}
	if got := held(app, "client_b"); got != "" {
		t.Errorf("it holds %q", got)
	}
}

func TestNoWindowIsHeldInTheDark(t *testing.T) {
	var dark atomic.Bool
	app, _, _ := newSplitApp(t, func(req bridgeRequest) any {
		if !dark.Load() || req.Params["window"] == nil {
			return nil
		}
		return map[string]any{"outcome": outcomeNotSent, "error_code": "screen_off", "error": "The screen is off."}
	})
	dark.Store(true)
	text, isErr := callTool(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "com.gone", "ttl_ms": float64(600_000)})
	if m := decode(t, text); !isErr || m["error_code"] != "screen_off" || m["outcome"] != outcomeNotSent || !strings.Contains(fmt.Sprint(m["hint"]), "wake") {
		t.Errorf("lock in the dark = %s", text)
	}
	callTool(t, app, ctxAlpha, "phone_get_tree", map[string]any{"window": "com.gone"})
	callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "com.gone", "code": `click("OK")`})
	if got := held(app, "client_a"); got != "" {
		t.Errorf("holds %q", got)
	}
	dark.Store(false)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	// A lock from before can be renewed, whatever the screen does.
	dark.Store(false)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
	dark.Store(true)
	mustCall(t, app, ctxAlpha, "phone_lock", map[string]any{"action": "acquire", "window": "left"})
}

func TestBusySaysWhatIsHeldAndHowTheWaitEnds(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	home := map[string]any{"action": "home"}
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "right"})
	single := mustBeBusy(t, app, ctxAlpha, "phone_global_action", home)
	if hint := fmt.Sprint(single["hint"]); !strings.Contains(hint, "starts again with each of its calls") {
		t.Errorf("hint = %s", hint)
	}
	if single["error"] != "Another client (Beta) holds window right for 30s more." {
		t.Errorf("error = %v", single["error"])
	}

	// A script that ends on it says the same.
	text, _ := callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `click("Play"); globalAction("home");`})
	m := decode(t, text)
	for _, k := range []string{"error_code", "hint", "busy_by", "busy_scope", "retry_after_ms"} {
		if m[k] == nil || m[k] != single[k] {
			t.Errorf("script: %s = %v, want %v", k, m[k], single[k])
		}
	}
	if m["error"] != "Error: globalAction: "+single["error"].(string) && m["error"] != "globalAction: "+single["error"].(string) {
		t.Errorf("script: error = %v", m["error"])
	}

	// A lock ends when it says, whatever its owner does.
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	m = mustBeBusy(t, app, ctxAlpha, "phone_global_action", home)
	if hint := fmt.Sprint(m["hint"]); strings.Contains(hint, "starts again") || !strings.Contains(hint, "its lock") ||
		m["error"] != "Another client (Beta) holds a phone lock on window right for 120s more." {
		t.Errorf("under a lock = %v", m)
	}

	// The phone's own busy names no scope: it is over soon.
	app, _, _ = newSplitApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "busy", "error": "another input is running", "retry_after_ms": 500}
		}
		return nil
	})
	text, _ = callTool(t, app, ctxAlpha, "phone_script", map[string]any{"code": `click("Play")`})
	if m := decode(t, text); m["hint"] != errorHints["busy"] || m["busy_scope"] != nil || m["busy_by"] != nil || m["retry_after_ms"] != float64(500) {
		t.Errorf("the phone's own busy = %s", text)
	}
}

func TestScriptRoundsCoordinates(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "drag", "pinch":
			return map[string]any{"outcome": outcomeSent}
		case "get_pixels":
			return map[string]any{"colors": []any{map[string]any{"hex": "#000000", "r": 0, "g": 0, "b": 0}}}
		}
		return nil
	})
	for code, want := range map[string]string{
		`click({x: 10.5, y: 19.4})`:                               "map[x:11 y:19]",
		`click({x: -0.2, y: 7})`:                                  "map[x:0 y:7]",
		`scroll({x1: 1.5, y1: 2.5, x2: 3.4, y2: 1089/2})`:         "map[x1:2 x2:3 y1:3 y2:545]",
		`drag({x1: 1.5, y1: 2.5, x2: 3.4, y2: 4, hold_ms: 0})`:    "map[hold_ms:0 x1:2 x2:3 y1:3 y2:4]",
		`pinch(0.5, {center_x: 540, center_y: 255 + 1089/2})`:     "map[center_x:540 center_y:800 scale:0.5]",
		`pixels({points: [{x: 1.6, y: 2}, {x: 3, y: 4.4}]})`:      "map[points:[map[x:2 y:2] map[x:3 y:4]]]",
		`pixels({region: {x: 1.6, y: 2.2, width: 5, height: 6}})`: "map[region:map[height:6 width:5 x:2 y:2]]",
		`pixel(1.6, 2.2)`:                                        "map[points:[map[x:2 y:2]]]",
		`pixel({x: 1.6, y: 2.2})`:                                "map[points:[map[x:2 y:2]]]",
		`matchPixel(1.6, 2.2, "#000")`:                           "map[points:[map[x:2 y:2]]]",
		`ocr({region: {x: 1.6, y: 2.2, width: 50, height: 60}})`: "map[region:map[height:60 width:50 x:2 y:2]]",
	} {
		out := runTestScript(t, app, fullCaller, code+";", nil)
		var last map[string]any
		if n := len(b.params); n > 0 {
			last = b.params[n-1]
		}
		if out["ok"] != true || fmt.Sprint(last) != want {
			t.Errorf("%s sent %v, want %s (%v)", code, last, want, out["error"])
		}
	}
	calls := len(b.list())
	for _, code := range []string{
		`click(5.5)`, `click({node_id: 5.5})`, `click({text: "OK", index: 1.5})`, `click({x: NaN, y: 5})`, `click({x: undefined, y: 5})`,
		`click({x: "10.5", y: 5})`, `click({x: 1/0, y: 5})`, `click({x: -1, y: 5})`, `click({x: 1e12, y: 5})`, `pixel(NaN, 5)`, `pixel({x: 5, y: NaN})`,
		`pixels({region: {x: 1, y: 2, width: 5.5, height: 6}})`, `drag({x1: 1, y1: 2, x2: 3, y2: 4, duration_ms: 100.5})`, `pixels({points: [5, null]})`,
	} {
		if out := runTestScript(t, app, fullCaller, code+";", nil); out["error_code"] != "invalid_args" {
			t.Errorf("%s = %v", code, out)
		}
	}
	for _, a := range b.list()[calls:] {
		if a != "get_tree" {
			t.Errorf("%s reached the phone", a)
		}
	}
}

// The rows of an open drop-down are in no tree of its page, so scrolling there is the wrong advice.
func TestFailedSearchPointsToTheOpenPopup(t *testing.T) {
	inPopup := pageWithPopup(dropDown(nil))
	inPopup["window"] = map[string]any{"id": 77, "slot": "floating"}
	blocked := pageWithPopup(dropDown(nil))
	blocked["error"] = "blocked_app"
	keyboard := func(top, bottom int) map[string]any {
		sc := pageWithPopup(nil)
		sc["windows"] = append([]any{map[string]any{"id": 90, "type": "ime", "bounds": []any{0, top, 1080, bottom}}}, sc["windows"].([]any)...)
		return sc
	}
	for _, tc := range []struct {
		name string
		sc   map[string]any
		want string
	}{
		{"open drop-down", pageWithPopup(dropDown(nil)), `A popup is open above this window; look there with window:{"id":77}.`},
		{"no popup", pageWithPopup(nil), errorHints["no_match"]},
		{"searched in the popup", inPopup, errorHints["no_match"]},
		{"a protected app", blocked, errorHints["no_match"]},
		{"under the keyboard", keyboard(1500, 2400), "The keyboard covers part of the page. " + errorHints["no_match"]},
		{"keyboard elsewhere", keyboard(9000, 9900), errorHints["no_match"]},
		{"no tree", nil, noScreenHints["no_match"]},
	} {
		app := newBridgeApp(t, func(bridgeRequest) any {
			m := map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched"}
			if tc.sc != nil {
				m["screen"] = tc.sc
			}
			return m
		})
		text, _ := callTool(t, app, context.Background(), "phone_click", map[string]any{"text": "Korea"})
		line, _, _ := strings.Cut(text, "\n")
		if got := decode(t, line)["hint"]; got != tc.want {
			t.Errorf("%s: hint = %v", tc.name, got)
		}
		m := runTestScript(t, app, fullCaller, `try { click("Korea") } catch (e) { return e.hint }`, nil)
		if m["error_code"] != "blocked_app" && m["result"] != tc.want {
			t.Errorf("%s: hint in a script = %v", tc.name, m["result"])
		}
	}
}

// Back goes to one app when the call or its script names a window, and holds no more than that one.
func TestBackInAWindowHoldsOnlyThatOne(t *testing.T) {
	app, b, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	back := map[string]any{"action": "back", "window": "com.a"}
	if m := mustCall(t, app, ctxAlpha, "phone_global_action", back); m["error_code"] != nil {
		t.Errorf("back beside the lock of another client = %v", m)
	}
	mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `globalAction("back"); globalAction("back", {window: "com.a"})`})
	if got := held(app, "client_a"); !strings.HasPrefix(got, "window ") {
		t.Errorf("it holds %q", got)
	}
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "OK", "window": "right"})
	mustCall(t, app, ctxBeta, "phone_global_action", map[string]any{"action": "back", "window": "right"})
	var windows []any
	for i, action := range b.list() {
		if action == "global_action" {
			windows = append(windows, b.params[i]["window"])
		}
	}
	if got := fmt.Sprint(windows); got != "[com.a left com.a right]" {
		t.Errorf("back went to %s", got)
	}

	// Not in the window of the other one, and without a name to nobody's.
	mustBeBusy(t, app, ctxAlpha, "phone_global_action", map[string]any{"action": "back", "window": "right"})
	mustBeBusy(t, app, ctxAlpha, "phone_global_action", map[string]any{"action": "back"})
	m := mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `try { globalAction("back", {window: "right"}) } catch (e) { return e.code }`})
	if m["result"] != "busy" {
		t.Errorf("back of a script in the window of another client = %v", m)
	}
	n := b.count("global_action")
	for _, action := range []string{"home", "recents", "notifications", "quick_settings", "dismiss_notifications", "wake", "lock"} {
		text, isErr := callTool(t, app, ctxAlpha, "phone_global_action", map[string]any{"action": action, "window": "left"})
		if m := decode(t, text); !isErr || m["error_code"] != "invalid_args" || m["outcome"] != outcomeNotSent {
			t.Errorf("%s with a window = %s", action, text)
		}
	}
	if b.count("global_action") != n {
		t.Error("a refused call reached the phone")
	}
}

// The open shade hides the window of a script and is nobody's: a step back closes it, as for the whole screen, so not while
// another client holds a part of that. A step with a window of its own, and the tool, say how to close it.
func TestBackInAScriptClosesTheShade(t *testing.T) {
	open := true
	app, b, _ := newSplitApp(t, func(req bridgeRequest) any {
		switch {
		case req.Params["action"] == "dismiss_notifications":
			open = false
			return map[string]any{"outcome": outcomeSent, "action": "dismiss_notifications"}
		case open && req.Action != "same_window" && req.Params["window"] != nil:
			return map[string]any{"outcome": outcomeNotSent, "error_code": "window_not_found", "error": "No window matches the requested window.",
				"windows": []any{}, "shade_open": true, "hint": "Close the shade."}
		}
		return nil
	})
	back := map[string]any{"window": "left", "code": `var r = globalAction("back", {return_tree: false}); globalAction("back"); return r.action`}
	if m := mustCall(t, app, ctxAlpha, "phone_script", back); m["result"] != "dismiss_notifications" {
		t.Errorf("back with the shade open = %v", m)
	}
	var sent []string
	for i, action := range b.list() {
		if action == "global_action" {
			sent = append(sent, fmt.Sprint(b.params[i]["action"], " ", b.params[i]["window"], " ", b.params[i]["return_tree"]))
		}
	}
	if got := strings.Join(sent, ", "); got != "back left false, dismiss_notifications <nil> false, back left <nil>" {
		t.Errorf("sent: %s", got)
	}

	open = true
	for _, step := range []string{`globalAction("back", {window: "left"})`, `click("Play")`} {
		m := mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `try { ` + step + ` } catch (e) { return e.code + ": " + e.hint }`})
		if m["result"] != "window_not_found: Close the shade." || !open {
			t.Errorf("%s = %v", step, m)
		}
	}
	mustCall(t, app, ctxAlpha, "phone_release", nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	m := mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left", "code": `try { globalAction("back") } catch (e) { return [e.code, e.result.busy_by, e.hint] }`})
	got, _ := m["result"].([]any)
	if len(got) != 3 || got[0] != "busy" || got[1] == nil || !open {
		t.Fatalf("back with the shade open and a part of the screen held by another client = %v", m)
	}
	if hint, _ := got[2].(string); strings.Contains(hint, "name the one") || !strings.Contains(hint, "shade lies over all windows; to close it, wait for its lock to end") {
		t.Errorf("hint = %q", hint)
	}
}
