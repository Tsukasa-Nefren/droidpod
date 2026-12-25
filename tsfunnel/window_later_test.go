package main

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

// placesPhone answers for a screen whose windows come and go: slot or package to window id.
type placesPhone struct {
	mu     sync.Mutex
	places map[string]int
	asked  []map[string]any // the params of each same_window
}

func (p *placesPhone) put(places map[string]int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.places = places
}

func (p *placesPhone) idOf(ref any) int {
	p.mu.Lock()
	defer p.mu.Unlock()
	w, _ := ref.(map[string]any)
	if id, ok := wholeNumber(w["id"]); ok {
		for _, there := range p.places {
			if there == int(id) {
				return there
			}
		}
		return 0
	}
	for _, name := range []any{w["slot"], w["package"]} {
		if s, _ := name.(string); s != "" {
			return p.places[s]
		}
	}
	return 0
}

func (p *placesPhone) questions() []map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]map[string]any(nil), p.asked...)
}

// sameWindow looks for the window as long as the app does (PhoneAccessibilityService.sameWindow).
func (p *placesPhone) sameWindow(params map[string]any) any {
	p.mu.Lock()
	p.asked = append(p.asked, params)
	p.mu.Unlock()
	others := params["others"].([]any)
	look, given := wholeNumber(params["wait_ms"])
	if !given {
		look = 800
	}
	own := p.idOf(params["window"])
	for end := time.Now().Add(time.Duration(look) * time.Millisecond); own == 0 && len(others) > 0 && time.Now().Before(end); own = p.idOf(params["window"]) {
		time.Sleep(20 * time.Millisecond)
	}
	if own == 0 {
		return map[string]any{"outcome": outcomeNotSent, "error_code": "window_not_found", "error": "No window matches the requested window.", "windows": []any{}}
	}
	same := []any{}
	for _, o := range others {
		id := p.idOf(o)
		same = append(same, id == 0 || id == own)
	}
	return map[string]any{"same": same, "id": own}
}

func newPlacesApp(t *testing.T, places map[string]int, answer func(req bridgeRequest) any) (*App, *scriptBridge, *placesPhone) {
	t.Helper()
	p := &placesPhone{places: places}
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "same_window" {
			return p.sameWindow(req.Params)
		}
		if answer != nil {
			return answer(req)
		}
		return nil
	})
	return app, b, p
}

// Alpha waits for an app that is still to come while Beta works in another window.
func TestAWaitLooksForItsWindowAsLongAsItMay(t *testing.T) {
	before := map[string]int{"left": 51, "com.a": 51, "com.b": 52}
	after := map[string]int{"left": 51, "com.a": 51, "com.b": 52, "com.new": 60}
	for name, call := range map[string]struct {
		tool string
		args map[string]any
	}{
		"the tool":         {"phone_wait", map[string]any{"text": "Done", "window": "com.new", "timeout_ms": 4000}},
		"a step":           {"phone_script", map[string]any{"window": "left", "code": `return wait("Done", {window: "com.new", timeout_ms: 4000})`}},
		"the default time": {"phone_wait", map[string]any{"text": "Done", "window": map[string]any{"package": "com.new"}}},
	} {
		t.Run(name, func(t *testing.T) {
			app, b, phone := newPlacesApp(t, before, nil)
			mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "com.b"})
			time.AfterFunc(1300*time.Millisecond, func() { phone.put(after) })
			done := make(chan map[string]any, 1)
			go func() {
				text, isErr := callTool(t, app, ctxAlpha, call.tool, call.args)
				if isErr {
					t.Errorf("%s", text)
				}
				done <- decode(t, text)
			}()
			waitUntil(t, "the question", func() bool { return len(phone.questions()) > 0 })
			// Beta goes on meanwhile.
			for range 5 {
				mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "com.b"})
				time.Sleep(100 * time.Millisecond)
			}
			<-done
			at := -1
			for i, action := range b.list() {
				if action == "wait" {
					at = i
				}
			}
			if at < 0 {
				t.Fatalf("the wait never reached the phone: %v", b.list())
			}
			if ms, _ := wholeNumber(b.params[at]["waited_ms"]); ms < 1000 || ms > 4000 {
				t.Errorf("the wait goes on with %v", b.params[at])
			}
		})
	}
}

func TestAWaitForAWindowThatNeverComesEndsInTime(t *testing.T) {
	app, b, phone := newPlacesApp(t, map[string]int{"com.a": 51, "com.b": 52}, nil)
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "com.b"})
	start := time.Now()
	text, isErr := callTool(t, app, ctxAlpha, "phone_wait", map[string]any{"text": "Done", "window": "com.gone", "timeout_ms": 1500})
	m := decode(t, text)
	if took := time.Since(start); !isErr || m["error_code"] != "window_not_found" || took < 1400*time.Millisecond || took > 4*time.Second {
		t.Errorf("after %v: %s", took, text)
	}
	if ms, _ := wholeNumber(m["waited_ms"]); ms < 1400 {
		t.Errorf("waited_ms: %s", text)
	}
	if held := app.lease.locksSnapshot("client_a"); len(held) != 1 || held[0]["mine"] != false {
		t.Errorf("held %v", held)
	}
	// Everything else fails as fast as before, and so does a wait that need not look.
	n := len(phone.questions())
	callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "OK", "window": "com.gone"})
	callTool(t, app, ctxAlpha, "phone_wait", map[string]any{"text": "OK", "window": "com.gone", "timeout_ms": 0})
	asked := phone.questions()[n:]
	if len(asked) != 2 || asked[0]["wait_ms"] != nil || asked[1]["wait_ms"] != float64(0) {
		t.Errorf("asked %v", asked)
	}
	if calls := b.count("wait") + b.count("click"); calls != 1 {
		t.Errorf("%d calls in a window that is not there", calls-1)
	}
}

func TestALookForAWindowEndsWithItsClient(t *testing.T) {
	for says, stop := range map[string]func(app *App, cancel context.CancelFunc){
		"request_cancelled":  func(_ *App, cancel context.CancelFunc) { cancel() },
		"access was revoked": func(app *App, _ context.CancelFunc) { app.cancelRuns("client_a") },
	} {
		app, b, phone := newPlacesApp(t, map[string]int{"com.b": 52}, nil)
		mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "com.b"})
		ctx, cancel := context.WithCancel(ctxAlpha)
		ctx, untrack := app.trackRun(ctx, "client_a")
		done := make(chan string, 1)
		go func() {
			text, _ := callTool(t, app, ctx, "phone_wait", map[string]any{"text": "Done", "window": "com.new", "timeout_ms": 4000})
			done <- text
		}()
		waitUntil(t, "the question", func() bool { return len(phone.questions()) > 0 })
		at := time.Now()
		stop(app, cancel)
		text := <-done
		if took := time.Since(at); took > time.Second || !strings.Contains(text, says) {
			t.Errorf("%s: after %v %s", says, took, text)
		}
		if b.count("wait") != 0 {
			t.Errorf("%s: the wait went on", says)
		}
		untrack()
		cancel()
	}
}

func TestWindowPatience(t *testing.T) {
	for args, want := range map[string]time.Duration{
		`{"text":"Done"}`:                     5 * time.Second,
		`{"text":"Done","timeout_ms":9000}`:   9 * time.Second,
		`{"package":"com.a","timeout_ms":0}`:  0,
		`{"text":"Busy","gone":true}`:         time.Second,
		`{"text_gone":"Busy","exact":true}`:   time.Second,
		`{"text_gone":"Busy","timeout_ms":5}`: 5 * time.Millisecond,
		`{"text_gone":"Busy","text":"Done"}`:  5 * time.Second,
		`{"text_gone":"Busy","res_id":"ok"}`:  5 * time.Second,
	} {
		m := decode(t, args)
		m["window"], m["settle"], m["return_tree"] = "com.a", "fast", false
		if got := windowPatience(m); got != want {
			t.Errorf("%s: %v, want %v", args, got, want)
		}
	}
}

// Between an input and its picture the slot it named can go to another window, also to one another client opened.
func TestReturnedScreenshotShowsNoWindowOfAnotherClient(t *testing.T) {
	three := map[string]int{"left": 51, "com.a": 51, "top_right": 52, "com.b": 52, "bottom_right": 70, "com.c": 70}
	for _, tc := range []struct {
		name   string
		window any
		beta   any            // what Beta works in
		next   map[string]int // the screen after the click
		want   any            // the window of the picture, nil for none
	}{
		{"nothing changed", "left", "com.b", three, map[string]any{"id": 51, "slot": "left"}},
		{"nothing changed, by package", "com.a", "com.b", three, map[string]any{"id": 51, "package": "com.a"}},
		{"by id", map[string]any{"id": 51}, "com.b", three, map[string]any{"id": 51}},
		{"nobody else is there", "left", nil, map[string]int{"left": 52, "com.b": 52}, "left"},
		{"the next page", "left", "com.b", map[string]int{"left": 53, "com.a": 53, "com.b": 52}, map[string]any{"id": 53, "slot": "left"}},
		{"another app, which nobody uses", "left", "com.b", map[string]int{"left": 70, "com.c": 70, "com.b": 52}, map[string]any{"id": 70, "slot": "left"}},
		{"Beta's app", "left", "com.c", map[string]int{"left": 70, "com.c": 70, "right": 51, "com.a": 51}, nil},
		{"a window Beta names by id", "left", map[string]any{"id": 70}, map[string]int{"left": 70, "com.c": 70, "right": 51, "com.a": 51}, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var phone *placesPhone
			var app *App
			var b *scriptBridge
			app, b, phone = newPlacesApp(t, three, func(req bridgeRequest) any {
				switch {
				case req.Action == "click" && req.Params["text"] == "Go":
					phone.put(tc.next)
					return map[string]any{"outcome": "sent"}
				case req.Action == "screenshot":
					return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
				}
				return nil
			})
			if tc.beta != nil {
				mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": tc.beta})
			}
			m := mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Go", "window": tc.window, "return_screenshot": true, "return_tree": false})
			if m["outcome"] != "sent" {
				t.Fatalf("answer %v", m)
			}
			if tc.want == nil {
				if m["screenshot_error"] != "busy" || m["screenshot"] != nil || b.count("screenshot") != 0 {
					t.Errorf("%d pictures: %v", b.count("screenshot"), m)
				}
			} else if last := b.params[len(b.params)-1]; m["screenshot"] == nil || js(last["window"]) != js(tc.want) {
				t.Errorf("picture of %v: %v", last["window"], m)
			}
			if tc.beta == nil && len(phone.questions()) != 0 {
				t.Errorf("asked %v", phone.questions())
			}
			if held := fmt.Sprint(app.lease.locksSnapshot("client_a")); strings.Contains(held, "window id 70 ") && tc.want != nil {
				t.Errorf("the look left a hold: %s", held)
			}
		})
	}
}

// The phone answers an input in a slot with what came up in that slot. When that is an app another client works in, only
// the list is shown. The phone is asked whose it is in no other case.
func TestAnswerShowsNoTreeOfAnotherClientsWindow(t *testing.T) {
	before := map[string]int{"left": 51, "com.a": 51, "top_right": 52, "com.b": 52, "bottom_right": 70, "com.c": 70}
	after := map[string]int{"left": 70, "com.c": 70, "right": 52, "com.b": 52}
	for _, tc := range []struct {
		name    string
		window  any
		beta    any // what Beta works in
		changed bool
		hidden  bool
		asked   int // questions after the click
	}{
		{"Beta's app", "left", "com.c", true, true, 1},
		{"Beta's window by id", "left", map[string]any{"id": 70}, true, true, 0},
		{"an app nobody uses", "left", "com.b", true, false, 1},
		{"nobody else is there", "left", nil, true, false, 0},
		{"the same app", "left", "com.b", false, false, 0},
		{"by id", map[string]any{"id": 51}, "com.b", true, false, 0},
	} {
		for _, script := range []bool{false, true} {
			t.Run(fmt.Sprintf("%s, script %v", tc.name, script), func(t *testing.T) {
				var phone *placesPhone
				asked := 0
				app, _, phone := newPlacesApp(t, before, func(req bridgeRequest) any {
					if req.Action != "click" || req.Params["text"] != "Go" {
						return nil
					}
					phone.put(after)
					asked = len(phone.questions())
					return map[string]any{"outcome": "sent", "app_changed": tc.changed, "window_changed": true, "screen": map[string]any{
						"tree": "Private", "window": map[string]any{"id": 70, "slot": "left", "package": "com.c"},
						"windows": []any{map[string]any{"id": 70, "slot": "left", "package": "com.c"}}}}
				})
				if tc.beta != nil {
					mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": tc.beta})
				}
				var text string
				if script {
					text, _ = callTool(t, app, ctxAlpha, "phone_script", map[string]any{"window": tc.window,
						"code": `return click("Go", {window: args.window, return_tree: true})`, "args": map[string]any{"window": tc.window}})
				} else {
					text, _ = callTool(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Go", "window": tc.window})
				}
				if !strings.Contains(text, `"outcome":"sent"`) && !strings.Contains(text, `"outcome": "sent"`) {
					t.Fatalf("answer %s", text)
				}
				if strings.Contains(text, "Private") == tc.hidden || strings.Contains(text, "window_gone") != tc.hidden || !strings.Contains(text, "com.c") {
					t.Errorf("answer %s", text)
				}
				if n := len(phone.questions()) - asked; n != tc.asked {
					t.Errorf("%d questions after the click: %v", n, phone.questions()[asked:])
				}
			})
		}
	}
}

// The picture after an input is of the window the input went to, also when that stands in another slot by then.
func TestReturnedScreenshotFollowsAWindowThatChangedPlaces(t *testing.T) {
	for slot, want := range map[string]any{"right": map[string]any{"id": 51}, "left": "left", "top_left": "left"} {
		app, b, _ := newPlacesApp(t, map[string]int{"left": 52, "right": 51}, func(req bridgeRequest) any {
			switch req.Action {
			case "click":
				return map[string]any{"outcome": "sent", "window": map[string]any{"id": 51, "slot": slot, "package": "com.a"}}
			case "screenshot":
				return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
			}
			return nil
		})
		m := mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Go", "window": "left", "return_screenshot": true, "return_tree": false})
		if last := b.params[len(b.params)-1]; m["screenshot"] == nil || js(last["window"]) != js(want) {
			t.Errorf("%s: picture of %v: %v", slot, last["window"], m)
		}
	}
}

// Both editions of the app are served by the same texts, so a hint that is about one app's settings does not name it.
func TestHintsAboutSettingsFitBothEditions(t *testing.T) {
	for _, code := range []string{"storage_permission_required", "accessibility_disabled", "notification_listener_disabled", "notification_listener_unbound"} {
		if h := errorHints[code]; h == "" || strings.Contains(h, "DroidPod") {
			t.Errorf("%s: %q", code, h)
		}
	}
}

// Off and on again is no advice for a switch that is off, and "enable it" none for one that is on.
func TestAccessibilityHintTellsOffFromDisconnected(t *testing.T) {
	if h := hintFor("accessibility_disabled", map[string]any{"accessibility_configured": true}); h != reconnectHint || strings.Contains(h, "DroidPod") {
		t.Errorf("switched on: %q", h)
	}
	if h := hintFor("accessibility_disabled", map[string]any{}); h != errorHints["accessibility_disabled"] {
		t.Errorf("switched off: %q", h)
	}
}

// An app that opens a second window has two under its name. The picture is of the one in the old place, also beside another client.
func TestReturnedScreenshotTellsTwoWindowsOfAnAppApart(t *testing.T) {
	win := func(id int, slot string, bounds ...int) map[string]any {
		return map[string]any{"id": id, "type": "app", "slot": slot, "package": "com.a", "bounds": bounds}
	}
	first, second := win(51, "top_left", 0, 0, 900, 900), win(54, "bottom_left", 0, 1000, 900, 1900)
	twice := false
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		w, _ := req.Params["window"].(map[string]any)
		switch {
		case req.Action == "same_window" && twice && w["id"] == nil:
			return map[string]any{"outcome": outcomeNotSent, "error_code": "ambiguous_window", "error": "2 windows match", "candidates": []any{second, first}}
		case req.Action == "same_window":
			return map[string]any{"same": []any{false}, "id": 51}
		case req.Action == "click" && req.Params["text"] == "Go":
			twice = true
			return map[string]any{"outcome": "sent", "window": first}
		case req.Action == "screenshot":
			return map[string]any{"base64": "AAAA", "mime_type": "image/jpeg", "screenshot_id": "s"}
		}
		return nil
	})
	mustCall(t, app, ctxBeta, "phone_click", map[string]any{"text": "Bravo", "window": "com.b"})
	m := mustCall(t, app, ctxAlpha, "phone_click", map[string]any{"text": "Go", "window": "com.a", "return_screenshot": true, "return_tree": false})
	if last := b.params[len(b.params)-1]; m["screenshot"] == nil || js(last["window"]) != `{"id":51}` {
		t.Errorf("picture of %v: %v", last["window"], m)
	}
}

func js(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

func TestReadFieldTakesTheOptionsOfFind(t *testing.T) {
	app, b := newScriptApp(t, nil)
	for _, opts := range []string{`{"window":"com.shop"}`, `{"window":{"id":7,"slot":"left"},"within":{"text":"Cart"},"settle":"none","max_chars":9}`} {
		n := len(b.list())
		out := runTestScript(t, app, fullCaller, `return readField({res_id:"total"}, args)`, decode(t, opts))
		if out["ok"] != true || len(b.list()) != n+1 {
			t.Fatalf("%s: %v", opts, out)
		}
		got := b.params[n]
		delete(got, "res_id")
		if js(got) != js(decode(t, opts)) {
			t.Errorf("find was asked with %v, want %s", got, opts)
		}
	}
	// readField picks the match itself, and a window has one place.
	runTestScript(t, app, fullCaller, `return readField("Total", {index: 0})`, nil)
	if last := b.params[len(b.params)-1]; last["index"] != nil {
		t.Errorf("find was asked with %v", last)
	}
	out := runTestScript(t, app, fullCaller, `return readField({text:"Total", window:"com.a"}, {window:"com.b"})`, nil)
	if out["error_code"] != "invalid_args" {
		t.Errorf("two windows: %v", out)
	}
}
