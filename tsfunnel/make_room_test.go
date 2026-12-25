package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// roomServer serves with n places. /wait answers when release is closed.
func roomServer(t *testing.T, n int) (ln *limitedListener, addr string, cfg *tls.Config, release chan struct{}) {
	t.Helper()
	return roomServerWith(t, n, func(*http.Server) {})
}

func roomServerWith(t *testing.T, n int, change func(*http.Server)) (ln *limitedListener, addr string, cfg *tls.Config, release chan struct{}) {
	t.Helper()
	seed := httptest.NewTLSServer(http.NotFoundHandler())
	cert := seed.TLS.Certificates[0]
	cfg = seed.Client().Transport.(*http.Transport).TLSClientConfig.Clone()
	seed.Close()
	cfg.ServerName = "example.com"
	raw, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	release = make(chan struct{})
	ln = limitListener(tls.NewListener(raw, funnelTLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil })), n)
	srv := newPublicServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/wait" {
			w.WriteHeader(http.StatusOK)
			w.(http.Flusher).Flush()
			<-release
		}
	}))
	change(srv)
	go srv.Serve(ln)
	t.Cleanup(func() { srv.Close() })
	return ln, raw.Addr().String(), cfg, release
}

// roomConn is an HTTP/1.1 client with one connection.
type roomConn struct {
	net.Conn
	r *bufio.Reader
}

func dialRoom(t *testing.T, addr string, cfg *tls.Config) *roomConn {
	t.Helper()
	c, err := tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, cfg)
	if err != nil {
		t.Fatalf("a new connection: %v", err)
	}
	t.Cleanup(func() { c.Close() })
	c.SetDeadline(time.Now().Add(10 * time.Second))
	return &roomConn{c, bufio.NewReader(c)}
}

func (c *roomConn) get(path string) (*http.Response, error) {
	if _, err := io.WriteString(c, "GET "+path+" HTTP/1.1\r\nHost: example.com\r\n\r\n"); err != nil {
		return nil, err
	}
	return http.ReadResponse(c.r, nil)
}

func (c *roomConn) works(t *testing.T, who string) {
	t.Helper()
	if resp, err := c.get("/"); err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("%s: %v %v", who, resp, err)
	}
}

func (l *limitedListener) idleConns() int {
	l.idleMu.Lock()
	defer l.idleMu.Unlock()
	return l.idle.Len()
}

func waitIdle(t *testing.T, ln *limitedListener, n int) {
	t.Helper()
	for end := time.Now().Add(5 * time.Second); ln.idleConns() != n; time.Sleep(time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("%d idle connections, want %d", ln.idleConns(), n)
		}
	}
}

func TestFullListenerClosesTheLongestIdleConnection(t *testing.T) {
	ln, addr, cfg, release := roomServer(t, 4)
	busy := dialRoom(t, addr, cfg) // the oldest of all, with a request in it
	resp, err := busy.get("/wait")
	if err != nil {
		t.Fatal(err)
	}
	first, second, third := dialRoom(t, addr, cfg), dialRoom(t, addr, cfg), dialRoom(t, addr, cfg)
	for i, c := range []*roomConn{first, second, third} {
		c.works(t, "a connection with room")
		waitIdle(t, ln, i+1)
	}
	first.works(t, "all places taken, but nobody waits") // now second is idle for longest
	waitIdle(t, ln, 3)

	dialRoom(t, addr, cfg).works(t, "the fifth connection")
	if _, err := second.get("/"); err == nil {
		t.Fatal("the connection idle for longest is still served")
	}
	third.works(t, "idle for a shorter time")
	first.works(t, "used last")
	close(release)
	if _, err := io.Copy(io.Discard, resp.Body); err != nil {
		t.Fatalf("the running request was cut: %v", err)
	}
	busy.works(t, "after its request")
}

func TestNewConnectionTakesThePlaceThatBecomesIdleWhileItWaits(t *testing.T) {
	_, addr, cfg, release := roomServer(t, 1)
	busy := dialRoom(t, addr, cfg)
	resp, err := busy.get("/wait")
	if err != nil {
		t.Fatal(err)
	}
	time.AfterFunc(100*time.Millisecond, func() { close(release) })
	dialRoom(t, addr, cfg).works(t, "the one that waited")
	if _, err := io.Copy(io.Discard, resp.Body); err != nil {
		t.Fatalf("the running request was cut: %v", err)
	}
}

func TestFullListenerKeepsHTTP2ConnectionsWithAStream(t *testing.T) {
	ln, addr, cfg, release := roomServer(t, 1)
	protocols := new(http.Protocols)
	protocols.SetHTTP2(true)
	client := &http.Client{Transport: &http.Transport{TLSClientConfig: cfg.Clone(), Protocols: protocols}, Timeout: 10 * time.Second}
	defer client.CloseIdleConnections()
	stream, err := client.Get("https://" + addr + "/wait")
	if err != nil {
		t.Fatal(err)
	}
	resp, err := client.Get("https://" + addr + "/") // a second stream that ends
	if err != nil || resp.ProtoMajor != 2 {
		t.Fatalf("%v %v", resp, err)
	}
	resp.Body.Close()
	if c, err := tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, cfg); err == nil {
		c.Close()
		t.Fatal("an HTTP/2 connection with an open stream made room")
	}
	close(release)
	if _, err := io.Copy(io.Discard, stream.Body); err != nil {
		t.Fatalf("the stream was cut: %v", err)
	}
	waitIdle(t, ln, 1)
	dialRoom(t, addr, cfg).works(t, "after the last stream")
}

// A request that arrives while its connection is being closed is not carried
// out: its client gets no answer and may send it again.
func TestRequestOnADroppedConnectionIsNotCarriedOut(t *testing.T) {
	ran := false
	srv := newPublicServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { ran = true }))
	ln := limitListener(nil, 1)
	ln.slots <- struct{}{}
	near, far := net.Pipe()
	defer far.Close()
	lc := &limitedConn{Conn: near, l: ln}
	c := &limitedTLSConn{limitedConn: lc, stats: &ln.stats}
	serve := func() (aborted bool) {
		defer func() {
			if err, ok := recover().(error); ok {
				aborted = errors.Is(err, http.ErrAbortHandler)
			}
		}()
		r := httptest.NewRequest("POST", "/mcp", nil)
		srv.Handler.ServeHTTP(httptest.NewRecorder(), r.WithContext(context.WithValue(r.Context(), tlsConnKey{}, c)))
		return false
	}
	drop := func() bool {
		if lc.el != nil {
			if dropped, wait := ln.dropLongestIdle(); dropped || wait <= 0 {
				t.Fatal("a connection that has just become idle was dropped")
			}
			lc.idleSince = lc.idleSince.Add(-connSettle)
		}
		dropped, _ := ln.dropLongestIdle()
		return dropped
	}
	srv.ConnState(c, http.StateIdle)
	srv.ConnState(c, http.StateActive)
	if drop() || serve() || !ran {
		t.Fatal("a connection with a request was dropped")
	}
	srv.ConnState(c, http.StateIdle)
	if !drop() || len(ln.slots) != 0 {
		t.Fatal("the idle connection did not make room")
	}
	srv.ConnState(c, http.StateActive)
	if ran = false; !serve() || ran {
		t.Fatal("a request without a way to answer it was carried out")
	}
	srv.ConnState(c, http.StateIdle)
	if drop() {
		t.Fatal("dropped twice")
	}
}

// HTTP/2 reports a connection as idle before the end of the last answer is
// written out. The one that waits for its place must not cut that answer: the
// call was carried out, and its client would not know.
func TestAnswerIsCompleteWhenItsConnectionMakesRoom(t *testing.T) {
	_, addr, cfg, release := roomServerWith(t, 1, func(srv *http.Server) {
		hook := srv.ConnState
		srv.ConnState = func(c net.Conn, state http.ConnState) {
			hook(c, state)
			if state == http.StateIdle { // the phone does something else just now
				time.Sleep(50 * time.Millisecond)
			}
		}
	})
	client := http2Client(cfg)
	resp, err := client.Get("https://" + addr + "/wait")
	if err != nil {
		t.Fatal(err)
	}
	time.AfterFunc(100*time.Millisecond, func() { close(release) })
	next := make(chan error, 1)
	go func() {
		c, err := tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, cfg)
		if err == nil {
			c.Close()
		}
		next <- err
	}()
	if _, err := io.Copy(io.Discard, resp.Body); err != nil {
		t.Errorf("the answer was cut: %v", err)
	}
	if err := <-next; err != nil {
		t.Errorf("the one that waited: %v", err)
	}
}

// A new HTTP/2 connection is idle until its first request is in. Connections
// that wait for a place must not close each other in that moment.
func TestNewConnectionsDoNotCloseEachOther(t *testing.T) {
	_, addr, cfg, _ := roomServer(t, 1)
	const clients = 4
	for range 5 {
		errs := make(chan error, clients)
		for range clients {
			go func() {
				client := http2Client(cfg)
				defer client.CloseIdleConnections()
				resp, err := client.Get("https://" + addr + "/")
				if err == nil {
					resp.Body.Close()
				}
				errs <- err
			}()
		}
		for range clients {
			if err := <-errs; err != nil {
				t.Error(err)
			}
		}
	}
}

func http2Client(cfg *tls.Config) *http.Client {
	protocols := new(http.Protocols)
	protocols.SetHTTP2(true)
	return &http.Client{Transport: &http.Transport{TLSClientConfig: cfg.Clone(), Protocols: protocols}, Timeout: 10 * time.Second}
}

// However a connection ends, its place is free afterwards, exactly once.
func TestEveryEndOfAConnectionFreesItsPlace(t *testing.T) {
	const places = 3
	ln, addr, cfg, release := roomServer(t, places)
	free := func(what string) {
		t.Helper()
		for end := time.Now().Add(5 * time.Second); len(ln.slots) != 0 || ln.idleConns() != 0; time.Sleep(time.Millisecond) {
			if time.Now().After(end) {
				t.Fatalf("%s: %d places taken, %d idle", what, len(ln.slots), ln.idleConns())
			}
		}
	}
	for range places + 1 {
		raw, err := net.Dial("tcp", addr)
		if err != nil {
			t.Fatal(err)
		}
		io.WriteString(raw, "GET / HTTP/1.1\r\n\r\n")
		io.Copy(io.Discard, raw)
		raw.Close()
	}
	free("no TLS")
	for range places + 1 {
		raw, err := net.Dial("tcp", addr)
		if err != nil {
			t.Fatal(err)
		}
		raw.Write([]byte{0x16, 3, 1, 2, 0, 1}) // half a ClientHello
		raw.Close()
	}
	free("gone in the handshake")
	for range places + 1 {
		c := dialRoom(t, addr, cfg)
		c.works(t, "before")
		io.WriteString(c, "GET / HTTP/1.1\r\nHost: exam")
		c.Close()
	}
	free("gone in the headers")
	for range places + 1 {
		c := dialRoom(t, addr, cfg)
		io.WriteString(c, "POST / HTTP/1.1\r\nHost: example.com\r\nContent-Length: 100\r\n\r\nabc")
		c.Close()
	}
	free("gone in the body")
	for range places + 1 {
		client := http2Client(cfg)
		ctx, cancel := context.WithCancel(t.Context())
		r, _ := http.NewRequestWithContext(ctx, "GET", "https://"+addr+"/", nil)
		if resp, err := client.Do(r); err != nil {
			t.Fatal(err)
		} else {
			resp.Body.Close()
		}
		cancel()
		client.CloseIdleConnections()
	}
	free("HTTP/2")

	for range places * 2 { // every second one makes room for the next
		dialRoom(t, addr, cfg).works(t, "with idle ones")
	}
	if n := len(ln.slots); n != places {
		t.Fatalf("%d places taken, want %d", n, places)
	}
	// All of them busy, one more waits, and the server is shut down.
	for range places {
		if _, err := dialRoom(t, addr, cfg).get("/wait"); err != nil {
			t.Fatal(err)
		}
	}
	late, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer late.Close()
	time.Sleep(50 * time.Millisecond)
	start := time.Now()
	ln.Close()
	late.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := late.Read(make([]byte, 1)); err == nil || time.Since(start) > connPatience/2 {
		t.Fatalf("the one that waited for a place: %v after %v", err, time.Since(start))
	}
	if _, err := ln.Accept(); !errors.Is(err, net.ErrClosed) {
		t.Fatalf("accept after the end: %v", err)
	}
	close(release)
}
