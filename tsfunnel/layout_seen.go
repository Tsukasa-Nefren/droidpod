package main

import (
	"bytes"
	"encoding/json"
	"maps"
	"strings"
	"sync"
)

// The phone says with each answer how its display was turned and how big it
// was when it read what the answer shows (ScreenLayout.java). layoutMemory is
// the one a client was shown last, which plain coordinates in its next call
// are taken from: the phone refuses them once it was folded or turned. Like a
// lease it belongs to one agent. A script has its own while it runs, since its
// caller sees nothing of what it reads until it is over.
//
// Beside it the phone lists the app windows there were (AppWindows.java), and
// refuses coordinates also where another app lies now. The list never leaves
// tsfunnel and is not read here.
type layoutMemory struct {
	mu   sync.Mutex
	seen layoutSeen
	// script keeps an answer in last, for the script engine to say whether
	// the script looks at it.
	script bool
	last   layoutAnswer
}

type layoutSeen struct {
	// screen is the layout of the last tree, picture or list of windows. apps
	// are the windows then, or after the client's last input.
	screen, apps string
	// An answer can also show single places alone (find, ocr). They are good
	// as they are, while other coordinates may still be from before the turn.
	placesIn, placesApps string
	places               [][4]float64
}

type layoutAnswer struct {
	layout, apps string
	// places says that the answer shows single places, those in result.
	places bool
	result json.RawMessage
}

const (
	maxLayoutPlaces = 512
	// wideLayoutPlace is how far, in pixels, a place may reach in both
	// directions for all of it to count. Of a larger one, such as a whole web
	// page or what OCR makes of a picture, only this much around its middle
	// does, where a click on the place itself goes: coordinates from before
	// the turn are likely to lie in the rest of it.
	wideLayoutPlace = 256
	// afterInput precedes the windows in the answer to an input that shows no
	// screen. What a client's own input led to it knows without looking. Alone
	// it stands for those the client knows already: the input changed none.
	afterInput = "~"
)

func ownApps(apps string) string {
	if apps == "" {
		return ""
	}
	return afterInput + strings.TrimPrefix(apps, afterInput)
}

func sameApps(a, b string) bool {
	return strings.TrimPrefix(a, afterInput) == strings.TrimPrefix(b, afterInput)
}

// note takes in what an answer showed.
func (s *layoutSeen) note(an layoutAnswer) {
	if an.apps == afterInput {
		s.apps, s.placesApps = ownApps(s.apps), ownApps(s.placesApps)
		return
	}
	if strings.HasPrefix(an.apps, afterInput) {
		s.apps, s.placesApps = an.apps, an.apps
	}
	switch {
	case an.layout == "":
	case !an.places || an.layout == s.screen && sameApps(an.apps, s.apps):
		if !an.places {
			s.screen = an.layout
			if an.apps != "" { // a list of windows in a refusal is no look
				s.apps = an.apps
			}
		}
		s.placesIn, s.placesApps, s.places = "", "", nil
	default:
		found := placesIn(an.result)
		if len(found) == 0 {
			return
		}
		if s.placesIn != an.layout || !sameApps(s.placesApps, an.apps) {
			s.placesIn, s.placesApps, s.places = an.layout, an.apps, nil
		}
		s.places = append(s.places[:len(s.places):len(s.places)], found...)
		s.places = s.places[max(0, len(s.places)-maxLayoutPlaces):]
	}
}

// from is the layout that the plain coordinates in params are taken from, and
// the windows there were, or "" when there are none or the client has seen no
// screen yet.
func (s *layoutSeen) from(params map[string]any) (layout, apps string) {
	points, plain := plainPoints(params)
	if !plain {
		return "", ""
	}
	for _, p := range points {
		if !withinOne(s.places, p) {
			return s.screen, s.apps
		}
	}
	if len(points) == 0 || s.placesIn == "" {
		return s.screen, s.apps
	}
	// A node that was found does not tell of the keyboard, which the screen may have shown.
	if s.placesIn == display(s.screen) {
		return s.screen, s.placesApps
	}
	return s.placesIn, s.placesApps
}

func withinOne(places [][4]float64, p [2]float64) bool {
	for _, b := range places {
		if p[0] >= b[0] && p[0] <= b[2] && p[1] >= b[1] && p[1] <= b[3] {
			return true
		}
	}
	return false
}

// placesIn lists the bounds of the nodes, lines or rows in an answer, and the
// region whose pixels it samples.
func placesIn(raw json.RawMessage) (out [][4]float64) {
	var m map[string]any
	if json.Unmarshal(raw, &m) != nil {
		return nil
	}
	add := func(bounds any) {
		b, ok := boundsOf(bounds)
		if !ok {
			return
		}
		if min(b[2]-b[0], b[3]-b[1]) > wideLayoutPlace {
			x, y := (b[0]+b[2])/2, (b[1]+b[3])/2
			const half = wideLayoutPlace / 2
			b = [4]float64{x - half, y - half, x + half, y + half}
		}
		out = append(out, b)
	}
	for _, k := range []string{"matches", "lines", "items", "candidates"} {
		list, _ := m[k].([]any)
		for _, v := range list {
			one, _ := v.(map[string]any)
			add(one["bounds"])
		}
	}
	match, _ := m["match"].(map[string]any)
	add(match["bounds"])
	if b, ok := boundsOf(m["region"]); ok && m["samples"] != nil {
		out = append(out, b)
	}
	return out
}

// plainPoints are the points and the corners of the areas that params name in
// pixels of the screen. plain is also true for pixels of a window, whose
// points on the screen only the phone knows. Those of a screenshot are none.
func plainPoints(params map[string]any) (points [][2]float64, plain bool) {
	add := func(space any, m map[string]any, kx, ky string, w, h float64) {
		x, okX := asFloat64(m[kx])
		y, okY := asFloat64(m[ky])
		if !okX || !okY || space == "screenshot" {
			return
		}
		plain = true
		if space != "window" {
			points = append(points, [2]float64{x, y})
			if w > 0 && h > 0 {
				points = append(points, [2]float64{x + w, y + h})
			}
		}
	}
	space := params["coord_space"]
	for _, k := range [][2]string{{"x", "y"}, {"x1", "y1"}, {"x2", "y2"}, {"center_x", "center_y"}} {
		add(space, params, k[0], k[1], 0, 0)
	}
	for _, k := range []string{"points", "via"} {
		list, _ := params[k].([]any)
		for _, v := range list {
			p, _ := v.(map[string]any)
			add(space, p, "x", "y", 0, 0)
		}
	}
	area := func(space, v any) {
		r, _ := v.(map[string]any)
		w, _ := asFloat64(r["width"])
		h, _ := asFloat64(r["height"])
		add(space, r, "x", "y", w, h)
	}
	area(space, params["region"])
	crop, _ := params["crop"].(map[string]any)
	area(crop["coord_space"], crop)
	return points, plain
}

// layoutsOf is the memory a call of caller uses, or nil for a call that is no client's.
func (a *App) layoutsOf(caller rpcCaller) *layoutMemory {
	if caller.layouts != nil || caller.ClientID == "" {
		return caller.layouts
	}
	a.layoutsMu.Lock()
	defer a.layoutsMu.Unlock()
	latest := a.layouts[caller.ClientID]
	if caller.Session == "" && latest != nil {
		return latest
	}
	m := a.layouts[caller.agentKey()]
	if m == nil {
		if len(a.layouts) >= maxSessions {
			maps.DeleteFunc(a.layouts, func(key string, _ *layoutMemory) bool { return strings.Contains(key, agentKeySep) })
		}
		m = &layoutMemory{}
		if latest != nil { // its client's connection may have been made anew
			m.seen = latest.now()
		}
		a.layouts[caller.agentKey()] = m
	}
	a.layouts[caller.ClientID] = m
	return m
}

// forgetLayouts drops the memory of one client, or of all when clientID is "".
func (a *App) forgetLayouts(clientID string) {
	a.layoutsMu.Lock()
	defer a.layoutsMu.Unlock()
	maps.DeleteFunc(a.layouts, func(key string, _ *layoutMemory) bool {
		id, _, _ := strings.Cut(key, agentKeySep)
		return clientID == "" || id == clientID
	})
}

func (m *layoutMemory) from(params map[string]any) (layout, apps string) {
	if m == nil {
		return "", ""
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.seen.from(params)
}

func (m *layoutMemory) answered(an layoutAnswer) {
	if m == nil {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.script {
		m.last = an
		return
	}
	m.seen.note(an)
}

func (m *layoutMemory) now() layoutSeen {
	if m == nil {
		return layoutSeen{}
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.seen
}

// scriptLayouts is what a script knows of the phone's layout.
type scriptLayouts struct {
	memory *layoutMemory
	// looked and turned: it read the screen, and it read it in two layouts.
	looked, turned bool
	// own says that the windows in memory are what it read or did itself, not
	// what its caller saw before. sent are those after its last input.
	own  bool
	sent string
	// summary is the screen its failure shows.
	summary layoutAnswer
}

func newScriptLayouts(caller *layoutMemory) scriptLayouts {
	return scriptLayouts{memory: &layoutMemory{script: true, seen: caller.now()}}
}

// display is a layout without the note that the on-screen keyboard was open,
// which the phone looks at before a tap on one of its keys.
func display(layout string) string {
	return strings.TrimSuffix(layout, "+keyboard")
}

// used takes in the answer to a step. The tree that comes with an input, or
// with a failure, is no look: a script goes on with the coordinates it has.
func (s *scriptLayouts) used(look bool) {
	m := s.memory
	if strings.HasPrefix(m.last.apps, afterInput) {
		s.own, s.sent = true, m.last.apps
		m.seen.note(layoutAnswer{apps: m.last.apps})
	} else if look && m.last.apps != "" && !s.own {
		s.own, m.seen.apps = true, m.last.apps
	}
	if m.last.layout == "" || !look && !m.last.places {
		return
	}
	now := display(m.last.layout)
	s.turned = s.turned || s.looked && now != display(m.seen.screen) && now != display(m.seen.placesIn)
	s.looked = true
	m.seen.note(m.last)
}

// shown is the screen that came with the last answer, for the failure that shows it.
func (s *scriptLayouts) shown() layoutAnswer {
	last := s.memory.last
	return layoutAnswer{layout: last.layout, apps: strings.TrimPrefix(last.apps, afterInput)}
}

// tell passes on to the script's caller what it knows now: what the script's
// inputs led to, and what the answer out shows it, which is the screen after a
// failure, or places the script read and returned.
func (s *scriptLayouts) tell(caller *layoutMemory, out map[string]any) {
	if caller == nil {
		return
	}
	caller.answered(layoutAnswer{apps: s.sent})
	if out["screen_summary"] != nil {
		caller.answered(s.summary)
		return
	}
	knows, before := s.memory.seen, caller.now()
	if !s.looked || s.turned || knows.placesIn == "" && knows.screen == before.screen && sameApps(knows.apps, before.apps) {
		return
	}
	returned, err := json.Marshal([]any{out["result"], out["outputs"], out["logs"]})
	if err != nil || !bytes.Contains(returned, []byte("bounds")) && !bytes.Contains(returned, []byte("screen_size")) {
		return
	}
	caller.mu.Lock()
	defer caller.mu.Unlock()
	caller.seen = knows
}
