package main

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"
)

// The lease keeps the screen for an agent while it thinks, but not for ever.
// One that takes longer comes back to what another agent has opened meanwhile,
// and its next tap or text would go there. So an input that goes by what the
// screen showed is not sent once somebody else has used that part of the
// screen since the agent saw it: the answer brings the screen as it is now.
type screenUses struct {
	mu  sync.Mutex
	seq uint64
	// last is the last input of each agent in each lease scope, and in each
	// app it is known to have used there. seen is what seq was when an agent
	// (agentKey) looked at a scope last, or opened something itself.
	last map[screenPlace]screenInput
	seen map[string]map[string]uint64
}

// screenPlace is a lease scope, or with app that app in it.
type screenPlace struct{ agent, scope, app string }

type screenInput struct {
	by  rpcCaller
	seq uint64
	app string // the app it left on the screen, if the phone said so
}

// screenHeld says who keeps an input back. unseen marks an agent that has not
// looked at the screen at all yet.
type screenHeld struct {
	screenInput
	unseen bool
}

const (
	codeScreenUsed = "screen_used"
	maxScreenUses  = 512
	maxSeenScopes  = 64
)

// goesByScreen reports whether a call depends on what is on the screen. The
// others lead to the same place from anywhere, or only show it.
func goesByScreen(action string, params map[string]any) bool {
	switch action {
	case "click", "type", "key", "scroll", "drag", "pinch", "read_list":
		return true
	}
	return action == "global_action" && params["action"] == "back"
}

// changesScreen reports whether a call can leave another screen behind. A
// notification does when it opens an app: it has the screen then (leased).
func changesScreen(action string, params map[string]any, leased bool) bool {
	return action == "notification_action" && leased && params["action"] != "dismiss" || actionScreenUse(action) == screenControl && !wakes(action, params) && action != "clipboard" && action != "update"
}

// opensPlace reports whether a call that was sent leads to a place its agent
// knows without looking.
func opensPlace(action string, params map[string]any, leased bool) bool {
	return changesScreen(action, params, leased) && !goesByScreen(action, params) && params["action"] != "dismiss_notifications" && params["action"] != "lock"
}

// byNode reports whether a call says where to go by nothing but ids from a
// tree. The phone knows what they stand for, and refuses those of a window
// that has been read again since, but not those of another window.
func byNode(params map[string]any) bool {
	return params["node_id"] != nil || params["from_node_id"] != nil && params["to_node_id"] != nil
}

// otherWindow reports whether two scopes cannot name the same window.
func otherWindow(a, b string) bool {
	if a == "" || b == "" {
		return false
	}
	x, y := scopeWindow(a), scopeWindow(b)
	differ := func(k string) bool { return x[k] != nil && y[k] != nil && x[k] != y[k] }
	return slotsApart(a, b) || differ("package") || differ("id")
}

// mayMeet reports whether an input in scope can land in what an earlier one
// has used. A window named by id or package is found wherever it is; a slot
// holds whatever app is there.
func mayMeet(scope string, used screenPlace) bool {
	if scope != "" && used.scope != "" && slotsApart(scope, used.scope) {
		return false
	}
	ref := scopeWindow(scope)
	if pkg := ref["package"]; used.app != "" || pkg != nil && scopeWindow(used.scope)["package"] != nil {
		return pkg != nil && (pkg == used.app || used.app == "" && pkg == scopeWindow(used.scope)["package"])
	}
	return scope == "" || scope == used.scope || ref["slot"] != nil && ref["package"] == nil
}

// usedByOther is the input of another agent that came between caller's last
// look and this one, or nil. An agent that has seen nothing yet is not held
// up, unless its client runs several at a time: then it is not the one that
// has the screen from before.
func (a *App) usedByOther(action string, params map[string]any, caller rpcCaller) *screenHeld {
	if a.lease == nil || caller.ClientID == "" || !goesByScreen(action, params) {
		return nil
	}
	// Sessions that only follow one another are one agent, whose connection is made anew now and then.
	parallel := a.lease.isParallel(caller)
	u, scope := &a.uses, scopeFromArgs(params)
	u.mu.Lock()
	defer u.mu.Unlock()
	// The tree of another window does not show this one, unless the call has
	// its id from there.
	shown := func(looks map[string]uint64) uint64 {
		newest := max(looks[""], looks[scope])
		if byNode(params) {
			for at, seq := range looks {
				if !otherWindow(scope, at) {
					newest = max(newest, seq)
				}
			}
		}
		return newest
	}
	var own, all uint64
	looked, known := false, false
	saw := func(session string, seq uint64) {
		known, all = true, max(all, seq)
		if oneAgent(session, caller.Session, parallel) {
			looked, own = true, max(own, seq)
		}
	}
	for key, looks := range u.seen {
		if clientID, session, _ := strings.Cut(key, agentKeySep); clientID == caller.ClientID {
			saw(session, shown(looks))
		}
	}
	if !looked { // it can also have sent something without a look
		for _, in := range u.last {
			if in.by.ClientID == caller.ClientID {
				saw(in.by.Session, in.seq)
			}
		}
	}
	var held *screenHeld
	for place, in := range u.last {
		same := in.by.ClientID == caller.ClientID
		if same && oneAgent(in.by.Session, caller.Session, parallel) {
			continue
		}
		seen := own
		if !looked && !same {
			seen = all // what its client's other agents have seen, it may have been
		}
		if !known || in.seq <= seen || held != nil && in.seq < held.seq || !mayMeet(scope, place) {
			continue
		}
		// Both could take their windows, so these are not the same one.
		if scope != "" && place.scope != "" && a.lease.holds(place.agent, place.scope) {
			continue
		}
		held = &screenHeld{in, !looked && same}
	}
	return held
}

// noteUse keeps track of a call that goes out to the phone. The returned func
// is told what came of it.
func (a *App) noteUse(action string, params map[string]any, caller rpcCaller, leased bool) func(res json.RawMessage, err error) {
	if a.lease == nil || caller.ClientID == "" {
		return func(json.RawMessage, error) {}
	}
	u, scope, changes := &a.uses, scopeFromArgs(params), changesScreen(action, params, leased)
	caller.layouts = nil
	here := screenPlace{caller.agentKey(), scope, ""}
	u.mu.Lock()
	defer u.mu.Unlock()
	before, had := u.last[here]
	if changes {
		u.usedLocked(here, caller, before.app)
	}
	began := u.seq
	return func(res json.RawMessage, err error) {
		out := readScreenAnswer(res, err)
		u.mu.Lock()
		defer u.mu.Unlock()
		switch {
		case !changes:
			if in, ok := u.last[here]; ok && out.app() != "" {
				in.app = out.app()
				u.last[here] = in
			}
		case out.Outcome != outcomeNotSent:
			// What it did can show only now.
			app := out.app()
			if app == "" && goesByScreen(action, params) {
				app = before.app // most taps stay in their app
			}
			u.usedLocked(here, caller, app)
			for _, used := range []string{before.app, app} {
				if used != "" && (used == app || goesByScreen(action, params)) {
					u.usedLocked(screenPlace{here.agent, scope, used}, caller, used)
				}
			}
		case had && u.last[here].seq == began:
			u.last[here] = before
		case u.last[here].seq == began:
			delete(u.last, here)
		}
		if out.shows(res) || out.Outcome == outcomeSent && out.Launched != false && opensPlace(action, params, leased) {
			u.sawLocked(here.agent, scope, began)
		}
	}
}

func (u *screenUses) usedLocked(at screenPlace, by rpcCaller, app string) {
	if u.last == nil {
		u.last = map[screenPlace]screenInput{}
	}
	u.seq++
	u.last[at] = screenInput{by, u.seq, app}
	if len(u.last) > maxScreenUses {
		oldest := at
		for place, in := range u.last {
			if in.seq < u.last[oldest].seq {
				oldest = place
			}
		}
		delete(u.last, oldest)
	}
}

func (u *screenUses) sawLocked(agent, scope string, at uint64) {
	looks := u.seen[agent]
	if looks == nil {
		if u.seen == nil {
			u.seen = map[string]map[string]uint64{}
		}
		if len(u.seen) >= maxSessions {
			oldest, least := "", uint64(0)
			for key, looks := range u.seen {
				newest := uint64(0)
				for _, seq := range looks {
					newest = max(newest, seq)
				}
				if oldest == "" || newest < least {
					oldest, least = key, newest
				}
			}
			delete(u.seen, oldest)
		}
		looks = map[string]uint64{}
		u.seen[agent] = looks
	}
	if len(looks) >= maxSeenScopes {
		clear(looks)
	}
	looks[scope] = max(looks[scope], at)
}

// screenAnswer is what an answer of the phone says of the screen.
type screenAnswer struct {
	Outcome string `json:"outcome"`
	Code    string `json:"error_code"`
	// Launched is false for an app that has not come up.
	Launched any    `json:"launched"`
	Package  string `json:"package"`
	Base64   string `json:"base64"`
	Screen   *struct {
		Error   string `json:"error"`
		Package string `json:"package"`
	} `json:"screen"`
}

func readScreenAnswer(res json.RawMessage, err error) (out screenAnswer) {
	var pe *phoneError
	if errors.As(err, &pe) {
		out.Outcome, out.Code = pe.Outcome, pe.Code
	} else if err == nil {
		_ = json.Unmarshal(res, &out)
		if out.Outcome == "" && out.Code != "" && len(placesIn(res)) == 0 {
			out.Outcome = outcomeNotSent // such as a window that is not there
		}
	}
	return out
}

func (s screenAnswer) app() string {
	if s.Screen != nil && s.Screen.Package != "" {
		return s.Screen.Package
	}
	return s.Package
}

// shows reports whether the answer shows what is on the screen, or a part of it.
func (s screenAnswer) shows(res json.RawMessage) bool {
	if s.Screen != nil && s.Screen.Error == "" || s.Base64 != "" {
		return true
	}
	return s.Code == "" && len(placesIn(res)) > 0
}

// screenUsedAnswer is what the phone would answer if it knew agents apart. A
// call that has no use for a tree is not shown one, but what keeps the screen
// from being used at all is said in place of the use by another agent.
func (a *App) screenUsedAnswer(ctx context.Context, held *screenHeld, params map[string]any, caller rpcCaller, budgetMs int64) (json.RawMessage, error) {
	shown := caller.layouts == nil && params["return_tree"] != false // a script looks itself
	if !shown {
		caller.layouts = &layoutMemory{script: true}
	}
	look := map[string]any{}
	if params["window"] != nil {
		look["window"] = params["window"]
	}
	a.uses.mu.Lock()
	began := a.uses.seq
	a.uses.mu.Unlock()
	res, err := a.sendToPhone(ctx, "get_tree", look, caller, 0, budgetMs)
	if err != nil {
		var pe *phoneError
		if errors.As(err, &pe) {
			return nil, &phoneError{outcomeNotSent, pe.Code, pe.Msg}
		}
		return nil, err
	}
	answer := map[string]json.RawMessage{}
	_ = json.Unmarshal(res, &answer)
	tree := readScreenAnswer(res, nil)
	if tree.Code != "" {
		delete(answer, "screen")
		answer["outcome"] = compactJSON(outcomeNotSent)
		return compactJSON(answer), nil
	}
	m := map[string]any{"outcome": outcomeNotSent}
	if tree.Screen != nil && lookRefused[tree.Screen.Error] != "" {
		m["error_code"], m["error"] = tree.Screen.Error, lookRefused[tree.Screen.Error]
		return compactJSON(m), nil
	}
	who, how := "Another client", ") has used the screen since you last saw it. Nothing was sent."
	if held.by.ClientID == caller.ClientID {
		who = "Another agent on the same login"
	}
	if held.unseen {
		how = ") has used the screen, and you have not looked at it yet. Nothing was sent."
	}
	m["error_code"], m["error"] = codeScreenUsed, who+" ("+held.by.displayName()+how
	if shown && tree.Screen != nil && tree.Screen.Error == "" {
		m["screen"] = answer["screen"]
		a.uses.mu.Lock()
		a.uses.sawLocked(caller.agentKey(), scopeFromArgs(params), began)
		a.uses.mu.Unlock()
	}
	return compactJSON(m), nil
}

// lookRefused is what keeps every input out, whoever used the screen last.
var lookRefused = map[string]string{
	"screen_off":  "The screen is off. Nothing was sent.",
	"blocked_app": "A protected app is on the screen. Nothing was sent.",
}

// screenUsedHint tells how to go on: from the screen that came along, if one did.
func screenUsedHint(m map[string]any) string {
	look := "Look at the screen first (phone_get_tree or phone_screenshot, in a script read()) without window, or with the same one as this call"
	if m["screen"] != nil {
		look = "Go on from the screen attached to this result"
	}
	return look + ", or open your app again. Then repeat the call if it still fits."
}
