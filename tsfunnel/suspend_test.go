package main

import (
	"context"
	"testing"
	"time"
)

// A phone that sleeps stops the clock a lease is measured with. The time it
// slept counts all the same: a client that forgot its lock does not keep the
// others out until the phone has been awake for that long.
func TestLeasesRunOutWhileThePhoneSleeps(t *testing.T) {
	app := newBridgeApp(t, func(bridgeRequest) any { return map[string]any{"outcome": "sent"} })
	awake := time.Now()
	app.now = func() time.Time { return awake }
	var slept time.Duration
	app.asleep = func() time.Duration { return slept }
	ctxA := withCaller(context.Background(), rpcCaller{ClientID: "client_a", ClientName: "Bot A"})
	ctxB := withCaller(context.Background(), rpcCaller{ClientID: "client_b", ClientName: "Bot B"})
	home := map[string]any{"action": "home"}

	if text, isErr := callTool(t, app, ctxA, "phone_lock", map[string]any{"action": "acquire", "ttl_ms": 600000}); isErr {
		t.Fatal(text)
	}
	slept = 9 * time.Minute
	text, isErr := callTool(t, app, ctxB, "phone_global_action", home)
	if m := decode(t, text); !isErr || m["error_code"] != "busy" || m["retry_after_ms"] != float64(60000) {
		t.Errorf("a lock with a minute left: %s", text)
	}
	slept = 3 * time.Hour
	if text, isErr = callTool(t, app, ctxB, "phone_global_action", home); isErr || decode(t, text)["outcome"] != "sent" {
		t.Errorf("a lock that ended in the night still keeps others out: %s", text)
	}
	text, _ = callTool(t, app, ctxA, "phone_lock", map[string]any{"action": "status"})
	for _, l := range decode(t, text)["locks"].([]any) {
		if l.(map[string]any)["kind"] == "session" {
			t.Errorf("the lock is still listed: %s", text)
		}
	}

	// The lease B's input left behind ends the same way.
	slept += 29 * time.Second
	if text, isErr = callTool(t, app, ctxA, "phone_get_tree", nil); !isErr {
		t.Errorf("29 s after an input the screen is B's: %s", text)
	}
	slept += time.Second
	if text, isErr = callTool(t, app, ctxA, "phone_get_tree", nil); isErr {
		t.Errorf("30 s after an input the screen is free: %s", text)
	}
}
