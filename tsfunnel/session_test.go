package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// sessionRig is one phone, and one login for all who connect.
type sessionRig struct {
	t     *testing.T
	app   *App
	b     *scriptBridge
	clock *fakeClock
	srv   *httptest.Server
	token string
	// answers is what the phone says in place of its usual answer, if not nil.
	answers func(req bridgeRequest) map[string]any
	// meanwhile is called while the phone is busy with a call, if not nil.
	meanwhile func(req bridgeRequest)
}

func newSessionRig(t *testing.T) *sessionRig {
	t.Helper()
	b, front := &scriptBridge{}, "home"
	r := &sessionRig{t: t, b: b}
	var mu sync.Mutex
	bridge := linkedBridge("secret", func(w http.ResponseWriter, hr *http.Request) {
		var req bridgeRequest
		_ = json.NewDecoder(hr.Body).Decode(&req)
		b.record(req)
		if r.meanwhile != nil {
			r.meanwhile(req)
		}
		mu.Lock()
		defer mu.Unlock()
		// As on the phone, every answer says how the display was, also one
		// that shows nothing of it.
		out := map[string]any{"ok": true, "layout": "0/1856x2160", "apps": front, "layout_places": true}
		if r.answers != nil {
			if res := r.answers(req); res != nil {
				out["result"] = res
				_ = json.NewEncoder(w).Encode(out)
				return
			}
		}
		if req.Action == "open_app" {
			front, _ = req.Params["app"].(string)
		}
		app := front
		if pkg, _ := req.Params["window"].(string); strings.Contains(pkg, ".") {
			app = pkg
		}
		screen := map[string]any{"package": app, "screen_on": true, "tree": ""}
		switch {
		case req.Action == "release":
			out["result"] = map[string]any{"released": true}
		case req.Action == "get_tree":
			out["result"] = map[string]any{"screen": screen}
			delete(out, "layout_places")
		case actionScreenUse(req.Action) == screenControl:
			res := map[string]any{"outcome": "sent"}
			if req.Params["return_tree"] != false {
				res["screen"] = screen
				delete(out, "layout_places")
			}
			out["result"] = res
		default:
			out["result"] = map[string]any{"screen_on": true}
		}
		_ = json.NewEncoder(w).Encode(out)
	})
	t.Cleanup(bridge.Close)
	app := newApp(t.TempDir(), bridge.URL, "secret")
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	app.now = clock.now
	app.pairingCode = func() (string, error) { return testCode, nil }
	srv := httptest.NewServer(app)
	t.Cleanup(srv.Close)
	token, _ := issueToken(t, srv, registerClient(t, srv, testRedirect))
	r.app, r.clock, r.srv, r.token = app, clock, srv, token
	return r
}

func (r *sessionRig) post(session string, msg map[string]any) *http.Response {
	r.t.Helper()
	body, _ := json.Marshal(msg)
	req, _ := http.NewRequest(http.MethodPost, r.srv.URL+"/mcp", bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+r.token)
	req.Header.Set("Content-Type", "application/json")
	if session != "" {
		req.Header.Set("Mcp-Session-Id", session)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		r.t.Fatal(err)
	}
	r.t.Cleanup(func() { resp.Body.Close() })
	return resp
}

// open connects one more agent, a moment after what was before.
func (r *sessionRig) open() string {
	r.t.Helper()
	r.clock.t = r.clock.t.Add(time.Second)
	resp := r.post("", map[string]any{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": map[string]any{"protocolVersion": "2025-06-18"}})
	id := resp.Header.Get("Mcp-Session-Id")
	if resp.StatusCode != http.StatusOK || !sessionPattern.MatchString(id) {
		r.t.Fatalf("initialize: status %d, session %q", resp.StatusCode, id)
	}
	r.clock.t = r.clock.t.Add(time.Second)
	return id
}

func (r *sessionRig) call(session, tool string, args map[string]any) map[string]any {
	r.t.Helper()
	if args == nil {
		args = map[string]any{}
	}
	resp := r.post(session, map[string]any{"jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": map[string]any{"name": tool, "arguments": args}})
	var rpc struct {
		Result struct {
			Content []struct {
				Text string `json:"text"`
			} `json:"content"`
		} `json:"result"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&rpc); err != nil || len(rpc.Result.Content) == 0 {
		r.t.Fatalf("%s: status %d, %v", tool, resp.StatusCode, err)
	}
	text, screen, _ := strings.Cut("\n"+rpc.Result.Content[0].Text, "\nscreen: ")
	m := map[string]any{}
	if text != "" {
		m = decode(r.t, text)
	}
	m["_screen"] = screen
	return m
}

func (r *sessionRig) sent(session, tool string, args map[string]any) {
	r.t.Helper()
	if m := r.call(session, tool, args); m["error_code"] != nil || m["outcome"] != "sent" {
		r.t.Fatalf("%s: %v", tool, m)
	}
}

func (r *sessionRig) inputs() int { return r.b.count("click") + r.b.count("open_app") }

func (r *sessionRig) busy(session, tool string, args map[string]any) map[string]any {
	r.t.Helper()
	n := r.inputs()
	m := r.call(session, tool, args)
	if m["error_code"] != "busy" || r.inputs() != n {
		r.t.Fatalf("%s is not refused as busy: %v", tool, m)
	}
	return m
}

// Two threads of one desktop app share its login. The second must not tap in
// the app that the first has open, nor the first in the one the second opens.
func TestTwoAgentsOnOneLoginDoNotShareTheScreen(t *testing.T) {
	r := newSessionRig(t)
	first, second := r.open(), r.open()
	if first == second {
		t.Fatal("both agents have the same session")
	}
	next := map[string]any{"text": "Next"}
	r.sent(first, "phone_open_app", map[string]any{"app": "Settings"})
	r.sent(first, "phone_click", next)

	m := r.busy(second, "phone_open_app", map[string]any{"app": "Notes"})
	if text, _ := m["error"].(string); !strings.Contains(text, "Another agent on the same login (Test Client)") || m["outcome"] != "not_sent" {
		t.Errorf("busy says %v", m)
	}
	r.busy(second, "phone_get_tree", nil)
	if m := r.call(second, "phone_status", nil); m["screen_lease"].(map[string]any)["mine"] != false {
		t.Errorf("the lease of the other agent is shown as one's own: %v", m["screen_lease"])
	}
	if m := r.call(first, "phone_status", nil); m["screen_lease"].(map[string]any)["mine"] != true {
		t.Errorf("one's own lease is not: %v", m["screen_lease"])
	}
	// The second one's release is not the first one's.
	if m := r.call(second, "phone_release", nil); m["released"] != false || m["reason"] != releaseNotHeld {
		t.Errorf("release of what another agent holds: %v", m)
	}
	r.sent(first, "phone_click", next)
	if m := r.call(first, "phone_release", nil); m["released"] != true {
		t.Fatalf("release: %v", m)
	}
	r.sent(second, "phone_open_app", map[string]any{"app": "Notes"})
	r.busy(first, "phone_click", next)
	r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
	r.sent(first, "phone_open_app", map[string]any{"app": "Settings"})

	// Another login is told as before.
	other, _ := issueToken(t, r.srv, registerClient(t, r.srv, testRedirect))
	r.token = other
	if text, _ := r.busy("", "phone_click", next)["error"].(string); !strings.HasPrefix(text, "Another client (Test Client)") {
		t.Errorf("another client is told %q", text)
	}
}

func TestTwoAgentsOnOneLoginWorkInAWindowEach(t *testing.T) {
	r := newSessionRig(t)
	first, second := r.open(), r.open()
	left, right := map[string]any{"text": "Next", "window": "left"}, map[string]any{"text": "Next", "window": "right"}
	for range 3 {
		r.sent(first, "phone_click", left)
		r.sent(second, "phone_click", right)
	}
	r.busy(first, "phone_click", right)
	r.busy(second, "phone_click", left)
	r.busy(second, "phone_click", map[string]any{"text": "Next"})
	if m := r.call(first, "phone_release", nil); m["released"] != true {
		t.Fatalf("release: %v", m)
	}
	r.busy(first, "phone_click", right)
	r.used(second, "phone_click", left)
	r.sent(second, "phone_click", left)
}

// used is an input that is not sent because somebody else has used the screen.
func (r *sessionRig) used(session, tool string, args map[string]any) map[string]any {
	r.t.Helper()
	n := r.inputs()
	m := r.call(session, tool, args)
	if m["error_code"] != "screen_used" || m["outcome"] != "not_sent" || r.inputs() != n {
		r.t.Fatalf("%s is not refused: %v", tool, m)
	}
	return m
}

// twoWindows is a phone on which no two windows that are asked about are the same.
func twoWindows(req bridgeRequest) map[string]any {
	switch req.Action {
	case "wait":
		return map[string]any{"matched": true}
	case "same_window":
		same := make([]any, len(req.Params["others"].([]any)))
		for i := range same {
			same[i] = false
		}
		return map[string]any{"same": same, "id": 1}
	}
	return nil
}

// An agent that thinks for longer than its lease comes back to what another
// one has opened. Its next tap must not go there.
func TestAnAgentThatComesBackLateLooksFirst(t *testing.T) {
	next, open := map[string]any{"text": "OK"}, func(app string) map[string]any { return map[string]any{"app": app} }
	setUp := func(t *testing.T) (r *sessionRig, late string) {
		r = newSessionRig(t)
		first, second := r.open(), r.open()
		r.sent(first, "phone_open_app", open("Settings"))
		r.sent(first, "phone_click", next)
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.sent(second, "phone_open_app", open("Notes"))
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		return r, first
	}
	t.Run("every input that goes by the screen", func(t *testing.T) {
		for tool, args := range map[string]map[string]any{
			"phone_click": next, "phone_type": {"text": "secret"}, "phone_key": {"key": "backspace"}, "phone_scroll": {"direction": "down"},
			"phone_drag": {"x1": 1, "y1": 1, "x2": 100, "y2": 100}, "phone_global_action": {"action": "back"}, "phone_pinch": {"center_x": 500, "center_y": 500, "scale": 2},
		} {
			r, late := setUp(t)
			m := r.used(late, tool, args)
			text, _ := m["error"].(string)
			hint, _ := m["hint"].(string)
			if !strings.HasPrefix(text, "Another agent on the same login (Test Client) has used the screen") || !strings.Contains(m["_screen"].(string), "package=Notes") || !strings.HasPrefix(hint, "Go on from the screen attached") {
				t.Errorf("%s: %v", tool, m)
			}
			if m := r.call(late, tool, args); m["error_code"] != nil {
				t.Errorf("%s after a look: %v", tool, m)
			}
		}
	})
	t.Run("without a tree", func(t *testing.T) {
		r, late := setUp(t)
		if m := r.used(late, "phone_click", map[string]any{"text": "OK", "return_tree": false}); m["_screen"] != "" || !strings.HasPrefix(m["hint"].(string), "Look at the screen first") {
			t.Errorf("%v", m)
		}
	})
	t.Run("one that looks or opens its app goes on", func(t *testing.T) {
		r, late := setUp(t)
		r.call(late, "phone_get_tree", nil)
		r.sent(late, "phone_click", next)
		r, late = setUp(t)
		r.sent(late, "phone_open_app", map[string]any{"app": "Settings", "return_tree": false})
		r.sent(late, "phone_click", next)
	})
	t.Run("what shows nothing of the screen is no look", func(t *testing.T) {
		notSent := func(code string) map[string]any {
			return map[string]any{"outcome": "not_sent", "error_code": code, "error": "No."}
		}
		for name, c := range map[string]struct {
			tool   string
			args   map[string]any
			answer map[string]any
		}{
			"status":                    {"phone_status", nil, nil},
			"list of apps":              {"phone_list_apps", nil, nil},
			"wait without a tree":       {"phone_wait", map[string]any{"text_gone": "Loading", "return_tree": false}, map[string]any{"matched": true}},
			"app that is not there":     {"phone_open_app", open("Nots"), notSent("app_not_found")},
			"app that does not come up": {"phone_open_app", open("Slow"), map[string]any{"outcome": "sent", "launched": false}},
			"clipboard":                 {"phone_clipboard", map[string]any{"action": "read"}, map[string]any{"text": "x"}},
			"notification sent away":    {"phone_notification_action", map[string]any{"notification_key": "k", "action": "dismiss"}, map[string]any{"outcome": "sent"}},
			"the same in a script":      {"phone_script", map[string]any{"code": `notificationAction({notification_key: "k", action: "dismiss"})`}, map[string]any{"outcome": "sent"}},
			"shade closed":              {"phone_global_action", map[string]any{"action": "dismiss_notifications", "return_tree": false}, nil},
			"tree that cannot be read":  {"phone_get_tree", nil, map[string]any{"screen": map[string]any{"error": "no_active_window"}}},
		} {
			r, late := setUp(t)
			r.answers = func(bridgeRequest) map[string]any { return c.answer }
			r.call(late, c.tool, c.args)
			r.answers = nil
			n := r.inputs()
			if m := r.call(late, "phone_click", next); m["error_code"] != "screen_used" || r.inputs() != n {
				t.Errorf("%s: the tap after it: %v", name, m)
			}
		}
	})
	t.Run("an id from the tree of a window needs no other look", func(t *testing.T) {
		for _, look := range []any{"com.android.settings", "left", 52} {
			r, late := setUp(t)
			blind := map[string]any{"node_id": 7, "return_tree": false}
			r.used(late, "phone_click", blind)
			r.call(late, "phone_get_tree", map[string]any{"window": look})
			r.sent(late, "phone_click", blind)
			// Words can stand in another window as well: that takes a look at the whole screen.
			tap := map[string]any{"text": "OK", "return_tree": false}
			r, late = setUp(t)
			r.call(late, "phone_get_tree", map[string]any{"window": look})
			if m := r.used(late, "phone_click", tap); !strings.Contains(m["hint"].(string), "without window, or with the same one") {
				t.Errorf("%v", m)
			}
			r.call(late, "phone_get_tree", nil)
			r.sent(late, "phone_click", tap)
		}
		r, late := setUp(t)
		r.call(late, "phone_get_tree", map[string]any{"window": "left"})
		if m := r.call(late, "phone_drag", map[string]any{"from_node_id": 7, "to_node_id": 9}); m["error_code"] != nil {
			t.Errorf("a drag between two of them: %v", m)
		}
	})
	t.Run("an id from before the input of another agent, after a look at another window", func(t *testing.T) {
		for win, look := range map[string]string{"com.mail": "com.notes", "left": "right"} {
			r := newSessionRig(t)
			r.answers = twoWindows
			a, b := r.open(), r.open()
			r.call(a, "phone_get_tree", map[string]any{"window": win})
			r.call(b, "phone_status", nil)
			r.call(a, "phone_status", nil)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.call(b, "phone_get_tree", map[string]any{"window": win})
			r.sent(b, "phone_type", map[string]any{"text": "a draft of B", "window": win, "return_tree": false, "target": map[string]any{"res_id": "body"}})
			r.call(b, "phone_release", nil)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.call(a, "phone_get_tree", map[string]any{"window": look})
			r.used(a, "phone_type", map[string]any{"text": "text of A", "window": win, "return_tree": false, "node_id": 1007})
		}
	})
	t.Run("a place that was found is a look", func(t *testing.T) {
		r, late := setUp(t)
		r.answers = func(bridgeRequest) map[string]any {
			return map[string]any{"matched": true, "match": map[string]any{"node_id": 7, "bounds": []int{10, 10, 90, 50}}}
		}
		r.call(late, "phone_wait", map[string]any{"text": "OK", "return_tree": false})
		r.answers = nil
		r.sent(late, "phone_click", next)
	})
	t.Run("a refusal without a screen is no look", func(t *testing.T) {
		r, late := setUp(t)
		blind := map[string]any{"text": "OK", "return_tree": false}
		for range 3 {
			r.used(late, "phone_click", blind)
		}
		m := r.call(late, "phone_script", map[string]any{"code": `for (let i = 0; i < 3; i++) { try { click("OK"); return "tapped"; } catch (e) { sleep(10); } } return "not"`})
		if m["result"] != "not" {
			t.Errorf("a script that tries again: %v", m)
		}
		r.used(late, "phone_click", next)
		r.sent(late, "phone_click", blind)
	})
	t.Run("what was not sent is no use", func(t *testing.T) {
		r, late := setUp(t)
		r.call(late, "phone_get_tree", nil)
		other := r.open()
		r.call(other, "phone_get_tree", nil)
		r.answers = func(req bridgeRequest) map[string]any {
			return map[string]any{"outcome": "not_sent", "error_code": "no_match", "error": "No."}
		}
		r.call(other, "phone_click", next)
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.call(late, "phone_click", next)
		r.answers = nil
		r.sent(late, "phone_click", next)
		// The failed tap of one's own does not cover up the use before it.
		r, late = setUp(t)
		r.answers = func(req bridgeRequest) map[string]any {
			return map[string]any{"outcome": "not_sent", "error_code": "app_not_found", "error": "No."}
		}
		r.call(late, "phone_open_app", open("Nots"))
		r.answers = nil
		r.used(late, "phone_click", next)
	})
	t.Run("what keeps every input out comes first", func(t *testing.T) {
		for name, answer := range map[string]map[string]any{
			"blocked_app":      {"error_code": "blocked_app", "error": "A bank is open.", "note": "Leave it."},
			"window_not_found": {"error_code": "window_not_found", "error": "No.", "windows": []any{map[string]any{"id": 5, "slot": "full"}}},
			"screen_off":       {"screen": map[string]any{"error": "screen_off"}},
		} {
			r, late := setUp(t)
			r.answers = func(req bridgeRequest) map[string]any {
				if req.Action == "get_tree" {
					return answer
				}
				return nil
			}
			n := r.inputs()
			m := r.call(late, "phone_click", next)
			if m["error_code"] != name || m["outcome"] != "not_sent" || r.inputs() != n || name == "window_not_found" && m["windows"] == nil {
				t.Errorf("%s: %v", name, m)
			}
			m = r.call(late, "phone_script", map[string]any{"code": `try { click("OK") } catch (e) {} return 1`})
			if name == "blocked_app" && m["error_code"] != name {
				t.Errorf("a script goes on over a protected app: %v", m)
			}
			r.answers = nil
			r.used(late, "phone_click", next)
		}
	})
	t.Run("in its own window", func(t *testing.T) {
		r, late := setUp(t)
		r.sent(late, "phone_click", map[string]any{"text": "OK", "window": "com.android.settings"})
		r.used(late, "phone_click", map[string]any{"text": "OK", "window": "left"})
		// The other agent has used that app, whatever it called it.
		mail := map[string]any{"text": "OK", "window": "com.mail"}
		for _, how := range []map[string]any{{"app": "com.mail"}, {"app": "com.mail", "return_tree": false}} {
			r := newSessionRig(t)
			late, other := r.open(), r.open()
			r.sent(late, "phone_click", mail)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.sent(other, "phone_open_app", open("com.maps"))
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.sent(late, "phone_click", mail)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.sent(other, "phone_open_app", how)
			r.sent(other, "phone_click", next)
			r.sent(other, "phone_open_app", open("com.maps")) // and has left it again
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.used(late, "phone_click", mail)
			r.sent(late, "phone_click", mail)
		}
	})
	t.Run("in the app the other one goes on in without a tree", func(t *testing.T) {
		r := newSessionRig(t)
		late, other := r.open(), r.open()
		mail, blind := map[string]any{"text": "OK", "window": "com.mail"}, map[string]any{"text": "OK", "return_tree": false}
		r.sent(late, "phone_click", mail)
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.sent(other, "phone_open_app", open("com.mail"))
		for range 3 {
			r.sent(other, "phone_click", blind)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			r.used(late, "phone_click", mail)
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		}
	})
	t.Run("a half each, by slot and by package", func(t *testing.T) {
		for _, names := range [][2]any{{"left", "com.notes"}, {"left", 52}, {"left", "right"}, {"com.settings", "com.notes"}} {
			r := newSessionRig(t)
			a, b := r.open(), r.open()
			r.answers = twoWindows
			for range 5 {
				r.sent(a, "phone_click", map[string]any{"text": "OK", "window": names[0]})
				r.sent(b, "phone_click", map[string]any{"text": "OK", "window": names[1]})
				r.clock.t = r.clock.t.Add(5 * time.Second)
			}
		}
	})
	t.Run("a list is scrolled too", func(t *testing.T) {
		r, late := setUp(t)
		if m := r.call(late, "phone_read_list", nil); m["error_code"] != "screen_used" || r.b.count("read_list") != 0 {
			t.Errorf("%v", m)
		}
	})
	t.Run("in a new session", func(t *testing.T) {
		// Known to run two agents at a time: a third one has seen nothing yet.
		r, late := setUp(t)
		r.call(late, "phone_status", nil)
		third := r.open()
		m := r.used(third, "phone_click", next)
		if text, _ := m["error"].(string); !strings.Contains(text, "you have not looked at it yet") {
			t.Errorf("%v", m)
		}
		r.sent(third, "phone_click", next)
		// One agent whose sessions follow one another goes on, but not into
		// what another client has opened.
		r = newSessionRig(t)
		for range 3 {
			session := r.open()
			r.sent(session, "phone_click", next)
			r.sent(session, "phone_click", map[string]any{"text": "OK", "window": "left"})
		}
		one := r.token
		r.token, _ = issueToken(t, r.srv, registerClient(t, r.srv, testRedirect))
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.sent("", "phone_open_app", open("Notes"))
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.token = one
		session := r.open()
		r.used(session, "phone_click", next)
		r.sent(session, "phone_click", next)
	})
	t.Run("a script", func(t *testing.T) {
		r, late := setUp(t)
		n := r.inputs()
		m := r.call(late, "phone_script", map[string]any{"code": `click({text:"OK"})`})
		if m["ok"] != false || m["error_code"] != "screen_used" || m["outcome"] != "not_sent" || r.inputs() != n {
			t.Errorf("a script taps blindly: %v", m)
		}
		r, late = setUp(t)
		if m := r.call(late, "phone_script", map[string]any{"code": `openApp("Settings"); click({text:"OK"},{return_tree:false}); click({text:"OK"}); return 1`}); m["result"] != float64(1) {
			t.Errorf("a script that opens its app: %v", m)
		}
	})
	t.Run("a script during which another agent comes for the first time", func(t *testing.T) {
		r := newSessionRig(t)
		r.answers = twoWindows
		first := r.open()
		r.sent(first, "phone_open_app", open("com.settings"))
		r.call(first, "phone_get_tree", map[string]any{"window": "com.notes"})
		r.call(first, "phone_release", nil)
		second, came := r.open(), false
		r.meanwhile = func(req bridgeRequest) {
			if req.Action == "wait" && !came {
				came = true
				r.sent(second, "phone_click", map[string]any{"text": "Delete", "window": "com.notes"})
				r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
			}
		}
		m := r.call(first, "phone_script", map[string]any{"window": "com.settings", "code": `click("OK"); wait("Ready"); click("OK", {window: "com.notes"}); return 1`})
		if !came || m["error_code"] != "screen_used" {
			t.Errorf("%v", m)
		}
		// Of a client with a session for every call that says nothing: they are one agent.
		r = newSessionRig(t)
		r.answers, came = twoWindows, false
		r.meanwhile = func(req bridgeRequest) {
			if req.Action == "wait" && !came {
				came = true
				r.call(r.open(), "phone_status", nil)
			}
		}
		if m := r.call(r.open(), "phone_script", map[string]any{"code": `click("OK"); wait("Ready"); click("OK"); return 1`}); !came || m["result"] != float64(1) {
			t.Errorf("%v", m)
		}
		// Also when it once called twice in one session.
		r = newSessionRig(t)
		r.answers, came = twoWindows, false
		s := r.open()
		r.call(s, "phone_get_tree", nil)
		r.call(s, "phone_click", next)
		r.meanwhile = func(req bridgeRequest) {
			if req.Action == "wait" && !came {
				came = true
				r.call(r.open(), "phone_status", nil)
			}
		}
		if m := r.call(r.open(), "phone_script", map[string]any{"code": `click("OK"); wait("Ready"); click("OK"); return 1`}); !came || m["result"] != float64(1) {
			t.Errorf("%v", m)
		}
		r.clock.t = r.clock.t.Add(time.Minute)
		r.call(r.open(), "phone_get_tree", nil)
		if m := r.call(r.open(), "phone_click", next); m["error_code"] != nil {
			t.Errorf("a look in one session, the click in the next: %v", m)
		}
		for range 3 {
			r.sent(r.open(), "phone_click", next)
		}
	})
	t.Run("after a restart", func(t *testing.T) {
		r := newSessionRig(t)
		late, other := r.open(), r.open()
		r.sent(late, "phone_open_app", open("Settings"))
		r.call(other, "phone_status", nil)
		r.app.lease = newScreenLease(r.clock.now)
		r.app.lease.born = r.clock.t.UnixMilli()
		r.app.uses.last, r.app.uses.seen = nil, nil
		r.clock.t = r.clock.t.Add(time.Second)
		r.sent(other, "phone_open_app", open("Notes"))
		r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		r.used(late, "phone_click", next)
		r.sent(late, "phone_click", next)
	})
	t.Run("alone nobody is held up", func(t *testing.T) {
		r := newSessionRig(t)
		first := r.open()
		for range 3 {
			r.sent(first, "phone_open_app", open("Settings"))
			r.sent(first, "phone_click", map[string]any{"text": "OK", "return_tree": false})
			r.clock.t = r.clock.t.Add(time.Hour)
			r.sent(first, "phone_click", next)
		}
		r.sent(r.open(), "phone_click", next) // it has seen nothing: there is nothing to go wrong about
	})
}

// Some clients open a session for every call, others for every turn, and
// every one may have to connect again: they must not wait for themselves.
func TestAnAgentDoesNotWaitForItsFormerSession(t *testing.T) {
	next := map[string]any{"text": "Next"}
	t.Run("a session for every call", func(t *testing.T) {
		r := newSessionRig(t)
		a, b, c := r.open(), r.open(), r.open()
		for _, session := range []string{b, a, c, r.open(), r.open()} {
			r.sent(session, "phone_click", next)
		}
		r.sent(r.open(), "phone_click", map[string]any{"text": "Next", "window": "left"})
		if m := r.call(r.open(), "phone_release", nil); m["released"] != true {
			t.Errorf("release: %v", m)
		}
		if m := r.call(r.open(), "phone_lock", map[string]any{"action": "acquire"}); m["locked"] != true {
			t.Fatalf("lock: %v", m)
		}
		r.sent(r.open(), "phone_click", next)
		if m := r.call(r.open(), "phone_lock", map[string]any{"action": "release"}); m["released"] != true {
			t.Errorf("release of the lock: %v", m)
		}
	})
	t.Run("a session for every turn", func(t *testing.T) {
		r := newSessionRig(t)
		for range 3 {
			session := r.open()
			r.sent(session, "phone_click", next)
			r.sent(session, "phone_click", next)
		}
		last := r.open()
		r.sent(last, "phone_click", next)
		if m := r.call(last, "phone_release", nil); m["released"] != true {
			t.Errorf("release: %v", m)
		}
	})
	t.Run("a new connection", func(t *testing.T) {
		r := newSessionRig(t)
		old, idle := r.open(), r.open()
		r.sent(old, "phone_click", next)
		r.sent(old, "phone_click", next)
		again := r.open()
		r.busy(idle, "phone_click", next) // it was there all the time: another agent
		r.sent(again, "phone_click", next)
		r.busy(old, "phone_click", next)
	})
	t.Run("not while the other one is there", func(t *testing.T) {
		r := newSessionRig(t)
		first := r.open()
		r.sent(first, "phone_click", next)
		r.sent(first, "phone_click", next)
		req, _ := http.NewRequest(http.MethodGet, r.srv.URL+"/mcp", nil)
		req.Header.Set("Authorization", "Bearer "+r.token)
		req.Header.Set("Mcp-Session-Id", first)
		stream, err := http.DefaultClient.Do(req)
		if err != nil || stream.StatusCode != http.StatusOK {
			t.Fatalf("stream: %v %v", stream, err)
		}
		r.busy(r.open(), "phone_click", next)
		stream.Body.Close()
		streams := func() int { r.app.lease.mu.Lock(); defer r.app.lease.mu.Unlock(); return len(r.app.lease.streams) }
		for deadline := time.Now().Add(5 * time.Second); streams() > 0 && time.Now().Before(deadline); {
			time.Sleep(5 * time.Millisecond)
		}
		r.sent(r.open(), "phone_click", next)
	})
	t.Run("two from before the server was started", func(t *testing.T) {
		r := newSessionRig(t)
		first, second := r.open(), r.open()
		r.app.lease.born = r.clock.t.UnixMilli()
		r.sent(first, "phone_click", next)
		r.busy(second, "phone_click", next)
	})
	t.Run("not while a call runs", func(t *testing.T) {
		r := newSessionRig(t)
		old := r.open()
		r.sent(old, "phone_click", next)
		caller, _ := r.app.authenticateBearer(&http.Request{Header: http.Header{"Authorization": {"Bearer " + r.token}, "Mcp-Session-Id": {old}}})
		r.app.lease.called(caller)
		release, _, conflict := r.app.lease.acquire(caller, "phone_wait", screenRead)
		if conflict != nil {
			t.Fatalf("acquire: %+v", conflict)
		}
		again := r.open()
		r.busy(again, "phone_click", next)
		release()
		r.busy(again, "phone_click", next)
		r.sent(r.open(), "phone_click", next)
	})
}

// A lock is taken for longer than a pause between two calls. An agent that
// comes later is kept out, but the one that connects again can free it.
func TestALockIsOfOneSession(t *testing.T) {
	r := newSessionRig(t)
	next := map[string]any{"text": "Next"}
	first := r.open()
	r.sent(first, "phone_click", next)
	if m := r.call(first, "phone_lock", map[string]any{"action": "acquire", "ttl_ms": 600_000}); m["locked"] != true {
		t.Fatalf("lock: %v", m)
	}
	later := r.open()
	if text, _ := r.busy(later, "phone_click", next)["error"].(string); !strings.Contains(text, "Another agent on the same login (Test Client) holds a phone lock for") {
		t.Errorf("busy says %q", text)
	}
	r.busy(later, "phone_lock", map[string]any{"action": "acquire"})
	if m := r.call(later, "phone_release", nil); m["released"] != false || m["hint"] != formerLockHint || m["busy_scope"] != "screen" {
		t.Errorf("phone_release gives up the lock of another agent: %v", m)
	}
	if m := r.busy(later, "phone_click", next); m["hint"] != formerLockHint {
		t.Errorf("busy with the lock that may be one's own: %v", m)
	}
	r.clock.t = r.clock.t.Add(5 * time.Minute)
	r.busy(later, "phone_click", next)
	r.sent(first, "phone_click", next)
	if hint, _ := r.busy(later, "phone_click", next)["hint"].(string); strings.Contains(hint, "phone_lock release") {
		t.Errorf("the lock of an agent that is at work: %q", hint)
	}
	if m := r.call(later, "phone_lock", map[string]any{"action": "release"}); m["released"] != false || m["reason"] != releaseNotHeld {
		t.Errorf("an agent that was there all the time frees the lock: %v", m)
	}
	r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
	again := r.open()
	if m := r.call(again, "phone_lock", map[string]any{"action": "release"}); m["released"] != true {
		t.Errorf("release of the lock after connecting again: %v", m)
	}
	r.used(again, "phone_click", next) // it can be a third agent as well
	r.sent(again, "phone_click", next)
}

// The old connection can break while a call runs. That call ends after the new
// session has begun, and its lock must not stay for that.
func TestALockIsFreedAfterACallThatWasCutOff(t *testing.T) {
	r := newSessionRig(t)
	next := map[string]any{"text": "Next"}
	old := r.open()
	r.sent(old, "phone_click", next)
	r.call(old, "phone_lock", map[string]any{"action": "acquire", "ttl_ms": 600_000})
	caller, _ := r.app.authenticateBearer(&http.Request{Header: http.Header{"Authorization": {"Bearer " + r.token}, "Mcp-Session-Id": {old}}})
	r.app.lease.called(caller)
	release, _, _ := r.app.lease.acquire(caller, "phone_wait", screenRead)
	again := r.open()
	release()
	if m := r.call(again, "phone_lock", map[string]any{"action": "release"}); m["released"] != true {
		t.Errorf("%v", m)
	}
}

// What another agent on the login starts meanwhile does not keep a release up.
func TestAReleaseCountsOnlyWhatItsAgentTook(t *testing.T) {
	r := newSessionRig(t)
	first, second := r.open(), r.open()
	left, right := map[string]any{"text": "Next", "window": "left"}, map[string]any{"text": "Next", "window": "right"}
	for range 2 {
		r.sent(first, "phone_click", left)
		r.sent(second, "phone_click", right)
	}
	r.call(second, "phone_release", nil)
	r.answers = func(req bridgeRequest) map[string]any {
		if req.Action == "release" {
			r.answers = nil
			caller, _ := r.app.authenticateBearer(&http.Request{Header: http.Header{"Authorization": {"Bearer " + r.token}, "Mcp-Session-Id": {second}}})
			end, _, conflict := r.app.lease.acquireScope(caller, "phone_click", screenControl, "window right", false, nil)
			if conflict != nil {
				t.Errorf("the other half: %+v", conflict)
			} else {
				end(true)
			}
		}
		return nil
	}
	if m := r.call(first, "phone_release", nil); m["released"] != true {
		t.Errorf("%v", m)
	}
}

// The layout that coordinates are checked against is what the agent itself saw.
func TestEachAgentRemembersTheScreenItSaw(t *testing.T) {
	r := newSessionRig(t)
	id := r.owner()
	one, two := rpcCaller{ClientID: id, Session: r.open()}, rpcCaller{ClientID: id, Session: r.open()}
	at := map[string]any{"x": 1, "y": 1}
	r.app.layoutsOf(one).answered(layoutAnswer{layout: "0/1856x2160"})
	if layout, _ := r.app.layoutsOf(two).from(at); layout != "0/1856x2160" {
		t.Errorf("a new session starts with %q", layout)
	}
	r.app.layoutsOf(two).answered(layoutAnswer{layout: "0/968x2376"})
	if layout, _ := r.app.layoutsOf(one).from(at); layout != "0/1856x2160" {
		t.Errorf("the first agent has %q after the second one looked", layout)
	}
	if r.app.forgetLayouts(id); len(r.app.layouts) != 0 {
		t.Errorf("%d memories are left", len(r.app.layouts))
	}
}

// A client may send no session, one of another server or none that is any good:
// it is served as before there were sessions.
func TestARequestWithoutASessionOfOursIsServed(t *testing.T) {
	r := newSessionRig(t)
	next := map[string]any{"text": "Next"}
	first := r.open()
	r.sent(first, "phone_click", next)
	r.sent(first, "phone_click", next)
	for _, session := range []string{"", "mcp-1", strings.Repeat("a", 4000), "m0000000-00112233445566778899aabbccddeeff"} {
		r.sent(session, "phone_click", next)
	}
	r.sent(first, "phone_click", next)
	// One from before the server was started again is known by its form.
	r.app.lease = newScreenLease(r.clock.now)
	second := r.open()
	r.sent(first, "phone_click", next)
	r.sent(first, "phone_click", next)
	r.busy(second, "phone_click", next)
	r.app.lease.clearOwner(r.owner())
	r.sent(second, "phone_click", next)
}

func (r *sessionRig) owner() string {
	caller, _ := r.app.authenticateBearer(&http.Request{Header: http.Header{"Authorization": {"Bearer " + r.token}}})
	return caller.ClientID
}

func TestSessionsAreForgotten(t *testing.T) {
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	l := newScreenLease(clock.now)
	for range 5000 {
		clock.t = clock.t.Add(10 * time.Second)
		l.called(rpcCaller{ClientID: "client_a", Session: newSessionID(clock.t)})
	}
	if len(l.sessions) > maxSessions {
		t.Errorf("%d sessions are kept", len(l.sessions))
	}
}

// Request ids are counted in each session, so two agents use the same ones.
func TestAnAgentCancelsOnlyItsOwnCall(t *testing.T) {
	r := newSessionRig(t)
	first, second := r.open(), r.open()
	loop := func(window string) map[string]any {
		return map[string]any{"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": map[string]any{"name": "phone_script", "arguments": map[string]any{
			"window": window, "code": "while (true) { try { click('More'); sleep(20); } catch (e) {} }"}}}
	}
	done := map[string]chan int{first: make(chan int, 1), second: make(chan int, 1)}
	for session, window := range map[string]string{first: "left", second: "right"} {
		n := len(r.b.list())
		go func() { done[session] <- r.post(session, loop(window)).StatusCode }()
		for deadline := time.Now().Add(5 * time.Second); len(r.b.list()) <= n && time.Now().Before(deadline); {
			time.Sleep(5 * time.Millisecond)
		}
	}
	cancel := map[string]any{"jsonrpc": "2.0", "method": "notifications/cancelled", "params": map[string]any{"requestId": 5}}
	r.post(second, cancel)
	select {
	case <-done[second]:
	case <-time.After(5 * time.Second):
		t.Fatal("the call goes on after its agent gave it up")
	}
	select {
	case <-done[first]:
		t.Fatal("the call of the other agent ended with it")
	case <-time.After(250 * time.Millisecond):
	}
	r.post(first, cancel)
	<-done[first]
}

// An agent whose first call is a script, as one that is started to run a saved one, while another one works on the same login.
func TestAScriptThatIsTheFirstCallOfItsAgent(t *testing.T) {
	r := newSessionRig(t)
	r.answers = twoWindows
	earlier := r.open()
	r.call(earlier, "phone_status", nil)
	r.call(earlier, "phone_status", nil)
	first, second, came := r.open(), r.open(), false
	r.meanwhile = func(req bridgeRequest) {
		if req.Action == "wait" && !came {
			came = true
			r.call(second, "phone_get_tree", map[string]any{"window": "com.notes"})
			r.sent(second, "phone_click", map[string]any{"text": "Another note", "window": "com.notes"})
			r.clock.t = r.clock.t.Add(screenLeaseControlTTL)
		}
	}
	m := r.call(first, "phone_script", map[string]any{"window": "com.settings",
		"code": `read({window: "com.notes"}); click("OK"); wait("Ready"); click("Delete", {window: "com.notes"}); return "deleted"`})
	if !came || m["error_code"] != "screen_used" {
		t.Errorf("another agent has opened another note meanwhile: %v", m)
	}
}

// A client that opens a session for each turn: the script of one turn goes on while the next turn calls twice.
func TestAScriptOfASessionPerTurn(t *testing.T) {
	r := newSessionRig(t)
	r.answers = twoWindows
	came := false
	r.meanwhile = func(req bridgeRequest) {
		if req.Action == "wait" && !came {
			came = true
			next := r.open()
			r.call(next, "phone_status", nil)
			r.call(next, "phone_status", nil)
		}
	}
	m := r.call(r.open(), "phone_script", map[string]any{"code": `click("OK"); wait("Ready"); click("OK"); return 1`})
	r.clock.t = r.clock.t.Add(screenLeaseControlTTL * 2)
	r.call(r.open(), "phone_get_tree", nil)
	next := r.call(r.open(), "phone_click", map[string]any{"text": "Next"})
	if !came || m["result"] != float64(1) || next["error_code"] != nil {
		t.Errorf("the script: %v, a look and then a click in the next session: %v", m, next)
	}
}
