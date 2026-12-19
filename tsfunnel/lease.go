package main

import (
	"context"
	"encoding/json"
	"fmt"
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
// window of a split screen ("w:..."). A global scope conflicts with every
// window scope; two window scopes conflict only when they name the same one.
type leaseScope struct {
	key        string
	ownerID    string
	ownerName  string
	inFlight   int
	activeTool string
	expiresAt  time.Time
	hasControl bool
	acquired   uint64
}

// sessionLock is a named lock taken with phone_lock. It lives until released
// or its TTL runs out, blocking other clients' tools for the same scope.
type sessionLock struct {
	key        string
	ownerID    string
	ownerName  string
	label      string
	inFlight   int
	activeTool string
	expiresAt  time.Time
}

func (s *leaseScope) idle(now time.Time) bool {
	return s.inFlight == 0 && !now.Before(s.expiresAt)
}

func scopeConflicts(a, b string) bool {
	return a == b || a == "" || b == ""
}

func remainingMs(t time.Time, now time.Time) int64 {
	rem := t.Sub(now)
	ms := int64((rem + time.Millisecond - 1) / time.Millisecond)
	if ms < 1 {
		ms = 1
	}
	return ms
}

// windowKey turns a tool's window argument into a stable scope key. The
// Android side still enforces one lock per real window id; this key only
// keeps two agents targeting different windows out of each other's way.
func windowKey(v any) string {
	switch x := v.(type) {
	case string:
		return "s:" + strings.TrimSpace(x)
	case float64:
		return fmt.Sprintf("id:%d", int64(x))
	case int:
		return fmt.Sprintf("id:%d", x)
	case int64:
		return fmt.Sprintf("id:%d", x)
	case json.Number:
		return "id:" + x.String()
	case map[string]any:
		var parts []string
		for _, k := range []string{"id", "slot", "package"} {
			if val, ok := x[k]; ok && val != nil {
				parts = append(parts, fmt.Sprintf("%s=%v", k, val))
			}
		}
		sort.Strings(parts)
		return "o:" + strings.Join(parts, ",")
	}
	b, _ := json.Marshal(v)
	return "o:" + string(b)
}

// scopeFromArgs is the lease scope a tool call uses: global when no window
// is named, else the named window.
func scopeFromArgs(args map[string]any) string {
	if args == nil {
		return ""
	}
	w, ok := args["window"]
	if !ok || w == nil {
		return ""
	}
	return "w:" + windowKey(w)
}

// scopeLabel is how a scope is shown to a person.
func scopeLabel(scope string) string {
	if scope == "" {
		return "screen"
	}
	return "window " + strings.TrimPrefix(scope, "w:")
}

// screenLease serializes multi-step phone screen sessions across OAuth clients.
// One client holds the screen (or one window) from its first screen tool until
// it gives it up (phone_release) or its idle TTL expires; another client
// calling a screen tool in the meantime is rejected immediately with busy
// rather than interleaved or queued.
type screenLease struct {
	mu       sync.Mutex
	now      func() time.Time
	scopes   map[string]*leaseScope
	locks    map[string]*sessionLock
	acquired uint64 // counts acquisitions (leases and locks) that succeeded
}

func newScreenLease(now func() time.Time) *screenLease {
	return &screenLease{now: now, scopes: map[string]*leaseScope{}, locks: map[string]*sessionLock{}}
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
	if sc.hasControl || use == screenControl {
		return screenLeaseControlTTL
	}
	return screenLeaseReadTTL
}

// acquire claims or renews the whole-screen lease for caller.
func (l *screenLease) acquire(caller rpcCaller, tool string, use screenUse) (func(), time.Duration, *leaseConflict) {
	return l.acquireScope(caller, tool, use, "")
}

// acquireScope claims or renews the lease for caller in one scope. When
// another client holds a conflicting scope (or session lock), it returns a
// conflict immediately without blocking. On success, it returns a release
// function (which must be called when the tool completes) and the idle TTL
// that will apply on completion.
func (l *screenLease) acquireScope(caller rpcCaller, tool string, use screenUse, scope string) (func(), time.Duration, *leaseConflict) {
	if use == screenNone || caller.ClientID == "" {
		return func() {}, 0, nil
	}

	l.mu.Lock()
	defer l.mu.Unlock()

	now := l.now()
	l.expireLocked(now)

	// Session locks first: they are the owner's explicit reservation.
	for key, lk := range l.locks {
		if lk.ownerID == caller.ClientID || !scopeConflicts(key, scope) {
			continue
		}
		retry := remainingMs(lk.expiresAt, now)
		if lk.inFlight > 0 && lk.activeTool == "phone_release" {
			retry = int64(screenLeaseControlTTL / time.Millisecond)
		}
		return nil, 0, &leaseConflict{
			OwnerID:      lk.ownerID,
			OwnerName:    lk.ownerName,
			InFlight:     lk.inFlight > 0,
			ActiveTool:   lk.activeTool,
			RetryAfterMs: retry,
			Lock:         true,
		}
	}
	for key, sc := range l.scopes {
		if sc.ownerID == caller.ClientID || !scopeConflicts(key, scope) {
			continue
		}
		var retryMs int64
		tool := ""
		if sc.inFlight > 0 {
			retryMs = l.ttlForLocked(sc, screenNone).Milliseconds()
			tool = sc.activeTool
		} else {
			retryMs = remainingMs(sc.expiresAt, now)
		}
		return nil, 0, &leaseConflict{
			OwnerID:      sc.ownerID,
			OwnerName:    sc.ownerName,
			InFlight:     sc.inFlight > 0,
			ActiveTool:   tool,
			RetryAfterMs: retryMs,
		}
	}

	sc := l.scopes[scope]
	if sc == nil {
		sc = &leaseScope{key: scope}
		l.scopes[scope] = sc
	}
	sc.ownerID = caller.ClientID
	sc.ownerName = caller.displayName()
	sc.inFlight++
	sc.acquired++
	l.acquired++
	sc.activeTool = tool
	if use == screenControl {
		sc.hasControl = true
	}
	ttl := l.ttlForLocked(sc, use)

	var once sync.Once
	return func() {
		once.Do(func() {
			l.finish(caller.ClientID, scope, use)
		})
	}, ttl, nil
}

func (l *screenLease) finish(clientID, scope string, use screenUse) {
	l.mu.Lock()
	defer l.mu.Unlock()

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
	nextExpiry := l.now().Add(l.ttlForLocked(sc, use))
	if nextExpiry.After(sc.expiresAt) {
		sc.expiresAt = nextExpiry
	}
}

// Why a release gave nothing up.
const (
	releaseNotHeld  = "not_held"  // the client does not hold the screen
	releaseInFlight = "in_flight" // a call of the client, or an input on the phone, is still running
)

// beginRelease starts giving up every lease and session lock clientID holds.
// Until the returned func runs, they stay with the client as if a call were
// running, so the phone can be asked first and no other client gets in
// between. The func is told whether the phone agreed, frees the scopes if so,
// and reports whether it did: a call the client started in the meantime keeps
// them, also when that call is over already. A lease that is kept ends when it
// would have ended without the release. finish is nil, and reason says why,
// when there is nothing to give up.
func (l *screenLease) beginRelease(clientID, tool string) (finish func(agreed bool) bool, reason string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	if clientID == "" {
		return nil, releaseNotHeld
	}
	var ownedScopes []*leaseScope
	var ownedLocks []*sessionLock
	inFlight := 0
	for _, sc := range l.scopes {
		if sc.ownerID == clientID {
			ownedScopes = append(ownedScopes, sc)
			inFlight += sc.inFlight
		}
	}
	for _, lk := range l.locks {
		if lk.ownerID == clientID {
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
	acquired := l.acquired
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
		if !agreed || l.acquired != acquired {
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
	if viewerID != "" {
		mine := sc.ownerID == viewerID
		snap.Mine = &mine
	}
	if sc.inFlight > 0 {
		snap.ActiveTool = sc.activeTool
	} else {
		ms := remainingMs(sc.expiresAt, now)
		snap.ExpiresInMs = &ms
	}
	return snap
}

// acquireSessionLock reserves scope for caller until released or ttl expires.
func (l *screenLease) acquireSessionLock(caller rpcCaller, scope, label string, ttl time.Duration) (map[string]any, *leaseConflict) {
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
	// Existing locks that conflict (same scope, or one side is global).
	for key, lk := range l.locks {
		if !scopeConflicts(key, scope) {
			continue
		}
		if lk.ownerID != caller.ClientID {
			return nil, &leaseConflict{
				OwnerID:      lk.ownerID,
				OwnerName:    lk.ownerName,
				InFlight:     lk.inFlight > 0,
				ActiveTool:   lk.activeTool,
				RetryAfterMs: remainingMs(lk.expiresAt, now),
				Lock:         true,
			}
		}
		if key != scope {
			// The caller itself holds a conflicting lock; two scopes of the
			// same client may coexist only if they do not conflict.
			return nil, &leaseConflict{
				OwnerID:      lk.ownerID,
				OwnerName:    lk.ownerName,
				RetryAfterMs: remainingMs(lk.expiresAt, now),
				Lock:         true,
			}
		}
	}
	// Active tool leases owned by others in a conflicting scope.
	for key, sc := range l.scopes {
		if sc.ownerID == caller.ClientID || !scopeConflicts(key, scope) {
			continue
		}
		retry := remainingMs(sc.expiresAt, now)
		if sc.inFlight > 0 {
			retry = l.ttlForLocked(sc, screenNone).Milliseconds()
		}
		return nil, &leaseConflict{
			OwnerID:      sc.ownerID,
			OwnerName:    sc.ownerName,
			InFlight:     sc.inFlight > 0,
			ActiveTool:   sc.activeTool,
			RetryAfterMs: retry,
		}
	}
	lk := l.locks[scope]
	if lk == nil {
		lk = &sessionLock{key: scope, ownerID: caller.ClientID, ownerName: caller.displayName()}
		l.locks[scope] = lk
	}
	lk.ownerID = caller.ClientID
	lk.ownerName = caller.displayName()
	if label != "" {
		lk.label = label
	}
	lk.expiresAt = now.Add(ttl)
	l.acquired++
	return l.lockMapLocked(lk, caller.ClientID, now), nil
}

func (l *screenLease) releaseSessionLock(caller rpcCaller, scope string) (bool, string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.expireLocked(l.now())
	lk := l.locks[scope]
	if lk == nil || lk.ownerID != caller.ClientID {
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
		"kind":       "session",
		"scope":      scopeLabel(lk.key),
		"owner":      lk.ownerName,
		"in_flight":  lk.inFlight > 0,
		"expires_in_ms": remainingMs(lk.expiresAt, now),
	}
	if lk.label != "" {
		m["label"] = lk.label
	}
	if viewerID != "" {
		m["mine"] = lk.ownerID == viewerID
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
		if viewerID != "" {
			m["mine"] = sc.ownerID == viewerID
		}
		if sc.inFlight > 0 {
			if sc.activeTool != "" {
				m["active_tool"] = sc.activeTool
			}
		} else {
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
	if c.Lock {
		secs := (c.RetryAfterMs + 999) / 1000
		if secs < 1 {
			secs = 1
		}
		if c.InFlight && c.ActiveTool != "" {
			return fmt.Sprintf("Another client (%s) is currently using the phone screen (%s).", c.OwnerName, c.ActiveTool)
		}
		return fmt.Sprintf("Another client (%s) holds a phone lock for %ds more.", c.OwnerName, secs)
	}
	if c.InFlight {
		if c.ActiveTool != "" {
			return fmt.Sprintf("Another client (%s) is currently using the phone screen (%s).", c.OwnerName, c.ActiveTool)
		}
		return fmt.Sprintf("Another client (%s) is currently using the phone screen.", c.OwnerName)
	}
	secs := (c.RetryAfterMs + 999) / 1000
	if secs < 1 {
		secs = 1
	}
	return fmt.Sprintf("Another client (%s) holds the phone screen lease for %ds more.", c.OwnerName, secs)
}
