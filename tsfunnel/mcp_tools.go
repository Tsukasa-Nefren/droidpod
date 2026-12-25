package main

import (
	"maps"
	"math"
)

// Give clients the phone-side steps while they can still reach the server.
// Some clients expose only tool descriptions, including read-only clients.
const connectionHelp = "If reconnection keeps failing, ask the user to open Settings → Network → Connection diagnostics in DroidPod before restarting. " +
	"Suggest “Check Public Funnel” if available. They can review the report, tap “Copy diagnostics” and paste what they choose."

// mcpInstructions is sent once at initialize; keep it within 150 words. A variable for useAppName.
var mcpInstructions = "DroidPod drives a real Android phone. " +
	"Inputs return `outcome`: `sent` (once), `not_sent` (with `error_code`: fix, retry) or `unknown` (check screen or `phone_status.last_actions`, never blindly resend). " +
	"Trees list `[node_id] Class \"text\" #res_id flags [l,t,r,b]`; inputs already return the settled tree (`return_tree:false` skips it; `settle:\"fast\"|\"none\"` speeds up rapid steps). " +
	"`node_id` is valid only for the latest tree (`stale_node` otherwise). " +
	"Before the first task read resource `droidpod://guide`. With apps side by side, pass `window` (the app's package) on every call that takes it. " +
	"Prefer `phone_wait` over polling, `phone_read_list` for lists, `phone_reply_notification` with a unique `operation_id`, and `phone_script`/`phone_run_script` for multi-step flows (on `approval_url`, share link and retry with `approval_id`). " +
	"Once done with the screen, call `phone_release`. " + connectionHelp

type toolSpec struct {
	action   string
	mutating bool
	screen   screenUse
	// local tools run in tsfunnel (the script tools) instead of being one
	// phone action. Their steps are checked one by one, so they are listed
	// for read-only tokens too.
	local bool
}

var toolActions = map[string]toolSpec{
	"phone_status":             {"status", false, screenNone, false},
	"phone_get_tree":           {"get_tree", false, screenRead, false},
	"phone_screenshot":         {"screenshot", false, screenRead, false},
	"phone_wait":               {"wait", false, screenRead, false},
	"phone_list_apps":          {"list_apps", false, screenNone, false},
	"phone_notifications":      {"get_notifications", false, screenNone, false},
	"phone_click":              {"click", true, screenControl, false},
	"phone_clipboard":          {"clipboard", true, screenControl, false},
	"phone_files":              {"files", true, screenNone, false},
	"phone_type":               {"type", true, screenControl, false},
	"phone_scroll":             {"scroll", true, screenControl, false},
	"phone_drag":               {"drag", true, screenControl, false},
	"phone_pinch":              {"pinch", true, screenControl, false},
	"phone_key":                {"key", true, screenControl, false},
	"phone_global_action":      {"global_action", true, screenControl, false},
	"phone_open_app":           {"open_app", true, screenControl, false},
	"phone_open_url":           {"open_url", true, screenControl, false},
	"phone_share":              {"share", true, screenControl, false},
	"phone_release":            {"release", false, screenNone, false},
	"phone_reply_notification": {"reply_notification", true, screenNone, false},
	"phone_read_list":          {"read_list", true, screenControl, false},
	"phone_get_pixels":         {"get_pixels", false, screenRead, false},
	"phone_ocr":                {"ocr", false, screenRead, false},
	// Takes the whole screen by itself when an app opens (handleNotificationAction).
	"phone_notification_action": {"notification_action", true, screenNone, false},
	// Touches no screen itself, but ends with a restart: whoever is using the
	// phone holds the lease and keeps others from pulling it away.
	"phone_update":     {"update", true, screenControl, false},
	"phone_script":     {"", false, screenControl, true},
	"phone_run_script": {"", false, screenControl, true},
	"phone_scripts":    {"", false, screenNone, true},
	"phone_lock":       {"", true, screenNone, true},
}

// publishedTools is mcpTools as tools/list sends it. Every client pays for that
// list in every session, so it leaves out what only the server checks: text
// patterns, and upper limits that no call gets near.
var publishedTools = func() []map[string]any {
	out := make([]map[string]any, len(mcpTools))
	for i, tool := range mcpTools {
		out[i] = maps.Clone(tool)
		out[i]["inputSchema"] = published(inputContracts[contractKey(tool["name"].(string))].schema)
	}
	return out
}()

// published copies a schema: the original is what calls are checked against.
func published(v any) any {
	switch x := v.(type) {
	case map[string]any:
		out := make(map[string]any, len(x))
		for k, v := range x {
			_, text := v.(string)
			if n, ok := asFloat64(v); k == "pattern" && text || k == "maximum" && ok && n >= math.MaxInt32 {
				continue
			}
			out[k] = published(v)
		}
		return out
	case []map[string]any:
		out := make([]map[string]any, len(x))
		for i, v := range x {
			out[i] = published(v).(map[string]any)
		}
		return out
	}
	return v
}

// readOnlyTools is the tool list for a token without the control scope.
func readOnlyTools() []map[string]any {
	var out []map[string]any
	for _, tool := range publishedTools {
		name, _ := tool["name"].(string)
		if spec, ok := toolActions[name]; ok && !spec.mutating {
			out = append(out, tool)
		}
	}
	return out
}

func schema(required []string, props map[string]any) map[string]any {
	s := map[string]any{"type": "object", "properties": props, "additionalProperties": false}
	if len(required) > 0 {
		s["required"] = required
	}
	return s
}

func prop(typ, desc string) map[string]any {
	p := map[string]any{"type": typ}
	if desc != "" {
		p["description"] = desc
	}
	return p
}

func enumProp(desc string, values ...string) map[string]any {
	p := prop("string", desc)
	p["enum"] = values
	return p
}

func withDefault(p map[string]any, v any) map[string]any {
	p["default"] = v
	return p
}

func integer(min, max int64, desc string) map[string]any {
	p := prop("integer", desc)
	p["minimum"], p["maximum"] = min, max
	return p
}

func bounded(min, max, def int64, desc string) map[string]any {
	return withDefault(integer(min, max, desc), def)
}

func nonempty(desc string) map[string]any {
	p := prop("string", desc)
	p["minLength"] = 1
	return p
}

func nonblank(desc string) map[string]any {
	p := nonempty(desc)
	p["pattern"] = visiblePattern
	return p
}

func resourceIDProp() map[string]any {
	p := nonempty("Resource id, # optional.")
	p["pattern"] = resourcePattern
	return p
}

func regexProp() map[string]any {
	p := nonempty("Android regex, case-sensitive without (?i), max 2 of *, + or {n,}.")
	p["maxLength"] = 500
	return p
}

var screenshotIDProp = nonblank("JPEG id (requires coord_space:\"screenshot\").")
var returnTreeProp = withDefault(prop("boolean", ""), true)
var settleProp = enumProp("Default normal when returning a tree. Explicit settle also waits without a tree.", "normal", "fast", "none")
var returnScreenshotProp = withDefault(prop("boolean", "Attach a JPEG of the window or full screen after sent action (Android 11+). Never repeat action on screenshot_error."), false)
var coordSpaceProp = enumProp("With coordinates only. Default screen; window counts from the corner of the named window.", "screen", "window", "screenshot")
var areaSpaceProp = enumProp("Default screen (no image pixels); window counts from its corner.", "screen", "window")

// windowProp picks one window of a split screen (or any non-active window).
var windowProp = func() map[string]any {
	p := schema(nil, map[string]any{
		"id":      integer(0, math.MaxInt32, ""),
		"slot":    enumProp("", windowSlots...),
		"package": nonblank(""),
	})
	p["type"] = []string{"integer", "string", "object"}
	p["description"] = "Target window: id, slot, package name, or {id, slot, package}. Coordinates stay screen pixels, as in every reply."
	p["minimum"], p["maximum"] = 0, math.MaxInt32
	// required applies only to objects, so the id and text forms stay valid.
	p["anyOf"] = windowCondition.schema["anyOf"]
	return p
}()

var regionProp = map[string]any{
	"type":                 "object",
	"additionalProperties": false,
	"required":             []string{"x", "y", "width", "height"},
	"properties": map[string]any{
		"x":      coordProp,
		"y":      coordProp,
		"width":  integer(1, math.MaxInt32, ""),
		"height": integer(1, math.MaxInt32, ""),
	},
}
var nodeProp = integer(1, math.MaxInt32, "ID from the current tree.")
var coordProp = integer(0, math.MaxInt32, "Screen pixel, or as coord_space says.")

var viaProp = map[string]any{
	"type":        "array",
	"minItems":    1,
	"maxItems":    100,
	"description": "Points between x1/y1 and x2/y2, for a curve or shape in one stroke.",
	"items":       schema([]string{"x", "y"}, map[string]any{"x": coordProp, "y": coordProp}),
}
var indexProp = integer(0, math.MaxInt32, "0-based reading order; a click counts controls only.")

func selectorFields() map[string]any {
	return map[string]any{
		"text":       nonblank(""),
		"desc":       nonblank(""),
		"hint":       nonblank(""),
		"text_regex": regexProp(),
		"res_id":     resourceIDProp(),
		"class":      nonblank(""),
		"editable":   prop("boolean", "Editable state."),
		"clickable":  prop("boolean", "Node or clickable ancestor."),
	}
}

// A target can be qualified by a container and index. Containers and
// group headers themselves take only the eight matching fields.
func selectorProp(desc string, target bool) map[string]any {
	props := selectorFields()
	if target {
		props["within"] = selectorProp("Container text, #res_id or selector.", false)
		props["index"] = indexProp
	}
	p := schema(nil, props)
	p["type"] = []string{"string", "object"}
	p["description"] = desc
	p["pattern"] = visiblePattern
	if !target {
		p["pattern"] = resourcePattern
	}
	// required applies only to objects, so text shorthand remains valid.
	p["anyOf"] = selectorCondition.schema["anyOf"]
	return p
}

var withinProp = selectorProp("Container text, #res_id or selector.", false)
var scriptArgsProp = map[string]any{
	"type": "object", "additionalProperties": true, "default": map[string]any{},
	"description": "Frozen global `args`. Arbitrary JSON values, including null.",
}
var scriptTimeoutProp = integer(1, maxScriptTimeoutMS, "Positive milliseconds for the whole run. Omit for no deadline.")
var scriptNameProp = map[string]any{"type": "string", "pattern": scriptNamePattern.String()}
var scriptCodeProp = map[string]any{"type": "string", "minLength": 1, "pattern": codePattern, "maxLength": maxScriptCodeBytes, "description": "Non-blank JS body (<= 32 KiB UTF-8)."}

// maxShareText is AppShare.MAX_TEXT on the Android side.
const maxShareText = 100000

var fileIDProp = map[string]any{"type": "string", "pattern": fileIDPattern, "description": "A file_id from the phone."}

func inputTargetProp() map[string]any {
	p := selectorProp("Input field text or selector.", true)
	p["properties"].(map[string]any)["editable"] = map[string]any{"type": "boolean", "const": true}
	return p
}

var mcpTools = []map[string]any{
	{
		"name":        "phone_status",
		"description": "Phone & service state (screen/lock/IME/foreground/windows/issues/guard/lease/scripts/last_actions). Check last_actions after `unknown` before retrying. " + connectionHelp,
		"inputSchema": schema(nil, map[string]any{}),
	},
	{
		"name":        "phone_get_tree",
		"description": "Current screen tree (passwords hidden; JSON returns nodes[].node_id with boolean enabled and checked when checkable, folding row labels). Rarely needed right after an input tool.",
		"inputSchema": schema(nil, map[string]any{
			"format":           withDefault(enumProp("", "compact", "json"), "compact"),
			"only_interactive": withDefault(prop("boolean", "true already has all visible text; false adds unlabeled containers."), true),
			"max_nodes":        integer(10, 300, "Default 120, or 200 without window for an app on the whole inner (unfolded) screen. Raise it when the tree says omitted."),
			"settle":           settleProp,
			"window":           windowProp,
		}),
	},
	{
		"name":        "phone_screenshot",
		"description": "Visual fallback JPEG (canvas, images; WebViews are in the tree). An app that forbids screenshots comes out black although the call succeeds: use phone_get_tree. Optional grid, centered zoom (center_x/center_y/zoom), or crop (not both). With window, defaults to its crop. Reuse screenshot_id with coord_space:\"screenshot\" (invalidated by a newer capture or size/orientation/app/window change). Each also returns a short-lived file_id for phone_files.",
		"inputSchema": schema(nil, map[string]any{
			"window":        windowProp,
			"max_width":     integer(240, 1856, "Default 720, or 1080 for the whole inner (unfolded) screen."),
			"quality":       bounded(30, 95, 75, ""),
			"grid":          prop("boolean", "Default true with grid_step, false otherwise."),
			"grid_step":     integer(10, 200, "Image pixels. Implies grid:true."),
			"center_x":      coordProp,
			"center_y":      coordProp,
			"zoom":          map[string]any{"type": "number", "minimum": 1, "maximum": 16},
			"coord_space":   coordSpaceProp,
			"screenshot_id": screenshotIDProp,
			"crop": map[string]any{
				"type":                 "object",
				"additionalProperties": false,
				"allOf":                []map[string]any{screenshotIDCondition.schema},
				"required":             []string{"x", "y", "width", "height"},
				"properties": map[string]any{
					"x":             coordProp,
					"y":             coordProp,
					"width":         integer(1, math.MaxInt32, ""),
					"height":        integer(1, math.MaxInt32, ""),
					"coord_space":   coordSpaceProp,
					"screenshot_id": screenshotIDProp,
				},
			},
		}),
	},
	{
		"name":        "phone_click",
		"description": "Click once by one mode only: node_id (preferred), top-level selector, target selector alias (as in phone_type; not both), or x/y. text also finds a label that only contains it (then exact:false). Multiple matches without index return ambiguous_selector with candidates[].node_id.",
		"inputSchema": schema(nil, map[string]any{
			"node_id":           nodeProp,
			"target":            selectorProp("Text or selector. Do not mix with top-level selector keys.", true),
			"text":              nonblank(""),
			"desc":              nonblank(""),
			"hint":              nonblank(""),
			"text_regex":        regexProp(),
			"res_id":            resourceIDProp(),
			"class":             nonblank(""),
			"editable":          prop("boolean", "Editable state."),
			"clickable":         prop("boolean", "Node or clickable ancestor."),
			"within":            withinProp,
			"index":             indexProp,
			"x":                 coordProp,
			"y":                 coordProp,
			"coord_space":       coordSpaceProp,
			"screenshot_id":     screenshotIDProp,
			"window":            windowProp,
			"long_click":        withDefault(prop("boolean", "Do not combine with double_click."), false),
			"double_click":      withDefault(prop("boolean", "Do not combine with long_click."), false),
			"return_screenshot": returnScreenshotProp,
			"return_tree":       returnTreeProp,
			"settle":            settleProp,
		}),
	},
	{
		"name":        "phone_clipboard",
		"description": "Read or replace the phone's clipboard text only when requested. Read briefly takes focus on Android 10+ and refuses sensitive clips. Write overwrites the clipboard and may remain in keyboard history. It does not paste.",
		"inputSchema": schema([]string{"action"}, map[string]any{
			"action": enumProp("", "read", "write"),
			"text":   prop("string", "Required for write only."),
		}),
	},
	{
		"name":        "phone_files",
		"description": "Transfer files between the agent and the phone (needs phone:control, no screen lease). Actions: \"copy\" saves a client-bound file_id (from phone_screenshot, return_screenshot, or POST /files) to \"gallery\" (Pictures/DroidPod, JPEG/PNG/WebP) or \"downloads\" (Download/DroidPod, images/PDF/TXT/CSV); \"write\" saves an inline Base64 file (<= 700 KiB) with unique operation_id for idempotent retries (never overwrites; upload larger files up to 8 MiB via POST /files then copy); \"list\" lists owner-confirmed Android Share Inbox files (location:\"inbox\") or this client's active handles (location:\"handles\"); \"get\" fetches an inbox file or caller handle (inline Base64 <= 700 KiB, or encoding:\"metadata\" + GET /files/{id} for larger files).",
		"inputSchema": schema([]string{"action"}, map[string]any{
			"action":       enumProp("", "copy", "write", "list", "get"),
			"source":       fileIDProp,
			"destination":  enumProp("For copy/write: gallery (Pictures/DroidPod, images only) or downloads (Download/DroidPod).", "gallery", "downloads"),
			"filename":     map[string]any{"type": "string", "minLength": 1, "maxLength": maxFilenameLen, "description": "For write, or a new name for copy: no path."},
			"mime_type":    enumProp("Required for write: declared file MIME type (must match content).", "image/jpeg", "image/png", "image/webp", "application/pdf", "text/plain", "text/csv"),
			"data_base64":  nonempty("Required for write: Base64 file content (<= 700 KiB raw)."),
			"operation_id": map[string]any{"type": "string", "pattern": visiblePattern, "maxLength": 128, "description": "Idempotency key. Required for write, optional for copy."},
			"sha256":       map[string]any{"type": "string", "pattern": shaPattern},
			"location":     enumProp("For list: inbox (owner-confirmed Share Inbox, default) or handles (this client's active handles).", "inbox", "handles"),
			"query":        prop("string", "Optional for list: filename substring filter."),
			"limit":        integer(1, 50, "For list only. Defaults to 20."),
			"file_id":      fileIDProp,
			"encoding":     enumProp("Optional for get: base64 (default, <= 700 KiB) or metadata (use GET /files/{id} for binary download).", "base64", "metadata"),
		}),
	},
	{
		"name":        "phone_type",
		"description": "Type Unicode text into focused field, node_id or target (selector keys inside target, never top-level). Overwrites the field by default. Check value_matches; never resend if submit_sent:true; on no_ime_action click Send.",
		"inputSchema": schema(nil, map[string]any{
			"text":         prop("string", "Empty clears the field. Omit only for submit:true."),
			"replace":      nonempty("Replace only this part, which must occur exactly once."),
			"node_id":      nodeProp,
			"target":       inputTargetProp(),
			"append":       withDefault(prop("boolean", "Adds at the very end, below a signature or quoted mail."), false),
			"at_cursor":    withDefault(prop("boolean", "Inserts where you clicked, or atop a new reply, even in an editor missing from the tree (Android 13+)."), false),
			"ime_fallback": withDefault(prop("boolean", "Android 13+, only for an editor missing from the tree, never for passwords. If it holds text, needs append:true."), false),
			"submit":       withDefault(prop("boolean", "Trigger IME action."), false),
			"return_tree":  returnTreeProp,
			"settle":       settleProp,
			"window":       windowProp,
		}),
	},
	{
		"name":        "phone_scroll",
		"description": "Scroll by direction (optionally node_id or until_text -> found/match.node_id; moved:false: stuck, not the end) OR swipe by x1,y1,x2,y2 — do not mix modes.",
		"inputSchema": schema(nil, map[string]any{
			"direction":     enumProp("Defaults to down.", "down", "up", "left", "right"),
			"node_id":       nodeProp,
			"until_text":    nonblank("Text or description to scroll to, e.g. a button's label naming its row (ignores input fields)."),
			"exact":         prop("boolean", "Defaults to false."),
			"max_scrolls":   integer(1, 30, "Defaults to 8 with until_text, else 1."),
			"x1":            coordProp,
			"y1":            coordProp,
			"x2":            coordProp,
			"y2":            coordProp,
			"duration_ms":   integer(50, 3000, "Coordinate swipe only. Defaults to 300 ms."),
			"coord_space":   coordSpaceProp,
			"screenshot_id": screenshotIDProp,
			"window":        windowProp,
			"return_tree":   returnTreeProp,
			"settle":        settleProp,
		}),
	},
	{
		"name":        "phone_drag",
		"description": "Drag from one start (from_node_id, from selector, or x1/y1) to one end (to_node_id, to selector, or x2/y2). Holds first, to pick up an item; hold_ms:0 for sliders/canvases.",
		"inputSchema": schema(nil, map[string]any{
			"from_node_id":      nodeProp,
			"from":              selectorProp("Start text or selector.", true),
			"x1":                coordProp,
			"y1":                coordProp,
			"to_node_id":        nodeProp,
			"to":                selectorProp("End text or selector.", true),
			"x2":                coordProp,
			"y2":                coordProp,
			"via":               viaProp,
			"coord_space":       coordSpaceProp,
			"screenshot_id":     screenshotIDProp,
			"window":            windowProp,
			"hold_ms":           integer(0, 3000, "Default: longer than the phone's own long press. A shorter hold acts as a swipe."),
			"duration_ms":       integer(50, 5000, "Default 500, longer with via."),
			"return_screenshot": returnScreenshotProp,
			"return_tree":       returnTreeProp,
			"settle":            settleProp,
		}),
	},
	{
		"name":        "phone_pinch",
		"description": "Two-finger pinch zoom (>1 zooms in, <1 zooms out; cannot be 1.0). Centers on node_id, center_x/center_y, or the usable center of the active app. Both fingers stay on node_id, or on the web page, map or window under the center.",
		"inputSchema": schema([]string{"scale"}, map[string]any{
			"scale":             map[string]any{"type": "number", "minimum": 0.1, "maximum": 10, "not": map[string]any{"const": 1}, "description": ">1 zoom in, <1 zoom out (!= 1.0)."},
			"node_id":           nodeProp,
			"center_x":          coordProp,
			"center_y":          coordProp,
			"coord_space":       coordSpaceProp,
			"screenshot_id":     screenshotIDProp,
			"window":            windowProp,
			"duration_ms":       bounded(100, 2000, 400, ""),
			"return_screenshot": returnScreenshotProp,
			"return_tree":       returnTreeProp,
			"settle":            settleProp,
		}),
	},
	{
		"name":        "phone_key",
		"description": "Send special key (Android 13+; on Android 9–12 enter and backspace only): editor keys need an active non-password editor; select_text selects a part of its text, say to make it bold; dpad_* navigates editor or app focus. With window, keys go to the field focused there (no dpad_center). Refused on passwords/guards.",
		"inputSchema": schema([]string{"key"}, map[string]any{
			"key":         enumProp("", "enter", "backspace", "delete", "tab", "escape", "move_home", "move_end", "page_up", "page_down", "select_all", "select_text", "undo", "redo", "dpad_up", "dpad_down", "dpad_left", "dpad_right", "dpad_center"),
			"text":        nonempty("For select_text: the part to select, letter for letter."),
			"index":       integer(0, math.MaxInt32, "0-based, if text occurs more than once."),
			"repeat":      bounded(1, 20, 1, "Not for select_*."),
			"return_tree": returnTreeProp,
			"settle":      settleProp,
			"window":      windowProp,
		}),
	},
	{
		"name":        "phone_wait",
		"description": "Wait up to timeout_ms until all conditions hold (text, text_gone, package, or selector keys). For a small window over an app, use window and a text in it, not package. Without editable, plain text ignores input fields unless hint/res_id/class is given; true matches fields, false excludes them. text_gone is a separate non-input check of the named window, else the active one. Timeout: matched:false or window_not_found.",
		"inputSchema": schema(nil, map[string]any{
			"text":        nonblank(""),
			"text_gone":   nonblank(""),
			"gone":        withDefault(prop("boolean", "Wait until text or the selector no longer matches."), false),
			"exact":       withDefault(prop("boolean", ""), false),
			"package":     nonblank(""),
			"desc":        nonblank(""),
			"hint":        nonblank(""),
			"text_regex":  regexProp(),
			"res_id":      resourceIDProp(),
			"class":       nonblank(""),
			"editable":    prop("boolean", "Editable state (omit keeps default rule)."),
			"clickable":   prop("boolean", "Node or clickable ancestor."),
			"within":      withinProp,
			"window":      windowProp,
			"timeout_ms":  bounded(0, 10000, 5000, "Zero checks once."),
			"return_tree": returnTreeProp,
			"settle":      settleProp,
		}),
	},
	{
		"name":        "phone_global_action",
		"description": "System action. back goes to the app touched last, by whomever; with window (back only) to that one. wake also opens a lock screen without a PIN; if credential_required, the user must unlock. lock turns the screen off; you may be unable to undo it: only if the user asks. Both give no tree.",
		"inputSchema": schema([]string{"action"}, map[string]any{
			"action":      enumProp("", "back", "home", "recents", "notifications", "quick_settings", "dismiss_notifications", "wake", "lock"),
			"return_tree": returnTreeProp,
			"settle":      settleProp,
			"window":      windowProp,
		}),
	},
	{
		"name":        "phone_list_apps",
		"description": "List launchable apps (name, package), optionally filtered by query.",
		"inputSchema": schema(nil, map[string]any{
			"query": prop("string", ""),
		}),
	},
	{
		"name":        "phone_open_app",
		"description": "Launch app by package or display name, wait until it is in front (launched) and return its settled tree, so no phone_wait or phone_get_tree is needed after it.",
		"inputSchema": schema([]string{"app"}, map[string]any{
			"app":         nonblank(""),
			"beside":      nonblank("App (package or name) to share the screen with. Opens app in the other half; answers split:true with both windows, or split:false if the phone did not split."),
			"start_page":  withDefault(prop("boolean", "Open its start page instead of the page it was left on. Unsaved input there is lost."), false),
			"timeout_ms":  bounded(0, 10000, 8000, "Foreground wait in ms. Zero checks immediately."),
			"return_tree": returnTreeProp,
			"settle":      settleProp,
		}),
	},
	{
		"name":        "phone_open_url",
		"description": "Open http(s) URL and return the settled tree. If the link ends in an app, pass wait_package: it may pass through a browser first, and the call then waits for that app (launched), so no phone_wait or phone_get_tree is needed after it. App schemes need allow_deep_link:true; intent:/file:/content: and DroidPod's own host are refused.",
		"inputSchema": schema([]string{"url"}, map[string]any{
			"url":             nonblank(""),
			"allow_deep_link": withDefault(prop("boolean", ""), false),
			"wait_package":    nonblank("Package of the app the link should end in."),
			"timeout_ms":      integer(0, 10000, "Requires wait_package. Defaults to 8000 ms. Zero checks immediately."),
			"return_tree":     returnTreeProp,
			"settle":          settleProp,
		}),
	},
	{
		"name":        "phone_release",
		"description": "Give up the phone screen when the task is done, so another connected client can use it at once instead of after 30 s without a call. Also gives up your phone_lock locks. Not needed between steps.",
		"inputSchema": schema(nil, map[string]any{}),
	},
	{
		"name":        "phone_notifications",
		"description": "Recent notifications (works screen-off; omits Sensitive App Guard apps). Replyable items carry reply_key. Active ones carry notification_key for phone_notification_action, their button titles in actions, ongoing if they cannot be dismissed, and group_summary if dismissing them dismisses the whole group. withheld: Android kept the text (login codes, some others) from DroidPod; read it in the app or the shade, or ask the user.",
		"inputSchema": schema(nil, map[string]any{
			"package_filter": prop("string", "Part of the package name (com.kakao.talk), not the app's name."),
			"limit":          bounded(1, 100, 30, ""),
			"only_replyable": withDefault(prop("boolean", ""), false),
		}),
	},
	{
		"name":        "phone_share",
		"description": "Hand a file or text to one app through Android's share, wait for it (launched) and return its settled tree. Nothing is sent to anyone yet: finish in the app. Give one of file_id (your upload or screenshot; this also saves it to Pictures/DroidPod or Download/DroidPod), saved_operation_id or text.",
		"inputSchema": schema([]string{"app"}, map[string]any{
			"app":                nonblank("App that gets it: package, name, or its name in the Share menu."),
			"file_id":            fileIDProp,
			"saved_operation_id": map[string]any{"type": "string", "pattern": visiblePattern, "maxLength": 128, "description": "operation_id of your earlier phone_files write or copy."},
			"text":               map[string]any{"type": "string", "pattern": visiblePattern, "maxLength": maxShareText},
			"timeout_ms":         bounded(0, 10000, 8000, "Foreground wait in ms."),
			"return_tree":        returnTreeProp,
			"settle":             settleProp,
		}),
	},
	{
		"name":        "phone_reply_notification",
		"description": "Inline reply via reply_key without opening the app. Pass a unique operation_id for idempotent retries (reusing for another message -> operation_id_conflict). Refuses notification_changed, notification_gone, duplicate_suspected.",
		"inputSchema": schema([]string{"reply_key", "message"}, map[string]any{
			"reply_key":       nonblank(""),
			"message":         nonempty(""),
			"operation_id":    nonblank("Idempotency key."),
			"allow_duplicate": withDefault(prop("boolean", ""), false),
		}),
	},
	{
		"name":        "phone_notification_action",
		"description": "Open or dismiss an active notification, or press one of its buttons, without the notification shade. Dismissing and buttons that open no app work with the screen off or locked and beside another client; the rest takes the whole screen and returns the settled tree. A button can pay, delete or call: press only what the user asked for, with a unique operation_id. Refuses notification_changed, notification_gone, button_not_found, not_dismissable.",
		"inputSchema": schema([]string{"notification_key", "action"}, map[string]any{
			"notification_key": nonblank("From phone_notifications."),
			"action":           enumProp("", "open", "dismiss", "button"),
			"button":           nonblank("Exact title from actions; only with action button."),
			"operation_id":     nonblank("Idempotency key."),
			"return_tree":      returnTreeProp,
			"settle":           settleProp,
		}),
	},
	{
		"name":        "phone_read_list",
		"description": "Scroll and merge a list in one call -> items[], count, scrolls, reached_end, stopped_by, truncated. Only reached_end:true means the list ended. Starts where the list stands: starts_midway:true means rows before the first one were not read (null on web pages: unknown). Stops on app_changed, window_gone, guards, limits, or stop conditions.",
		"inputSchema": schema(nil, map[string]any{
			"direction":      withDefault(enumProp("", "down", "up"), "down"),
			"max_scrolls":    bounded(0, 30, 10, "Zero reads the visible page."),
			"max_items":      bounded(1, 500, 100, ""),
			"within":         withinProp,
			"item_res_id":    resourceIDProp(),
			"stop_on_text":   nonblank("Stops after the screen with this row; items still has it."),
			"exact":          prop("boolean", "Requires stop_on_text. Defaults to false."),
			"stop_regex":     regexProp(),
			"group_selector": selectorProp("Section header text, #res_id or selector.", false),
			"return_tree":    withDefault(prop("boolean", ""), false),
			"settle":         settleProp,
			"window":         windowProp,
		}),
	},
	{
		"name":        "phone_update",
		"description": "Update DroidPod to its latest official release between tasks only. Returns sent with from/to when the download starts, or up_to_date. Android asks on the phone if state is waiting_for_confirmation. Expect about a minute offline during restart. Retry phone_status to check update.current or update.error_code. " + connectionHelp,
		"inputSchema": schema(nil, map[string]any{}),
	},
	{
		"name":        "phone_get_pixels",
		"description": "Sample RGB colors without a full screenshot: points [{x,y}] (max 64) or region {x,y,width,height} with step/max_samples (grid samples[] or unique color counts). Works for canvas games and color checks.",
		"inputSchema": schema(nil, map[string]any{
			"window":      windowProp,
			"coord_space": areaSpaceProp,
			"points": map[string]any{
				"type":     "array",
				"minItems": 1,
				"maxItems": 64,
				"items":    schema([]string{"x", "y"}, map[string]any{"x": coordProp, "y": coordProp}),
			},
			"region":      regionProp,
			"step":        integer(1, 200, "Region only: sampling step in pixels, raised until the grid fits max_samples; samples lie at cell centers (x + col*step + step/2). Default auto."),
			"max_samples": bounded(1, 1024, 256, ""),
			"unique":      prop("boolean", "Region only: distinct colors with counts instead of a grid."),
		}),
	},
	{
		"name":        "phone_ocr",
		"description": "On-device OCR (no network, no Play Services) for Latin letters, digits and punctuation on a screen region or window. Returns text, lines with screen bounds and confidence: below 0.9 partly guessed, so check a screenshot. No Hangul, no photos.",
		"inputSchema": schema(nil, map[string]any{
			"window":      windowProp,
			"coord_space": areaSpaceProp,
			"region":      regionProp,
		}),
	},
	{
		"name":        "phone_lock",
		"description": "Coordinate agents across a split screen: acquire, release or inspect a named session lock on the whole screen or one window (same window reference as your tools). Other clients' screen tools for that scope are refused as busy until released or ttl_ms expires. Agents that share one connection count as one client: they are never busy for each other, renew each other's lock (previous_label then names it), and one phone_release gives up everything. A window is locked under all its names, with its dialogs. phone_status lists all locks.",
		"inputSchema": schema([]string{"action"}, map[string]any{
			"action": enumProp("", "acquire", "release", "status"),
			"window": windowProp,
			"label":  map[string]any{"type": "string", "maxLength": 64, "description": "Optional label for acquire."},
			"ttl_ms": integer(1000, 600000, "For acquire: lock lifetime. Defaults to 120000."),
		}),
	},
	{
		"name":        "phone_script",
		"description": "Run sync JS (ES5.1+, no async) in one call; `return` sets result. Globals: status, read (unwrapped JSON nodes[].node_id), find, readField, click, type (selector in target), scroll, drag, pinch, key, wait (return_tree:false; throws wait_timeout), exists, waitGone, pixel, pixels, matchPixel, waitPixel, ocr, dismissAd, globalAction, openApp, openUrl, apps, notifications, replyNotification, notificationAction, readList, sleep, log/console.log, output, args. Arguments of each: resource droidpod://script-api. Steps take settle:\"fast\"|\"none\". Pass `window` when you use one app of several: it reserves only that window for the script and is the default for steps that accept window. Non-fatal errors throw catchable Error; timeout, pause, unknown outcome, owner stop, and guards abort immediately. `outcome` tracks inputs only (not_sent on read-only success). On approval_url, share link and retry with approval_id. Use plain JS options. Stop if a target value is undefined.",
		"inputSchema": schema([]string{"code"}, map[string]any{
			"code":        scriptCodeProp,
			"args":        scriptArgsProp,
			"window":      windowProp,
			"timeout_ms":  scriptTimeoutProp,
			"approval_id": nonblank(""),
		}),
	},
	{
		"name":        "phone_run_script",
		"description": "Run saved script by name (same API/result as phone_script; `window` reserves only that window). On invalid_args, check earlier steps before retrying. Unapproved/disabled scripts return approval_url; retry with approval_id.",
		"inputSchema": schema([]string{"name"}, map[string]any{
			"name":        scriptNameProp,
			"args":        scriptArgsProp,
			"window":      windowProp,
			"timeout_ms":  scriptTimeoutProp,
			"approval_id": nonblank(""),
		}),
	},
	{
		"name":        "phone_scripts",
		"description": "Manage saved scripts (list, get, save, delete). save/delete need phone:control and owner approval unless policy is full. Name: ^[a-z0-9][a-z0-9_-]{0,63}$.",
		"inputSchema": schema([]string{"action"}, map[string]any{
			"action":      enumProp("", "list", "get", "save", "delete"),
			"name":        scriptNameProp,
			"description": map[string]any{"type": "string", "maxLength": maxScriptDescRunes, "description": "Omitted or blank uses the leading // comment."},
			"code":        scriptCodeProp,
			"approval_id": nonblank(""),
		}),
	},
}
