package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

var pairingInput = regexp.MustCompile(`<input[^>]*name="pairing_code"[^>]*>`)

// The page can be open in a browser on the phone, where a paired agent reads
// the screen. Only a password field keeps the code from it.
func TestPairingCodeIsTypedIntoAPasswordField(t *testing.T) {
	app, _, srv := newTestApp(t)
	id := registerClient(t, srv, testRedirect)
	form := authorizeForm(id, "")
	form.Del("pairing_code")
	_, consent := getPage(t, http.DefaultClient, srv.URL+"/oauth/authorize?"+form.Encode())
	_, wrong := postAuthorize(t, srv, authorizeForm(id, "999 999"))
	_, user := deviceRequest(t, srv, url.Values{"client_id": {deviceClient(t, srv, "none").ClientID}}, 200)
	device := verifyDevice(t, srv, user, false, 200)
	req := app.requestApproval(approvalRequest{Kind: approvalRunScript, ClientID: "client_x", Code: "return 1;"})
	_, signIn := getPage(t, http.DefaultClient, srv.URL+"/approve/"+req.ID)
	_, signInWrong := postPage(t, http.DefaultClient, srv.URL+"/approve/"+req.ID, url.Values{"login": {"1"}, "pairing_code": {"999999"}})
	for name, page := range map[string]string{"consent": consent, "consent after a wrong code": wrong, "device": device,
		"sign-in": signIn, "sign-in after a wrong code": signInWrong} {
		fields := pairingInput.FindAllString(page, -1)
		if len(fields) != 1 {
			t.Fatalf("%s: %d fields for the pairing code", name, len(fields))
		}
		for _, want := range []string{`type="password"`, `inputmode="numeric"`, `autocomplete="one-time-code"`} {
			if !strings.Contains(fields[0], want) {
				t.Errorf("%s: no %s in %s", name, want, fields[0])
			}
		}
		if strings.Contains(fields[0], "value=") || strings.Contains(page, "999 999") || strings.Contains(page, "999999") {
			t.Errorf("%s: the page repeats a code", name)
		}
		if strings.Contains(name, "wrong") && !strings.Contains(fields[0], "autofocus") {
			t.Errorf("%s: the field is not ready for another try", name)
		}
	}

	// And any page added later.
	files, _ := filepath.Glob("*.go")
	found := 0
	for _, f := range files {
		if strings.HasSuffix(f, "_test.go") {
			continue
		}
		src, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		for _, field := range pairingInput.FindAllString(string(src), -1) {
			found++
			if !strings.Contains(field, `type="password"`) {
				t.Errorf("%s: %s", f, field)
			}
		}
	}
	if found == 0 {
		t.Error("no field for the pairing code found in the sources")
	}
}

// privateAnswer is what the phone could send with everything that is read from the screen in it.
func privateAnswer(outcome string) map[string]any {
	m := map[string]any{"screen": compactScreen("PRIVATE"), "match": "PRIVATE", "matches": []any{"PRIVATE"}, "items": []any{"PRIVATE"},
		"messages": []any{"PRIVATE"}, "value_before": "PRIVATE", "windows": []any{"PRIVATE"}, "candidates": []any{"PRIVATE"},
		"text": "PRIVATE", "notifications": []any{"PRIVATE"}, "foreground_package": "PRIVATE", "base64": "PRIVATE", "later": "PRIVATE"}
	if outcome != "" {
		m["outcome"], m["submit_sent"] = outcome, false
	}
	return m
}

func TestNothingReadLeavesAfterAPause(t *testing.T) {
	for _, tc := range []struct {
		tool    string
		args    map[string]any
		outcome string
		code    string
	}{
		{"phone_wait", map[string]any{"text": "x"}, "", ""},
		{"phone_get_tree", nil, "", ""},
		{"phone_screenshot", nil, "", ""},
		{"phone_ocr", nil, "", ""},
		{"phone_status", nil, "", ""},
		{"phone_notifications", nil, "", ""},
		{"phone_clipboard", map[string]any{"action": "read"}, "", ""},
		{"phone_read_list", nil, outcomeSent, ""},
		{"phone_open_app", map[string]any{"app": "x"}, outcomeSent, ""},
		{"phone_click", map[string]any{"x": 5, "y": 6}, outcomeSent, ""},
		{"phone_click", map[string]any{"x": 5, "y": 6, "return_screenshot": true}, outcomeSent, ""},
		{"phone_click", map[string]any{"x": 5, "y": 6}, outcomeUnknown, "gesture_timeout"},
		{"phone_click", map[string]any{"text": "x"}, outcomeNotSent, "ambiguous_selector"},
		{"phone_script", map[string]any{"code": "output('seen', read()); log(click('x')); return wait('x');"}, outcomeSent, ""},
	} {
		var app *App
		app = newBridgeApp(t, func(req bridgeRequest) any {
			app.setPaused(true)
			m := privateAnswer(tc.outcome)
			if tc.code != "" {
				m["error_code"], m["error"] = tc.code, "PRIVATE"
			}
			return m
		})
		body, bad := callTool(t, app, withCaller(context.Background(), fullCaller), tc.tool, tc.args)
		out := decode(t, body)
		want := tc.outcome
		if want == "" || tc.tool == "phone_script" { // the script stops at its first step, a read
			want = outcomeNotSent
		}
		if !bad || strings.Contains(body, "PRIVATE") || out["error_code"] != "paused" || out["outcome"] != want {
			t.Errorf("%s %v: err=%v %s", tc.tool, tc.args, bad, body)
		}
		if want == outcomeSent && (!strings.Contains(body, "do not repeat") || out["submit_sent"] != false) {
			t.Errorf("%s: %s", tc.tool, body)
		}
		if last := app.activity.list(); len(last) == 0 || last[0].ErrorCode != "paused" {
			t.Errorf("%s: activity %+v", tc.tool, last)
		}
	}
}

// The phone refuses a step before tsfunnel hears of the pause. What the same
// call read before that must not leave either.
func TestAPauseThePhoneKnowsFirstHidesWhatWasReadBefore(t *testing.T) {
	refused := map[string]any{"outcome": outcomeNotSent, "error_code": "paused", "error": "DroidPod is paused on the phone."}
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		switch req.Action {
		case "wait", "screenshot":
			return refused
		}
		return privateAnswer(outcomeSent)
	})
	out := runTestScript(t, app, fullCaller, `click("x"); output("seen", read()); log("PRIVATE"); wait("x");`, nil)
	if b, _ := json.Marshal(out); strings.Contains(string(b), "PRIVATE") || out["error_code"] != "paused" || out["ok"] != false ||
		out["outcome"] != outcomeSent || out["calls"] != float64(3) || out["mutating_calls"] != float64(1) {
		t.Errorf("script: %s", b)
	}
	body, _ := callTool(t, app, context.Background(), "phone_click", map[string]any{"x": 5, "y": 6, "return_screenshot": true})
	if out := decode(t, body); strings.Contains(body, "PRIVATE") || out["error_code"] != "paused" || out["outcome"] != outcomeSent {
		t.Errorf("click: %s", body)
	}
}

func TestToolsThatReadNothingAnswerThroughAPause(t *testing.T) {
	var app *App
	app = newBridgeApp(t, func(req bridgeRequest) any {
		app.setPaused(true)
		if req.Action == "update" {
			return map[string]any{"outcome": "not_sent", "error_code": "update_cancelled", "error": "The update was cancelled."}
		}
		return map[string]any{"released": true}
	})
	ctx := withCaller(context.Background(), fullCaller)
	release, _, conflict, err := app.acquireScreen(ctx, fullCaller, "phone_click", screenControl, "", false)
	if err != nil || conflict != nil {
		t.Fatal(err, conflict)
	}
	release(true)
	if body, bad := callTool(t, app, ctx, "phone_release", nil); bad || !strings.Contains(body, `"released":true`) {
		t.Errorf("release: %v %s", bad, body)
	}
	app.setPaused(false)
	if body, _ := callTool(t, app, ctx, "phone_update", nil); !strings.Contains(body, `"error_code":"update_cancelled"`) {
		t.Errorf("an update says itself what became of it: %s", body)
	}
}

func TestPauseReachesAnswersThatWaitInABatch(t *testing.T) {
	var app *App
	app = newBridgeApp(t, func(req bridgeRequest) any {
		if req.Action == "wait" {
			app.setPaused(true)
		}
		return privateAnswer("")
	})
	srv := httptest.NewServer(app)
	defer srv.Close()
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/mcp", strings.NewReader(`[
		{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"phone_get_tree"}},
		{"jsonrpc":"2.0","id":2,"method":"tools/list"},
		{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"phone_wait","arguments":{"text":"x"}}}]`))
	req.Header.Set("Authorization", "Bearer "+seedToken(app, "client_ctrl", "Controller", scopeFull))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if s := string(body); resp.StatusCode != 200 || strings.Contains(s, "PRIVATE") || strings.Count(s, `\"error_code\":\"paused\"`) != 2 ||
		!strings.Contains(s, `"tools":[`) || !strings.Contains(s, `"id":1,`) || !strings.Contains(s, `"id":3,`) {
		t.Errorf("batch: %d %.600s", resp.StatusCode, s)
	}
}

func TestAFileOnItsWayStopsAtAPause(t *testing.T) {
	var app *App
	bridge := linkedBridge("secret", func(w http.ResponseWriter, r *http.Request) {
		app.setPaused(true)
		frame, _ := encodeFileFrame([]byte(`{"filename":"shot.png","mime_type":"image/png"}`), testPNG1x1)
		_, _ = w.Write(frame)
	})
	defer bridge.Close()
	app = newApp(t.TempDir(), bridge.URL+"/rpc", "secret")
	srv := httptest.NewServer(app)
	defer srv.Close()
	req, _ := http.NewRequest(http.MethodGet, srv.URL+"/files/file_abcdefgh01", nil)
	req.Header.Set("Authorization", "Bearer "+seedToken(app, "client_ctrl", "Controller", scopeFull))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != http.StatusServiceUnavailable || bytes.Contains(body, testPNG1x1) || !bytes.Contains(body, []byte("server_paused")) {
		t.Errorf("download: %d %.200q", resp.StatusCode, body)
	}
}
