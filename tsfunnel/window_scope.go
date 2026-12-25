package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strings"
	"time"
)

// A window can be named by slot, id or package. Each lease scope keeps the
// name its client used, so two clients can hold the same window under two
// names. Names that differ only in spelling become one scope here. What else
// may be the same window is a question for the phone, asked only when another
// client holds a window under a different name.

const (
	windowScopePrefix = "window "
	// sameWindowBudget is how long the phone may take to compare windows.
	sameWindowBudget = 3 * time.Second
	// answerMargin is how much later than that its answer can come: a question to an app that hangs takes 5 s.
	answerMargin = phoneRPCTimeout - phoneBudgetMs*time.Millisecond
)

// windowScope is the lease scope of one window reference: "" for none, else
// "window left", "window id 7", "window com.x" or "window left com.x". It is
// also how the scope is shown.
func windowScope(w any) string {
	name := ""
	switch x := w.(type) {
	case nil:
		return ""
	case string:
		name = strings.TrimSpace(x)
	case map[string]any:
		if x["id"] != nil {
			return windowScope(x["id"]) // an id names one window by itself
		}
		slot, _ := x["slot"].(string)
		pkg, _ := x["package"].(string)
		name = strings.TrimSpace(strings.TrimSpace(slot) + " " + strings.TrimSpace(pkg))
	default:
		id, _ := wholeNumber(w)
		name = fmt.Sprintf("id %d", int64(id))
	}
	return windowScopePrefix + name
}

// scopeFromArgs is the lease scope a tool call uses: global when no window
// is named, else the named window.
func scopeFromArgs(args map[string]any) string {
	return windowScope(args["window"])
}

// scopeLabel is how a scope is shown to a person.
func scopeLabel(scope string) string {
	if scope == "" {
		return "screen"
	}
	return scope
}

// scopeWindow is the window reference a window scope stands for.
func scopeWindow(scope string) map[string]any {
	name := strings.TrimPrefix(scope, windowScopePrefix)
	if id, ok := strings.CutPrefix(name, "id "); ok {
		return map[string]any{"id": json.Number(id)}
	}
	ref := map[string]any{}
	for _, part := range strings.Fields(name) {
		if slices.Contains(windowSlots, part) {
			ref["slot"] = part
		} else {
			ref["package"] = part
		}
	}
	return ref
}

// slotSides says where a half or a quarter lies: left or right, top or bottom.
var slotSides = map[string][2]int{
	"left": {-1, 0}, "right": {1, 0}, "top": {0, -1}, "bottom": {0, 1},
	"top_left": {-1, -1}, "top_right": {1, -1}, "bottom_left": {-1, 1}, "bottom_right": {1, 1},
}

// slotsApart reports whether two window scopes name opposite parts of the
// screen, which are never the same window.
func slotsApart(a, b string) bool {
	sa, _ := scopeWindow(a)["slot"].(string)
	sb, _ := scopeWindow(b)["slot"].(string)
	x, y := slotSides[sa], slotSides[sb]
	return x[0]*y[0] < 0 || x[1]*y[1] < 0
}

// settleScope runs try, which takes a lease or a lock on scope, and asks the
// phone about the windows others hold under different names when that decides
// the answer. A window the phone cannot place counts as the same one. An
// error means that scope itself could not be used, and nothing was taken:
// until lookUntil, if that is not zero, the phone looks for its window. The
// same goes for a client that was revoked while the phone was asked.
func (a *App) settleScope(ctx context.Context, caller rpcCaller, scope string, lookUntil time.Time, try func(apart map[string]bool) *leaseConflict) (*leaseConflict, error) {
	apart := map[string]bool{}
	for range 3 {
		c := try(apart)
		if c == nil {
			return nil, a.giveBackIfRevoked(ctx, caller)
		}
		if len(c.ask) == 0 {
			return c, nil
		}
		if scope == "" {
			gone := a.goneWindows(ctx, caller, c.ask)
			for i, other := range c.ask {
				apart[other] = i < len(gone) && gone[i] == true
			}
			continue
		}
		same, err := a.sameWindows(ctx, caller, scope, c.ask, lookUntil)
		if err != nil {
			return nil, err
		}
		for i, other := range c.ask {
			apart[other] = i < len(same) && !same[i]
		}
	}
	if c := try(apart); c != nil {
		return c, nil
	}
	return nil, a.giveBackIfRevoked(ctx, caller)
}

// giveBackIfRevoked takes back what a call was just given when its client has been
// revoked: nobody would give it up again. A revoke ends the client's calls
// before it clears what the client holds, so while ctx runs that is still to come.
func (a *App) giveBackIfRevoked(ctx context.Context, caller rpcCaller) error {
	if ctx.Err() == nil || !revokedContext(ctx) && !a.clientGone(caller) {
		return nil
	}
	a.lease.clearOwner(caller.ClientID)
	return &phoneError{outcomeNotSent, "revoked", errAccessRevoked.Error()}
}

// acquireScreen takes the screen lease for one call (screenLease.acquireScope).
func (a *App) acquireScreen(ctx context.Context, caller rpcCaller, tool string, use screenUse, scope string, step bool) (release func(hold bool), ttl time.Duration, conflict *leaseConflict, err error) {
	return a.acquireScreenUntil(ctx, caller, tool, use, scope, step, time.Time{})
}

func (a *App) acquireScreenUntil(ctx context.Context, caller rpcCaller, tool string, use screenUse, scope string, step bool, lookUntil time.Time) (release func(hold bool), ttl time.Duration, conflict *leaseConflict, err error) {
	conflict, err = a.settleScope(ctx, caller, scope, lookUntil, func(apart map[string]bool) *leaseConflict {
		var c *leaseConflict
		release, ttl, c = a.lease.acquireScope(caller, tool, use, scope, step, apart)
		return c
	})
	return release, ttl, conflict, err
}

// acquireForCall is acquireScreen for one phone action with these args. The
// window that a wait names may be what it waits for, and only once it is there
// can the phone tell it from the windows of others. So the phone looks for it
// as long as the wait itself would, and nothing is held meanwhile. The wait
// then gets the rest of its time.
func (a *App) acquireForCall(ctx context.Context, caller rpcCaller, tool, action string, args map[string]any, use screenUse, scope string, step bool) (release func(hold bool), ttl time.Duration, conflict *leaseConflict, err error) {
	if action != "wait" {
		return a.acquireScreen(ctx, caller, tool, use, scope, step)
	}
	start := time.Now()
	release, ttl, conflict, err = a.acquireScreenUntil(ctx, caller, tool, use, scope, step, start.Add(windowPatience(args)))
	waited := time.Since(start)
	var e *extraPhoneError
	if errors.As(err, &e) && windowMissing(e.Code, e.Outcome) {
		e.Extra["waited_ms"] = waited.Milliseconds()
	} else if waited >= 100*time.Millisecond { // less is only the question
		args["waited_ms"] = waited.Milliseconds()
	}
	return release, ttl, conflict, err
}

// windowPatience is how long a phone_wait looks for a window that is not
// there, as the phone does when no other client is at work (waitFor): what is
// to go from a window that stays away is never seen to go.
func windowPatience(args map[string]any) time.Duration {
	ms, ok := wholeNumber(args["timeout_ms"])
	if !ok {
		ms = 5000
	}
	onlyGone := true
	for k := range args {
		switch k {
		case "text_gone", "window", "exact", "timeout_ms", "return_tree", "settle":
		default:
			onlyGone = false
		}
	}
	if onlyGone || args["gone"] == true {
		ms = min(ms, 1000)
	}
	return time.Duration(ms) * time.Millisecond
}

// windowMissing reports whether an answer of the phone says that the window
// the call named is not there, so that the call used nothing on the screen.
func windowMissing(code, outcome string) bool {
	return (code == "window_not_found" || code == "ambiguous_window") && outcome != outcomeSent
}

// windowUnseen is windowMissing, or the answer of a dark screen, on which the
// phone cannot tell whether the window is there. That call used nothing either.
func windowUnseen(code, outcome string) bool {
	return windowMissing(code, outcome) || code == "screen_off" && outcome != outcomeSent
}

// foundWindow is windowUnseen's opposite for the raw answer to a call with scope.
func foundWindow(scope string, raw json.RawMessage) bool {
	var r struct {
		Code    string `json:"error_code"`
		Outcome string `json:"outcome"`
	}
	return scope == "" || json.Unmarshal(raw, &r) != nil || !windowUnseen(r.Code, r.Outcome)
}

// checkWindow asks the phone whether the window scope names is there. A no and
// a dark screen are errors, and so is a client that has gone meanwhile; a phone
// that does not answer is none.
func (a *App) checkWindow(ctx context.Context, caller rpcCaller, scope string) error {
	_, err := a.sameWindows(ctx, caller, scope, nil, time.Time{})
	if revokedContext(ctx) {
		return &phoneError{outcomeNotSent, "revoked", errAccessRevoked.Error()}
	} else if ctx.Err() != nil {
		return &phoneError{outcomeNotSent, "request_cancelled", "the request was cancelled"}
	}
	var pe *phoneError
	if errors.As(err, &pe) && windowUnseen(pe.Code, pe.Outcome) {
		return err
	}
	return nil
}

// sameWindows asks the phone, for each scope in others, whether it is the
// same part of the screen as scope. Nothing on the phone is touched, so every
// failure is not_sent. The phone looks for the window of scope for a moment,
// or until lookUntil.
func (a *App) sameWindows(ctx context.Context, caller rpcCaller, scope string, others []string, lookUntil time.Time) ([]bool, error) {
	m, err := a.compareWindows(ctx, caller, scope, others, lookUntil)
	if err != nil {
		return nil, err
	}
	list, _ := m["same"].([]any)
	same := make([]bool, len(list))
	for i, v := range list {
		same[i] = v != false
	}
	return same, nil
}

// goneWindows asks the phone which of the windows others hold are closed, with
// another app in their place. What it does not say is not gone.
func (a *App) goneWindows(ctx context.Context, caller rpcCaller, others []string) []any {
	refs := make([]any, len(others))
	for i, o := range others {
		refs[i] = scopeWindow(o)
	}
	ctx, cancel := context.WithTimeout(ctx, sameWindowBudget+answerMargin)
	defer cancel()
	raw, err := a.callPhoneRPCBudget(ctx, "same_window", map[string]any{"others": refs}, caller, 0, sameWindowBudget.Milliseconds())
	if err != nil {
		return nil
	}
	var m struct{ Gone []any }
	_ = json.Unmarshal(raw, &m)
	return m.Gone
}

// windowNow is the id of the window that scope names at the moment.
func (a *App) windowNow(ctx context.Context, caller rpcCaller, scope string) (any, error) {
	m, err := a.compareWindows(ctx, caller, scope, nil, time.Time{})
	if err != nil {
		return nil, err
	}
	if _, ok := wholeNumber(m["id"]); !ok {
		return nil, &phoneError{outcomeNotSent, "bridge_bad_response", "phone bridge named no window"}
	}
	return m["id"], nil
}

func (a *App) compareWindows(ctx context.Context, caller rpcCaller, scope string, others []string, lookUntil time.Time) (map[string]any, error) {
	refs := make([]any, len(others))
	for i, o := range others {
		refs[i] = scopeWindow(o)
	}
	params, budget := map[string]any{"window": scopeWindow(scope), "others": refs}, sameWindowBudget
	if !lookUntil.IsZero() {
		look := max(time.Until(lookUntil), 0)
		params["wait_ms"] = look.Milliseconds()
		budget += look
	}
	ctx, cancel := context.WithTimeout(ctx, budget+answerMargin)
	defer cancel()
	// The client is shown nothing, and in a script the answer to its last step is still to be taken in.
	caller.layouts = &layoutMemory{}
	raw, err := a.callPhoneRPCBudget(ctx, "same_window", params, caller, 0, budget.Milliseconds())
	if err != nil {
		var pe *phoneError
		if !errors.As(err, &pe) {
			pe = &phoneError{Code: "bridge_error", Msg: err.Error()}
		}
		return nil, &phoneError{outcomeNotSent, pe.Code, pe.Msg}
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var m map[string]any
	if dec.Decode(&m) != nil {
		return nil, &phoneError{outcomeNotSent, "bridge_bad_response", "phone bridge sent an unreadable answer"}
	}
	if code, _ := m["error_code"].(string); code != "" {
		msg, _ := m["error"].(string)
		e := &extraPhoneError{phoneError{outcomeNotSent, code, msg}, map[string]any{}}
		for _, k := range []string{"windows", "candidates", "hint"} {
			if v, ok := m[k]; ok {
				e.Extra[k] = v
			}
		}
		return nil, e
	}
	return m, nil
}

// actionScreenUse is how a script step's action uses the screen.
func actionScreenUse(action string) screenUse {
	if action == "find" {
		return screenRead
	}
	for _, spec := range toolActions {
		if spec.action == action {
			return spec.screen
		}
	}
	return screenNone
}

// wakes reports whether a call only turns the screen on. That changes no
// window, and no client can go on without it, so it takes no lease.
func wakes(action string, args map[string]any) bool {
	return action == "global_action" && args["action"] == "wake"
}
