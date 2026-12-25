package main

import (
	"context"
	"encoding/json"
	"fmt"
	"maps"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"
)

// scriptBridge records the actions a script sends and answers each with
// answer(action, params).
type scriptBridge struct {
	mu      sync.Mutex
	actions []string
	params  []map[string]any
}

func (b *scriptBridge) record(req bridgeRequest) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.actions = append(b.actions, req.Action)
	b.params = append(b.params, req.Params)
}

func (b *scriptBridge) list() []string {
	b.mu.Lock()
	defer b.mu.Unlock()
	return append([]string(nil), b.actions...)
}

func (b *scriptBridge) count(action string) int {
	n := 0
	for _, a := range b.list() {
		if a == action {
			n++
		}
	}
	return n
}

func newScriptApp(t *testing.T, answer func(req bridgeRequest) any) (*App, *scriptBridge) {
	t.Helper()
	b := &scriptBridge{}
	app := newBridgeApp(t, func(req bridgeRequest) any {
		b.record(req)
		if answer != nil {
			if out := answer(req); out != nil {
				return out
			}
		}
		switch req.Action {
		case "click", "type", "scroll", "global_action", "open_app", "open_url", "reply_notification", "read_list":
			return map[string]any{"outcome": outcomeSent}
		case "find":
			return map[string]any{"package": "com.example", "count": 1, "matches": []any{
				map[string]any{"node_id": 1001, "text": "Total: 12,300 won", "desc": "", "class": "TextView"},
			}}
		case "wait":
			return map[string]any{"matched": true}
		}
		return map[string]any{"screen_on": true}
	})
	return app, b
}

var (
	fullCaller = rpcCaller{ClientID: "client_full", ClientName: "Driver", Scope: scopeFull}
	readCaller = rpcCaller{ClientID: "client_read", ClientName: "Reader", Scope: scopeRead}
)

func runTestScript(t *testing.T, app *App, caller rpcCaller, code string, args map[string]any) map[string]any {
	t.Helper()
	if args == nil {
		args = map[string]any{}
	}
	text, _ := callTool(t, app, withCaller(context.Background(), caller), "phone_script",
		map[string]any{"code": code, "args": args, "timeout_ms": 5000})
	return decode(t, text)
}

// The phone waits for what the last tap brings late only when the client itself asks for the tree, the pixels or the text
// of the picture. A script is told to wait() instead, and one that watches a game cannot spare the time.
func TestOnlyTheClientsOwnLooksAreMarked(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "find" {
			return map[string]any{"error_code": "no_match", "error": "No node matches."}
		}
		if req.Action == "get_pixels" {
			return map[string]any{"mode": "points", "colors": []any{map[string]any{"x": 1, "y": 2, "hex": "#FF0000", "r": 255, "g": 0, "b": 0}}}
		}
		return nil
	})
	ctx := withCaller(context.Background(), fullCaller)
	args, at := map[string]any{"max_nodes": 50}, map[string]any{"points": []any{map[string]any{"x": 1, "y": 2}}}
	callTool(t, app, ctx, "phone_get_tree", nil)
	callTool(t, app, ctx, "phone_get_tree", args)
	callTool(t, app, ctx, "phone_get_pixels", at)
	callTool(t, app, ctx, "phone_ocr", nil)
	if len(args) != 1 || len(at) != 1 {
		t.Errorf("the client's own arguments were changed: %v %v", args, at)
	}
	direct := len(b.list())
	for _, name := range []string{"phone_screenshot", "phone_status"} {
		callTool(t, app, ctx, name, nil)
	}
	runTestScript(t, app, fullCaller, `click({x:1, y:2}, {return_tree:false}); read(); return 1;`, nil)
	runTestScript(t, app, fullCaller, `click({x:1, y:2}, {return_tree:false}); pixels({points:[{x:1, y:2}]}); ocr(); waitPixel(1, 2, "#FF0000");`, nil)
	runTestScript(t, app, fullCaller, `click({x:1, y:2}, {return_tree:false}); readField("Total");`, nil) // fails, and the tree is read for the answer
	looks := map[string]int{}
	for i, action := range b.list() {
		if marked := b.params[i]["_direct"] == true; marked != (i < direct) {
			t.Errorf("call %d, %s: %v", i, action, b.params[i])
		}
		looks[action]++
	}
	if direct != 4 || looks["get_tree"] != 4 || looks["get_pixels"] != 3 || looks["ocr"] != 2 {
		t.Errorf("%v: %v", looks, b.list())
	}
}

func TestScriptRunsStepsAndReturns(t *testing.T) {
	app, b := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `
		var st = status();
		log("screen", st.screen_on, {a: 1});
		console.log("second");
		click("OK");
		output("name", args.who);
		try { args.who = "x"; } catch (e) {}
		output("frozen", args.who);
		try { args.list.push(4); } catch (e) {}
		try { args.deep.k = "x"; } catch (e) {}
		output("deep", args.list.length + ":" + args.deep.k + ":" + Object.isFrozen(args.deep));
		return {done: true, n: 2};
	`, map[string]any{"who": "kim", "list": []any{1, 2, 3}, "deep": map[string]any{"k": "v"}})
	if out["ok"] != true || out["outcome"] != outcomeSent {
		t.Fatalf("script = %v", out)
	}
	if res, _ := out["result"].(map[string]any); res["done"] != true {
		t.Errorf("result = %v", out["result"])
	}
	if out["calls"] != float64(2) || out["mutating_calls"] != float64(1) {
		t.Errorf("calls = %v / %v, want 2 / 1", out["calls"], out["mutating_calls"])
	}
	outputs := out["outputs"].(map[string]any)
	if outputs["name"] != "kim" || outputs["frozen"] != "kim" || outputs["deep"] != "3:v:true" {
		t.Errorf("outputs = %v; args must be readable and frozen", outputs)
	}
	logs := out["logs"].([]any)
	if len(logs) != 2 || logs[0] != `screen true {"a":1}` || logs[1] != "second" {
		t.Errorf("logs = %v", logs)
	}
	if got := strings.Join(b.list(), ","); got != "status,click" {
		t.Errorf("bridge actions = %s", got)
	}
	if b.params[1]["text"] != "OK" {
		t.Errorf("click params = %v", b.params[1])
	}
}

func TestScriptReadOnlyStepsGiveNotSentOutcome(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `return readField({text_regex: "Total"}, {regex: "([0-9,]+) won"});`, nil)
	if out["ok"] != true || out["outcome"] != outcomeNotSent || out["result"] != "12,300" {
		t.Fatalf("readField script = %v", out)
	}
}

func TestScriptCatchesNonFatalErrors(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches"}
		}
		if req.Action == "wait" {
			return map[string]any{"matched": false, "budget_exhausted": true}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		try { click("Close"); } catch (e) { output("code", e.code); output("outcome", e.outcome); output("hint", !!e.hint); output("call", e.call); }
		try { wait({text: "Done", timeout_ms: 10}); } catch (e) { output("wait", e.code); }
		return "after";
	`, nil)
	if out["ok"] != true || out["result"] != "after" {
		t.Fatalf("script = %v", out)
	}
	o := out["outputs"].(map[string]any)
	if o["code"] != "no_match" || o["outcome"] != outcomeNotSent || o["hint"] != true || o["call"] != "click" || o["wait"] != "wait_timeout" {
		t.Errorf("caught error = %v", o)
	}
	if out["outcome"] != outcomeNotSent {
		t.Errorf("outcome = %v: no input was delivered", out["outcome"])
	}

	// Uncaught, the same error ends the script with its code.
	out = runTestScript(t, app, fullCaller, `click("Close"); return 1;`, nil)
	if out["ok"] != false || out["error_code"] != "no_match" || out["failed_call"] != "click" {
		t.Errorf("uncaught error = %v", out)
	}
}

// The answer names the line that threw, counted as the caller wrote it, also inside a function.
func TestScriptErrorNamesTheLine(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, c := range []struct {
		code string
		line any
	}{
		{"var a = 1;\nclick({text: \"Close\", junk: 1});\nreturn a;", 2.0},
		{"nope.x = 1;", 1.0},
		{"function go() {\n  click({text: \"Close\", junk: 1});\n}\n\ngo();", 2.0},
		{"log(1);\n\nthrow new Error(\"stop\");", 3.0},
		{"try { click({text: \"Close\", junk: 1}); } catch (e) { }\nreturn 1;", nil},
	} {
		out := runTestScript(t, app, fullCaller, c.code, nil)
		if out["line"] != c.line || out["ok"] != (c.line == nil) {
			t.Errorf("%q: line = %v, want %v (%v)", c.code, out["line"], c.line, out["error"])
		}
	}
}

// An app that did not answer proves neither that something is there nor that it is not.
func TestScriptTellsASlowAppFromAMissingNode(t *testing.T) {
	slow := func(m map[string]any) map[string]any {
		m["app_slow"] = true
		return m
	}
	seen := false
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		switch {
		case req.Action == "wait":
			return slow(map[string]any{"matched": false, "budget_exhausted": true})
		case req.Action == "find" && seen:
			return slow(map[string]any{"count": 1, "truncated": true, "matches": []any{map[string]any{"node_id": 7, "text": "Total"}}})
		case req.Action == "find":
			return map[string]any{"error_code": "app_slow", "error": "only part of the screen was read"}
		}
		return nil
	})
	code := `
		var codes = [];
		[function () { wait("Done"); }, function () { waitGone("Done"); }, function () { readField("Total"); },
		 function () { return find("Total").app_slow; }, function () { return exists("Total"); }].forEach(function (f) {
			try { codes.push(String(f())); } catch (e) { codes.push(e.code + (e.hint ? "+hint" : "")); }
		});
		return codes.join(" ");
	`
	out := runTestScript(t, app, fullCaller, code, nil)
	if want := "app_slow+hint app_slow+hint app_slow+hint app_slow+hint app_slow+hint"; out["result"] != want {
		t.Errorf("nothing found: %v", out)
	}
	seen = true
	out = runTestScript(t, app, fullCaller, code, nil)
	if want := "app_slow+hint app_slow+hint app_slow true true"; out["result"] != want {
		t.Errorf("something found: %v", out)
	}
	app, _ = newScriptApp(t, func(req bridgeRequest) any {
		return map[string]any{"outcome": outcomeNotSent, "error_code": "app_slow", "error": "only part of the screen was read"}
	})
	out = runTestScript(t, app, fullCaller, `return dismissAd();`, nil)
	if out["error_code"] != "app_slow" || fmt.Sprint(out["calls"]) != "1" {
		t.Errorf("dismissAd: %v", out)
	}
	if !activityCodes["app_slow"] {
		t.Error("the activity log does not know app_slow")
	}
}

// On a dark phone nothing can be looked for, and nothing a script reads there says that it is missing.
func TestScriptTellsADarkScreenFromAMissingNode(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "wait", "find":
			return map[string]any{"outcome": outcomeNotSent, "error_code": "screen_off", "error": "The screen is off."}
		case "get_tree":
			return map[string]any{"screen": map[string]any{"format": "json", "screen_on": false, "error": "screen_off", "node_count": 0, "nodes": []any{}}}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		var codes = [];
		[function () { wait("Done"); }, function () { waitGone("Done"); }, function () { readField("Total"); },
		 function () { return find("Total").count; }, function () { return exists("Total"); }, function () { dismissAd(); }].forEach(function (f) {
			try { codes.push(String(f())); } catch (e) { codes.push(e.code + (/wake/.test(e.hint) ? "+wake" : "")); }
		});
		var s = read();
		return codes.concat(s.error + (/wake/.test(s.hint) ? "+wake" : "")).join(" ");
	`, nil)
	if want := strings.TrimSpace(strings.Repeat("screen_off+wake ", 7)); out["result"] != want {
		t.Errorf("result = %v\n     want %s", out, want)
	}
	if n := b.count("click"); n != 0 {
		t.Errorf("dismissAd clicked %d times on a dark phone", n)
	}
}

// Whoever waited or read until the display went dark learns why it did, and that the phone may be locked by now.
func TestADarkScreenSaysWhyItIsDark(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		dark := map[string]any{"screen_on": false, "error": "screen_off", "node_count": 0}
		if req.Action == "get_tree" {
			dark[map[bool]string{true: "nodes", false: "tree"}[req.Params["format"] == "json"]] = ""
			return map[string]any{"screen": dark}
		}
		return map[string]any{"error_code": "screen_off", "error": "The screen is off."}
	})
	ctx := withCaller(context.Background(), fullCaller)
	for name, args := range map[string]map[string]any{
		"phone_wait":     {"text": "Done"},
		"phone_get_tree": {},
		"phone_script":   {"code": `wait("Done");`},
		"phone_script ":  {"code": `return read().hint;`},
	} {
		text, _ := callTool(t, app, ctx, strings.TrimSpace(name), args)
		if !strings.Contains(text, "wake") || !strings.Contains(text, "owner's timeout, and a phone with a PIN then locks") {
			t.Errorf("%s %v: %s", name, args, text)
		}
	}
}

// A script that keeps only the nodes of a dark read() answers as if the page were empty, so its caller is told.
func TestAScriptThatEndedInTheDarkSaysSo(t *testing.T) {
	const nodes = `read().nodes.map(function (n) { return n.text; })`
	for _, tc := range []struct {
		name, code string
		hint       bool
	}{
		{"nodes of a dark read", `return ` + nodes + `;`, true},
		{"only the lock screen was in it", `return ` + nodes + `;`, true},
		{"the input came first", `click("Next"); return ` + nodes + `;`, true},
		{"dark again after a lit one", `read(); globalAction("lock"); return ` + nodes + `;`, true},
		{"another call in the dark after it", `var r = ` + nodes + `; notifications(); status(); return r;`, true},
		{"woken and read again", `read(); globalAction("wake"); return ` + nodes + `;`, false},
		{"woken, not read again", `read(); globalAction("wake"); return 1;`, false},
		{"lit again by somebody else", `read(); log("lit"); read(); return 1;`, false},
		{"notifications in the dark", `for (var i = 0; i < 3; i++) { notifications(); status(); } return "none";`, false},
		{"it failed for another reason", `read(); throw Error("mine");`, false},
	} {
		dark, reads := true, 0
		app, _ := newScriptApp(t, func(req bridgeRequest) any {
			switch req.Action {
			case "get_tree":
				reads++
				if tc.name == "lit again by somebody else" && reads == 2 || tc.name == "dark again after a lit one" && reads == 1 {
					dark = false
				}
				if tc.name == "only the lock screen was in it" {
					return map[string]any{"screen": map[string]any{"format": "json", "screen_on": false, "is_locked": true, "nodes": []any{map[string]any{"text": "12:33"}}}}
				}
				if dark {
					return map[string]any{"screen": map[string]any{"format": "json", "screen_on": false, "error": "screen_off", "node_count": 0, "nodes": []any{}}}
				}
				return map[string]any{"screen": map[string]any{"format": "json", "screen_on": true, "nodes": []any{map[string]any{"text": "Total"}}}}
			case "global_action":
				dark = req.Params["action"] == "lock"
				return map[string]any{"outcome": outcomeSent}
			case "click":
				return map[string]any{"outcome": outcomeSent}
			case "get_notifications":
				return map[string]any{"count": 0, "notifications": []any{}}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, tc.code, nil)
		hint, _ := out["hint"].(string)
		if got := strings.HasPrefix(hint, "The last read() found the screen off") && strings.Contains(hint, `"wake"`); got != tc.hint {
			t.Errorf("%s: %v", tc.name, out)
		}
		if ok := tc.name != "it failed for another reason"; out["ok"] != ok || ok && out["result"] == nil {
			t.Errorf("%s: the answer itself changed: %v", tc.name, out)
		}
	}
}

// What the phone says of a text that find did not see goes with the error of readField.
func TestReadFieldPassesOnWhereTheTextIs(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "find" {
			return map[string]any{"count": 0, "matches": []any{}, "hint": "It is there, but off the screen"}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `try { readField("Total"); } catch (e) { return e.code + ": " + e.hint; }`, nil)
	if want := "no_match: It is there, but off the screen"; out["result"] != want {
		t.Errorf("result = %v", out)
	}
	// The same when nobody catches it, and the error names what was looked for.
	const there = "It is there, but off the screen"
	long := `{text: "` + strings.Repeat("a", 300) + `"}`
	for _, tc := range []struct{ code, hint, says string }{
		{`readField({res_id: "name"});`, there, `no node matches {"res_id":"name"}`},
		{`readField("Total", {index: 2});`, there, `no node matches "Total" at index 2`},
		{`readField(` + long + `);`, there, `no node matches {"text":"aaaaaaaaaaaaa`},
		{`click("Next"); readField({res_id: "name"});`, there, `{"res_id":"name"}`},
		{`var e = Error("x"); e.code = "no_match"; e.hint = "Nothing was sent. Look up."; throw e;`, "Nothing was sent. Look up.", "x"},
		{`click("Next"); var e = Error("x"); e.code = "no_match"; e.hint = "Nothing was sent. Look up."; throw e;`,
			"Earlier inputs were sent; check the screen before retrying. Look up.", "x"},
		{`var e = Error("x"); e.code = "no_match"; throw e;`, errorHints["no_match"], "x"},
		{`var e = Error("x"); e.code = "no_match"; Object.defineProperty(e, "hint", {get: function () { output("ran", 1); return "mine"; }}); throw e;`, errorHints["no_match"], "x"},
		{`var e = Error("x"); e.code = "no_match"; e.hint = {toString: function () { output("ran", 1); return "mine"; }}; throw e;`, errorHints["no_match"], "x"},
		{`var e = Error("x"); e.hint = "` + strings.Repeat("b", 900) + `"; throw e;`, strings.Repeat("b", 500), "x"},
	} {
		app, _ := newScriptApp(t, func(req bridgeRequest) any {
			switch req.Action {
			case "find":
				return map[string]any{"count": 0, "matches": []any{}, "hint": there}
			case "click":
				return map[string]any{"outcome": outcomeSent}
			case "get_tree":
				return map[string]any{"screen": map[string]any{"package": "a.b", "tree": "[1] View"}}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, tc.code, nil)
		said, _ := out["error"].(string)
		if out["hint"] != tc.hint || !strings.Contains(said, tc.says) || len(said) > 200 || len(out["outputs"].(map[string]any)) != 0 {
			t.Errorf("%.80s: %v", tc.code, out)
		}
	}
}

// Without a PIN the agent opens the lock screen itself, also when it stopped a script.
func TestScriptSaysWhoOpensTheLockScreen(t *testing.T) {
	for _, sent := range []string{"", `click("Next"); `} {
		for _, tc := range []struct {
			credential any
			want       string
		}{{false, openLockScreenHint}, {true, errorHints["device_locked"]}, {nil, errorHints["device_locked"]}} {
			app, _ := newScriptApp(t, func(req bridgeRequest) any {
				if req.Action == "click" && req.Params["text"] == "Next" {
					return map[string]any{"outcome": outcomeSent}
				}
				m := map[string]any{"outcome": outcomeNotSent, "error_code": "device_locked", "error": "The lock screen is showing."}
				if tc.credential != nil {
					m["credential_required"] = tc.credential
				}
				return m
			})
			out := runTestScript(t, app, fullCaller, sent+`try { click("Pay"); } catch (e) {} return 1;`, nil)
			want := tc.want
			if sent != "" { // the whole script again would send them twice
				want = strings.Replace(want, "then retry", "then check the screen before retrying", 1)
			}
			if out["error_code"] != "device_locked" || out["hint"] != want || out["failed_call"] != "click" {
				t.Errorf("%scredential_required %v: %v", sent, tc.credential, out)
			}
		}
	}
	// A step that may have gone out is first of all to be checked.
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		return map[string]any{"outcome": outcomeUnknown, "error_code": "device_locked", "credential_required": false}
	})
	if out := runTestScript(t, app, fullCaller, `click("Pay");`, nil); out["hint"] != unknownHint {
		t.Errorf("unknown outcome: %v", out)
	}
}

func TestScriptFatalCodesCannotBeCaught(t *testing.T) {
	for _, code := range []string{"blocked_app", "protected_ui", "paused", "device_locked"} {
		t.Run(code, func(t *testing.T) {
			app, b := newScriptApp(t, func(req bridgeRequest) any {
				if req.Action == "click" {
					return map[string]any{"outcome": outcomeNotSent, "error_code": code, "error": "refused"}
				}
				return nil
			})
			out := runTestScript(t, app, fullCaller, `
				try { click("A"); } catch (e) { output("caught", true); }
				click("B");
				return "kept going";
			`, nil)
			if out["ok"] != false || out["error_code"] != code || out["failed_call"] != "click" && code != "paused" {
				t.Fatalf("script = %v", out)
			}
			if len(out["outputs"].(map[string]any)) != 0 {
				t.Errorf("a try/catch caught %s: %v", code, out["outputs"])
			}
			if n := b.count("click"); n != 1 {
				t.Errorf("%d clicks reached the phone, want 1", n)
			}
		})
	}
}

func TestScriptStopsOnUnknownOutcome(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeUnknown, "error_code": "action_timeout", "error": "slow"}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `try { click("Send"); } catch (e) {} click("Send"); return 1;`, nil)
	if out["ok"] != false || out["outcome"] != outcomeUnknown || out["error_code"] != "action_timeout" {
		t.Fatalf("script = %v", out)
	}
	if b.count("click") != 1 {
		t.Errorf("the script went on after an unknown outcome")
	}
}

func TestScriptTimeoutInterruptsLoopsAndSleep(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, code := range []string{`while (true) {}`, `try { while (true) {} } catch (e) { return "caught"; }`, `sleep(5000); sleep(5000); return 1;`} {
		start := time.Now()
		text, isError := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script",
			map[string]any{"code": code, "timeout_ms": 1000})
		out := decode(t, text)
		if !isError || out["error_code"] != "script_timeout" {
			t.Errorf("%s: %v", code, out)
		}
		if took := time.Since(start); took > 3*time.Second {
			t.Errorf("%s: stopped after %s, want about 1s", code, took)
		}
	}
}

func TestScriptStopsWhenPaused(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	go func() {
		time.Sleep(200 * time.Millisecond)
		app.setPaused(true)
	}()
	out := runTestScript(t, app, fullCaller, `while (true) {}`, nil)
	if out["error_code"] != "paused" {
		t.Fatalf("script = %v", out)
	}
	// While paused nothing starts at all.
	out = runTestScript(t, app, fullCaller, `return status();`, nil)
	if out["ok"] != false || out["error_code"] != "paused" {
		t.Errorf("script while paused = %v", out)
	}
}

func TestScriptWithoutDeadlineAllowsLongInputSequence(t *testing.T) {
	app, b := newScriptApp(t, nil)
	text, failed := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script",
		map[string]any{"code": "for (var i=0; i<125; i++) click('a');"})
	out := decode(t, text)
	if failed || out["mutating_calls"] != float64(125) || b.count("click") != 125 {
		t.Fatalf("script = %v", out)
	}
}

// Virtual time exercises both former cutoffs without slowing the suite.
func TestScriptRunsPastOneMinute(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, timeout := range []time.Duration{0, 90 * time.Second} {
		synctest.Test(t, func(t *testing.T) {
			out := app.runScript(context.Background(), scriptOptions{
				Code:    "for (var i=0; i<13; i++) sleep(5000); return true;",
				Timeout: timeout,
			})
			if out["ok"] != true || out["result"] != true || out["duration_ms"] != int64(65000) {
				t.Fatalf("timeout %v: %v", timeout, out)
			}
		})
	}
}

func TestScriptOptionalDeadline(t *testing.T) {
	if d, msg := scriptTimeout(nil); d != 0 || msg != "" {
		t.Fatalf("omitted timeout: %v %s", d, msg)
	}
	if d, msg := scriptTimeout(map[string]any{"timeout_ms": nil}); d != 0 || msg == "" {
		t.Fatalf("null timeout: %v %s", d, msg)
	}
	if d, msg := scriptTimeout(map[string]any{"timeout_ms": 900000}); d != 15*time.Minute || msg != "" {
		t.Fatalf("explicit timeout: %v %s", d, msg)
	}
	app, _ := newScriptApp(t, nil)
	for _, tool := range []string{"phone_script", "phone_run_script"} {
		for _, bad := range []any{nil, -1, 0, 1.5, 1e15, "5000"} {
			args := map[string]any{"timeout_ms": bad}
			if tool == "phone_script" {
				args["code"] = "return 1;"
			} else {
				args["name"] = "job"
			}
			text, failed := callTool(t, app, withCaller(context.Background(), fullCaller), tool, args)
			if !failed || !strings.Contains(text, "timeout_ms") {
				t.Errorf("%s accepted %v: %s", tool, bad, text)
			}
		}
	}
}

// No watcher is running here. A fast return must still honor expiration.
func TestScriptFinishChecksDeadlineSynchronously(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Millisecond)
	defer cancel()
	<-ctx.Done()
	s := &scriptRun{ctx: ctx, cancel: cancel, parent: context.Background(), start: time.Now(), opts: scriptOptions{Timeout: time.Millisecond}}
	if out := s.finish(nil, nil); out["error_code"] != "script_timeout" || out["ok"] != false {
		t.Fatal(out)
	}
}

func TestOwnerStopsOnlyRunningScripts(t *testing.T) {
	started := make(chan struct{}, 2)
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "status" {
			started <- struct{}{}
		}
		return nil
	})
	other, release := app.trackRun(context.Background(), fullCaller.ClientID)
	defer release()
	ctl := newControlServer(t, app)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan string, 2)
	for range 2 {
		go func() {
			text, _ := callTool(t, app, withCaller(ctx, fullCaller), "phone_script",
				map[string]any{"code": "status(); while (true) {}"})
			done <- text
		}()
		select {
		case <-started:
		case <-time.After(3 * time.Second):
			t.Fatal("script did not start")
		}
	}
	if status, _ := control(t, ctl, "secret", "GET", "/control/script-stop", ""); status != 405 {
		t.Fatalf("GET returned %d", status)
	}
	if status, out := control(t, ctl, "secret", "POST", "/control/script-stop", "{}"); status != 200 || out["stopped"] != float64(2) {
		t.Fatalf("stop: %d %v", status, out)
	}
	for range 2 {
		select {
		case text := <-done:
			if out := decode(t, text); out["error_code"] != "script_interrupted" {
				t.Fatal(out)
			}
		case <-time.After(3 * time.Second):
			t.Fatal("script kept running")
		}
	}
	if other.Err() != nil {
		t.Fatal("unrelated request cancelled")
	}
	if out := runTestScript(t, app, fullCaller, "return 1;", nil); out["ok"] != true {
		t.Fatal(out)
	}
}

func TestScriptReadOnlyScopeCannotSendInputs(t *testing.T) {
	app, b := newScriptApp(t, nil)
	out := runTestScript(t, app, readCaller, `
		var st = status();
		output("read", st.screen_on);
		try { click("OK"); } catch (e) { output("caught", true); }
		return 1;
	`, nil)
	if out["ok"] != false || out["error_code"] != "insufficient_scope" || out["outcome"] != outcomeNotSent {
		t.Fatalf("script = %v", out)
	}
	if o := out["outputs"].(map[string]any); o["read"] != true || o["caught"] != nil {
		t.Errorf("outputs = %v", o)
	}
	if b.count("click") != 0 {
		t.Error("a read-only script reached the phone with an input")
	}
	for _, fn := range []string{`type("x")`, `scroll("down")`, `globalAction("home")`, `openApp("Chrome")`,
		`openUrl("https://example.com")`, `replyNotification({reply_key: "k", message: "m"})`, `readList()`} {
		out := runTestScript(t, app, readCaller, fn+"; return 1;", nil)
		if out["error_code"] != "insufficient_scope" {
			t.Errorf("%s with phone:read: %v", fn, out)
		}
	}
	if n := len(b.list()); n != 1 {
		t.Errorf("bridge saw %v, want only the status read", b.list())
	}
}

func TestScriptSandboxHasNoHostAccess(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `
		return [typeof require, typeof process, typeof setTimeout, typeof setInterval, typeof fetch,
			typeof XMLHttpRequest, typeof Deno, typeof module, typeof __argsJSON].join(",");
	`, nil)
	if out["result"] != "undefined,undefined,undefined,undefined,undefined,undefined,undefined,undefined,undefined" {
		t.Errorf("globals = %v", out)
	}
	out = runTestScript(t, app, fullCaller, `function f(){ return f(); } return f();`, nil)
	if out["ok"] != false {
		t.Errorf("unbounded recursion = %v", out)
	}
}

func TestScriptSyntaxErrorSendsNothing(t *testing.T) {
	app, b := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `click("a"`, nil)
	if out["error_code"] != "script_syntax_error" || out["outcome"] != outcomeNotSent || len(b.list()) != 0 {
		t.Fatalf("script = %v, bridge = %v", out, b.list())
	}
}

// The place in a syntax error is one in the code that was sent, not in what the server puts around it.
func TestScriptSyntaxErrorNamesThePlaceInTheCode(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, c := range [][2]string{
		{"var a = 1;\nvar b = 2;\nvar = 3;\nreturn a;", "script.js:3:5"},
		{"var = 3;", "script.js:1:5"},
		{"let a = 1;\nlet a = 2;", "script.js:2:5"}, // found by the compiler, not the parser
		{"let a = 1; let a = 2;", "script.js:1:16"},
	} {
		code, place := c[0], c[1]
		out := runTestScript(t, app, fullCaller, code, nil)
		msg, _ := out["error"].(string)
		if out["error_code"] != "script_syntax_error" || !strings.Contains(msg, place) {
			t.Errorf("%q: %v, want %s", code, out, place)
		}
	}
	if out := runTestScript(t, app, fullCaller, "return 1; // comment", nil); out["result"] != 1.0 {
		t.Errorf("a comment at the end: %v", out)
	}
}

func TestScriptHoldsTheScreenLease(t *testing.T) {
	inClick := make(chan struct{})
	release := make(chan struct{})
	var once sync.Once
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" && req.CallerID == fullCaller.ClientID {
			once.Do(func() { close(inClick) })
			<-release
		}
		return nil
	})
	done := make(chan map[string]any)
	go func() {
		done <- runTestScript(t, app, fullCaller, `click("a"); sleep(50); click("b"); return 1;`, nil)
	}()
	<-inClick
	other := rpcCaller{ClientID: "client_other", ClientName: "Other", Scope: scopeFull}
	text, isError := callTool(t, app, withCaller(context.Background(), other), "phone_click", map[string]any{"text": "x"})
	if out := decode(t, text); !isError || out["error_code"] != "busy" {
		t.Errorf("another client during a script = %v", out)
	}
	close(release)
	if out := <-done; out["ok"] != true {
		t.Errorf("script = %v", out)
	}
}

func TestScriptBudgetFitsTheScriptTimeout(t *testing.T) {
	var budgets []int
	var mu sync.Mutex
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		mu.Lock()
		budgets = append(budgets, req.DeadlineMs)
		mu.Unlock()
		return nil
	})
	text, _ := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script",
		map[string]any{"code": `status(); readList(); return 1;`, "timeout_ms": 4000})
	if out := decode(t, text); out["ok"] != true {
		t.Fatal(out)
	}
	for _, b := range budgets {
		if b <= 0 || b > 4000 {
			t.Errorf("step budget %d ms exceeds the 4s script", b)
		}
	}
	// Omitting the script deadline preserves both Android RPC budgets.
	budgets = nil
	text, _ = callTool(t, app, withCaller(context.Background(), fullCaller), "phone_script",
		map[string]any{"code": "status(); readList();"})
	if len(budgets) != 2 || budgets[0] != phoneBudgetMs || budgets[1] != longPhoneBudgetMs {
		t.Fatalf("unlimited script budgets = %v, result = %s", budgets, text)
	}
	// A plain read_list call gets the long budget.
	budgets = nil
	callTool(t, app, withCaller(context.Background(), fullCaller), "phone_read_list", map[string]any{})
	if len(budgets) != 1 || budgets[0] != longPhoneBudgetMs {
		t.Errorf("phone_read_list budget = %v, want %d", budgets, longPhoneBudgetMs)
	}
}

func TestScriptResultIsBounded(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `var s = "x"; while (s.length < 400000) s += s; return s;`, nil)
	if out["result_truncated"] != true || out["result"] != nil || !strings.Contains(fmt.Sprint(out["hint"]), "64 KiB in one string") {
		t.Errorf("oversized result kept: %v, %v", out["result_truncated"], out["hint"])
	}
	out = runTestScript(t, app, fullCaller, `var a = []; for (var i = 0; i < 100; i++) a.push("y".repeat(4000)); return a;`, nil)
	if out["result_truncated"] != true || !strings.Contains(fmt.Sprint(out["hint"]), "256 KiB") {
		t.Errorf("oversized list: %v, %v", out["result_truncated"], out["hint"])
	}
	out = runTestScript(t, app, fullCaller, `for (var i = 0; i < 1000; i++) log("line " + i); return 1;`, nil)
	if n := len(out["logs"].([]any)); n > maxScriptLogLines+1 {
		t.Errorf("%d log lines kept", n)
	}
}

// A log line that does not fit keeps its beginning and says that it was cut.
func TestScriptLogLineIsCutWithAMark(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, c := range []struct {
		code string
		want []int // bytes of each line without its mark
		mark []bool
	}{
		{`log("x".repeat(20000));`, []int{16384}, []bool{true}},
		{`log("\uac00".repeat(8000)); log("b");`, []int{16383}, []bool{true}},
		{`log("tree", "x".repeat(20000));`, []int{16384}, []bool{true}},
		{`log("a"); log("x".repeat(20000)); log("b");`, []int{1, 16383}, []bool{false, true}},
		{`log("x".repeat(16384));`, []int{16384}, []bool{false}},
		{`log("x".repeat(16384)); log("b");`, []int{16384, 0}, []bool{false, true}},
	} {
		out := runTestScript(t, app, fullCaller, c.code, nil)
		logs, _ := out["logs"].([]any)
		if len(logs) != len(c.want) {
			t.Errorf("%s: %d lines", c.code, len(logs))
			continue
		}
		for i, l := range logs {
			line, marked := strings.CutSuffix(l.(string), logCutMark)
			if len(line) != c.want[i] || marked != c.mark[i] || strings.ContainsRune(line, 0xFFFD) {
				t.Errorf("%s: line %d has %d bytes, marked %v", c.code, i, len(line), marked)
			}
		}
	}
}

func compactScreen(tree string) map[string]any {
	return map[string]any{"format": "compact", "package": "com.example", "screen_on": true, "is_locked": false,
		"ime_visible": false, "truncated": false, "node_count": 1, "tree": tree}
}

// A list that already shows the text is not scrolled: no error and no input.
func TestScriptScrollThatWasNotNeeded(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "scroll" {
			return map[string]any{"outcome": outcomeNotSent, "scrolls": 0, "found": true, "match": map[string]any{"node_id": 7001}}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `var r = scroll("down", {until_text: "About"}); return r.found + " " + r.match.node_id;`, nil)
	if out["ok"] != true || out["result"] != "true 7001" || out["outcome"] != outcomeNotSent || out["mutating_calls"] != float64(0) {
		t.Fatalf("script = %v", out)
	}
	text, isErr := callTool(t, app, withCaller(context.Background(), fullCaller), "phone_scroll", map[string]any{"until_text": "About"})
	if isErr || decode(t, text)["hint"] != nil {
		t.Errorf("phone_scroll = %s", text)
	}
}

// Refused inputs count as calls, but not as delivered inputs.
func TestScriptNotSentInputsDoNotCountAsInputs(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			if req.Params["text"] == "missing" {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches"}
			}
			if req.Params["text"] == "busy" {
				return map[string]any{"outcome": outcomeNotSent, "error_code": "node_disabled", "error": "disabled"}
			}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		for (var i = 0; i < 40; i++) { try { click("missing"); } catch (e) {} }
		click("OK");
		return 1;
	`, nil)
	if out["ok"] != true || out["mutating_calls"] != float64(1) || out["outcome"] != outcomeSent {
		t.Fatalf("script = %v", out)
	}
	if out["calls"] != float64(41) {
		t.Errorf("calls = %v, want 41", out["calls"])
	}

	b.mu.Lock()
	b.actions = nil
	b.mu.Unlock()
	out = runTestScript(t, app, fullCaller, `for (var i=0; i<125; i++) { try { click("busy"); } catch (e) {} }`, nil)
	if out["ok"] != true || out["mutating_calls"] != float64(0) {
		t.Fatalf("loop of refused inputs = %v", out)
	}
	if n := b.count("click"); n != 125 {
		t.Errorf("%d refused clicks reached the phone, want %d", n, 125)
	}
}

// A script that fails on a step keeps what it output and shows the screen
// it failed on: the failing step's own screen when it brought one.
func TestScriptFailureKeepsOutputsAndScreen(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches",
				"screen": compactScreen(`[7001] Button "Later" click [0,0,10,10]`)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `output("step", 1); click("Install"); return 2;`, nil)
	if out["ok"] != false || out["error_code"] != "no_match" || out["failed_call"] != "click" {
		t.Fatalf("script = %v", out)
	}
	if o, _ := out["outputs"].(map[string]any); o["step"] != float64(1) {
		t.Errorf("outputs = %v, want the output made before the failure", out["outputs"])
	}
	sum, _ := out["screen_summary"].(string)
	if !strings.Contains(sum, `[7001] Button "Later"`) || !strings.HasPrefix(sum, "screen: package=com.example") {
		t.Errorf("screen_summary = %q", sum)
	}
	if h, _ := out["hint"].(string); !strings.Contains(h, "attached screen") {
		t.Errorf("hint = %q", h)
	}
	if b.count("get_tree") != 0 {
		t.Error("the step's own screen was there; no extra read is needed")
	}
}

// With no screen in the failing step (a wait, a script error), one read is
// taken after the failure. A stop (pause, timeout) gets none.
func TestScriptFailureReadsTheScreenOnce(t *testing.T) {
	var paused bool
	var app *App
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "wait":
			if paused {
				app.setPaused(true)
			}
			return map[string]any{"matched": false, "budget_exhausted": true}
		case "get_tree":
			return map[string]any{"screen": compactScreen(`[7002] TextView "Loading"`)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `wait("Done", {timeout_ms: 10}); return 1;`, nil)
	if out["error_code"] != "wait_timeout" || !strings.Contains(out["screen_summary"].(string), `"Loading"`) {
		t.Fatalf("script = %v", out)
	}
	if b.count("get_tree") != 1 {
		t.Errorf("get_tree reads = %d, want 1", b.count("get_tree"))
	}
	b.mu.Lock()
	waitParams := b.params[0]
	b.mu.Unlock()
	if waitParams["text"] != "Done" || waitParams["timeout_ms"] != float64(10) || waitParams["return_tree"] != false {
		t.Errorf("wait(\"Done\", opts) sent %v", waitParams)
	}

	out = runTestScript(t, app, fullCaller, `null.x; return 1;`, nil)
	if out["error_code"] != "script_error" || !strings.Contains(out["screen_summary"].(string), `"Loading"`) {
		t.Errorf("script error = %v", out)
	}
	if h, _ := out["hint"].(string); strings.Contains(h, "attached screen") {
		t.Errorf("hint = %q", h)
	}

	// Paused during the step: nothing is read after the failure.
	paused = true
	before := b.count("get_tree")
	out = runTestScript(t, app, fullCaller, `wait("Done", {timeout_ms: 10}); return 1;`, nil)
	if (out["error_code"] != "paused" && out["error_code"] != "wait_timeout") || out["screen_summary"] != nil {
		t.Errorf("paused script = %v", out)
	}
	if b.count("get_tree") != before {
		t.Error("a paused phone was read after the script stopped")
	}
}

// A guard refusing the read after a failure leaves the summary out.
func TestScriptFailureScreenRespectsGuards(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "get_tree" {
			sc := compactScreen("")
			sc["error"] = "blocked_app"
			return map[string]any{"screen": sc}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `throw new Error("stop here");`, nil)
	if out["error_code"] != "script_error" || out["screen_summary"] != nil {
		t.Errorf("script = %v", out)
	}
	// The hint for a failure without a screen does not point at one.
	m := map[string]any{"error_code": "no_match"}
	addHint(m, "no_match")
	if strings.Contains(m["hint"].(string), "attached screen") {
		t.Errorf("no_match hint without a screen = %q", m["hint"])
	}
}

func TestReadFieldRejectsUnknownTake(t *testing.T) {
	app, b := newScriptApp(t, nil)
	out := runTestScript(t, app, fullCaller, `return readField({text: "Total"}, {take: "content"});`, nil)
	if out["ok"] != false || out["error_code"] != "invalid_args" || !strings.Contains(out["error"].(string), "text, desc, hint, res_id, class, state, checked, value, error") {
		t.Fatalf("script = %v", out)
	}
	if b.count("find") != 0 {
		t.Error("readField looked at the phone with a take it cannot use")
	}
	out = runTestScript(t, app, fullCaller, `return readField({text: "Total"}, {take: "class"});`, nil)
	if out["ok"] != true || out["result"] != "TextView" {
		t.Errorf("take class = %v", out)
	}
}

// A pause after the failing step hides the screen that step brought too:
// the checks come before any cached screen is shown.
func TestScriptFailureScreenHiddenOncePaused(t *testing.T) {
	var app *App
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			app.setPaused(true)
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches",
				"screen": compactScreen(`[7101] Button "Secret" click [0,0,10,10]`)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `click("Install"); return 1;`, nil)
	if out["ok"] != false || out["screen_summary"] != nil {
		t.Errorf("paused script = %v, want no screen_summary", out)
	}
	if b.count("get_tree") != 0 {
		t.Error("a paused phone was read after the script failed")
	}
}

// A caught step error's screen belongs to that Error only: a later error
// with the same code gets a fresh read, and changing e.result in the
// script does not change what is shown for the Error it came with.
func TestScriptFailureScreenBoundToItsError(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "click":
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches",
				"screen": compactScreen(`[7201] Button "Old" click [0,0,10,10]`)}
		case "get_tree":
			time.Sleep(60 * time.Millisecond)
			return map[string]any{"screen": compactScreen(`[7202] TextView "Fresh"`)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		try { click("Install"); } catch (e) {}
		var e2 = new Error("later"); e2.code = "no_match"; e2.call = "click";
		throw e2;
	`, nil)
	sum, _ := out["screen_summary"].(string)
	if out["error_code"] != "no_match" || strings.Contains(sum, `"Old"`) || !strings.Contains(sum, `"Fresh"`) {
		t.Fatalf("later error = %v, want the fresh screen, not the caught one", out)
	}
	if b.count("get_tree") != 1 {
		t.Errorf("get_tree reads = %d, want 1", b.count("get_tree"))
	}
	// duration_ms covers the read taken after the failure.
	if d, _ := out["duration_ms"].(float64); d < 60 {
		t.Errorf("duration_ms = %v, want the failure read counted", out["duration_ms"])
	}

	out = runTestScript(t, app, fullCaller, `
		try { click("Install"); } catch (e) {
			e.result.screen.tree = '[1] TextView "Forged"';
			throw e;
		}
	`, nil)
	sum, _ = out["screen_summary"].(string)
	if !strings.Contains(sum, `"Old"`) || strings.Contains(sum, "Forged") {
		t.Errorf("rethrown error summary = %q, want the screen the step brought", sum)
	}
	if b.count("get_tree") != 1 {
		t.Error("a rethrown step error read the screen again")
	}
}

// A result over the size limit loses its screen summary first; the outputs
// and logs stay when they fit without it.
func TestScriptOversizedFailureDropsSummaryFirst(t *testing.T) {
	var lines []string
	for i := 0; i < 400; i++ {
		lines = append(lines, fmt.Sprintf(`[%d] TextView "row %03d with some padding text"`, 8000+i, i))
	}
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches",
				"screen": compactScreen(strings.Join(lines, "\n"))}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		for (var i = 0; i < 4; i++) output("big" + i, new Array(62001).join("x"));
		console.log(new Array(12001).join("y"));
		click("Install");
	`, nil)
	if out["error_code"] != "no_match" || out["screen_summary"] != nil || out["result_truncated"] != nil {
		t.Fatalf("script = error_code %v, screen_summary set %v, result_truncated %v",
			out["error_code"], out["screen_summary"] != nil, out["result_truncated"])
	}
	if o, _ := out["outputs"].(map[string]any); len(o) != 4 || len(o["big3"].(string)) != 62000 {
		t.Error("the outputs were dropped although they fit without the screen summary")
	}
	if logs, _ := out["logs"].([]any); len(logs) != 1 || len(logs[0].(string)) != 12000 {
		t.Errorf("%d log lines kept, want 1", len(logs))
	}
}

// What output() took is in the answer, whatever the result and the logs need: they give way first.
func TestScriptOutputsOutliveLogsAndResult(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" && req.Params["text"] == "nope" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches"}
		}
		return nil
	})
	const four = `for (var i = 0; i < 4; i++) output("page" + i, "x".repeat(65000)); `
	for _, c := range []struct {
		code      string
		outputs   int
		logs      string
		result    any
		truncated any
	}{
		{`click("Buy"); ` + four + `log("y".repeat(3000)); return "done";`, 4, logCutMark, nil, true},
		{four + `log("y".repeat(3000)); click("nope");`, 4, logCutMark, nil, true},
		{`log("short"); for (var i = 0; i < 3; i++) output("page" + i, "x".repeat(60000)); return ["y".repeat(45000), "y".repeat(45000)];`, 3, "short", nil, true},
		{four + `return "done";`, 4, "", "done", nil},
		{`for (var i = 0; i < 4; i++) output("page" + i, "x".repeat(65525)); return "done";`, 4, "", nil, true},
	} {
		out := runTestScript(t, app, fullCaller, c.code, nil)
		outs, _ := out["outputs"].(map[string]any)
		logs, _ := out["logs"].([]any)
		if len(outs) != c.outputs || strings.Trim(fmt.Sprint(logs), "[]") != c.logs || out["result"] != c.result || out["result_truncated"] != c.truncated {
			t.Errorf("%.90s: %d outputs, logs %.60v, result %v, truncated %v", c.code, len(outs), logs, out["result"], out["result_truncated"])
		}
	}
}

// The error names the limit that the value went over.
func TestScriptOutputTooLargeNamesTheLimit(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	for _, c := range []struct{ code, want string }{
		{`output("a", "x".repeat(70000));`, "64 KiB"},
		{`output("a", "\uac00".repeat(22000));`, "64 KiB"},
		{`var a = []; for (var i = 0; i < 5000; i++) a.push(i); output("a", a);`, "4096 entries"},
		{`var a = {}; a.a = a; output("a", a);`, "loops"},
		{`for (var i = 0; i < 5; i++) output("page" + i, "x".repeat(65000));`, "262144"},
	} {
		out := runTestScript(t, app, fullCaller, c.code, nil)
		if out["error_code"] != "output_too_large" || !strings.Contains(fmt.Sprint(out["error"]), c.want) {
			t.Errorf("%s: %v %v", c.code, out["error_code"], out["error"])
		}
	}
}

// Two mails whose titles begin alike are two outputs.
func TestScriptOutputKeepsLongKeysApart(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	const title = "Re: Your booking at the Grand Hotel Seeblick, confirmation of the room for "
	out := runTestScript(t, app, fullCaller, `output("`+title+`Jan 4", "room 12"); output("`+title+`Feb 9", "room 31");`, nil)
	o, _ := out["outputs"].(map[string]any)
	if len(o) != 2 || o[title+"Jan 4"] != "room 12" || o[title+"Feb 9"] != "room 31" {
		t.Errorf("outputs = %v", o)
	}
	out = runTestScript(t, app, fullCaller, `output("a", 1); output("k".repeat(300000), 1);`, nil)
	if o, _ = out["outputs"].(map[string]any); out["error_code"] != "output_too_large" || len(o) != 1 {
		t.Errorf("a key of 300,000 characters: error_code %v, %d outputs", out["error_code"], len(o))
	}
	// A key counts as what it takes in the answer, where one control character is six bytes.
	out = runTestScript(t, app, fullCaller, `output("a", 1); output("\u0001".repeat(60000), 1);`, nil)
	if o, _ = out["outputs"].(map[string]any); out["error_code"] != "output_too_large" || len(o) != 1 {
		t.Errorf("a key that is 360,000 bytes in the answer: error_code %v, %d outputs", out["error_code"], len(o))
	}
}

// A script that saves its progress under one key goes on for as long as what it holds fits.
func TestScriptOutputReplacesWhatAKeyHeld(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	const kb = `var page = new Array(1001).join("x"); function kb(n) { var a = []; while (a.length < n) a.push(page); return a; }`
	out := runTestScript(t, app, fullCaller, kb+`
		for (var i = 1; i <= 100; i++) output("rows", kb(i));
		output("other", kb(110));
		var big = kb(158);
		try { output("rows", big); } catch (e) { output("caught", e.code); }
		output("other", "");
		output("room again", big);
		output("room again", 1);
	`, nil)
	o, _ := out["outputs"].(map[string]any)
	if out["ok"] != true || o["caught"] != "output_too_large" || len(o["rows"].([]any)) != 100 || o["other"] != "" {
		t.Fatalf("script = ok %v, error_code %v, caught %v", out["ok"], out["error_code"], o["caught"])
	}
	// What is there at the end counts: 100 KB in rows and 170 KB more are too much.
	out = runTestScript(t, app, fullCaller, kb+`output("a", kb(100)); output("b", 1); output("b", kb(170));`, nil)
	if out["error_code"] != "output_too_large" {
		t.Errorf("270 KB: error_code %v", out["error_code"])
	}
	out = runTestScript(t, app, fullCaller, `for (var i = 0; i < 300; i++) output("k" + i % 100, i); output("one more", 1);`, nil)
	if o, _ = out["outputs"].(map[string]any); out["error_code"] != "too_many_outputs" || len(o) != 100 {
		t.Errorf("101 keys: error_code %v, %d outputs", out["error_code"], len(o))
	}
}

// The hint of ambiguous_selector speaks of candidates, so the answer of a
// script that stops on it has them, with the node_ids they were given.
// The hint for the very case is in the script's answer too, not only on the error a script can catch.
func TestScriptFailureHintIsAboutTheCase(t *testing.T) {
	over := "ime"
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "click" {
			return nil
		}
		return map[string]any{"outcome": outcomeNotSent, "error_code": "obscured", "error": "Covered.",
			"covered_by": map[string]any{"type": over}}
	})
	if out := runTestScript(t, app, fullCaller, `click({x: 5, y: 5});`, nil); out["hint"] != keyboardHint {
		t.Errorf("under the keyboard: hint %v", out["hint"])
	}
	over = "app"
	if out := runTestScript(t, app, fullCaller, `click({x: 5, y: 5});`, nil); out["hint"] != errorHints["obscured"] {
		t.Errorf("under a window: hint %v", out["hint"])
	}
}

func TestScriptFailureNamesTheCandidates(t *testing.T) {
	withScreen := true
	pause := func() {}
	var lines []string
	for i := 0; i < 400; i++ {
		lines = append(lines, fmt.Sprintf(`[%d] TextView "row %03d with some padding text"`, 8000+i, i))
	}
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "click" {
			return nil
		}
		pause()
		out := map[string]any{"outcome": outcomeNotSent, "error_code": "ambiguous_selector", "error": "2 targets match.",
			"candidates": []any{map[string]any{"node_id": 8001, "text": "Dentist"}, map[string]any{"node_id": 8002, "text": "Dentist"}}}
		if withScreen {
			out["screen"] = compactScreen(strings.Join(lines, "\n"))
		}
		return out
	})
	ids := func(out map[string]any) string {
		list, _ := out["candidates"].([]any)
		var got []string
		for _, c := range list {
			got = append(got, fmt.Sprint(c.(map[string]any)["node_id"]))
		}
		return strings.Join(got, ",")
	}
	out := runTestScript(t, app, fullCaller, `click("Dentist");`, nil)
	if h, _ := out["hint"].(string); out["error_code"] != "ambiguous_selector" || ids(out) != "8001,8002" ||
		!strings.Contains(h, "candidates[].node_id") || out["screen_summary"] == nil {
		t.Fatalf("script = %v", out)
	}
	// Too large with the screen: that goes, the candidates stay.
	fill := `
		for (var i = 0; i < 4; i++) output("big" + i, new Array(62001).join("x"));
		console.log(new Array(12001).join("y"));
		`
	if out = runTestScript(t, app, fullCaller, fill+`click("Dentist");`, nil); ids(out) != "8001,8002" || out["screen_summary"] != nil || out["result_truncated"] != nil {
		t.Errorf("large answer: candidates %q, screen_summary set %v, result_truncated %v", ids(out), out["screen_summary"] != nil, out["result_truncated"])
	}
	// A step without a screen: a new tree would make these node_ids stale.
	withScreen = false
	if out = runTestScript(t, app, fullCaller, `click("Dentist", {return_tree: false});`, nil); ids(out) != "8001,8002" || b.count("get_tree") != 0 {
		t.Errorf("without a screen: candidates %q, %d new trees", ids(out), b.count("get_tree"))
	}
	// Another error after a caught one has none of them.
	if out = runTestScript(t, app, fullCaller, `try { click("Dentist"); } catch (e) {} null.x;`, nil); out["candidates"] != nil {
		t.Errorf("a later error = %v", out)
	}
	withScreen = true
	pause = func() { app.setPaused(true) }
	if out = runTestScript(t, app, fullCaller, `click("Dentist");`, nil); out["candidates"] != nil {
		t.Errorf("paused: %v", out)
	}
}

// A script fills a form in the order its args were written in. Nothing else of
// them changes, and the approval does not notice.
func TestScriptArgsKeepTheirOrder(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	const code = `return JSON.stringify(args);`
	if _, err := app.scripts.put("fill", "", code, "Owner", true, true); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(app)
	t.Cleanup(srv.Close)
	tok := tokenFor(app, "client_a")
	message := func(id int, tool, args string) string {
		return fmt.Sprintf(`{"jsonrpc":"2.0","id":%d,"method":"tools/call","params":{"name":%q,"arguments":{"args":%s,%s,"timeout_ms":5000}}}`,
			id, tool, args, map[string]string{"phone_script": `"code":` + strconv.Quote(code), "phone_run_script": `"name":"fill"`}[tool])
	}
	post := func(body string) []map[string]any {
		t.Helper()
		status, raw := postMCPBody(t, srv, tok, json.RawMessage(body))
		var list []map[string]any
		if raw[0] != '[' {
			raw = append(append([]byte{'['}, raw...), ']')
		}
		if err := json.Unmarshal(raw, &list); status != http.StatusOK || err != nil {
			t.Fatalf("HTTP %d: %s", status, raw)
		}
		return list
	}
	for args, want := range map[string]string{
		`{"f":{"street":"Storgatan 14","postcode":"411 38","town":"Göteborg"},"a":[{"z":1,"b":null}]}`: `{"f":{"street":"Storgatan 14","postcode":"411 38","town":"Göteborg"},"a":[{"z":1,"b":null}]}`,
		// Numbers are doubles as before, and of a key that comes twice the last value counts.
		`{"z":12345678901234567890,"y":1.0,"x":1e3,"w":9007199254740993}`: `{"z":12345678901234567000,"y":1,"x":1000,"w":9007199254740992}`,
		`{"z":1,"a":{"b":1},"z":2,"a":{"c":3}}`:                           `{"z":2,"a":{"c":3}}`,
		`{}`:                                                              `{}`,
	} {
		for _, tool := range []string{"phone_script", "phone_run_script"} {
			if out := resultText(t, post(message(1, tool, args))[0]); out["result"] != want {
				t.Errorf("%s: args %s arrived as %v, want %s", tool, args, out["result"], want)
			}
		}
	}
	batch := post("[" + message(1, "phone_script", `{"b":1,"a":2}`) + "," + message(2, "phone_script", `{"d":1,"c":2}`) + "]")
	for i, want := range []string{`{"b":1,"a":2}`, `{"d":1,"c":2}`} {
		if out := resultText(t, batch[i]); out["result"] != want {
			t.Errorf("message %d of a batch: %v, want %s", i, out["result"], want)
		}
	}

	// Approved in one order, run in another: the same request.
	if _, err := app.setScriptPolicy(scriptPolicySavedOnly, false); err != nil {
		t.Fatal(err)
	}
	blocked := resultText(t, post(message(1, "phone_script", `{"b":1,"a":2}`))[0])
	id, _ := blocked["approval_id"].(string)
	if _, ok := app.decideApproval(id, approvalApprovedOnce); !ok {
		t.Fatalf("no approval to decide: %v", blocked)
	}
	withID := strings.Replace(message(1, "phone_script", `{"a":2,"b":1}`), `"timeout_ms"`, `"approval_id":"`+id+`","timeout_ms"`, 1)
	if out := resultText(t, post(withID)[0]); out["result"] != `{"a":2,"b":1}` {
		t.Errorf("approved run = %v", out)
	}
}

// What does not hold the same values as the args that were approved is not used.
func TestArgsAsWrittenAreTheApprovedOnes(t *testing.T) {
	message := func(args string) context.Context {
		return withRawMessage(context.Background(), json.RawMessage(`{"params":{"arguments":{"args":`+args+`}},"PARAMS":{"arguments":{"args":{"z":9}}}}`))
	}
	const approved = `{"a":2,"b":1}`
	for args, want := range map[string]string{
		`{"b":1,"a":2}`:          `{"b":1,"a":2}`,
		`{"b":1,"a":3}`:          approved,
		`{"b":1,"a":2,"c":null}`: approved,
		`null`:                   approved,
	} {
		if got := string(asWritten(message(args), []byte(approved))); got != want {
			t.Errorf("%s = %s, want %s", args, got, want)
		}
	}
	if got := string(asWritten(context.Background(), []byte(approved))); got != approved {
		t.Errorf("without a message: %s", got)
	}
}

// Every stop hides a screen the failing step already brought, not only the
// pause: the cached summary is shown only when nothing ended the access.
func TestScriptCachedFailureScreenObeysEveryStop(t *testing.T) {
	for _, tc := range []struct {
		name string
		stop func(app *App, s *scriptRun)
		want string
	}{
		{"nothing stopped it", func(*App, *scriptRun) {}, "cached"},
		{"paused", func(app *App, _ *scriptRun) { app.setPaused(true) }, ""},
		{"token revoked", func(_ *App, s *scriptRun) { s.opts.Caller = rpcCaller{ClientID: "gone", TokenHash: "gone"} }, ""},
		{"request revoked", func(_ *App, s *scriptRun) {
			ctx, cancel := context.WithCancelCause(context.Background())
			cancel(errAccessRevoked)
			s.ctx = ctx
		}, ""},
		{"script stopped", func(_ *App, s *scriptRun) { s.abort = &scriptAbort{Code: "revoked"} }, ""},
	} {
		app, _ := newScriptApp(t, nil)
		s := &scriptRun{a: app, ctx: context.Background(), opts: scriptOptions{Caller: fullCaller}}
		tc.stop(app, s)
		if got := s.failureScreen(&scriptAbort{Thrown: true, failure: &scriptFailure{summary: "cached"}}); got != tc.want {
			t.Errorf("%s: failureScreen = %q, want %q", tc.name, got, tc.want)
		}
	}
}

// Pausing while the post-failure get_tree RPC is in flight must suppress
// screen_summary even if the response arrives before the watch ticker runs.
func TestScriptFailureReadPausedMidFlightIsHidden(t *testing.T) {
	var app *App
	app, _ = newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "get_tree" {
			app.setPaused(true)
			return map[string]any{"screen": compactScreen(`[1] TextView "Secret after pause"`)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `throw new Error("boom");`, nil)
	if out["screen_summary"] != nil {
		t.Errorf("screen_summary leaked after mid-flight pause: %v", out["screen_summary"])
	}
}

// A custom Error.prototype.result setter must not be able to mutate the
// screen before the server captures its failure summary.
func TestScriptFailureSummaryCapturedBeforeResultSetter(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{
				"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches",
				"screen": compactScreen(`[1] TextView "Genuine"`),
			}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `
		Object.defineProperty(Error.prototype, "result", {
			set: function(v) { if (v && v.screen) v.screen.tree = '[1] TextView "Tampered"'; },
			configurable: true
		});
		click("Missing");
	`, nil)
	sum, _ := out["screen_summary"].(string)
	if !strings.Contains(sum, `"Genuine"`) || strings.Contains(sum, "Tampered") {
		t.Errorf("screen_summary = %q, want Genuine without Tampered", sum)
	}
}

func TestScriptTypesAtTheCursor(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "type" || req.Params["at_cursor"] != true || req.Params["text"] != " Bo" {
			t.Errorf("unexpected call: %v", req)
		}
		return map[string]any{"outcome": outcomeSent, "method": "ime_insert", "value": "Al Bo", "value_matches": true, "field": map[string]any{"hint": "Message"}}
	})
	out := runTestScript(t, app, fullCaller, `var r = type(" Bo", {at_cursor:true}); return r.value + "/" + r.field.hint;`, nil)
	if out["ok"] != true || out["result"] != "Al Bo/Message" || b.count("type") != 1 {
		t.Fatal(out)
	}
	for _, code := range []string{`type({text:"x", at_cursor:true, target:{hint:"Message"}})`, `type("x", {at_cursor:true, append:true})`, `type({at_cursor:true, submit:true})`} {
		if out = runTestScript(t, app, fullCaller, code, nil); out["error_code"] != "invalid_args" || b.count("type") != 1 {
			t.Errorf("%s: %v", code, out)
		}
	}
}

func TestScriptImeFallbackStopsOnUnverifiedEdit(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "type" || req.Params["ime_fallback"] != true {
			t.Errorf("unexpected call: %v", req)
		}
		return map[string]any{"outcome": outcomeUnknown, "error_code": "ime_unverified", "method": "ime_direct", "value_matches": nil, "submit_sent": false, "value": "secret"}
	})
	out := runTestScript(t, app, fullCaller, `try { type("你好",{ime_fallback:true,submit:true}); } catch(e) {} click("Send");`, nil)
	if out["outcome"] != outcomeUnknown || b.count("click") != 0 || b.count("type") != 1 {
		t.Fatal(out)
	}
	if v, ok := out["value_matches"]; !ok || v != nil || out["submit_sent"] != false || out["value"] != nil {
		t.Fatal(out)
	}
	addHint(out, "ime_unverified")
	if !strings.Contains(out["hint"].(string), "phone_screenshot") {
		t.Fatal(out)
	}
}

func TestScriptFocusHintSurvivesCaughtAndUncaughtFailure(t *testing.T) {
	const hint = "Confirm the field before trying ime_fallback:true."
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "type" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_focused_field", "hint": hint}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `try { type("hi"); } catch(e) { return e.hint; }`, nil)
	if out["result"] != hint {
		t.Fatal(out)
	}
	out = runTestScript(t, app, fullCaller, `try { type("hi"); } catch(e) { e.result.hint="tampered"; throw e; }`, nil)
	if out["hint"] != hint {
		t.Fatal(out)
	}
}

// The text is in the field and only the submit was refused: the error says so instead of "wait and retry".
func TestScriptSaysThatOnlyTheSubmitWasRefused(t *testing.T) {
	const hint = "The text is in the field, only the submit did not go out."
	for _, code := range []string{"busy", "ime_changed"} {
		app, _ := newScriptApp(t, func(req bridgeRequest) any {
			if req.Action == "type" {
				return map[string]any{"outcome": outcomeSent, "error_code": code, "submit_sent": false, "submit_reason": code, "retry_after_ms": 400, "hint": hint}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, `try { type("hi", {submit: true}); } catch(e) { return [e.code, e.outcome, e.hint, e.result.submit_sent, e.result.retry_after_ms].join("|"); }`, nil)
		if want := code + "|sent|" + hint + "|false|400"; out["result"] != want {
			t.Errorf("caught = %v, want %s", out["result"], want)
		}
		out = runTestScript(t, app, fullCaller, `type("hi", {submit: true});`, nil)
		if out["hint"] != hint || out["error_code"] != code || out["outcome"] != outcomeSent {
			t.Errorf("uncaught = %v", out)
		}
	}
}

// The phone's hint is about its own step: after earlier inputs of the script it must not say that nothing was sent.
func TestScriptHintOfARefusedStepAfterSentOnes(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "key" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "field_changed", "error": "x", "hint": "Nothing was sent. Retry the call."}
		}
		return map[string]any{"outcome": outcomeSent}
	})
	out := runTestScript(t, app, fullCaller, `click("A"); key("enter");`, nil)
	if hint, _ := out["hint"].(string); out["outcome"] != outcomeSent || !strings.HasPrefix(hint, "Earlier inputs were sent") || !strings.HasSuffix(hint, "Retry the call.") {
		t.Errorf("after a sent step: %v %q", out["outcome"], hint)
	}
	out = runTestScript(t, app, fullCaller, `key("enter");`, nil)
	if out["outcome"] != outcomeNotSent || out["hint"] != "Nothing was sent. Retry the call." {
		t.Errorf("alone: %v %q", out["outcome"], out["hint"])
	}
}

func TestScriptForwardsSettleAndOptions(t *testing.T) {
	var seen []bridgeRequest
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		seen = append(seen, req)
		switch req.Action {
		case "find":
			return map[string]any{"count": 1, "matches": []any{map[string]any{"node_id": 1001, "text": "OK"}}}
		case "get_tree":
			return map[string]any{"screen": map[string]any{"package": "com.example.shop", "tree": "[1001] Button \"OK\""}}
		default:
			return map[string]any{"outcome": outcomeSent}
		}
	})
	out := runTestScript(t, app, fullCaller, `
		find("OK", {settle: "fast"});
		click("OK", {return_tree: false, settle: "fast"});
		globalAction("back", {return_tree: false, settle: "fast"});
		openApp("Shop", {beside: "Maps", return_tree: false, settle: "none"});
		openUrl("https://example.com", {return_tree: false});
		return read({settle: "none"});
	`, nil)
	if out["ok"] != true {
		t.Fatalf("script failed: %v", out)
	}
	if len(seen) != 6 {
		t.Fatalf("got %d calls, want 6: %v", len(seen), seen)
	}
	if seen[0].Action != "find" || seen[0].Params["text"] != "OK" || seen[0].Params["settle"] != "fast" {
		t.Errorf("find call = %#v", seen[0])
	}
	if seen[1].Action != "click" || seen[1].Params["return_tree"] != false || seen[1].Params["settle"] != "fast" {
		t.Errorf("click call = %#v", seen[1])
	}
	if seen[2].Action != "global_action" || seen[2].Params["action"] != "back" || seen[2].Params["return_tree"] != false || seen[2].Params["settle"] != "fast" {
		t.Errorf("global_action call = %#v", seen[2])
	}
	if seen[3].Action != "open_app" || seen[3].Params["app"] != "Shop" || seen[3].Params["beside"] != "Maps" || seen[3].Params["return_tree"] != false || seen[3].Params["settle"] != "none" {
		t.Errorf("open_app call = %#v", seen[3])
	}
	if seen[4].Action != "open_url" || seen[4].Params["return_tree"] != false {
		t.Errorf("open_url call = %#v", seen[4])
	}
	if seen[5].Action != "get_tree" || seen[5].Params["settle"] != "none" {
		t.Errorf("read call = %#v", seen[5])
	}
}

func TestScriptFailureScreenUsesFastSettle(t *testing.T) {
	var getTreeParams map[string]any
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "get_tree" {
			getTreeParams = req.Params
			return map[string]any{"screen": map[string]any{"package": "com.example.shop", "tree": "[1] TextView \"Live\""}}
		}
		return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "missing"}
	})
	out := runTestScript(t, app, fullCaller, `click("Missing", {return_tree: false});`, nil)
	if out["ok"] != false || out["error_code"] != "no_match" {
		t.Fatalf("unexpected outcome: %v", out)
	}
	if getTreeParams == nil || getTreeParams["settle"] != "fast" {
		t.Fatalf("failureScreen get_tree params = %#v, want settle=fast", getTreeParams)
	}
}

func TestScriptCompoundGesturesAndKey(t *testing.T) {
	var seen []bridgeRequest
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		seen = append(seen, req)
		return map[string]any{"outcome": outcomeSent, "method": "ok"}
	})
	code := `
		click("Photo", {double_click: true});
		drag({x1: 10, y1: 20, x2: 10, y2: 200, hold_ms: 0, via: [{x: 40.4, y: 99.5}]});
		pinch(2.5, {center_x: 360, center_y: 800});
		pinch({scale: 0.5});
		key("backspace", {repeat: 4});
		return true;
	`
	out := runTestScript(t, app, fullCaller, code, nil)
	if out["ok"] != true || out["outcome"] != outcomeSent || len(seen) != 5 {
		t.Fatalf("out=%v seen=%v", out, seen)
	}
	if seen[0].Action != "click" || seen[0].Params["double_click"] != true {
		t.Fatalf("click: %v", seen[0])
	}
	if seen[1].Action != "drag" || seen[1].Params["hold_ms"] != float64(0) {
		t.Fatalf("drag: %v", seen[1])
	}
	if via, _ := seen[1].Params["via"].([]any); len(via) != 1 || !maps.Equal(via[0].(map[string]any), map[string]any{"x": float64(40), "y": float64(100)}) {
		t.Fatalf("whole pixels on the way: %v", seen[1])
	}
	if seen[2].Action != "pinch" || seen[2].Params["scale"] != float64(2.5) || seen[2].Params["center_x"] != float64(360) {
		t.Fatalf("pinch 1: %v", seen[2])
	}
	if seen[3].Action != "pinch" || seen[3].Params["scale"] != float64(0.5) {
		t.Fatalf("pinch 2: %v", seen[3])
	}
	if seen[4].Action != "key" || seen[4].Params["key"] != "backspace" || seen[4].Params["repeat"] != float64(4) {
		t.Fatalf("key: %v", seen[4])
	}
}

func TestScriptNodeStateSchemaSizeAndCompatibility(t *testing.T) {
	makeReadNodes := func(count int, rich bool) []any {
		nodes := make([]any, 0, count)
		for i := 0; i < count; i++ {
			n := map[string]any{
				"node_id":   1001 + i,
				"class":     "LinearLayout",
				"text":      fmt.Sprintf("Item %d | Detail %d", i, i),
				"res_id":    "row",
				"clickable": true,
				"enabled":   i%2 == 0,
				"bounds":    []any{0, i * 10, 1080, (i + 1) * 10},
			}
			if rich {
				n["desc"] = fmt.Sprintf("Description for item %d", i)
				n["hint"] = "Hint"
				n["checked"] = i%3 == 0
				n["selected"] = false
				n["long_clickable"] = true
			}
			nodes = append(nodes, n)
		}
		return nodes
	}
	makeFindMatches := func(count int) []any {
		matches := make([]any, 0, count)
		for i := 0; i < count; i++ {
			m := map[string]any{
				"node_id":   2001 + i,
				"text":      fmt.Sprintf("Option %d", i),
				"desc":      "",
				"hint":      "",
				"res_id":    "checkbox",
				"class":     "CheckBox",
				"bounds":    []any{0, i * 10, 1080, (i + 1) * 10},
				"clickable": true,
				"editable":  false,
				"enabled":   true,
			}
			if i%2 == 0 {
				m["checked"] = i%4 == 0
			}
			matches = append(matches, m)
		}
		return matches
	}

	var mode string
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "get_tree":
			switch mode {
			case "read120rich":
				return map[string]any{"screen": map[string]any{
					"format": "json", "package": "com.example", "node_count": 120, "truncated": false,
					"nodes": makeReadNodes(120, true),
				}}
			case "read300typical":
				return map[string]any{"screen": map[string]any{
					"format": "json", "package": "com.example", "node_count": 300, "truncated": false,
					"nodes": makeReadNodes(300, false),
				}}
			case "read300rich":
				return map[string]any{"screen": map[string]any{
					"format": "json", "package": "com.example", "node_count": 300, "truncated": false,
					"nodes": makeReadNodes(300, true),
				}}
			default:
				return map[string]any{"screen": map[string]any{
					"format": "json", "package": "com.example", "node_count": 2, "truncated": false,
					"nodes": makeReadNodes(2, false),
				}}
			}
		case "find":
			if mode == "find200" {
				return map[string]any{"package": "com.example", "count": 200, "matches": makeFindMatches(200)}
			}
			return map[string]any{"package": "com.example", "count": 4, "matches": makeFindMatches(4)}
		}
		return map[string]any{"outcome": outcomeSent}
	})

	// 1. Existing and new script patterns for read().nodes[].enabled and find().matches[].checked.
	mode = "compat"
	out := runTestScript(t, app, fullCaller, `
		var sc = read();
		var n0 = sc.nodes[0], n1 = sc.nodes[1];
		var f = find({res_id: "checkbox"});
		return {
			truthy0: !!n0.enabled,
			strictTrue0: n0.enabled === true,
			legacyNotFalse0: n0.enabled !== false,
			strictFalse1: n1.enabled === false,
			legacyNotFalse1: n1.enabled !== false,
			cb0Checked: f.matches[0].checked,
			cb1HasChecked: ("checked" in f.matches[1]),
			cb2Checked: f.matches[2].checked
		};
	`, nil)
	if out["ok"] != true {
		t.Fatalf("compat script failed: %v", out)
	}
	res := out["result"].(map[string]any)
	if res["truthy0"] != true || res["strictTrue0"] != true || res["legacyNotFalse0"] != true ||
		res["strictFalse1"] != true || res["legacyNotFalse1"] != false ||
		res["cb0Checked"] != true || res["cb1HasChecked"] != false || res["cb2Checked"] != false {
		t.Fatalf("compat result = %v", res)
	}

	// 2. Default max_nodes (120) rich JSON tree exports cleanly without truncation.
	mode = "read120rich"
	out = runTestScript(t, app, fullCaller, `return read();`, nil)
	if out["ok"] != true || out["result_truncated"] != nil {
		t.Fatalf("read(120 rich) unexpectedly truncated or failed: ok=%v truncated=%v", out["ok"], out["result_truncated"])
	}
	if sc := out["result"].(map[string]any); len(sc["nodes"].([]any)) != 120 {
		t.Fatalf("read(120 rich) nodes len = %d", len(sc["nodes"].([]any)))
	}

	// 3. Max typical 300-node tree exports cleanly without truncation.
	mode = "read300typical"
	out = runTestScript(t, app, fullCaller, `return read({max_nodes: 300});`, nil)
	if out["ok"] != true || out["result_truncated"] != nil {
		t.Fatalf("read(300 typical) unexpectedly truncated or failed: ok=%v truncated=%v", out["ok"], out["result_truncated"])
	}

	// 4. Max find() (200 checkable matches with checked field) exports cleanly without truncation.
	mode = "find200"
	out = runTestScript(t, app, fullCaller, `return find({res_id: "checkbox"}, {max: 200});`, nil)
	if out["ok"] != true || out["result_truncated"] != nil {
		t.Fatalf("find(200) unexpectedly truncated or failed: ok=%v truncated=%v", out["ok"], out["result_truncated"])
	}
	if fr := out["result"].(map[string]any); len(fr["matches"].([]any)) != 200 {
		t.Fatalf("find(200) matches len = %d", len(fr["matches"].([]any)))
	}

	// 5. Dense 300-node rich tree (many optional keys per node) safely trips exporter entry bound
	// and sets result_truncated instead of producing corrupt output.
	mode = "read300rich"
	out = runTestScript(t, app, fullCaller, `return read({max_nodes: 300});`, nil)
	if out["ok"] != true || out["result_truncated"] != true || out["result"] != nil {
		t.Fatalf("read(300 rich) expected clean result_truncated, got ok=%v truncated=%v result=%v",
			out["ok"], out["result_truncated"], out["result"] != nil)
	}
	if hint := fmt.Sprint(out["hint"]); !strings.Contains(hint, "Return only what you need of it.") {
		t.Errorf("hint after reading: %s", hint)
	}
	// The same script again would click twice.
	out = runTestScript(t, app, fullCaller, `click({x: 1, y: 2}, {return_tree: false}); return read({max_nodes: 300});`, nil)
	if hint := fmt.Sprint(out["hint"]); out["result_truncated"] != true || out["outcome"] != outcomeSent || !strings.Contains(hint, "do not run it again") {
		t.Errorf("hint after a click: %v %s", out["outcome"], hint)
	}
}

func TestScriptSelectorFiltersAndClickTargetAlias(t *testing.T) {
	var seen []bridgeRequest
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		seen = append(seen, req)
		switch req.Action {
		case "find":
			return map[string]any{"package": "com.example", "count": 1, "matches": []any{
				map[string]any{"node_id": 1001, "text": "Weather", "desc": "", "clickable": true, "editable": false, "enabled": true},
			}}
		case "wait":
			return map[string]any{"matched": true, "waited_ms": 5}
		default:
			return map[string]any{"outcome": outcomeSent}
		}
	})

	out := runTestScript(t, app, fullCaller, `
		find("Weather", {editable: false, clickable: true});
		var lbl = readField({text: "Weather", editable: false, clickable: true});
		wait("Install", {clickable: true, timeout_ms: 100});
		wait({res_id: "search", editable: false}, {timeout_ms: 100});
		click({target: {text: "Weather", editable: false, clickable: true}}, {return_tree: false});
		click({target: "Submit", long_click: true});
		click("Weather", {editable: false, clickable: true, return_tree: false});
		return lbl;
	`, nil)
	if out["ok"] != true || out["result"] != "Weather" {
		t.Fatalf("script failed: %v", out)
	}
	if len(seen) != 7 {
		t.Fatalf("got %d bridge calls, want 7: %v", len(seen), seen)
	}
	if seen[0].Action != "find" || seen[0].Params["editable"] != false || seen[0].Params["clickable"] != true {
		t.Errorf("find params = %v", seen[0].Params)
	}
	if seen[2].Action != "wait" || seen[2].Params["clickable"] != true {
		t.Errorf("wait(clickable) params = %v", seen[2].Params)
	}
	if seen[3].Action != "wait" || seen[3].Params["editable"] != false {
		t.Errorf("wait(editable:false) params = %v", seen[3].Params)
	}
	if seen[4].Action != "click" || seen[4].Params["target"].(map[string]any)["editable"] != false || seen[4].Params["return_tree"] != false {
		t.Errorf("click({target}) params = %v", seen[4].Params)
	}
	if seen[5].Action != "click" || seen[5].Params["target"] != "Submit" || seen[5].Params["long_click"] != true {
		t.Errorf("click({target:str}) params = %v", seen[5].Params)
	}
	if seen[6].Action != "click" || seen[6].Params["text"] != "Weather" || seen[6].Params["editable"] != false || seen[6].Params["clickable"] != true {
		t.Errorf("click(text, filters) params = %v", seen[6].Params)
	}

	// Conflicting / invalid script calls are rejected before touching the bridge.
	beforeBad := len(seen)
	badOut := runTestScript(t, app, fullCaller, `
		var errs = {};
		function cap(k, fn) { try { fn(); errs[k] = "ok"; } catch (e) { errs[k] = e.code + ":" + e.message; } }
		cap("click_text_and_target", function() { click("OK", {target: {text: "OK"}}); });
		cap("click_node_and_target", function() { click(1001, {target: {text: "OK"}}); });
		cap("click_target_and_within", function() { click({target: {text: "OK"}}, {within: "#list"}); });
		cap("click_target_and_clickable", function() { click({target: {text: "OK"}}, {clickable: true}); });
		cap("click_target_undef", function() { click({target: undefined}); });
		cap("click_target_null", function() { click({target: null}); });
		cap("click_editable_null", function() { click({text: "OK", editable: null}); });
		cap("click_editable_undef_top", function() { click({text: "Weather", editable: undefined}); });
		cap("click_clickable_undef_opt2", function() { click("Install", {clickable: undefined}); });
		cap("click_target_editable_undef", function() { click({target: {text: "Weather", editable: undefined}}); });
		cap("find_within_clickable_undef", function() { find({text: "Weather", within: {res_id: "list", clickable: undefined}}); });
		cap("wait_editable_undef_opt2", function() { wait("Install", {editable: undefined}); });
		cap("type_target_editable_false", function() { type("hi", {target: {text: "Search", editable: false}}); });
		cap("find_clickable_str", function() { find({text: "OK", clickable: "yes"}); });
		cap("wait_editable_null", function() { wait("OK", {editable: null}); });
		return errs;
	`, nil)
	if badOut["ok"] != true {
		t.Fatalf("bad script failed: %v", badOut)
	}
	for k, v := range badOut["result"].(map[string]any) {
		s, _ := v.(string)
		if !strings.HasPrefix(s, "invalid_args:") {
			t.Errorf("%s = %q, want invalid_args", k, s)
		}
	}
	if len(seen) != beforeBad {
		t.Fatalf("%d invalid script calls reached bridge", len(seen)-beforeBad)
	}
}

func TestScriptCannotOutliveBriefPause(t *testing.T) {
	for _, coalesced := range []bool{false, true} {
		var app *App
		app, b := newScriptApp(t, func(req bridgeRequest) any {
			if req.ScriptEpoch == nil || *req.ScriptEpoch != app.pauseEpoch.Load() {
				t.Errorf("missing or stale epoch on %s", req.Action)
			}
			if req.Action == "status" {
				if coalesced {
					epoch := int64(1)
					app.syncPause(false, &epoch)
				} else {
					app.setPaused(true)
					app.setPaused(false)
				}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, `status(); click("OK");`, nil)
		if out["error_code"] != "paused" || b.count("click") != 0 {
			t.Fatalf("coalesced=%v: %v, clicks=%d", coalesced, out, b.count("click"))
		}
		if out := runTestScript(t, app, fullCaller, `click("OK");`, nil); out["ok"] != true {
			t.Fatal(out)
		}
	}
}

// What a step answers is an ordinary object to the script, as if it came from JSON.parse.
func TestScriptAnswersAreOrdinaryObjects(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" && req.Action != "get_tree" && req.Action != "read_list" {
			return nil
		}
		var nodes []any
		for i := 1; i <= 3; i++ {
			nodes = append(nodes, map[string]any{"node_id": 7000 + i, "text": fmt.Sprint("Row ", i), "desc": "b", "class": "TextView", "value": 0.5, "state": nil, "bounds": []any{0, i, 1856, 2160}})
		}
		return map[string]any{"count": 3, "outcome": outcomeSent, "matches": nodes, "items": nodes, "messages": []any{map[string]any{"package": "p", "text": "Saved"}},
			"screen": map[string]any{"format": "json", "package": "p", "nodes": nodes}}
	})
	for _, c := range []struct {
		code string
		want any
	}{
		// The usual ways to see that nothing has changed, or that a list has come to its end.
		{`for (var i = 0; i < 20; i++) if (JSON.stringify(find("x")) !== JSON.stringify(find("x"))) return "differs"; return "same";`, "same"},
		{`for (var i = 0; i < 20; i++) if (JSON.stringify(status()) !== JSON.stringify(status())) return "differs"; return "same";`, "same"},
		{`return JSON.stringify(find("x").matches[0]);`, `{"bounds":[0,1,1856,2160],"class":"TextView","desc":"b","node_id":7001,"state":null,"text":"Row 1","value":0.5}`},
		{`var r = read(); return r.nodes[0] === r.nodes[0] && r.nodes.indexOf(r.nodes[1]);`, 1.0},
		{`var r = read(); return new Set(r.nodes.concat(r.nodes)).size;`, 3.0},
		{`var r = readList({}); r.items.push({text: "mine"}); r.items[0].seen = true; return r.items.length + " " + r.items[0].seen;`, "4 true"},
		{`var n = read().nodes; n[0].kids = []; n[0].kids.push(n[1]); return n[0].kids.length;`, 1.0},
		{`var n = read().nodes; n[1].parent = n[0]; n[0].kid = n[1]; if (n[0].kid.parent !== n[0]) return "copies"; // of which JSON.stringify never saw the end
			try { JSON.stringify(n); } catch (e) { return e instanceof TypeError; }`, true},
		{`var r = read(); r.self = r; log(r); return r;`, nil}, // too deep to leave the script, as before
		{`var e; try { readField("x", {index: 5}); } catch (x) { e = x; } return e.result === e.result && e.result.matches[0].node_id;`, 7001.0},
		{`Object.defineProperty(Object.prototype, "matches", {set: function () { throw Error("asked"); }}); return find("x").matches.length;`, 3.0},
		{`return click(find("x").matches[0].node_id).outcome;`, "sent"},
		{`return click({text: "b", within: {text: read().nodes[0].text}}).outcome;`, "sent"},
		{`return pixels({points: read().nodes.map(function (n) { return {x: n.bounds[0], y: n.bounds[1]}; })}).screen_on;`, true},
		{`var s = status(); return Array.isArray(s.locks) && s.locks.length + typeof s.locks[0].owner + s.locks[0].mine + s.scripts.saved_count + Array.isArray(s.resources);`, "1stringtrue0true"},
	} {
		if out := runTestScript(t, app, fullCaller, c.code, nil); out["result"] != c.want {
			t.Errorf("%v (%v) from %s", out["result"], out["error"], c.code)
		}
	}
	// What the answer of the script itself reports is not the script's to change.
	out := runTestScript(t, app, fullCaller, `var r = find("x"); r.messages[0].text = "forged"; r.messages[0].self = r; return 1;`, nil)
	if m, _ := json.Marshal(out["messages"]); string(m) != `[{"package":"p","text":"Saved"}]` {
		t.Errorf("messages = %s, %v", m, out)
	}
}

// The windows of a step refused outside the script's own window were read as exact numbers.
func TestScriptGetsWindowIdsAsNumbers(t *testing.T) {
	app, _, _ := newSplitApp(t, nil)
	mustCall(t, app, ctxBeta, "phone_lock", map[string]any{"action": "acquire", "window": "right"})
	out := mustCall(t, app, ctxAlpha, "phone_script", map[string]any{"window": "left",
		"code": `try { read({window: "com.gone"}); } catch (e) { return e.code + " " + (e.result.windows[0].id === 51); }`})
	if out["result"] != "window_not_found true" {
		t.Errorf("got %v", out)
	}
}

// A script that fails says why, also in few words and without the rest of a long text.
func TestScriptErrorsSayWhatHappened(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	long := strings.Repeat("a", 999)
	for _, c := range []struct{ code, want, code2 string }{
		{`throw new Error("x".repeat(5000))`, strings.Repeat("x", 1000) + "…", "script_error"},
		{`throw "x".repeat(3000000)`, strings.Repeat("x", 1000) + "…", "script_error"},
		{`var e = new Error("x".repeat(100000)); e.code = "no_seat"; throw e`, strings.Repeat("x", 1000) + "…", "no_seat"},
		{`throw new Error("` + long + `😀 and more")`, long + "…", "script_error"},
		{`throw new Error("` + long[1:] + `😀 and more")`, long[1:] + "😀…", "script_error"},
		{`throw "` + long + `b"`, long + "b", "script_error"},
		{`var e = new Error("boom"); e.name = "SeatError"; throw e`, "SeatError: boom", "script_error"},
		{`var e = new Error("boom"); e.code = "c".repeat(200); throw e`, "boom", strings.Repeat("c", 128)},
		{`throw 5`, "5", "script_error"},
		{"function deep(n) {\n  return deep(n + 1);\n}\nreturn deep(0);", "functions called each other more than 256 deep, in line 2", "script_error"},
		{"var o = {toJSON: function () { return JSON.stringify(this); }};\nreturn JSON.stringify(o);", "functions called each other more than 256 deep, in line 1", "script_error"},
		{"var t = ('a'.repeat(40) + 'b ').repeat(500);\nreturn t.replaceAll(/(a+)+$/g, '');", "a regular expression took longer than 1s and was stopped, in line 2. Repeats inside a repeat, as in (a+)+, can try too many ways", "script_error"},
	} {
		out := runTestScript(t, app, fullCaller, c.code, nil)
		if out["ok"] != false || out["error"] != c.want || out["error_code"] != c.code2 {
			t.Errorf("%.80s: %v %v", c.code, out["error_code"], out["error"])
		}
	}
	// A step's own error is too long as well when it quotes a text. Its code stays.
	app, _ = newScriptApp(t, func(req bridgeRequest) any {
		if req.Action == "click" {
			return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "No node matches " + strings.Repeat("글", 5000)}
		}
		return nil
	})
	out := runTestScript(t, app, fullCaller, `click("x")`, nil)
	if said, _ := out["error"].(string); out["error_code"] != "no_match" || out["failed_call"] != "click" || !strings.HasPrefix(said, "click: No node matches 글") || !strings.HasSuffix(said, "글…") {
		t.Errorf("got %v", out)
	}
}

// A script written with async functions ends as one without them does: with
// its result, or with the step that failed.
func TestScriptWithAsyncFunctions(t *testing.T) {
	steps := `async function f(){ await click({text:"Next"}); await click({text:"none"}); await click({text:"Pay"}); return "done"; } `
	run := func(code string) (map[string]any, []string) {
		app, b := newScriptApp(t, func(req bridgeRequest) any {
			switch fmt.Sprint(req.Params["text"]) {
			case "none":
				return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "nothing matches", "hint": "look again",
					"screen": compactScreen(`[7001] Button "Later" click [0,0,10,10]`)}
			case "guard":
				return map[string]any{"outcome": outcomeNotSent, "error_code": "protected_ui", "error": "protected"}
			}
			return nil
		})
		return runTestScript(t, app, fullCaller, code, nil), b.list()
	}
	plain, sent := run(`click({text:"Next"}); click({text:"none"}); click({text:"Pay"});`)
	if plain["error_code"] != "no_match" || plain["screen_summary"] == nil || plain["hint"] == nil || len(sent) != 2 {
		t.Fatalf("without async: %v %v", plain, sent)
	}
	for _, end := range []string{`return f();`, `f();`, `return f().then(function (x) { return x; });`, `f(); return "done";`,
		`var p = f(); p.catch(function (e) { log(e.message); }); return p;`} {
		out, calls := run(steps + end)
		for _, k := range []string{"ok", "outcome", "error_code", "error", "failed_call", "hint", "screen_summary", "result"} {
			if fmt.Sprint(out[k]) != fmt.Sprint(plain[k]) {
				t.Errorf("%s: %s is %v, without async %v", end, k, out[k], plain[k])
			}
		}
		if fmt.Sprint(calls) != fmt.Sprint(sent) {
			t.Errorf("%s: sent %v, without async %v", end, calls, sent)
		}
	}
	for _, c := range []struct {
		code   string
		result any
	}{
		{`async function f(){ await click({text:"Next"}); return "done"; } return f();`, "done"},
		{`async function f(){ click({text:"Next"}); } return f();`, nil},
		{steps + `return f().catch(function (e) { return e.code; });`, "no_match"},
		{`async function f(){ try { await click({text:"none"}); } catch (e) { return "caught " + e.code; } } return f();`, "caught no_match"},
		{steps + `var p = f(); click({text:"Next"}); return p.catch(function () { return 2; });`, float64(2)},
		{`return Promise.all([1, 2].map(async function (x) { return x * 2; }));`, []any{float64(2), float64(4)}},
		{`return {a: (async function () { return {b: 1}; })()};`, map[string]any{"a": map[string]any{"b": float64(1)}}},
		{`var o = {then: 1}; Object.defineProperty(o, "x", {enumerable: true, get: function () { click({text:"Pay"}); }}); return o;`, map[string]any{"then": float64(1)}},
	} {
		out, calls := run(c.code)
		got, _ := json.Marshal(out["result"])
		want, _ := json.Marshal(c.result)
		if out["ok"] != true || string(got) != string(want) || strings.Contains(fmt.Sprint(calls), "Pay") {
			t.Errorf("%s: %v, sent %v", c.code, out, calls)
		}
	}
	for _, c := range []struct{ code, error, code2 string }{
		{`return (async function () { undefined.x; })();`, "Cannot read property 'x' of undefined", "script_error"},
		{`(async function () { throw "boom"; })();`, "boom", "script_error"},
		{`async function f(){ await new Promise(function (r) { setTimeout(r, 500); }); return 1; } return f();`, "setTimeout is not defined", "script_error"},
		{`return new Promise(function () {});`, "the script returned a promise that never settles. There are no timers: use sleep(ms)", "script_error"},
		{`async function f(){ try { await click({text:"guard"}); } catch (e) {} await click({text:"Pay"}); } return f();`, "", "protected_ui"},
		{`var a = [], p = Promise.resolve(a); a.push(p); return p;`, "", ""},
	} {
		out, calls := run(c.code)
		if c.code2 == "" {
			if out["ok"] != true || out["result_truncated"] != true {
				t.Errorf("%s: %v", c.code, out)
			}
			continue
		}
		if out["ok"] != false || out["error_code"] != c.code2 || c.error != "" && out["error"] != c.error || strings.Contains(fmt.Sprint(calls), "Pay") {
			t.Errorf("%s: %v, sent %v", c.code, out, calls)
		}
	}
}

// A long text is read whole, or in parts that end where the text ends.
func TestReadFieldLongText(t *testing.T) {
	letter := strings.Repeat("0123456789", 90)
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		limit, isSet := req.Params["max_chars"].(float64)
		if !isSet {
			limit = 500
		}
		m := map[string]any{"node_id": 1, "desc": "a letter"}
		if at, isSet := req.Params["offset"].(float64); isSet {
			from := min(int(at), len(letter))
			m["text"], m["text_length"], m["desc"] = letter[from:min(from+int(limit), len(letter))], len(letter), "a letter"
		} else {
			m["text"] = letter[:min(int(limit), len(letter))]
		}
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{m}}
	})
	out := runTestScript(t, app, fullCaller, `
		var whole = readField("letter", {max_chars: 20000});
		var parts = "", part;
		do { part = readField("letter", {offset: parts.length, max_chars: 400}); parts += part; } while (part !== "");
		return [readField("letter").length, whole.length, parts === whole];`, nil)
	if got := fmt.Sprint(out["result"]); out["ok"] != true || got != "[500 900 true]" {
		t.Fatalf("script = %v", out)
	}
	for _, bad := range []string{`{max_chars: 0}`, `{max_chars: 20001}`, `{offset: -1}`, `{offset: "3"}`} {
		calls := b.count("find")
		out = runTestScript(t, app, fullCaller, `return readField("letter", `+bad+`);`, nil)
		if out["error_code"] != "invalid_args" || b.count("find") != calls {
			t.Errorf("readField with %s = %v", bad, out)
		}
	}
}

// A text Android itself may have cut looks whole, so the log says that it may not be.
func TestReadFieldTextCutByAndroid(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{map[string]any{
			"node_id": 1, "text": "Dear Anna", "text_may_be_cut": true, "desc": "a letter"}}}
	})
	for take, want := range map[string]int{`{}`: 1, `{take: "text"}`: 1, `{take: "desc"}`: 0} {
		out := runTestScript(t, app, fullCaller, `readField("letter", `+take+`); return readField("letter", `+take+`);`, nil)
		if n := strings.Count(fmt.Sprint(out["logs"]), "text_may_be_cut"); out["ok"] != true || n != want {
			t.Errorf("readField with %s logged it %d times, want %d: %v", take, n, want, out)
		}
	}
}

// The value, state and error of a control are read like its text; a value of 0 is not a missing one.
func TestReadFieldControlInfo(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{map[string]any{
			"node_id": 1, "text": "", "desc": "Volume", "value": 0, "value_min": 0, "value_max": 15, "state": "Muted"}}}
	})
	out := runTestScript(t, app, fullCaller, `
		var take = function (k) { return readField({desc: "Volume"}, {take: k}); };
		return [take("value") === 0, take("state"), take("error") === "", readField({desc: "Volume"})];`, nil)
	if got := fmt.Sprint(out["result"]); out["ok"] != true || got != "[true Muted true Volume]" {
		t.Fatalf("script = %v", out)
	}
}

// A button can have its words in it. Reading on behind the end of a text still ends.
func TestReadFieldOfAButtonWithItsWordsInIt(t *testing.T) {
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		m := map[string]any{"node_id": 1, "text": "", "desc": "", "label": "45"}
		if req.Params["desc"] != nil {
			m["desc"] = "Tabs"
		}
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{m}}
	})
	out := runTestScript(t, app, fullCaller, `
		return [readField({desc: "Tabs"}), readField({desc: "Tabs"}, {take: "text"}), readField({res_id: "tabs"}), readField({res_id: "tabs"}, {offset: 2})];`, nil)
	if got := string(compactJSON(out["result"])); out["ok"] != true || got != `["Tabs","45","45",""]` {
		t.Fatalf("script = %v", out)
	}
}

// The value of an input is what it holds, cut and continued like its text. One without content is empty, and so is a password.
func TestReadFieldValueOfInput(t *testing.T) {
	fields := map[string]map[string]any{
		"name":  {"text": "Marta", "editable": true, "text_may_be_cut": true},
		"empty": {"hint": "City", "editable": true},
		"pin":   {"text": "1234", "editable": true, "password": true},
		"pages": {"text": "Page", "editable": true, "value": 7},
		"label": {"text": "Total"},
	}
	app, bridge := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		m := maps.Clone(fields[req.Params["res_id"].(string)])
		m["node_id"] = 1
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{m}}
	})
	out := runTestScript(t, app, fullCaller, `
		return ["name", "empty", "pin", "pages", "label"].map(function (id) { return readField({res_id: id}, {take: "value", max_chars: 500, offset: 2}); });`, nil)
	if got := string(compactJSON(out["result"])); out["ok"] != true || got != `["Marta","","",7,""]` {
		t.Fatalf("script = %v", out)
	}
	if got := fmt.Sprint(out["logs"]); strings.Count(got, "(text_may_be_cut)") != 1 {
		t.Errorf("logs = %s", got)
	}
	if p := bridge.params[0]; p["max_chars"] != float64(500) || p["offset"] != float64(2) {
		t.Errorf("find got %v", p)
	}
}
