package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"
)

const (
	upright = "1856x2160@0"
	turned  = "2160x1856@90"
)

// turningPhone is a phone that can be turned. Like the real one it says with
// each answer how it is, and refuses plain coordinates from another layout.
type turningPhone struct {
	layout string
	// turnAfter turns the phone once it has answered that many more calls.
	turnAfter int
	// noPicture lists windows instead of taking a picture.
	noPicture bool
	// from is the layout each refused or sent input came with.
	from []string
	// told are the windows that came with each back.
	told []string
	// apps are the windows on the screen. A click by text opens an app over them.
	apps string
	// coverAfter has the owner open another app once it has answered that many more calls.
	coverAfter int
	// split says that a click by text names the window of the app it opens.
	split bool
}

const (
	alone   = "1,app,0,0,1856,2160"
	opened  = "2,opened,0,0,1856,2160"
	covered = "3,phone,0,0,1856,2160"
)

// tell adds what the real phone says of its app windows (ScreenLayout.tellApps),
// and refuses coordinates from other ones. seen is what came with the call.
func (p *turningPhone) tell(out, params map[string]any, action, seen string, script bool) {
	res := out["result"].(map[string]any)
	if _, plain := plainPoints(params); plain && p.apps != "" && seen != "" && strings.TrimPrefix(seen, "~") != p.apps {
		res = map[string]any{"error_code": "stale_screenshot", "error": "Another app is at this place now"}
		if action == "click" {
			res["outcome"] = outcomeNotSent
		}
		if params["return_tree"] != false {
			res["screen"] = map[string]any{"package": "app", "windows": []any{}, "tree": ""}
		}
		out["result"] = res
	}
	shown := res["screen"] != nil || res["windows"] != nil || res["base64"] != nil
	sent := res["outcome"] == outcomeSent
	before := p.apps
	if sent && params["text"] != nil {
		p.apps = opened
	}
	switch {
	case p.apps == "" || !shown && !sent && res["error_code"] != nil:
	case sent && !shown && !script && p.apps == before:
		out["apps"] = "~"
	case sent && (!shown || script):
		out["apps"] = "~" + p.apps
	default:
		out["apps"] = p.apps
	}
	if p.coverAfter--; p.coverAfter == 0 {
		p.apps = covered
	}
}

func (p *turningPhone) answer(action string, params map[string]any, from string) map[string]any {
	tree := func() map[string]any {
		return map[string]any{"package": "app", "windows": []any{}, "tree": ""}
	}
	place := map[string]any{"text": "Next", "bounds": []any{100, 200, 300, 260}}
	switch action {
	case "get_tree":
		return map[string]any{"screen": tree()}
	case "status":
		return map[string]any{"screen_size": []any{1, 2}, "windows": []any{}}
	case "screenshot":
		if p.noPicture {
			return map[string]any{"error_code": "window_not_found", "error": "gone", "windows": []any{}}
		}
		return map[string]any{"base64": "AAAA", "image_width": 10}
	case "find":
		return map[string]any{"count": 1, "matches": []any{place}}
	case "ocr":
		return map[string]any{"lines": []any{place}, "region": []any{0, 0, 1856, 2160}}
	case "get_pixels":
		return map[string]any{"mode": "grid", "samples": []any{"#fff"}, "region": []any{100, 200, 300, 260}}
	case "wait":
		return map[string]any{"matched": true, "match": place}
	case "click", "drag", "scroll", "pinch":
		m := map[string]any{"outcome": outcomeSent}
		if _, plain := plainPoints(params); plain {
			p.from = append(p.from, from)
			if from != "" && from != p.layout {
				m = map[string]any{"outcome": outcomeNotSent, "error_code": "stale_screenshot", "error": "The phone was folded or turned"}
			}
		}
		if params["return_tree"] != false {
			screen := tree()
			if p.split && params["text"] != nil {
				m["app_changed"], screen["window"] = true, map[string]any{"id": 2}
			}
			m["screen"] = screen
		}
		return m
	}
	return map[string]any{}
}

func newTurningApp(t *testing.T) (*App, *turningPhone) {
	t.Helper()
	p := &turningPhone{layout: upright}
	bridge := linkedBridge("secret", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Action string         `json:"action"`
			Params map[string]any `json:"params"`
			From   string         `json:"coords_layout"`
			Apps   string         `json:"coords_apps"`
			Script *int64         `json:"script_epoch"`
		}
		body, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(body, &req)
		if req.Action == "same_window" { // the only one that reads no layout
			_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "result": map[string]any{"id": 2, "same": []any{false}}})
			return
		}
		if req.Action == "global_action" {
			p.told = append(p.told, req.Apps)
		}
		res := p.answer(req.Action, req.Params, req.From)
		out := map[string]any{"ok": true, "result": res, "layout": p.layout}
		p.tell(out, req.Params, req.Action, req.Apps, req.Script != nil)
		res = out["result"].(map[string]any)
		if res["screen"] == nil && res["windows"] == nil && res["base64"] == nil {
			out["layout_places"] = true
		}
		if p.turnAfter--; p.turnAfter == 0 {
			p.layout = turned
		}
		_ = json.NewEncoder(w).Encode(out)
	})
	t.Cleanup(bridge.Close)
	app := newApp(t.TempDir(), bridge.URL, "secret")
	app.lease = nil // the clients do not wait for each other
	return app, p
}

// tool calls a tool as a client and returns the error code of its answer.
func (p *turningPhone) tool(t *testing.T, app *App, client, name string, args map[string]any) string {
	t.Helper()
	text, _ := callTool(t, app, withCaller(context.Background(), rpcCaller{ClientID: client, ClientName: client, Scope: scopeFull}), name, args)
	if strings.Contains(text, "stale_screenshot") {
		return "stale_screenshot"
	}
	if strings.Contains(text, "error_code") {
		t.Fatalf("%s: %s", name, text)
	}
	return ""
}

func at(x, y int, more ...string) map[string]any {
	m := map[string]any{"x": x, "y": y, "return_tree": false}
	for i := 0; i < len(more); i += 2 {
		m[more[i]] = more[i+1]
	}
	return m
}

func TestCoordinatesFromBeforeATurnAreToldToThePhone(t *testing.T) {
	for _, look := range []string{"phone_get_tree", "phone_screenshot", "phone_status"} {
		t.Run(look, func(t *testing.T) {
			app, p := newTurningApp(t)
			click := func(client string, args map[string]any, want string) {
				t.Helper()
				if got := p.tool(t, app, client, "phone_click", args); got != want {
					t.Errorf("%s clicks %v: %q, want %q (from %v)", client, args, got, want, p.from)
				}
			}
			click("a", at(10, 10), "") // has seen nothing
			p.tool(t, app, "a", look, map[string]any{})
			click("a", at(10, 10), "")
			p.layout = turned
			click("b", at(10, 10), "")
			click("a", at(10, 10), "stale_screenshot")
			click("a", at(10, 10), "stale_screenshot") // return_tree:false showed nothing
			click("a", at(10, 10, "coord_space", "window", "window", "left"), "stale_screenshot")
			if got := p.tool(t, app, "a", "phone_click", map[string]any{"text": "OK", "return_tree": false}); got != "" {
				t.Errorf("a click by text: %s", got)
			}
			for name, args := range map[string]map[string]any{
				"phone_scroll": {"x1": 1, "y1": 2, "x2": 3, "y2": 4, "return_tree": false},
				"phone_drag":   {"from_node_id": 1001, "x2": 3, "y2": 4, "return_tree": false},
				"phone_pinch":  {"scale": 2, "center_x": 3, "center_y": 4, "return_tree": false},
			} {
				if got := p.tool(t, app, "a", name, args); got != "stale_screenshot" {
					t.Errorf("%s: %q", name, got)
				}
			}
			p.layout = upright // there and back
			click("a", at(10, 10), "")
			p.layout = turned
			args := at(10, 10)
			delete(args, "return_tree")
			click("a", args, "stale_screenshot")
			click("a", at(10, 10), "") // the refusal showed the screen
			p.tool(t, app, "b", "phone_status", nil)
			p.layout = upright
			p.tool(t, app, "a", look, map[string]any{})
			click("b", at(10, 10), "stale_screenshot") // each client has its own memory
			if app.revokeClient("b"); len(app.layouts) != 1 {
				t.Errorf("%d memories after b was revoked", len(app.layouts))
			}
		})
	}
}

func TestPlacesFoundAfterATurnAreGood(t *testing.T) {
	for name, args := range map[string]map[string]any{
		"phone_ocr":        {},
		"phone_get_pixels": {"region": map[string]any{"x": 100, "y": 200, "width": 200, "height": 60}},
		"phone_wait":       {"text": "Next", "return_tree": false},
	} {
		t.Run(name, func(t *testing.T) {
			app, p := newTurningApp(t)
			p.tool(t, app, "a", "phone_get_tree", nil)
			p.layout = turned
			p.tool(t, app, "a", name, args)
			if got := p.tool(t, app, "a", "phone_click", at(200, 230)); got != "" {
				t.Errorf("the place it found: %s", got)
			}
			if got := p.tool(t, app, "a", "phone_click", at(200, 300)); got != "stale_screenshot" {
				t.Errorf("a place from before: %q", got)
			}
			p.layout = upright
			if got := p.tool(t, app, "a", "phone_click", at(200, 230)); got != "stale_screenshot" {
				t.Errorf("turned again: %q", got)
			}
			p.tool(t, app, "a", "phone_get_tree", nil)
			if got := p.tool(t, app, "a", "phone_click", at(200, 230)); got != "" {
				t.Errorf("after a look: %s", got)
			}
		})
	}
}

// The phone is turned once the script has made some calls.
func TestThePictureOfAnInputIsSeenWhenThereIsOne(t *testing.T) {
	for _, failed := range []bool{false, true} {
		app, p := newTurningApp(t)
		p.tool(t, app, "a", "phone_get_tree", nil)
		p.layout, p.noPicture = turned, failed
		want := ""
		if failed {
			want = "stale_screenshot"
		}
		caller := withCaller(context.Background(), rpcCaller{ClientID: "a", ClientName: "a", Scope: scopeFull})
		callTool(t, app, caller, "phone_click", map[string]any{"text": "Next", "return_tree": false, "return_screenshot": true})
		if got := p.tool(t, app, "a", "phone_click", at(10, 10)); got != want {
			t.Errorf("no picture %v: %q, want %q", failed, got, want)
		}
	}
}

// OCR makes one line of half the screen out of a picture. That is no reason to
// take whatever lies in it for a place of the turned screen.
func TestOnlyTheMiddleOfAHugePlaceIsGood(t *testing.T) {
	seen := layoutSeen{screen: upright}
	seen.note(layoutAnswer{layout: turned, places: true, result: json.RawMessage(`{"lines":[{"bounds":[0,129,2034,977]},{"bounds":[11,1200,1900,1240]}]}`)})
	for _, c := range []struct {
		x, y int
		want string
	}{{1017, 553, turned}, {900, 860, upright}, {200, 553, upright}, {20, 1220, turned}} {
		if got, _ := seen.from(map[string]any{"x": c.x, "y": c.y}); got != c.want {
			t.Errorf("%d,%d: taken from %q, want %q", c.x, c.y, got, c.want)
		}
	}
}

func TestAScriptUsesCoordinatesOfTheScreenItRead(t *testing.T) {
	for _, c := range []struct {
		name, code string
		turnAfter  int
		stale      bool
	}{
		{"a first call", `click({x: 10, y: 10})`, 0, false},
		{"turned in between", `read(); click({x: 10, y: 10})`, 1, true},
		{"read again", `read(); status(); click({x: 10, y: 10})`, 1, false},
		{"the tree of an input is no look", `read(); click("OK"); click({x: 10, y: 10})`, 1, true},
		{"nor is the one of a refusal", `read(); try { click({x: 1, y: 1}) } catch (e) {} click({x: 10, y: 10})`, 1, true},
		{"nor an exists", `read(); exists("Next"); click({x: 10, y: 10})`, 1, true},
		{"a place it found", `read(); var b = find("Next").matches[0].bounds; click({x: (b[0]+b[2])/2, y: (b[1]+b[3])/2})`, 1, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			app, p := newTurningApp(t)
			p.turnAfter = c.turnAfter
			got := p.tool(t, app, "a", "phone_script", map[string]any{"code": c.code})
			if (got != "") != c.stale {
				t.Errorf("refused: %q, want %v (from %v)", got, c.stale, p.from)
			}
			// Its failure shows the screen, so the same script runs now.
			if c.stale {
				if got := p.tool(t, app, "a", "phone_script", map[string]any{"code": c.code}); got != "" {
					t.Errorf("the second run: %s", got)
				}
			}
		})
	}
}

// The keyboard is no turn: what a script returns after it opened one is still good for its caller.
func TestAnOpenKeyboardIsToldToThePhoneAndIsNoTurn(t *testing.T) {
	app, p := newTurningApp(t)
	p.tool(t, app, "a", "phone_get_tree", map[string]any{})
	p.layout = upright + "+keyboard"
	p.tool(t, app, "a", "phone_get_tree", map[string]any{})
	_ = p.tool(t, app, "a", "phone_click", at(10, 10))
	if got := p.from[len(p.from)-1]; got != p.layout {
		t.Errorf("clicked with %q, want %q", got, p.layout)
	}

	s := newScriptLayouts(&layoutMemory{seen: layoutSeen{screen: turned}})
	for _, layout := range []string{upright, upright + "+keyboard", upright} {
		s.memory.answered(layoutAnswer{layout: layout})
		s.used(true)
	}
	if s.turned {
		t.Error("the keyboard counts as a turn")
	}
	s.memory.answered(layoutAnswer{layout: turned + "+keyboard"})
	if s.used(true); !s.turned {
		t.Error("a turn with the keyboard open does not count")
	}
}

// A node that was found says nothing about the keyboard. A tap in it is taken
// from what the last screen showed, like a tap anywhere else.
func TestAPlaceFoundKeepsTheKeyboardOfTheScreen(t *testing.T) {
	found := layoutAnswer{layout: upright, places: true, result: json.RawMessage(`{"matches":[{"bounds":[0,1500,300,1600]}]}`)}
	var s layoutSeen
	s.note(layoutAnswer{layout: upright + "+keyboard"})
	s.note(found)
	if got, _ := s.from(at(100, 1550)); got != upright+"+keyboard" {
		t.Errorf("in a place found while the keyboard was open: %q", got)
	}
	// What was read from a picture does show the keys.
	s = layoutSeen{}
	s.note(layoutAnswer{layout: upright})
	found.layout = upright + "+keyboard"
	s.note(found)
	in, _ := s.from(at(100, 1550))
	if out, _ := s.from(at(100, 100)); in != upright+"+keyboard" || out != upright {
		t.Errorf("read from a picture with the keyboard: in it %q, elsewhere %q", in, out)
	}
}

func TestWhatAScriptReadIsSeenByItsCallerOnlyWhenReturned(t *testing.T) {
	for _, c := range []struct {
		name, code string
		x          int
		stale      bool
	}{
		{"coordinates in the code", `click({x: 10, y: 10})`, 10, true},
		{"nothing returned", `read(); click("OK"); return {ok: true}`, 10, true},
		{"the screen returned", `return status()`, 10, false},
		{"places returned", `return find("Next").matches`, 200, false},
		{"other places", `return find("Next").matches`, 10, true},
	} {
		t.Run(c.name, func(t *testing.T) {
			app, p := newTurningApp(t)
			p.tool(t, app, "a", "phone_screenshot", nil)
			p.layout = turned
			got := p.tool(t, app, "a", "phone_script", map[string]any{"code": c.code})
			if got == "" {
				got = p.tool(t, app, "a", "phone_click", at(c.x, 230))
			}
			if (got != "") != c.stale {
				t.Errorf("refused: %q, want %v (from %v)", got, c.stale, p.from)
			}
		})
	}
}

// A script that read the screen before and after a turn returns places of
// either: its caller is told of neither screen.
func TestAScriptThatWasTurnedTellsItsCallerNoScreen(t *testing.T) {
	for _, c := range []struct {
		code  string
		stale bool
	}{
		{`read(); var m = find("Next").matches; status(); return m`, true},
		{`read(); status(); return find("Next").matches`, true},
		{`sleep(1); sleep(1); return find("Next").matches`, false},
	} {
		app, p := newTurningApp(t)
		p.tool(t, app, "a", "phone_screenshot", nil)
		if c.stale {
			p.turnAfter = 2 // the script's first two calls see the phone upright
		} else {
			p.layout = turned
		}
		if got := p.tool(t, app, "a", "phone_script", map[string]any{"code": c.code}); got != "" {
			t.Fatalf("%s: %s", c.code, got)
		}
		if got := p.tool(t, app, "a", "phone_click", at(200, 230)); (got != "") != c.stale {
			t.Errorf("%s: refused %q, want %v (from %v)", c.code, got, c.stale, p.from)
		}
	}
}

func TestCoordinatesFromUnderAnotherAppAreToldToThePhone(t *testing.T) {
	for _, look := range []string{"phone_get_tree", "phone_screenshot", "phone_status"} {
		t.Run(look, func(t *testing.T) {
			app, p := newTurningApp(t)
			p.apps = alone
			click := func(client string, args map[string]any, want string) {
				t.Helper()
				if got := p.tool(t, app, client, "phone_click", args); got != want {
					t.Errorf("%s clicks %v: %q, want %q", client, args, got, want)
				}
			}
			click("a", at(10, 10), "") // has seen nothing
			p.tool(t, app, "a", look, map[string]any{})
			click("a", at(10, 10), "")
			p.apps = covered
			p.tool(t, app, "b", look, map[string]any{})
			click("b", at(10, 10), "")
			click("a", at(10, 10), "stale_screenshot")
			click("a", at(10, 10), "stale_screenshot") // it was shown nothing
			click("a", at(10, 10, "coord_space", "window", "window", "left"), "stale_screenshot")
			p.tool(t, app, "a", "phone_ocr", nil)
			click("a", at(200, 230), "") // the place it found
			click("a", at(200, 230), "") // and it still is one
			click("a", at(10, 10), "stale_screenshot")
			args := at(10, 10)
			delete(args, "return_tree")
			click("a", args, "stale_screenshot")
			click("a", at(10, 10), "") // the refusal showed the screen
			p.apps = alone
			if got := p.tool(t, app, "a", "phone_get_pixels", map[string]any{"region": map[string]any{"x": 1, "y": 2, "width": 3, "height": 4}}); got != "stale_screenshot" {
				t.Errorf("the pixels of another app: %q", got)
			}
			click("a", at(10, 10), "")

			// What its own input opens the client knows, what another one opens it does not.
			click("a", map[string]any{"text": "OK", "return_tree": false}, "")
			click("a", at(10, 10), "")
			click("b", at(10, 10), "stale_screenshot")
			p.tool(t, app, "b", look, map[string]any{})
			p.apps = covered
			click("b", map[string]any{"text": "OK", "return_tree": false}, "")
			p.apps = covered
			click("a", at(10, 10), "stale_screenshot")
		})
	}
}

// A half names whatever app is in it, so the phone hears which one the client knows there.
func TestBackInAWindowTellsWhichAppsTheClientKnows(t *testing.T) {
	app, p := newTurningApp(t)
	p.apps = alone
	p.tool(t, app, "a", "phone_get_tree", map[string]any{})
	p.apps = covered
	p.tool(t, app, "a", "phone_global_action", map[string]any{"action": "back", "window": "right", "return_tree": false})
	p.tool(t, app, "a", "phone_global_action", map[string]any{"action": "back", "return_tree": false})
	p.tool(t, app, "b", "phone_global_action", map[string]any{"action": "back", "window": "right", "return_tree": false})
	if got := strings.Join(p.told, "|"); got != alone+"||" {
		t.Errorf("the phone was told %q", got)
	}
}

func TestAScriptGoesByTheAppsItOpenedItself(t *testing.T) {
	for _, c := range []struct {
		name, code string
		coverAfter int
		stale      bool
		after      string // what its caller's next click gets
	}{
		{"coordinates of its caller", `click({x: 10, y: 10})`, 0, true, ""},
		{"after its own input", `click("OK"); click({x: 10, y: 10}); click({x: 20, y: 20})`, 0, false, ""},
		{"after an input that brought a tree", `click("OK", {return_tree: true}); click({x: 10, y: 10})`, 0, false, ""},
		{"after a look", `exists("Next"); click({x: 10, y: 10}); return 1`, 0, false, ""},
		{"covered after its input", `click("OK"); click({x: 10, y: 10})`, 1, true, ""},
		{"covered after it read", `read(); exists("Next"); click({x: 10, y: 10})`, 1, true, ""},
		{"it tries again", `read(); try { click({x: 1, y: 1}) } catch (e) {} click({x: 10, y: 10})`, 1, true, ""},
		{"it only looks", `exists("Next"); return 1`, 0, false, "stale_screenshot"},
		{"it returns what it read", `return status()`, 0, false, ""},
		{"covered after its last input", `click("OK"); read(); return 1`, 1, false, "stale_screenshot"},
	} {
		t.Run(c.name, func(t *testing.T) {
			app, p := newTurningApp(t)
			p.apps = alone
			p.tool(t, app, "a", "phone_get_tree", nil)
			p.apps, p.coverAfter = covered, c.coverAfter
			if c.coverAfter > 0 {
				p.apps = alone
			}
			got := p.tool(t, app, "a", "phone_script", map[string]any{"code": c.code})
			if (got != "") != c.stale {
				t.Errorf("refused: %q, want %v", got, c.stale)
			}
			if got := p.tool(t, app, "a", "phone_click", at(10, 10)); got != c.after {
				t.Errorf("its caller's next click: %q, want %q", got, c.after)
			}
		})
	}
}

// Beside a second client tsfunnel asks the phone whose window a step brought up. That answer is not the step's.
func TestALeaseQuestionIsNoAnswerToAStep(t *testing.T) {
	for _, code := range []string{`click("OK", {return_tree: true}); click({x: 10, y: 10})`, `click("OK", {return_tree: true}); return 1`} {
		app, p := newTurningApp(t)
		app.lease = newScreenLease(time.Now)
		p.apps, p.split = alone, true
		p.tool(t, app, "b", "phone_click", map[string]any{"text": "OK", "window": "right", "return_tree": false})
		p.apps = alone
		p.tool(t, app, "a", "phone_get_tree", map[string]any{"window": "left"})
		if got := p.tool(t, app, "a", "phone_script", map[string]any{"code": code, "window": "left"}); got != "" {
			t.Errorf("%s: %s", code, got)
		}
		if got := p.tool(t, app, "a", "phone_click", at(10, 10, "window", "left")); got != "" {
			t.Errorf("the next click after %s: %s", code, got)
		}
	}
}

// The list says which apps are on the screen, a protected one included.
func TestTheListOfWindowsStaysInTsfunnel(t *testing.T) {
	app, p := newTurningApp(t)
	p.apps = "7,com.bank.secret,0,0,1856,2160"
	ctx := withCaller(context.Background(), rpcCaller{ClientID: "a", ClientName: "a", Scope: scopeFull})
	for name, args := range map[string]map[string]any{
		"phone_get_tree": {}, "phone_status": {}, "phone_screenshot": {}, "phone_ocr": {},
		"phone_click":  {"text": "OK", "return_tree": false},
		"phone_script": {"code": `click("OK"); return [read(), status()]`},
	} {
		p.apps = "7,com.bank.secret,0,0,1856,2160"
		text, _ := callTool(t, app, ctx, name, args)
		if strings.Contains(text, "secret") || strings.Contains(text, `"apps"`) {
			t.Errorf("%s: %s", name, text)
		}
	}
	p.apps = covered
	text, _ := callTool(t, app, ctx, "phone_click", map[string]any{"x": 10, "y": 10})
	if !strings.Contains(text, "stale_screenshot") || strings.Contains(text, "secret") {
		t.Errorf("a refusal: %s", text)
	}
}

// The slot of old coordinates is gone: a list of the windows is no look at what lies there now.
func TestARefusalWithAListOfWindowsKeepsTheAppsSeen(t *testing.T) {
	s := layoutSeen{screen: upright, apps: alone}
	s.note(layoutAnswer{layout: upright})
	if _, apps := s.from(at(10, 10)); apps != alone {
		t.Errorf("taken from %q", apps)
	}
}

// An input that changed no window leaves the windows the client saw, and what comes up next is its doing.
func TestAnInputThatChangedNoWindowKeepsTheAppsSeen(t *testing.T) {
	s := layoutSeen{screen: upright, apps: alone}
	for range 2 {
		s.note(layoutAnswer{layout: upright, apps: afterInput, places: true})
		if _, apps := s.from(at(10, 10)); apps != afterInput+alone {
			t.Errorf("taken from %q", apps)
		}
	}
}
