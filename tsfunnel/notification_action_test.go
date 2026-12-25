package main

import (
	"context"
	"fmt"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// notificationPhone answers phone_notification_action the way the app does:
// "Track" is a button that opens an app, and that and "open" need a lease.
func notificationPhone(t *testing.T) (*App, func() []bridgeRequest) {
	t.Helper()
	var mu sync.Mutex
	var seen []bridgeRequest
	app := newBridgeApp(t, func(req bridgeRequest) any {
		mu.Lock()
		seen = append(seen, req)
		mu.Unlock()
		if req.Action != "notification_action" {
			return map[string]any{"outcome": outcomeSent, "released": true}
		}
		opens := req.Params["action"] == "open" || req.Params["button"] == "Track"
		if opens && req.LeaseTTLMs == 0 {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "needs_screen", "error": "needs the screen"}
		}
		return map[string]any{"outcome": outcomeSent, "action": req.Params["action"]}
	})
	return app, func() []bridgeRequest {
		mu.Lock()
		defer mu.Unlock()
		out := seen
		seen = nil
		return out
	}
}

func TestNotificationActionTakesTheScreenOnlyToOpenAnApp(t *testing.T) {
	app, seen := notificationPhone(t)
	other := withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Bot A", Scope: scopeFull})
	mine := withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Bot B", Scope: scopeFull})
	act := func(args map[string]any) (map[string]any, []bridgeRequest) {
		t.Helper()
		args["notification_key"] = "k~1"
		seen()
		text, _ := callTool(t, app, mine, "phone_notification_action", args)
		sent := slices.DeleteFunc(seen(), func(r bridgeRequest) bool { return r.Action == "same_window" })
		return decode(t, text), sent
	}

	// Another client holds one window: nothing that stays in the shade minds.
	callTool(t, app, other, "phone_click", map[string]any{"text": "OK", "window": "left"})
	for _, args := range []map[string]any{{"action": "dismiss"}, {"action": "button", "button": "Archive"}} {
		out, sent := act(args)
		if out["outcome"] != outcomeSent || len(sent) != 1 || sent[0].LeaseTTLMs != 0 || sent[0].CallerID != "client_b" {
			t.Errorf("%v beside another client = %v, requests %+v", args, out, sent)
		}
	}
	if snap := app.lease.snapshot("client_b"); snap != nil && snap.Mine != nil && *snap.Mine {
		t.Error("a dismissal took the screen lease")
	}

	// An app that opens may cover that window, so it has to wait.
	out, sent := act(map[string]any{"action": "open"})
	if out["error_code"] != "busy" || out["outcome"] != outcomeNotSent || out["busy_by"] != "Bot A" || len(sent) != 0 {
		t.Errorf("open beside another client = %v, requests %+v", out, sent)
	}
	out, sent = act(map[string]any{"action": "button", "button": "Track"})
	if out["error_code"] != "busy" || out["outcome"] != outcomeNotSent || len(sent) != 1 || sent[0].LeaseTTLMs != 0 {
		t.Errorf("a button that opens an app beside another client = %v, requests %+v", out, sent)
	}

	// With the screen free, both get it and keep it like any other input.
	callTool(t, app, other, "phone_release", nil)
	out, sent = act(map[string]any{"action": "open"})
	if out["outcome"] != outcomeSent || len(sent) != 1 || sent[0].LeaseTTLMs != 30000 {
		t.Errorf("open = %v, requests %+v", out, sent)
	}
	out, sent = act(map[string]any{"action": "button", "button": "Track"})
	if out["outcome"] != outcomeSent || len(sent) != 2 || sent[1].LeaseTTLMs != 30000 {
		t.Errorf("a button that opens an app = %v, requests %+v", out, sent)
	}
	if text, isError := callTool(t, app, other, "phone_click", map[string]any{"text": "OK", "window": "left"}); !isError || !strings.Contains(text, `"busy"`) {
		t.Errorf("the screen was not held after an app opened: %s", text)
	}
}

// Opening a notification needs the whole screen like any other tool does: not one that somebody
// locked before another app filled the screen.
func TestNotificationOpensPastTheLockOnAWindowThatIsGone(t *testing.T) {
	for _, gone := range []bool{true, false} {
		app, b, clock := newSplitApp(t, func(req bridgeRequest) any {
			if req.Action == "same_window" && req.Params["window"] == nil {
				return map[string]any{"gone": []any{gone}}
			}
			if req.Action == "notification_action" && req.LeaseTTLMs == 0 {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "needs_screen", "error": "needs the screen"}
			} else if req.Action == "notification_action" {
				return map[string]any{"outcome": outcomeSent}
			}
			return nil
		})
		mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "com.b", "ttl_ms": 600000})
		for _, args := range []map[string]any{{"action": "open"}, {"action": "button", "button": "Track"}} {
			args["notification_key"] = "k~1"
			if !gone {
				mustBeBusy(t, app, ctxAlpha, "phone_notification_action", args)
				continue
			}
			if m := mustCall(t, app, ctxAlpha, "phone_notification_action", args); m["outcome"] != outcomeSent {
				t.Errorf("%v = %v", args, m)
			}
			// The window may come back, so nothing is held after the call.
			clock.t = clock.t.Add(time.Second)
			if h := held(app, "client_a"); h != "" {
				t.Errorf("after %v it holds %q", args, h)
			}
		}
		if n := b.count("notification_action"); n != map[bool]int{true: 3, false: 1}[gone] {
			t.Errorf("gone=%v: %d calls", gone, n)
		}
	}
}

func TestNotificationActionErrorsHaveHints(t *testing.T) {
	for _, code := range []string{"needs_screen", "button_not_found", "not_dismissable", "not_openable", "notification_changed", "notification_gone"} {
		if errorHints[code] == "" || !activityCodes[code] {
			t.Errorf("%s has no hint or is not in activityCodes", code)
		}
	}
}

func TestScriptNotificationAction(t *testing.T) {
	app, seen := notificationPhone(t)
	run := func(args map[string]any) map[string]any {
		t.Helper()
		seen()
		out, _ := callScriptTool(t, app, fullCaller, "phone_script", args)
		return out
	}
	out := run(map[string]any{"code": `return notificationAction({notification_key: "k~1", action: "open"}).outcome`})
	if out["result"] != outcomeSent || out["mutating_calls"] != float64(1) || seen()[0].LeaseTTLMs != 30000 {
		t.Errorf("open in a script = %v", out)
	}
	// A script for one window holds only that window.
	out = run(map[string]any{"window": "left", "code": `
		notificationAction({notification_key: "k~1", action: "dismiss"});
		try { notificationAction({notification_key: "k~1", action: "button", button: "Track"}); } catch (e) { return e.code + " " + e.outcome; }`})
	if out["result"] != "needs_screen not_sent" || out["mutating_calls"] != float64(1) {
		t.Errorf("in a script for one window = %v", out)
	}
	out = run(map[string]any{"code": `notificationAction({notification_key: "k~1", action: "button"})`})
	if out["error_code"] != "invalid_args" || len(seen()) != 0 {
		t.Errorf("a button without its title = %v", out)
	}
}

// A script gets the short messages its steps came upon: read() returns only
// the screen, and a script that does not look would hide "Upload failed".
func TestScriptReportsShortMessages(t *testing.T) {
	steps := 0
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		steps++
		out := map[string]any{"outcome": outcomeSent, "screen": map[string]any{"package": "com.example"}}
		if req.Action == "wait" {
			return map[string]any{"error_code": "blocked_app", "error": "protected"}
		}
		if req.Action != "type" {
			out["messages"] = []any{map[string]any{"package": "com.example", "text": fmt.Sprint("m", steps)}}
		}
		return out
	})
	run := func(code string) map[string]any {
		t.Helper()
		steps = 0
		out, _ := callScriptTool(t, app, fullCaller, "phone_script", map[string]any{"code": code})
		return out
	}
	texts := func(out map[string]any) string {
		var s []string
		list, _ := out["messages"].([]any)
		for _, m := range list {
			s = append(s, m.(map[string]any)["text"].(string))
		}
		return strings.Join(s, " ")
	}
	if out := run(`click("Upload"); type("x"); return read().package`); out["result"] != "com.example" || texts(out) != "m1 m3" {
		t.Errorf("messages of a script = %v", out)
	}
	if out := run(`for (var i = 0; i < 10; i++) click("Upload")`); texts(out) != "m3 m4 m5 m6 m7 m8 m9 m10" {
		t.Errorf("the last messages = %v", out)
	}
	if out := run(`click("Upload"); throw new Error("stop")`); texts(out) != "m1" {
		t.Errorf("messages of a failed script = %v", out)
	}
	if out := run(`type("x")`); out["messages"] != nil {
		t.Errorf("messages without any = %v", out)
	}
	if out := run(`click("Upload"); wait("Done")`); out["error_code"] != "blocked_app" || out["messages"] != nil {
		t.Errorf("messages after a protection stopped the script = %v", out)
	}
}
