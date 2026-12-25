package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"log"
	"maps"
	"strings"
	"time"
)

const serverVersion = "0.12.0"

func textResult(id any, text string, isError bool) map[string]any {
	result := map[string]any{
		"content": []map[string]any{{"type": "text", "text": text}},
	}
	if isError {
		result["isError"] = true
	}
	return map[string]any{"jsonrpc": "2.0", "id": id, "result": result}
}

// errorResult reports an RPC that failed before the phone produced a result.
func errorResult(id any, mutating bool, err error) map[string]any {
	var pe *phoneError
	if !errors.As(err, &pe) {
		pe = &phoneError{outcomeUnknown, "bridge_error", err.Error()}
	}
	m := map[string]any{"error_code": pe.Code, "error": pe.Msg}
	var epe *extraPhoneError
	if errors.As(err, &epe) {
		for k, v := range epe.Extra {
			m[k] = v
		}
	}
	if mutating {
		m["outcome"] = pe.Outcome
	}
	addHint(m, pe.Code)
	return textResult(id, marshalResult(m), true)
}

func leaseBusyResult(id any, mutating bool, c *leaseConflict) map[string]any {
	return textResult(id, marshalResult(busyFields(mutating, c)), true)
}

// formerLockHint is for a lock that can be the caller's own, taken before its
// connection was made anew.
const formerLockHint = "If you took this lock yourself before your connection was made anew, free it with phone_lock release (same window); otherwise wait for its end."

const busyNameWindow = "If it takes window, name the one you work in and it works at once; otherwise wait "

func busyFields(mutating bool, c *leaseConflict) map[string]any {
	m := map[string]any{"error_code": "busy", "error": formatConflictMessage(c)}
	if mutating {
		m["outcome"] = outcomeNotSent
	}
	if c.Own {
		// Waiting would be waiting for oneself.
		m["hint"] = "Call phone_lock with action \"release\" for that scope, then acquire again."
		return m
	}
	m["busy_by"] = c.OwnerName
	m["retry_after_ms"] = c.RetryAfterMs
	if c.InFlight {
		m["in_flight"] = true
	}
	if c.Scope != "" {
		m["busy_scope"] = c.Scope
		if c.Whole {
			// Each call of the other client starts its lease again, a lock only ends.
			wait := "until that client pauses or calls phone_release: retry_after_ms starts again with each of its calls"
			if c.Lock {
				wait = "for its lock to end (see retry_after_ms)"
			}
			m["hint"] = "Only the window in busy_scope is in use, but this call needs the whole screen. " + busyNameWindow + wait + "."
		}
	}
	if c.Lock && c.Follows {
		if h, _ := m["hint"].(string); h != "" {
			m["hint"] = h + " " + formerLockHint
		} else {
			m["hint"] = formerLockHint
		}
	}
	addHint(m, "busy")
	return m
}

// releaseBudget is how long phone_release waits for the phone to answer.
const releaseBudget = 3 * time.Second

// handleRelease gives up the caller's screen lease before it expires, so
// another client can start at once. The phone has to agree: an input goes on
// there when its client hangs up, and the next client must not meet it. When
// the phone does not answer, the lease ends by itself as before.
func (a *App) handleRelease(ctx context.Context, id any, caller rpcCaller) map[string]any {
	notReleased := func(reason string) map[string]any {
		m := map[string]any{"released": false, "reason": reason}
		if reason == releaseInFlight {
			m["hint"] = "A call of yours, or an input it sent, is still running. Release again when it is over, or leave it: the screen is free 30 s after your last call, a phone_lock when it ends."
		} else if a.lease != nil {
			if scope, ok := a.lease.formerLock(caller.agentKey()); ok {
				m["busy_scope"], m["hint"] = scopeLabel(scope), formerLockHint
			}
		}
		return textResult(id, marshalResult(m), false)
	}
	if a.lease == nil {
		return notReleased(releaseNotHeld)
	}
	finish, reason := a.lease.beginRelease(caller.agentKey(), "phone_release")
	if finish == nil {
		return notReleased(reason)
	}
	if a.lease.sharesLogin(caller) {
		// The phone knows one client only: it would take the screen from the other agent too.
		if finish(true) {
			return textResult(id, marshalResult(map[string]any{"released": true}), false)
		}
		return notReleased(releaseInFlight)
	}
	res, err := a.releaseOnPhone(ctx, caller)
	if err != nil {
		finish(false)
		return errorResult(id, false, err)
	}
	var answer struct {
		Released  bool   `json:"released"`
		ErrorCode string `json:"error_code"`
	}
	_ = json.Unmarshal(res, &answer)
	if finish(answer.Released) {
		return textResult(id, marshalResult(map[string]any{"released": true}), false)
	}
	if !answer.Released && answer.ErrorCode != "busy" {
		text, isError := renderToolResult(res)
		return textResult(id, text, isError)
	}
	return notReleased(releaseInFlight)
}

func (a *App) releaseOnPhone(ctx context.Context, caller rpcCaller) (json.RawMessage, error) {
	ctx, cancel := context.WithTimeout(ctx, releaseBudget)
	defer cancel()
	var params map[string]any
	if a.lease.othersHold(caller.agentKey()) {
		params = map[string]any{"display_in_use": true} // the display must not go dark under them
	}
	return a.callPhoneRPCBudget(ctx, "release", params, caller, 0, releaseBudget.Milliseconds())
}

func injectScreenLease(raw json.RawMessage, snap *leaseSnapshot) json.RawMessage {
	if snap == nil {
		return raw
	}
	return injectField(raw, "screen_lease", snap)
}

// injectField adds one top-level field to a JSON object result.
func injectField(raw json.RawMessage, key string, value any) json.RawMessage {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var m map[string]any
	if err := dec.Decode(&m); err != nil || m == nil {
		return raw
	}
	m[key] = value
	out, err := json.Marshal(m)
	if err != nil {
		return raw
	}
	return out
}

// invalidRPC answers a message that is no JSON-RPC 2.0 request or
// notification at all (no method, or an id of the wrong type) with -32600,
// or returns nil for a well-formed one. {} is not a notification.
func invalidRPC(msg map[string]any) map[string]any {
	id, hasID := msg["id"]
	switch id.(type) {
	case nil, string, float64, int, int64, json.Number:
	default:
		return map[string]any{"jsonrpc": "2.0", "id": nil,
			"error": map[string]any{"code": -32600, "message": "Invalid Request: id must be a string or a number"}}
	}
	if v, hasVer := msg["jsonrpc"]; hasVer {
		if ver, ok := v.(string); !ok || ver != "2.0" {
			if !hasID {
				id = nil
			}
			return map[string]any{"jsonrpc": "2.0", "id": id,
				"error": map[string]any{"code": -32600, "message": "Invalid Request: jsonrpc must be \"2.0\""}}
		}
	}
	method, _ := msg["method"].(string)
	if method == "" {
		if !hasID {
			id = nil
		}
		return map[string]any{"jsonrpc": "2.0", "id": id,
			"error": map[string]any{"code": -32600, "message": "Invalid Request: method must be a non-empty string"}}
	}
	return nil
}

// isNotification reports a JSON-RPC 2.0 notification (§4.1): a well-formed
// message with a method and no "id" member. An MCP "notifications/..."
// message sent with "id": null counts as one too, since an answer with
// "id": null breaks strict MCP clients. The server never answers one; the
// HTTP layer replies 202 with no body.
func isNotification(msg map[string]any) bool {
	if invalidRPC(msg) != nil {
		return false
	}
	id, hasID := msg["id"]
	if !hasID {
		return true
	}
	method, _ := msg["method"].(string)
	return id == nil && strings.HasPrefix(method, "notifications/")
}

func (a *App) handleRPC(ctx context.Context, msg map[string]any) (answer map[string]any) {
	if resp := invalidRPC(msg); resp != nil {
		return resp
	}
	// A notification gets no answer, whatever its method. Nothing is run
	// for it either, so a tools/call sent without an id never reaches the
	// phone. One of them stops something: the client gave a request up.
	if isNotification(msg) {
		if msg["method"] == "notifications/cancelled" {
			params, _ := msg["params"].(map[string]any)
			a.cancelCall(ctx, params["requestId"])
		}
		return nil
	}
	id := msg["id"]
	method, _ := msg["method"].(string)
	params, _ := msg["params"].(map[string]any)
	if params == nil {
		params = map[string]any{}
	}

	switch method {
	case "ping":
		return map[string]any{"jsonrpc": "2.0", "id": id, "result": map[string]any{}}
	case "initialize":
		proto, _ := params["protocolVersion"].(string)
		if proto == "" {
			proto = "2025-03-26"
		}
		return map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"result": map[string]any{
				"protocolVersion": proto,
				"capabilities": map[string]any{
					"tools":     map[string]any{"listChanged": false},
					"resources": map[string]any{"subscribe": false, "listChanged": false},
				},
				"serverInfo": map[string]any{
					"name":        "droidpod",
					"title":       serverTitle,
					"version":     serverVersion,
					"description": serverDescription,
					"websiteUrl":  serverWebsiteURL,
					"icons":       a.serverIcons(ctx),
				},
				"instructions": mcpInstructions,
			},
		}
	case "resources/list":
		return map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"result":  map[string]any{"resources": mcpResourceList()},
		}
	case "resources/templates/list":
		return map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"result":  map[string]any{"resourceTemplates": []map[string]any{}},
		}
	case "resources/read":
		caller, hasCaller := callerFromContext(ctx)
		return readMCPResource(id, params, caller, hasCaller)
	case "tools/list":
		tools := publishedTools
		if caller, ok := callerFromContext(ctx); ok && !scopeAllowsControl(caller.Scope) {
			tools = readOnlyTools()
		}
		return map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"result":  map[string]any{"tools": tools},
		}
	case "tools/call":
		name, _ := params["name"].(string)
		rawArgs, hasArgs := params["arguments"]
		args, okArgs := rawArgs.(map[string]any)
		ctx, ended := a.trackCall(ctx, id)
		defer ended()
		// Every call that gets this far is in the activity log, however it ends.
		ctx, record := a.startCall(ctx, name, args)
		defer func() {
			answer = a.unlessPaused(name, answer)
			record(answer)
			a.addUpdateNotice(ctx, name, answer)
		}()
		spec, ok := toolActions[name]
		if !ok {
			return map[string]any{
				"jsonrpc": "2.0",
				"id":      id,
				"error":   map[string]any{"code": -32601, "message": "Unknown tool: " + name},
			}
		}
		caller, hasCaller := callerFromContext(ctx)
		if hasCaller {
			log.Printf("[MCP] tools/call %s (client=%s)", name, caller.ClientID)
		} else {
			log.Printf("[MCP] tools/call %s", name)
		}
		// A token approved for reading only never reaches a tool that changes
		// something, whatever the client lists or calls.
		if hasCaller && spec.mutating && !scopeAllowsControl(caller.Scope) {
			log.Printf("[MCP] tools/call %s rejected: read-only scope (client=%s)", name, caller.ClientID)
			return errorResult(id, true, &phoneError{outcomeNotSent, "insufficient_scope",
				"this connection was approved for " + scopeRead + " only, so it cannot use " + name})
		}
		if hasArgs && !okArgs {
			msg := "arguments must be an object."
			if rawArgs == nil {
				msg += " For a call without options, omit arguments or send {}."
			}
			return errorResult(id, spec.mutating, &phoneError{outcomeNotSent, "invalid_args", msg})
		}
		if !hasCaller {
			caller = rpcCaller{}
		}
		if a.lease != nil {
			a.lease.called(caller)
		}
		if spec.local {
			return a.handleScriptTool(ctx, id, name, args, caller, hasCaller)
		}
		if err := validateToolArgsErr(name, args); err != nil {
			return errorResult(id, spec.mutating, err)
		}
		if name == "phone_release" {
			return a.handleRelease(ctx, id, caller)
		}
		if name == "phone_notification_action" {
			return a.handleNotificationAction(ctx, id, args, caller)
		}
		var leaseTTLMs int64
		scope, hold, use := scopeFromArgs(args), true, spec.screen
		if name == "phone_clipboard" && args["action"] == "write" || wakes(spec.action, args) {
			use = screenNone // only a read takes the focus, and a lit screen is what everybody needs
		}
		if a.lease != nil && hasCaller && use != screenNone {
			release, ttl, conflict, err := a.acquireForCall(ctx, caller, name, spec.action, args, use, scope, false)
			if err != nil {
				return errorResult(id, spec.mutating, err)
			}
			if conflict != nil {
				log.Printf("[MCP] tools/call %s rejected: busy (client=%s, owner=%s)", name, caller.ClientID, conflict.OwnerID)
				return leaseBusyResult(id, spec.mutating, conflict)
			}
			leaseTTLMs = ttl.Milliseconds()
			defer func() { release(hold) }()
		}
		supportsReturnShot := name == "phone_click" || name == "phone_drag" || name == "phone_pinch"
		sent := args
		if name == "phone_get_tree" || name == "phone_get_pixels" || name == "phone_ocr" {
			// What the client's last tap brings late is waited for; a script's read(), pixels() and ocr() are as quick as ever.
			sent = map[string]any{"_direct": true}
			maps.Copy(sent, args)
		}
		res, err := a.callPhoneRPCWithMeta(ctx, spec.action, sent, caller, leaseTTLMs)
		if err != nil {
			return errorResult(id, spec.mutating, err)
		}
		if spec.mutating {
			res = a.withoutOthersTree(ctx, caller, name, scope, res)
		}
		hold = foundWindow(scope, res)
		if name == "phone_get_tree" {
			noteScreenError(ctx, res)
		}
		if name == "phone_status" {
			if a.lease != nil {
				if snap := a.lease.snapshot(caller.agentKey()); snap != nil {
					res = injectScreenLease(res, snap)
				}
				res = injectField(res, "locks", a.lease.locksSnapshot(caller.agentKey()))
			}
			res = injectField(res, "scripts", a.scriptsStatus())
			res = injectField(res, "resources", mcpResourceURIs())
		}
		if name == "phone_screenshot" {
			if image, meta := screenshotContent(res); image != nil {
				return imageResult(id, image, string(compactJSON(meta)))
			}
		}
		if supportsReturnShot && args["return_screenshot"] == true {
			return a.actionWithScreenshot(ctx, id, name, args, res, caller, leaseTTLMs)
		}
		text, isError := renderToolResult(res)
		return textResult(id, text, isError)
	default:
		// An MCP notification sent with an id is a request: it is
		// acknowledged with an empty result, and nothing is run.
		if strings.HasPrefix(method, "notifications/") {
			return map[string]any{"jsonrpc": "2.0", "id": id, "result": map[string]any{}}
		}
		return map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"error":   map[string]any{"code": -32601, "message": "Method not found: " + method},
		}
	}
}

// unlessPaused is the last look at a tool's answer. Nothing that was read
// leaves the phone once DroidPod is paused, not even with the answer of a call
// that was under way: what was read before counts too (a script's outputs, the
// tree of a click whose picture is still to come). What became of the inputs
// stays. The phone does the same for each of its answers.
func (a *App) unlessPaused(name string, answer map[string]any) map[string]any {
	switch name {
	case "phone_release", "phone_lock", "phone_scripts", "phone_update": // these read nothing
		return answer
	}
	was := map[string]any{}
	res, _ := answer["result"].(map[string]any)
	answerFields(answer, &was)
	if res["content"] == nil || !a.isPaused() && was["error_code"] != "paused" {
		return answer
	}
	m := map[string]any{"outcome": outcomeNotSent, "error_code": "paused", "error": pausedMessage}
	switch was["outcome"] {
	case outcomeSent:
		m["outcome"], m["error"] = outcomeSent, pausedMessage+" Inputs were sent before that; do not repeat them."
	case outcomeUnknown:
		m["outcome"], m["error"] = outcomeUnknown, pausedMessage+" Inputs may have been sent before that."
	}
	if was["ok"] != nil {
		m["ok"], m["outputs"], m["logs"] = false, map[string]any{}, []string{}
	}
	for _, k := range []string{"calls", "mutating_calls", "scrolls", "sent_count", "submit_sent"} {
		if v, has := was[k]; has {
			m[k] = v
		}
	}
	addHint(m, "paused")
	return textResult(answer["id"], marshalResult(m), true)
}

func imageResult(id any, image map[string]any, text string) map[string]any {
	return map[string]any{"jsonrpc": "2.0", "id": id, "result": map[string]any{
		"content": []map[string]any{image, {"type": "text", "text": text}},
	}}
}

// Keep the JPEG out of the text block, including when it accompanies a click.
func screenshotContent(raw json.RawMessage) (image, meta map[string]any) {
	var shot map[string]any
	if json.Unmarshal(raw, &shot) != nil || shot["error_code"] != nil {
		return nil, nil
	}
	data, _ := shot["base64"].(string)
	if data == "" {
		return nil, nil
	}
	mime, _ := shot["mime_type"].(string)
	if mime == "" {
		mime = "image/jpeg"
	}
	image = map[string]any{"type": "image", "data": data, "mimeType": mime}
	meta = map[string]any{}
	for _, k := range []string{"screen_width", "screen_height", "image_width", "image_height", "screenshot_id", "rotation", "package", "grid", "grid_step", "crop", "file_id", "file_id_ttl_seconds", "window", "left_black"} {
		if v, ok := shot[k]; ok {
			meta[k] = v
		}
	}
	note := "Use this JPEG's top-left as origin. Earlier image coordinates are invalid."
	if meta["crop"] != nil {
		note = "Crop bounds are screen pixels. " + note
	}
	note += ` For clicks, swipes, drags, pinches or another zoom, pass coord_space:"screenshot" and this screenshot_id with the image coordinates.`
	if w, _ := meta["window"].(map[string]any); w["id"] != nil {
		note += ` Also pass window:{"id":` + string(compactJSON(w["id"])) + `}, the window it shows.`
	}
	if crop, _ := meta["crop"].(map[string]any); crop != nil {
		width, _ := meta["image_width"].(float64)
		if full, _ := crop["width"].(float64); full > 0 && width >= full {
			note += " This is full detail: if a map or plan lacks labels, phone_pinch makes the app draw more."
		}
	}
	if shot["black_screen"] == true {
		note += " " + behindNote
		if meta["left_black"] != nil {
			note += " " + leftBlackNote
		}
	}
	if meta["file_id"] != nil {
		note += ` To keep it on the phone: phone_files {"action":"copy","source":"<file_id>","destination":"gallery"}.`
	}
	meta["note"] = note
	return image, meta
}

// shoot takes a picture of one window, or of the full screen without one. A
// failure is an error code; windows is what the phone listed when window did
// not name one of them.
func (a *App) shoot(ctx context.Context, window any, caller rpcCaller, ttl int64) (image, meta map[string]any, failure string, windows []any) {
	var args map[string]any
	if window != nil {
		args = map[string]any{"window": window, "_no_wait": true} // the caller looks again itself
	}
	// What the phone says instead of a picture is not passed on, so the client has not seen it.
	seen := a.layoutsOf(caller)
	caller.layouts = &layoutMemory{script: true}
	raw, err := a.callPhoneRPCWithMeta(ctx, "screenshot", args, caller, ttl)
	if err != nil {
		return noPicture(err)
	}
	if image, meta = screenshotContent(raw); image != nil {
		seen.answered(caller.layouts.last)
		return image, meta, "", nil
	}
	var answer struct {
		Code       string `json:"error_code"`
		Windows    []any  `json:"windows"`
		Candidates []any  `json:"candidates"`
	}
	if json.Unmarshal(raw, &answer) == nil && answer.Code != "" {
		return nil, nil, answer.Code, append(answer.Windows, answer.Candidates...)
	}
	return nil, nil, "screenshot_failed", nil
}

// shootNamed takes the picture after an input by the name the input used. A
// slot or a package can stand for another window by then, also for one that
// another client has opened there and works in. So while others are at work it
// looks up which window that is, and takes no picture of one they hold (busy).
func (a *App) shootNamed(ctx context.Context, tool string, name any, caller rpcCaller, ttl int64) (image, meta map[string]any, failure string, windows []any) {
	scope := windowScope(name)
	window := scopeWindow(scope)
	if scope == "" || window["id"] != nil || a.lease == nil || !a.lease.othersHold(caller.agentKey()) {
		return a.shoot(ctx, name, caller, ttl)
	}
	id, err := a.windowNow(ctx, caller, scope)
	if err != nil {
		return noPicture(err)
	}
	release, _, conflict, err := a.acquireScreen(ctx, caller, tool, screenRead, windowScope(id), true)
	if err != nil {
		return noPicture(err)
	}
	if conflict != nil {
		return nil, nil, "busy", nil
	}
	defer release(true)
	window["id"] = id
	return a.shoot(ctx, window, caller, ttl)
}

// withoutOthersTree takes the tree out of an input's answer when it shows an
// app that another client has opened in the slot the input named and works in,
// as shootNamed does with a picture. The phone answers with the input's own
// window or with what came up there since. So it is asked only when that is
// another app, and only while others are at work.
func (a *App) withoutOthersTree(ctx context.Context, caller rpcCaller, tool, scope string, raw json.RawMessage) json.RawMessage {
	if scope == "" || scopeWindow(scope)["id"] != nil || a.lease == nil || !a.lease.othersHold(caller.agentKey()) {
		return raw
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var m map[string]any
	if dec.Decode(&m) != nil || m["app_changed"] != true {
		return raw
	}
	screen, _ := m["screen"].(map[string]any)
	w, _ := screen["window"].(map[string]any)
	if w["id"] == nil || screen["error"] != nil {
		return raw
	}
	release, _, conflict, err := a.acquireScreen(ctx, caller, tool, screenRead, windowScope(w["id"]), true)
	if conflict == nil && err == nil {
		release(true)
		return raw
	}
	delete(m, "screen")
	m["window_gone"], m["windows"] = true, screen["windows"]
	out, err := json.Marshal(m)
	if err != nil {
		return raw
	}
	return out
}

func noPicture(err error) (image, meta map[string]any, failure string, windows []any) {
	failure = "screenshot_failed"
	var pe *phoneError
	if errors.As(err, &pe) {
		failure = pe.Code
	}
	var epe *extraPhoneError
	if errors.As(err, &epe) {
		windows, _ = epe.Extra["windows"].([]any)
		candidates, _ := epe.Extra["candidates"].([]any)
		windows = append(windows, candidates...)
	}
	return nil, nil, failure, windows
}

// answerWindow is the window an input's answer is about, or nil.
func answerWindow(result map[string]any) map[string]any {
	screen, _ := result["screen"].(map[string]any)
	for _, m := range []map[string]any{screen, result} {
		if w, _ := m["window"].(map[string]any); w["id"] != nil {
			return w
		}
	}
	return nil
}

// windowInPlaceOf finds the topmost window of the same app where was is or was
// (the phone does the same with a tree).
func windowInPlaceOf(was map[string]any, windows []any) map[string]any {
	at, known := boundsOf(was["bounds"])
	for _, raw := range windows {
		w, _ := raw.(map[string]any)
		if b, ok := boundsOf(w["bounds"]); known && ok && w["type"] == "app" && w["package"] != nil && w["package"] == was["package"] &&
			(holdsCentre(b, at) || holdsCentre(at, b)) {
			return w
		}
	}
	return nil
}

func holdsCentre(outer, inner [4]float64) bool {
	x, y := (inner[0]+inner[2])/2, (inner[1]+inner[3])/2
	return x >= outer[0] && x < outer[2] && y >= outer[1] && y < outer[3]
}

// pictureLost reports whether a picture failed because its window went away,
// before the phone took it or while it did (stale_screenshot).
func pictureLost(code string) bool {
	return windowMissing(code, "") || code == "stale_screenshot"
}

// notGone follows a picture of the window by the name the input used: that
// name is good again, whatever the phone saw right after the input.
func notGone(result map[string]any) {
	delete(result, "window")
	if result["screen"] == nil {
		for _, k := range []string{"window_gone", "window_changed", "app_changed", "windows"} {
			delete(result, k)
		}
	}
}

const (
	insteadLooks = 6
	insteadPause = 150 * time.Millisecond
)

// shootInstead takes the picture after an input when the window it named is not
// there any more, as a menu it closed or a page it left: of the window its app
// has there now, which result then names, or else of the full screen. An app
// that opens a page has no window for a moment, so it looks more than once,
// unless args name an id that nothing is known of: no other window gets it.
// windows is what the phone listed when the picture failed.
func (a *App) shootInstead(ctx context.Context, tool string, args, result map[string]any, failure string, windows []any, caller rpcCaller, ttl int64) (image, meta map[string]any, code string) {
	was := answerWindow(result)
	delete(result, "window")
	byID := scopeWindow(windowScope(args["window"]))["id"] != nil
	gone := func(now map[string]any) {
		if result["screen"] == nil && field(now["id"]) != field(was["id"]) {
			result["window_gone"] = true
		}
	}
	for look := 1; was != nil || !byID; look++ {
		if now := windowInPlaceOf(was, windows); now != nil {
			gone(now)
			ref := map[string]any{"id": now["id"]}
			release, err := a.borrowScreen(ctx, caller, tool, windowScope(ref))
			if err != nil {
				return nil, nil, failure // another client works in it
			}
			image, meta, code, windows = a.shoot(ctx, ref, caller, ttl)
			release()
			if !pictureLost(code) {
				if result["screen"] == nil {
					result["window"] = map[string]any{"id": now["id"], "slot": now["slot"], "package": now["package"], "bounds": now["bounds"]}
				}
				return image, meta, code
			}
		}
		if look == insteadLooks {
			break
		}
		select {
		case <-ctx.Done():
			return nil, nil, failure
		case <-time.After(insteadPause):
		}
		if image, meta, code, windows = a.shootNamed(ctx, tool, args["window"], caller, ttl); !pictureLost(code) {
			if image != nil {
				notGone(result)
			}
			return image, meta, code
		}
	}
	gone(nil)
	if release, err := a.borrowScreen(ctx, caller, tool, ""); err == nil {
		defer release()
		image, meta, code, _ = a.shoot(ctx, nil, caller, ttl)
		return image, meta, code
	}
	return nil, nil, failure
}

// borrowScreen lets a call that holds one window look at another one, or at the
// whole screen (scope ""), once, unless another client works there.
func (a *App) borrowScreen(ctx context.Context, caller rpcCaller, tool, scope string) (func(), error) {
	if a.lease == nil {
		return func() {}, nil
	}
	release, _, conflict, err := a.acquireScreen(ctx, caller, tool, screenRead, scope, true)
	if err != nil {
		return nil, err
	}
	if conflict != nil {
		return nil, errors.New("another client works there")
	}
	return func() { release(true) }, nil
}

// The caller still holds the action's screen lease. A separate read uses the
// standard pixel guards and cannot turn a delivered input into a failed input.
// It shows the window the action named, or the full screen.
func (a *App) actionWithScreenshot(ctx context.Context, id any, toolName string, args map[string]any, actionRes json.RawMessage, caller rpcCaller, ttl int64) map[string]any {
	var result map[string]any
	if json.Unmarshal(actionRes, &result) != nil || result["outcome"] != outcomeSent || result["error_code"] != nil {
		text, failed := renderToolResult(actionRes)
		return textResult(id, text, failed)
	}
	noun := "action"
	switch toolName {
	case "phone_click":
		noun = "click"
	case "phone_drag":
		noun = "drag"
	case "phone_pinch":
		noun = "pinch"
	}
	skip := func(code string) map[string]any {
		result["screenshot_error"] = code
		if code == "paused" {
			result["error_code"] = code // unlessPaused takes out what was read
		}
		result["hint"] = "The " + noun + " was sent. Do not repeat it. Check the screen separately with phone_screenshot when available."
		text, _ := renderResultMap(result)
		return textResult(id, text, false)
	}
	access := func() string {
		if a.isPaused() {
			return "paused"
		}
		if revokedContext(ctx) || a.callerRevoked(caller) {
			return "revoked"
		}
		if ctx.Err() != nil {
			return "request_cancelled"
		}
		return ""
	}
	if code := access(); code != "" {
		delete(result, "screen")
		delete(result, "window")
		delete(result, "messages")
		return skip(code)
	}
	if code := nestedFatalCode(result); code != "" {
		return skip(code)
	}
	if code, _ := result["screen_unread"].(string); code != "" {
		return skip(code) // it would only meet the same
	}
	shown := args["window"]
	if w := answerWindow(result); w != nil {
		if slot, _ := w["slot"].(string); slotsApart(windowScope(shown), windowScope(slot)) {
			shown = map[string]any{"id": w["id"]} // the halves changed places: the picture is of the same window as the tree
		}
	}
	image, meta, failure, windows := a.shootNamed(ctx, toolName, shown, caller, ttl)
	if args["window"] != nil && pictureLost(failure) && access() == "" {
		image, meta, failure = a.shootInstead(ctx, toolName, args, result, failure, windows, caller, ttl)
	} else if image != nil {
		notGone(result)
	} else if result["window_gone"] != true {
		delete(result, "window")
	}
	if code := access(); code != "" {
		delete(result, "screen")
		delete(result, "window")
		delete(result, "messages")
		return skip(code)
	}
	if image == nil {
		return skip(failure)
	}
	result["screenshot"] = meta
	text, _ := renderResultMap(result)
	return imageResult(id, image, text)
}
