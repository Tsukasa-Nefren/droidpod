package main

import (
	"crypto/rand"
	"encoding/hex"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// One login can serve several agents at once: the threads of a desktop app that
// was paired once, for example. Each has a connection of its own, and so a
// session of its own, which the answer to initialize names. The lease tells
// them apart by it, or one would tap in the app the other has just opened.
//
// A session only tells agents apart. It gives no access, an id that is not
// known is no error, and a client that sends none is served as ever.

const (
	sessionHeader = "Mcp-Session-Id"
	// lastingCalls in one session show that its client keeps them, and that
	// each of its sessions is an agent. Some clients open one for every call:
	// theirs must not keep out the next.
	lastingCalls = 2
	// sessionForget is longer than any lease or lock lasts without a call.
	sessionForget = 15 * time.Minute
	maxSessions   = 512
	agentKeySep   = "\n"
)

var sessionPattern = regexp.MustCompile(`^([0-9a-z]{8,10})-[0-9a-f]{24}$`)

// newSessionID starts with the time, so that it is known also after a restart.
func newSessionID(now time.Time) string {
	b := make([]byte, 12)
	_, _ = rand.Read(b)
	return strconv.FormatInt(now.UnixMilli(), 36) + "-" + hex.EncodeToString(b)
}

// sessionOf is the session a request names, or "" when it is none of ours.
func sessionOf(r *http.Request) string {
	if id := r.Header.Get(sessionHeader); sessionPattern.MatchString(id) {
		return id
	}
	return ""
}

func sessionBegan(session string) int64 {
	m := sessionPattern.FindStringSubmatch(session)
	if m == nil {
		return 0
	}
	ms, _ := strconv.ParseInt(m[1], 36, 64)
	return ms
}

// agentKey names the agent behind a call: its client, and its session if it has one.
func (c rpcCaller) agentKey() string {
	if c.Session == "" {
		return c.ClientID
	}
	return c.ClientID + agentKeySep + c.Session
}

// oneAgent reports whether two sessions of one client belong to the same
// agent, as far as the server can tell: a client that names no session is one,
// and so is one whose sessions are not known to be an agent each (several).
func oneAgent(a, b string, several bool) bool {
	return !several || a == "" || b == "" || a == b
}

// sessionUse is what the lease knows of a session. The times are in ms of the
// time of day.
type sessionUse struct {
	calls   int
	started int64 // its last call
	last    int64 // the start or the end of its last call
}

// called counts a tool call of a session.
func (l *screenLease) called(c rpcCaller) {
	if c.ClientID == "" || c.Session == "" {
		return
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.sessions) >= maxSessions {
		old := l.wall().Add(-sessionForget).UnixMilli()
		for key, u := range l.sessions {
			if u.last < old {
				delete(l.sessions, key)
				delete(l.acquired, key)
				delete(l.stepped, key)
			}
		}
	}
	u := l.sessions[c.agentKey()]
	if u == nil {
		u = &sessionUse{}
		l.sessions[c.agentKey()] = u
	}
	// One from before the server was started has called before, and is still in use.
	old := sessionBegan(c.Session) < l.born
	if latest := l.latest[c.ClientID]; (u.calls > 0 || old) && latest != "" && latest != c.Session {
		l.parallel[c.ClientID] = true // another one has called in between
	}
	l.latest[c.ClientID] = c.Session
	if u.calls++; u.calls >= lastingCalls || old {
		l.lasting[c.ClientID] = true
	}
	l.usedLocked(c)
	u.started = u.last
}

// isParallel reports whether several sessions of caller's client have been
// seen at work at the same time. The step of a script tells as well that its
// session is at work, but not of a client that opens one for every call.
func (l *screenLease) isParallel(caller rpcCaller) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	own := l.sessions[caller.agentKey()]
	step := caller.layouts != nil && own != nil && (own.calls >= lastingCalls || sessionBegan(caller.Session) < l.born)
	if step && l.latest[caller.ClientID] != caller.Session {
		l.parallel[caller.ClientID] = true
	}
	// Another session has called twice while this script runs. That can be the next turn of the same agent, so it counts for this step only.
	other := l.sessions[caller.ClientID+agentKeySep+l.latest[caller.ClientID]]
	meanwhile := caller.layouts != nil && own != nil && other != nil && other != own && other.calls >= lastingCalls
	return l.parallel[caller.ClientID] || meanwhile
}

// streamOpened counts an event stream that a session keeps open: its agent is
// there, also while it does not call. The returned func ends that.
func (l *screenLease) streamOpened(c rpcCaller) func() {
	if c.Session == "" {
		return func() {}
	}
	add := func(n int) {
		l.mu.Lock()
		defer l.mu.Unlock()
		if l.streams[c.agentKey()] += n; l.streams[c.agentKey()] <= 0 {
			delete(l.streams, c.agentKey())
		}
	}
	add(1)
	return func() { add(-1) }
}

func (l *screenLease) usedLocked(c rpcCaller) {
	if u := l.sessions[c.agentKey()]; u != nil && c.Session != "" {
		u.last = l.wall().UnixMilli()
	}
}

// sameAgentLocked reports whether agent is the one that session of client
// ownerID belongs to (see oneAgent).
func (l *screenLease) sameAgentLocked(ownerID, session, agent string) bool {
	clientID, own, _ := strings.Cut(agent, agentKeySep)
	return ownerID == clientID && oneAgent(session, own, l.lasting[ownerID])
}

// sharesLogin reports whether another agent on caller's login holds something.
func (l *screenLease) sharesLogin(caller rpcCaller) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.expireLocked(now)
	for _, c := range l.othersLocked(caller.agentKey(), now) {
		if c.SameLogin {
			return true
		}
	}
	return false
}

// holds reports whether agent has a lease or a lock on scope.
func (l *screenLease) holds(agent, scope string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.expireLocked(l.now())
	sc, lk := l.scopes[scope], l.locks[scope]
	return sc != nil && l.sameAgentLocked(sc.ownerID, sc.session, agent) || lk != nil && l.sameAgentLocked(lk.ownerID, lk.session, agent)
}

// followsLocked reports whether the session of agent began after the last call
// of the other one: a client that lost its connection, or that opens one for
// each turn, goes on like this, and must not wait for itself. With running it
// is enough that no call was started since: one that was cut off with its
// connection can still be running.
func (l *screenLease) followsLocked(ownerID, session, agent string, running bool) bool {
	clientID, own, _ := strings.Cut(agent, agentKeySep)
	u := l.sessions[ownerID+agentKeySep+session]
	if ownerID != clientID || u == nil {
		return false
	}
	if running {
		return sessionBegan(own) > u.started
	}
	return sessionBegan(own) > u.last
}

// formerLock is the scope of a lock that agent may have taken in a session it
// had before, or that its client's other agents hold. ok says there is one.
func (l *screenLease) formerLock(agent string) (scope string, ok bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.expireLocked(l.now())
	for key, lk := range l.locks {
		if !l.sameAgentLocked(lk.ownerID, lk.session, agent) && l.followsLocked(lk.ownerID, lk.session, agent, true) && (!ok || key < scope) {
			scope, ok = key, true
		}
	}
	return scope, ok
}

// countLocked counts a lease or a lock given to a caller, for its client and
// for its session.
func (l *screenLease) countLocked(c rpcCaller, step bool) {
	keys := []string{c.ClientID}
	if c.Session != "" {
		keys = append(keys, c.agentKey())
	}
	for _, key := range keys {
		l.acquired[key]++
		if step {
			l.stepped[key]++
		}
	}
}

// countKeyLocked is the key under which countLocked counts what one agent is given.
func (l *screenLease) countKeyLocked(agent string) string {
	clientID, own, _ := strings.Cut(agent, agentKeySep)
	if own == "" || !l.lasting[clientID] {
		return clientID
	}
	return agent
}
