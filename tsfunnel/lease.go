package main

import (
	"context"
	"fmt"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	// screenLeaseControlTTL is how long a client keeps the phone screen after
	// a screen-mutating tool finishes, covering the think time between steps.
	screenLeaseControlTTL = 30 * time.Second
	// screenLeaseReadTTL is a short hold after a screen-reading tool (get_tree,
	// screenshot, wait) so another client does not invalidate node_ids or
	// screenshot dimensions before the reader follows up.
	screenLeaseReadTTL = 10 * time.Second

	// Session locks (phone_lock) are held explicitly and outlive a single
	// call. Their lifetime is chosen by the caller, bounded by these limits.
	sessionLockDefaultTTL = 120 * time.Second
	sessionLockMinTTL     = 1 * time.Second
	sessionLockMaxTTL     = 600 * time.Second

	maxOwnerNameRunes = 64

	// stepRetryMs is what a client is told to wait when only one step of
	// another client's script is in its way.
	stepRetryMs = 1000
)

type screenUse int

const (
	screenNone    screenUse = iota // does not depend on or change the screen
	screenRead                     // reads screen state (tree, screenshot, wait)
	screenControl                  // drives the screen (click, type, scroll, open_app, ...)
)

// rpcCaller identifies the OAuth client making an MCP request.
type rpcCaller struct {
	ClientID   string
	ClientName string
	// Scope is the scope of the token the request came with.
	Scope string
	// TokenHash and AuthGen say which token, issued under which Revoke All
	// generation, the request came with, so a long request (a script, a
	// batch) can check that it is still allowed (callerRevoked). Both are
	// empty for callers that did not come through authenticateBearer.
	TokenHash string
	AuthGen   uint64
	// Session is the MCP session the request belongs to, or "" when its client
	// names none of ours (see session.go).
	Session string
	// layouts is set for the calls of a script, which has its own memory.
	layouts *layoutMemory
}

func (c rpcCaller) displayName() string {
	name := strings.TrimSpace(c.ClientName)
	if name == "" {
		name = c.ClientID
	}
	runes := []rune(name)
	if len(runes) > maxOwnerNameRunes {
		return string(runes[:maxOwnerNameRunes]) + "…"
	}
	return name
}

type callerContextKey struct{}

func withCaller(ctx context.Context, c rpcCaller) context.Context {
	return context.WithValue(ctx, callerContextKey{}, c)
}

func callerFromContext(ctx context.Context) (rpcCaller, bool) {
	c, ok := ctx.Value(callerContextKey{}).(rpcCaller)
	return c, ok && c.ClientID != ""
}

type leaseConflict struct {
	OwnerID      string
	OwnerName    string
	InFlight     bool
	ActiveTool   string
	RetryAfterMs int64
	// Lock marks a conflict with a session lock (phone_lock) rather than a
	// screen lease held by a running or recent tool call.
	Lock bool
	// Own marks the caller's own lock, in the way of another one it wants.
	Own bool
	// SameLogin marks another agent of the caller's own client: a session of its own.
	SameLogin bool
	// Follows marks a lock of a session that made no call since the caller's
	// began. It can be the caller's own, from before its connection was made anew.
	Follows bool
	// Scope is the scope that is held.
	Scope string
	// Whole marks a caller that wanted the whole screen, not one window.
	Whole bool
	// ask lists the scopes held by others that only the phone can tell from
	// the wanted one. The conflict stands if it cannot (see settleScope).
	ask []string
}

type leaseSnapshot struct {
	Owner       string `json:"owner"`
	Mine        *bool  `json:"mine,omitempty"`
	InFlight    bool   `json:"in_flight"`
	ActiveTool  string `json:"active_tool,omitempty"`
	ExpiresInMs *int64 `json:"expires_in_ms,omitempty"`
}

func (s *leaseSnapshot) toMap() map[string]any {
	if s == nil {
		return nil
	}
	m := map[string]any{
		"owner":     s.Owner,
		"in_flight": s.InFlight,
	}
	if s.Mine != nil {
		m["mine"] = *s.Mine
	}
	if s.ActiveTool != "" {
		m["active_tool"] = s.ActiveTool
	}
	if s.ExpiresInMs != nil {
		m["expires_in_ms"] = *s.ExpiresInMs
	}
	return m
}

// leaseScope is one independent screen lease: the whole screen ("") or one
// window of a split screen ("window ..."). A global scope conflicts with every
// window scope; two window scopes conflict when they mean the same window.
type leaseScope struct {
	key       string
	ownerID   string
	session   string // of the owner's last call here
	ownerName string
	inFlight  int
	// steps counts the calls in flight that are script steps outside the
	// script's own window: they hold the scope only while they run.
	steps      int
	activeTool string
	expiresAt  time.Time
	// controls counts the calls in flight that drive the screen; hasControl
	// says that one did, and held the scope afterwards.
	controls   int
	hasControl bool
	acquired   uint64
}

// sessionLock is a named lock taken with phone_lock. It lives until released
// or its TTL runs out, blocking other clients' tools for the same scope.
type sessionLock struct {
	key        string
	ownerID    string
	session    string
	ownerName  string
	label      string
	inFlight   int
	activeTool string
	expiresAt  time.Time
}

func (s *leaseScope) idle(now time.Time) bool {
	return s.inFlight == 0 && !now.Before(s.expiresAt)
}

func remainingMs(t time.Time, now time.Time) int64 {
	rem := t.Sub(now)
	ms := int64((rem + time.Millisecond - 1) / time.Millisecond)
	if ms < 1 {
		ms = 1
	}
	return ms
}

// screenLease serializes multi-step phone screen sessions across OAuth clients,
// and across the agents of one client that have an MCP session each.
// One client holds the screen (or one window) from its first screen tool until
// it gives it up (phone_release) or its idle TTL expires; another client
// calling a screen tool in the meantime is rejected immediately with busy
// rather than interleaved or queued.
type screenLease struct {
	mu     sync.Mutex
	now    func() time.Time
	scopes map[string]*leaseScope
	locks  map[string]*sessionLock
	// acquired counts, per client and per agentKey, the leases and locks it
	// was given, and stepped how many of them were only for a step.
	acquired, stepped map[string]uint64
	// sessions are those that called a tool lately, by agentKey.
	sessions map[string]*sessionUse
	// lasting are the clients that go on in the session they opened, parallel
	// those of them that do so in several at a time.
	lasting, parallel map[string]bool
	// latest is the session that called last, of each client.
	latest map[string]string
	// streams counts the open event streams, by agentKey.
	streams map[string]int
	// born is when the server was started, in ms of the time of day.
	born int64
	// wall is the time of day, which session ids carry; now runs ahead of it
	// by the time the phone was asleep.
	wall func() time.Time
}

func newScreenLease(now func() time.Time) *screenLease {
	return &screenLease{now: now, scopes: map[string]*leaseScope{}, locks: map[string]*sessionLock{}, acquired: map[string]uint64{}, stepped: map[string]uint64{},
		sessions: map[string]*sessionUse{}, lasting: map[string]bool{}, parallel: map[string]bool{}, latest: map[string]string{}, streams: map[string]int{}, wall: now}
}

func (l *screenLease) expireLocked(now time.Time) {
	for key, sc := range l.scopes {
		if sc.idle(now) {
			delete(l.scopes, key)
		}
	}
	for key, lk := range l.locks {
		if lk.inFlight == 0 && !now.Before(lk.expiresAt) {
			delete(l.locks, key)
		}
	}
}

func (l *screenLease) ttlForLocked(sc *leaseScope, use screenUse) time.Duration {
	if sc.hasControl || sc.controls > 0 || use == screenControl {
		return screenLeaseControlTTL
	}
	return screenLeaseReadTTL
}

// acquire claims or renews the whole-screen lease for caller.
func (l *screenLease) acquire(caller rpcCaller, tool string, use screenUse) (func(), time.Duration, *leaseConflict) {
	end, ttl, conflict := l.acquireScope(caller, tool, use, "", false, nil)
	return func() { end(true) }, ttl, conflict
}

// othersLocked lists what others than agent (an agentKey) hold, as the conflict
// each would be. Session locks come first: they are the owner's explicit reservation.
func (l *screenLease) othersLocked(agent string, now time.Time) []*leaseConflict {
	var out []*leaseConflict
	clientID, _, _ := strings.Cut(agent, agentKeySep)
	for key, lk := range l.locks {
		if l.sameAgentLocked(lk.ownerID, lk.session, agent) {
			continue
		}
		retry := remainingMs(lk.expiresAt, now)
		if lk.inFlight > 0 && lk.activeTool == "phone_release" {
			retry = int64(screenLeaseControlTTL / time.Millisecond)
		}
		out = append(out, &leaseConflict{
			OwnerID:      lk.ownerID,
			OwnerName:    lk.ownerName,
			InFlight:     lk.inFlight > 0,
			ActiveTool:   lk.activeTool,
			RetryAfterMs: retry,
			Lock:         true,
			Scope:        key,
			SameLogin:    lk.ownerID == clientID,
			Follows:      l.followsLocked(lk.ownerID, lk.session, agent, true),
		})
	}
	for key, sc := range l.scopes {
		if l.sameAgentLocked(sc.ownerID, sc.session, agent) {
			continue
		}
		// One whose event stream is open is only thinking.
		if sc.inFlight == 0 && l.streams[sc.ownerID+agentKeySep+sc.session] == 0 && l.followsLocked(sc.ownerID, sc.session, agent, false) {
			continue
		}
		retry := remainingMs(sc.expiresAt, now)
		tool := ""
		if sc.inFlight > 0 {
			tool = sc.activeTool
			if sc.inFlight > sc.steps {
				retry = l.ttlForLocked(sc, screenNone).Milliseconds()
			} else {
				retry = max(retry, stepRetryMs)
			}
		}
		out = append(out, &leaseConflict{
			OwnerID:      sc.ownerID,
			OwnerName:    sc.ownerName,
			InFlight:     sc.inFlight > 0,
			ActiveTool:   tool,
			RetryAfterMs: retry,
			Scope:        key,
			SameLogin:    sc.ownerID == clientID,
		})
	}
	return out
}

// othersHold reports whether anybody but agent has a lease or a lock.
func (l *screenLease) othersHold(agent string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	return len(l.othersLocked(agent, now)) > 0
}

// conflictLocked is what keeps agent out of scope, or nil: of several, the
// one that lasts longest. apart holds what the phone has said about scopes
// named in another way: true for a different window, false for the same one.
func (l *screenLease) conflictLocked(agent, scope string, apart map[string]bool, now time.Time) *leaseConflict {
	var sure, unsure *leaseConflict
	for _, c := range l.othersLocked(agent, now) {
		c.Whole = scope == ""
		other, told := apart[c.Scope]
		// For the whole screen, apart says that the window is gone. A call in it blocks all the same.
		whole := scope == "" && (c.InFlight || apart == nil)
		if c.Scope == scope || c.Scope == "" || whole || told && !other {
			if sure == nil || c.outlasts(sure) {
				sure = c
			}
			continue
		}
		if told || slotsApart(c.Scope, scope) {
			continue
		}
		if unsure == nil {
			unsure = c
		}
		if !slices.Contains(unsure.ask, c.Scope) {
			unsure.ask = append(unsure.ask, c.Scope)
		}
	}
	if sure != nil {
		return sure
	}
	return unsure
}

// outlasts orders conflicts: the longer one first, then a lock, then by name.
func (c *leaseConflict) outlasts(o *leaseConflict) bool {
	if c.RetryAfterMs != o.RetryAfterMs {
		return c.RetryAfterMs > o.RetryAfterMs
	}
	if c.Lock != o.Lock {
		return c.Lock
	}
	return c.Scope < o.Scope
}

// acquireScope claims or renews the lease for caller in one scope. When
// another client holds a conflicting scope (or session lock), it returns a
// conflict immediately without blocking. On success, it returns a release
// function (which must be called when the tool completes) and the idle TTL
// that will apply on completion. A step holds the scope only until it is
// released: it leaves no idle lease behind and renews none. So does a call
// released with hold false, which is for one that found no such window. Any
// other call for a window ends the caller's own idle lease on the whole screen.
func (l *screenLease) acquireScope(caller rpcCaller, tool string, use screenUse, scope string, step bool, apart map[string]bool) (func(hold bool), time.Duration, *leaseConflict) {
	if use == screenNone || caller.ClientID == "" {
		return func(bool) {}, 0, nil
	}

	l.mu.Lock()
	defer l.mu.Unlock()

	now := l.now()
	l.expireLocked(now)

	if c := l.conflictLocked(caller.agentKey(), scope, apart, now); c != nil {
		return nil, 0, c
	}
	// Past the lock on a window that is gone: it may come back, so nothing is held after the call.
	step = step || scope == "" && len(l.othersLocked(caller.agentKey(), now)) > 0

	// A client that goes on in one window gives up the whole screen it used to
	// get there (as in acquireSessionLock), and keeps the window as long.
	var whole *leaseScope
	if w := l.scopes[""]; scope != "" && !step && w != nil && w.ownerID == caller.ClientID && w.inFlight == 0 {
		whole = w
		delete(l.scopes, "")
	}
	sc := l.scopes[scope]
	if sc == nil {
		sc = &leaseScope{key: scope}
		l.scopes[scope] = sc
	}
	sc.hasControl = sc.hasControl || whole != nil && whole.hasControl
	sc.ownerID = caller.ClientID
	sc.session = caller.Session
	sc.ownerName = caller.displayName()
	sc.inFlight++
	l.countLocked(caller, step)
	sc.activeTool = tool
	if step {
		sc.steps++
	} else if use == screenControl {
		sc.controls++
	}
	ttl := l.ttlForLocked(sc, use)

	count := l.countKeyLocked(caller.agentKey())
	given := l.acquired[count] - l.stepped[count]
	var once sync.Once
	return func(hold bool) {
		once.Do(func() {
			l.finish(caller, scope, use, step, hold, whole, count, given)
		})
	}, ttl, nil
}

// finish ends a call. whole is the lease on the whole screen that it gave up,
// when it had been given this many scopes under count, without those of steps.
func (l *screenLease) finish(caller rpcCaller, scope string, use screenUse, step, hold bool, whole *leaseScope, count string, given uint64) {
	l.mu.Lock()
	defer l.mu.Unlock()
	clientID := caller.ClientID
	l.usedLocked(caller)

	sc := l.scopes[scope]
	if sc == nil || sc.ownerID != clientID {
		return
	}
	if sc.inFlight > 0 {
		sc.inFlight--
	}
	if sc.inFlight == 0 {
		sc.activeTool = ""
	}
	if step {
		sc.steps = max(sc.steps-1, 0)
		return
	}
	if use == screenControl {
		sc.controls = max(sc.controls-1, 0)
		sc.hasControl = sc.hasControl || hold
	}
	if !hold {
		// There was no such window, or a script did nothing in it: the client
		// has the whole screen back, unless it went on elsewhere or another
		// client came in meanwhile.
		now := l.now()
		l.expireLocked(now)
		if whole != nil && l.scopes[""] == nil && l.acquired[count]-l.stepped[count] == given && len(l.othersLocked(caller.agentKey(), now)) == 0 {
			l.scopes[""] = whole
		}
		return
	}
	nextExpiry := l.now().Add(l.ttlForLocked(sc, use))
	if nextExpiry.After(sc.expiresAt) {
		sc.expiresAt = nextExpiry
	}
}

// Why a release gave nothing up.
const (
	releaseNotHeld  = "not_held"  // the client does not hold the screen
	releaseInFlight = "in_flight" // a call of the client, or an input it sent to the phone, is still running
)

// beginRelease starts giving up every lease and session lock agent holds.
// Until the returned func runs, they stay with the client as if a call were
// running, so the phone can be asked first and no other client gets in
// between. The func is told whether the phone agreed, frees the scopes if so,
// and reports whether it did: a call the client started in the meantime keeps
// them, also when that call is over already. A lease that is kept ends when it
// would have ended without the release. finish is nil, and reason says why,
// when there is nothing to give up.
func (l *screenLease) beginRelease(agent, tool string) (finish func(agreed bool) bool, reason string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	clientID, _, _ := strings.Cut(agent, agentKeySep)
	if clientID == "" {
		return nil, releaseNotHeld
	}
	var ownedScopes []*leaseScope
	var ownedLocks []*sessionLock
	inFlight := 0
	for _, sc := range l.scopes {
		if l.sameAgentLocked(sc.ownerID, sc.session, agent) {
			ownedScopes = append(ownedScopes, sc)
			inFlight += sc.inFlight
		}
	}
	for _, lk := range l.locks {
		if l.sameAgentLocked(lk.ownerID, lk.session, agent) {
			ownedLocks = append(ownedLocks, lk)
			inFlight += lk.inFlight
		}
	}
	if len(ownedScopes) == 0 && len(ownedLocks) == 0 {
		return nil, releaseNotHeld
	}
	if inFlight > 0 {
		return nil, releaseInFlight
	}
	count := l.countKeyLocked(agent)
	acquired := l.acquired[count]
	for _, sc := range ownedScopes {
		sc.inFlight++
		sc.activeTool = tool
	}
	for _, lk := range ownedLocks {
		lk.inFlight++
		lk.activeTool = tool
	}
	return func(agreed bool) bool {
		l.mu.Lock()
		defer l.mu.Unlock()
		var stillScopes []*leaseScope
		var stillLocks []*sessionLock
		for _, sc := range ownedScopes {
			if l.scopes[sc.key] != sc {
				continue // revoked or expired meanwhile: nothing left to give up
			}
			sc.inFlight--
			if sc.inFlight == 0 {
				sc.activeTool = ""
			}
			stillScopes = append(stillScopes, sc)
		}
		for _, lk := range ownedLocks {
			if l.locks[lk.key] != lk {
				continue
			}
			lk.inFlight--
			if lk.inFlight == 0 {
				lk.activeTool = ""
			}
			stillLocks = append(stillLocks, lk)
		}
		if len(stillScopes) == 0 && len(stillLocks) == 0 {
			return true
		}
		if !agreed || l.acquired[count] != acquired {
			return false
		}
		for _, sc := range stillScopes {
			if sc.inFlight > 0 {
				return false
			}
		}
		for _, lk := range stillLocks {
			if lk.inFlight > 0 {
				return false
			}
		}
		for _, sc := range stillScopes {
			delete(l.scopes, sc.key)
		}
		for _, lk := range stillLocks {
			delete(l.locks, lk.key)
		}
		return true
	}, ""
}

// clear drops any active lease and lock (used when all clients are revoked).
func (l *screenLease) clear() {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.scopes = map[string]*leaseScope{}
	l.locks = map[string]*sessionLock{}
}

// clearOwner drops leases and locks only when they belong to clientID (used
// when one client is revoked).
func (l *screenLease) clearOwner(clientID string) {
	if clientID == "" {
		return
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	for key, sc := range l.scopes {
		if sc.ownerID == clientID {
			delete(l.scopes, key)
		}
	}
	for key, lk := range l.locks {
		if lk.ownerID == clientID {
			delete(l.locks, key)
		}
	}
}

// snapshot returns the currently active whole-screen lease, or nil if the
// screen is free. Window-scoped leases are reported in locksSnapshot.
func (l *screenLease) snapshot(viewerID string) *leaseSnapshot {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	return l.snapshotScopeLocked("", viewerID, now)
}

func (l *screenLease) snapshotScopeLocked(scope, viewerID string, now time.Time) *leaseSnapshot {
	sc := l.scopes[scope]
	if sc == nil || sc.ownerID == "" {
		return nil
	}
	snap := &leaseSnapshot{
		Owner:    sc.ownerName,
		InFlight: sc.inFlight > 0,
	}
	mine := false
	if viewerID != "" {
		mine = l.sameAgentLocked(sc.ownerID, sc.session, viewerID)
		snap.Mine = &mine
	}
	if sc.inFlight > 0 {
		snap.ActiveTool = sc.activeTool
	} else if !mine {
		ms := remainingMs(sc.expiresAt, now)
		snap.ExpiresInMs = &ms
	}
	return snap
}

// acquireSessionLock reserves scope for caller until released or ttl expires.
// apart is as in conflictLocked.
func (l *screenLease) acquireSessionLock(caller rpcCaller, scope, label string, ttl time.Duration, apart map[string]bool) (map[string]any, *leaseConflict) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	if ttl <= 0 {
		ttl = sessionLockDefaultTTL
	}
	if ttl < sessionLockMinTTL {
		ttl = sessionLockMinTTL
	}
	if ttl > sessionLockMaxTTL {
		ttl = sessionLockMaxTTL
	}
	if scope == "" {
		apart = nil // two locks for one place would not add up
	}
	if c := l.conflictLocked(caller.agentKey(), scope, apart, now); c != nil {
		return nil, c
	}
	// One client's locks on the whole screen and on a window do not add up.
	for key, lk := range l.locks {
		if l.sameAgentLocked(lk.ownerID, lk.session, caller.agentKey()) && key != scope && (key == "" || scope == "") {
			return nil, &leaseConflict{OwnerID: lk.ownerID, OwnerName: lk.ownerName, Lock: true, Own: true, Scope: key}
		}
	}
	lk := l.locks[scope]
	if lk == nil {
		lk = &sessionLock{key: scope, ownerID: caller.ClientID, ownerName: caller.displayName()}
		l.locks[scope] = lk
	}
	lk.ownerID = caller.ClientID
	lk.session = caller.Session
	lk.ownerName = caller.displayName()
	previous := lk.label
	if label != "" {
		lk.label = label
	}
	lk.expiresAt = now.Add(ttl)
	l.countLocked(caller, false)
	// A client that settles for one window gives up the whole screen it used
	// to get there, or the lock would keep everybody out of the other window.
	if sc := l.scopes[""]; scope != "" && sc != nil && sc.ownerID == caller.ClientID && sc.inFlight == 0 { // nobody else's: see conflictLocked
		delete(l.scopes, "")
	}
	m := l.lockMapLocked(lk, caller.agentKey(), now)
	// Agents that share a connection are one client. Another label is the sign
	// that one of them holds this window already.
	if label != "" && previous != "" && previous != label {
		m["renewed"], m["previous_label"] = true, previous
	}
	return m, nil
}

// holdsLock reports whether agent has a session lock on scope.
func (l *screenLease) holdsLock(agent, scope string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.expireLocked(l.now())
	lk := l.locks[scope]
	return lk != nil && l.sameAgentLocked(lk.ownerID, lk.session, agent)
}

// releaseSessionLock gives one lock up. An agent whose connection was made anew
// can free the lock it took before; so can another one that has started since.
func (l *screenLease) releaseSessionLock(caller rpcCaller, scope string) (bool, string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.expireLocked(l.now())
	lk := l.locks[scope]
	agent := caller.agentKey()
	if lk == nil || !l.sameAgentLocked(lk.ownerID, lk.session, agent) && !l.followsLocked(lk.ownerID, lk.session, agent, true) {
		return false, releaseNotHeld
	}
	if lk.inFlight > 0 {
		return false, releaseInFlight
	}
	delete(l.locks, scope)
	return true, ""
}

func (l *screenLease) lockMapLocked(lk *sessionLock, viewerID string, now time.Time) map[string]any {
	m := map[string]any{
		"kind":          "session",
		"scope":         scopeLabel(lk.key),
		"owner":         lk.ownerName,
		"in_flight":     lk.inFlight > 0,
		"expires_in_ms": remainingMs(lk.expiresAt, now),
	}
	if lk.label != "" {
		m["label"] = lk.label
	}
	if viewerID != "" {
		m["mine"] = l.sameAgentLocked(lk.ownerID, lk.session, viewerID)
	}
	if lk.inFlight > 0 && lk.activeTool != "" {
		m["active_tool"] = lk.activeTool
	}
	return m
}

// locksSnapshot returns every active screen lease (whole screen and windows)
// and session lock, for phone_status and phone_lock status.
func (l *screenLease) locksSnapshot(viewerID string) []map[string]any {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	out := []map[string]any{}
	keys := make([]string, 0, len(l.scopes))
	for k := range l.scopes {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		sc := l.scopes[k]
		if sc.ownerID == "" {
			continue
		}
		m := map[string]any{
			"kind":      "lease",
			"scope":     scopeLabel(k),
			"owner":     sc.ownerName,
			"in_flight": sc.inFlight > 0,
		}
		mine := viewerID != "" && l.sameAgentLocked(sc.ownerID, sc.session, viewerID)
		if viewerID != "" {
			m["mine"] = mine
		}
		if sc.inFlight > 0 {
			if sc.activeTool != "" {
				m["active_tool"] = sc.activeTool
			}
		} else if !mine {
			// Each call of its owner renews it: to that one the number would only look like time running out.
			m["expires_in_ms"] = remainingMs(sc.expiresAt, now)
		}
		out = append(out, m)
	}
	lkeys := make([]string, 0, len(l.locks))
	for k := range l.locks {
		lkeys = append(lkeys, k)
	}
	sort.Strings(lkeys)
	for _, k := range lkeys {
		out = append(out, l.lockMapLocked(l.locks[k], viewerID, now))
	}
	return out
}

func formatConflictMessage(c *leaseConflict) string {
	if c.Own {
		scope := c.Scope
		if scope == "" {
			scope = "the whole screen"
		}
		return "You already hold a phone lock on " + scope + "; release it first."
	}
	uses, lease, lock := "the phone screen", "the phone screen lease", "a phone lock"
	if c.Scope != "" {
		uses, lease, lock = c.Scope, c.Scope, "a phone lock on "+c.Scope
	}
	who := "Another client"
	if c.SameLogin {
		who = "Another agent on the same login"
	}
	if c.Lock {
		secs := (c.RetryAfterMs + 999) / 1000
		if secs < 1 {
			secs = 1
		}
		if c.InFlight && c.ActiveTool != "" {
			return fmt.Sprintf(who+" (%s) is currently using %s (%s).", c.OwnerName, uses, c.ActiveTool)
		}
		return fmt.Sprintf(who+" (%s) holds %s for %ds more.", c.OwnerName, lock, secs)
	}
	if c.InFlight {
		if c.ActiveTool != "" {
			return fmt.Sprintf(who+" (%s) is currently using %s (%s).", c.OwnerName, uses, c.ActiveTool)
		}
		return fmt.Sprintf(who+" (%s) is currently using %s.", c.OwnerName, uses)
	}
	secs := (c.RetryAfterMs + 999) / 1000
	if secs < 1 {
		secs = 1
	}
	return fmt.Sprintf(who+" (%s) holds %s for %ds more.", c.OwnerName, lease, secs)
}
