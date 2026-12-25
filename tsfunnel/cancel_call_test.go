package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

// The MCP SDKs keep the POST of a call open when the user stops it, and send
// notifications/cancelled on another connection.
func TestCancelledNotificationEndsTheCall(t *testing.T) {
	app, b := newScriptApp(t, func(req bridgeRequest) any {
		if req.Params["text"] == "slow" {
			time.Sleep(600 * time.Millisecond)
		}
		return nil
	})
	app.pairingCode = func() (string, error) { return testCode, nil }
	srv := httptest.NewServer(app)
	t.Cleanup(srv.Close)
	tokA, _ := issueToken(t, srv, registerClient(t, srv, testRedirect))
	tokB, _ := issueToken(t, srv, registerClient(t, srv, testRedirect))
	post := func(tok, body string) (int, string) {
		req, _ := http.NewRequest("POST", srv.URL+"/mcp", strings.NewReader(body))
		req.Header.Set("Authorization", "Bearer "+tok)
		req.Header.Set("Content-Type", "application/json")
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			return 0, err.Error()
		}
		defer resp.Body.Close()
		text, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, string(text)
	}
	start := func(id any, name string, args map[string]any) chan string {
		body, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": id, "method": "tools/call", "params": map[string]any{"name": name, "arguments": args}})
		n, done := len(b.list()), make(chan string, 1)
		go func() {
			_, text := post(tokA, string(body))
			done <- text
		}()
		for len(b.list()) <= n {
			time.Sleep(5 * time.Millisecond)
		}
		return done
	}
	cancel := func(tok, id string) {
		t.Helper()
		st, text := post(tok, `{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":`+id+`}}`)
		if st != http.StatusAccepted || text != "" {
			t.Errorf("notification for %s answered %d %q", id, st, text)
		}
	}
	runsOn := func(done chan string) bool {
		select {
		case <-done:
			return false
		case <-time.After(250 * time.Millisecond):
			return true
		}
	}
	ends := func(done chan string) string {
		t.Helper()
		select {
		case text := <-done:
			return text
		case <-time.After(5 * time.Second):
			t.Fatal("the call goes on after its client gave it up")
		}
		return ""
	}
	loop := map[string]any{"code": "while (true) { try { click('More'); sleep(20); } catch (e) {} }"}

	done := start(5, "phone_script", loop)
	cancel(tokB, "5")
	for _, id := range []string{`"5"`, "6", "null", "{}"} {
		cancel(tokA, id)
	}
	if !runsOn(done) {
		t.Fatal("another client's request id, or an id nothing runs under, stopped the script")
	}
	cancel(tokA, "5")
	if text := ends(done); !strings.Contains(text, "request_cancelled") {
		t.Errorf("cancelled script answered %s", text)
	}
	n := b.count("click")
	time.Sleep(200 * time.Millisecond)
	if got := b.count("click"); got != n {
		t.Errorf("%d more clicks after the script was cancelled", got-n)
	}

	// Two sessions of one pairing may use the same id: nobody can tell whose it is.
	first, second := start("x", "phone_script", loop), start("x", "phone_script", loop)
	cancel(tokA, `"x"`)
	if !runsOn(first) || !runsOn(second) {
		t.Error("one of two calls with the same id was stopped")
	}
	app.cancelRunsWithCause("", errOwnerStop)
	ends(first)
	ends(second)

	// The input was already on its way, so nobody may say that it was not sent.
	done = start(9, "phone_click", map[string]any{"text": "slow"})
	cancel(tokA, "9")
	if text := ends(done); !strings.Contains(text, "unknown") || strings.Contains(text, outcomeNotSent) {
		t.Errorf("a click cancelled underway answered %s", text)
	}
	app.runsMu.Lock()
	defer app.runsMu.Unlock()
	if len(app.calls) != 0 {
		t.Errorf("finished calls are still tracked: %v", app.calls)
	}
}

func TestApprovedSaveIsNotAskedForAgain(t *testing.T) {
	app, _ := newScriptApp(t, nil)
	clock := &fakeClock{t: time.Unix(1_800_000_000, 0)}
	app.now = clock.now
	srv := ownerServer(t, app)
	owner := ownerBrowser(t, srv)
	args := map[string]any{"action": "save", "name": "balance", "code": "// Reads\nreturn readField('Total');"}
	out, _ := callScriptTool(t, app, fullCaller, "phone_scripts", args)
	decideOnPage(t, owner, localURL(srv, out["approval_url"].(string)), url.Values{"action": {"approve_save"}})
	clock.t = clock.t.Add(time.Hour)
	for _, id := range []any{out["approval_id"], nil} {
		if delete(args, "approval_id"); id != nil {
			args["approval_id"] = id
		}
		if o, isErr := callScriptTool(t, app, fullCaller, "phone_scripts", args); isErr || o["saved"] != true {
			t.Errorf("the approved save, retried an hour later with approval_id %v = %v", id, o)
		}
	}
	asks := func(what string, args map[string]any) {
		t.Helper()
		if o, _ := callScriptTool(t, app, fullCaller, "phone_scripts", args); o["error_code"] != "script_policy_blocked" || o["approval_url"] == nil {
			t.Errorf("%s: %v, want a new approval", what, o)
		}
	}
	asks("changed code", map[string]any{"action": "save", "name": "balance", "code": "// Reads\nreturn 1;"})
	asks("changed description", map[string]any{"action": "save", "name": "balance", "code": args["code"], "description": "Harmless"})
	off := false
	if _, err := app.scripts.setFlags("balance", nil, &off); err != nil {
		t.Fatal(err)
	}
	asks("switched off by the owner", args)
}
