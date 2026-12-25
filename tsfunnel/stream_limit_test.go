package main

import (
	"bufio"
	"crypto/tls"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"syscall"
	"testing"
	"time"
)

// impatientListener treats a connection the way tsnet does: it is offered to
// Accept for a moment, and closed without a word when nobody takes it.
type impatientListener struct {
	net.Listener
	patience time.Duration
	conns    chan net.Conn
	done     chan struct{}
}

func newImpatientListener(ln net.Listener, patience time.Duration) *impatientListener {
	l := &impatientListener{Listener: ln, patience: patience, conns: make(chan net.Conn), done: make(chan struct{})}
	go func() {
		defer close(l.done)
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				t := time.NewTimer(patience)
				defer t.Stop()
				select {
				case l.conns <- c:
				case <-t.C:
					c.Close()
				}
			}()
		}
	}()
	return l
}

func (l *impatientListener) Accept() (net.Conn, error) {
	select {
	case c := <-l.conns:
		return c, nil
	case <-l.done:
		return nil, net.ErrClosed
	}
}

// streamServer serves h the way the Funnel does, with at most n connections.
// One that finds no place is closed after patience.
func streamServer(t *testing.T, h http.Handler, n int, patience time.Duration) (string, *tls.Config) {
	t.Helper()
	seed := httptest.NewTLSServer(http.NotFoundHandler())
	cert := seed.TLS.Certificates[0]
	client := seed.Client().Transport.(*http.Transport).TLSClientConfig.Clone()
	seed.Close()
	client.ServerName = "example.com"
	raw, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	ln := tls.NewListener(newImpatientListener(raw, patience),
		funnelTLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }))
	srv := newPublicServer(h)
	go srv.Serve(limitListener(ln, n))
	t.Cleanup(func() { srv.Close() })
	return raw.Addr().String(), client
}

// openStream asks for an event stream on a connection of its own and leaves
// it open, the way an HTTP/1.1 client does.
func openStream(t *testing.T, addr string, cfg *tls.Config, token string) (net.Conn, *http.Response) {
	t.Helper()
	c, err := tls.DialWithDialer(&net.Dialer{Timeout: 30 * time.Second}, "tcp", addr, cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	c.SetDeadline(time.Now().Add(30 * time.Second))
	if err := transportMCP("https://"+addr, token, "").Write(c); err != nil {
		t.Fatal(err)
	}
	resp, err := http.ReadResponse(bufio.NewReader(c), &http.Request{Method: http.MethodGet})
	if err != nil {
		t.Fatal(err)
	}
	c.SetDeadline(time.Time{})
	return c, resp
}

// What a client sees once every connection is taken: the connection ends in
// the middle of the TLS handshake, with no reason given.
func TestNoFreeConnectionEndsTheHandshake(t *testing.T) {
	addr, cfg := streamServer(t, http.NotFoundHandler(), 1, time.Second)
	busy, err := tls.Dial("tcp", addr, cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	late, err := tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, cfg)
	if err == nil {
		late.Close()
		t.Fatal("a second connection was served")
	}
	// Closing with the client's hello unread resets a plain TCP connection;
	// through the Funnel's relay the client reads an EOF.
	if !errors.Is(err, io.EOF) && !errors.Is(err, syscall.ECONNRESET) {
		t.Fatalf("the handshake failed another way: %v", err)
	}
}

// Event streams that nobody closes must not take the connections commands
// need. Beyond the limit a client is told, as MCP has it, that there is no
// stream here (405), and goes on without one.
func TestForgottenEventStreamsLeaveRoomForCommands(t *testing.T) {
	app, _, auth := newTestApp(t)
	token, _ := issueToken(t, auth, registerClient(t, auth, testRedirect))
	// Longer than a busy build machine keeps a connection waiting.
	addr, cfg := streamServer(t, app, maxPublicConns, 20*time.Second)
	var first net.Conn
	for i := range maxPublicConns {
		c, resp := openStream(t, addr, cfg, token)
		if i == 0 {
			first = c
		}
		if i < maxEventStreams {
			if ct := resp.Header.Get("Content-Type"); resp.StatusCode != http.StatusOK || ct != "text/event-stream" {
				t.Fatalf("stream %d: %d %q", i+1, resp.StatusCode, ct)
			}
			continue
		}
		if resp.StatusCode != http.StatusMethodNotAllowed { // reading a stream would never end
			t.Fatalf("stream %d: %d", i+1, resp.StatusCode)
		}
		body, err := io.ReadAll(resp.Body)
		if err != nil || resp.Header.Get("Allow") != "POST, DELETE" || !strings.Contains(string(body), "event_stream_limit") {
			t.Fatalf("stream %d: %d allow=%q %s %v", i+1, resp.StatusCode, resp.Header.Get("Allow"), body, err)
		}
		c.Close()
	}
	client := &http.Client{Timeout: 30 * time.Second, Transport: &http.Transport{TLSClientConfig: cfg, DisableKeepAlives: true}}
	for range 3 {
		resp, err := client.Do(transportMCP("https://"+addr, token, transportPing))
		if err != nil {
			t.Fatalf("a command beside %d forgotten streams: %v", maxEventStreams, err)
		}
		checkTransportResponse(t, resp, 1, http.StatusOK, `"result":{}`)
	}

	// A stream that ends makes room for the next one.
	first.Close()
	deadline := time.Now().Add(30 * time.Second)
	for {
		c, resp := openStream(t, addr, cfg, token)
		if resp.StatusCode == http.StatusOK {
			return
		}
		c.Close()
		if time.Now().After(deadline) {
			t.Fatalf("no stream after one had ended: %d", resp.StatusCode)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

// An HTTP/2 connection carries eight requests at a time. A client that keeps
// to one connection, as browsers do, must find room for a command on it
// however many event streams it has left open there.
func TestForgottenEventStreamsLeaveRoomOnTheirConnection(t *testing.T) {
	app, _, auth := newTestApp(t)
	token, _ := issueToken(t, auth, registerClient(t, auth, testRedirect))
	client, base, _ := testTransport(t, app, true) // serves one connection
	client.Timeout = 20 * time.Second
	open := func() *http.Response {
		t.Helper()
		resp, err := client.Do(transportMCP(base, token, ""))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { resp.Body.Close() })
		return resp
	}
	var streams []*http.Response
	for range 8 {
		if resp := open(); resp.StatusCode == http.StatusOK {
			streams = append(streams, resp)
		} else {
			checkTransportResponse(t, resp, 2, http.StatusMethodNotAllowed, "event_stream_limit")
		}
	}
	resp, err := client.Do(transportMCP(base, token, transportPing))
	if err != nil {
		t.Fatalf("a command beside %d event streams on its connection: %v", len(streams), err)
	}
	checkTransportResponse(t, resp, 2, http.StatusOK, `"result":{}`)
	if len(streams) != maxConnEventStreams {
		t.Fatalf("%d event streams on one connection, want %d", len(streams), maxConnEventStreams)
	}
	streams[0].Body.Close()
	for deadline := time.Now().Add(10 * time.Second); open().StatusCode != http.StatusOK; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("no stream after one had ended")
		}
	}
}
