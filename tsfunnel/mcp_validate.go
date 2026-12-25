package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"math"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"unicode/utf8"
)

// Mirrors Selector.blank, including zero-width characters and marks for the direction of writing. Unlike a
// selector, text to type or put on the clipboard may be empty.
const blankChars = "\\x00-\\x20\\x85\u00a0\u00ad\u061c\u1680\u2000-\u200f\u2028-\u202f\u205f-\u2069\u3000\ufeff"
const visiblePattern = "[^" + blankChars + "]"

// A single # introduces an id. A second # is part of the id itself.
const resourcePattern = "[^#" + blankChars + "]|#[\\s\\S]*#"
const codePattern = `[^\u0009-\u000d\u0020\u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]`
const fileIDPattern = "^[A-Za-z0-9_-]{1,128}$"
const shaPattern = "^[a-f0-9]{64}$"

// A window is named by a slot or by a package name (which has a dot).
var windowSlots = []string{"full", "left", "right", "top", "bottom",
	"top_left", "top_right", "bottom_left", "bottom_right", "floating"}

var windowText = regexp.MustCompile(`^\s*(full|left|right|top|bottom|top_left|top_right|bottom_left|bottom_right|floating|[^\s.]\S*\.\S*)\s*$`)
var visibleText = regexp.MustCompile(visiblePattern)
var resourceText = regexp.MustCompile(resourcePattern)

type argumentContract struct {
	schema map[string]any
	rules  []argumentRule
}

// Indexed by phone action (also used by script steps) or local tool name.
// Attach conditional requirements to the objects publishedTools copies.
var inputContracts = buildContracts()

func buildContracts() map[string]argumentContract {
	contracts := map[string]argumentContract{}
	register := func(action string, s map[string]any) {
		rules := argumentRules(action, s["properties"].(map[string]any))
		var conditions []map[string]any
		for _, r := range rules {
			conditions = append(conditions, r.schema)
		}
		if len(conditions) > 0 {
			// Some hosts reject top-level allOf, anyOf and oneOf. Scope the
			// shared cross-field checks to object inputs under then.
			s["if"] = map[string]any{"type": "object"}
			s["then"] = map[string]any{"allOf": conditions}
		}
		contracts[action] = argumentContract{s, rules}
	}
	for _, tool := range mcpTools {
		register(contractKey(tool["name"].(string)), tool["inputSchema"].(map[string]any))
	}
	find := selectorFields()
	find["within"], find["index"], find["max"], find["settle"] = withinProp, indexProp, bounded(1, 200, 50, ""), settleProp
	find["window"] = windowProp
	find["max_chars"], find["offset"] = bounded(1, 20000, 500, "Per text or desc."), integer(0, 2147483647, "Skip this many characters.")
	register("find", schema(nil, find))
	return contracts
}

// contractKey is the phone action of a tool, or the name of a local one.
func contractKey(tool string) string {
	if action := toolActions[tool].action; action != "" {
		return action
	}
	return tool
}

func keySet(names ...string) map[string]bool {
	m := make(map[string]bool, len(names))
	for _, k := range names {
		m[k] = true
	}
	return m
}

func asFloat64(v any) (float64, bool) {
	var f float64
	switch x := v.(type) {
	case int:
		f = float64(x)
	case int32:
		f = float64(x)
	case int64:
		f = float64(x)
	case float64:
		f = x
	case json.Number:
		var err error
		f, err = x.Float64()
		if err != nil {
			return 0, false
		}
	default:
		return 0, false
	}
	return f, !math.IsInf(f, 0) && !math.IsNaN(f)
}

// JSON Schema accepts 1.0 and 10e-1 as integers. Count decimal places
// instead of expanding an untrusted exponent or relying on float rounding.
func wholeNumber(v any) (float64, bool) {
	n, ok := asFloat64(v)
	if !ok || math.Trunc(n) != n {
		return 0, false
	}
	raw, wire := v.(json.Number)
	if !wire {
		return n, true
	}
	digits := raw.String()
	exp := 0
	if i := strings.IndexAny(digits, "eE"); i >= 0 {
		exp, _ = strconv.Atoi(digits[i+1:])
		digits = digits[:i]
	}
	digits = strings.TrimPrefix(digits, "-")
	places := 0
	if i := strings.IndexByte(digits, '.'); i >= 0 {
		places = len(digits) - i - 1
		digits = digits[:i] + digits[i+1:]
	}
	significant := strings.TrimRight(digits, "0")
	return n, significant == "" || exp >= places-(len(digits)-len(significant))
}

// Validate the closed option objects we publish. An object without
// properties is opaque script data. Never walk or default its contents.
// typeTargetKeys belong inside phone_type's target; text is its own argument.
var typeTargetKeys = keySet("desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within", "index")

func checkObject(ctx string, m, s map[string]any) string {
	props, closed := s["properties"].(map[string]any)
	if !closed {
		return ""
	}
	var unknown []string
	for k := range m {
		if _, ok := props[k]; !ok {
			unknown = append(unknown, k)
		}
	}
	if len(unknown) > 0 {
		slices.Sort(unknown)
		msg := fmt.Sprintf("Unknown argument for %s: %s.", ctx, strings.Join(unknown, ", "))
		if (ctx == "phone_type" || ctx == "type") && slices.ContainsFunc(unknown, func(k string) bool {
			return typeTargetKeys[k]
		}) {
			msg += " Put selector keys inside target: {...}."
		}
		if (ctx == "phone_scroll" || ctx == "scroll") && slices.Contains(unknown, "within") {
			msg += " Name the list with node_id, or leave it out to scroll the largest one."
		}
		if !strings.Contains(ctx, ".") && slices.Contains(unknown, "window") {
			msg += " This works on the whole screen and takes no window."
		}
		return msg
	}
	required, _ := s["required"].([]string)
	for _, k := range required {
		if _, ok := m[k]; !ok {
			return ctx + "." + k + " is required."
		}
	}
	for k, v := range m {
		path := ctx + "." + k
		if msg := checkProperty(path, k, v, props[k].(map[string]any)); msg != "" {
			if v == nil && !slices.Contains(required, k) {
				switch path {
				case "phone_script.timeout_ms", "phone_run_script.timeout_ms":
					return path + " does not accept null. Omit it to run without a deadline."
				case "phone_script.args", "phone_run_script.args":
					return msg + " Omit args for an empty object. Null is allowed inside args."
				}
				msg += " If unused, omit this key instead of sending null."
			}
			return msg
		}
	}
	return ""
}

func checkProperty(path, key string, v any, p map[string]any) string {
	typ, _ := p["type"].(string)
	switch typ {
	case "integer", "number":
		var n float64
		var ok bool
		if typ == "integer" {
			n, ok = wholeNumber(v)
			if !ok {
				return path + " must be an integer."
			}
		} else {
			n, ok = asFloat64(v)
		}
		lo, _ := asFloat64(p["minimum"])
		hi, _ := asFloat64(p["maximum"])
		if !ok || n < lo || n > hi {
			return fmt.Sprintf("%s must be in the %s range %v to %v.", path, typ, p["minimum"], p["maximum"])
		}
		if excluded, ok := p["not"].(map[string]any); ok {
			if x, _ := asFloat64(excluded["const"]); n == x {
				return fmt.Sprintf("%s must not equal %v.", path, x)
			}
		}
	case "boolean":
		b, ok := v.(bool)
		if !ok {
			return path + " must be a boolean."
		}
		if c, ok := p["const"]; ok && b != c {
			return path + " cannot use editable:false."
		}
	case "string":
		s, ok := v.(string)
		if !ok {
			return path + " must be a string."
		}
		if values, ok := p["enum"].([]string); ok && !slices.Contains(values, s) {
			return path + " must be one of " + strings.Join(values, ", ") + "."
		}
		if min, ok := p["minLength"].(int); ok && utf8.RuneCountInString(s) < min {
			return path + " must not be empty."
		}
		if max, ok := p["maxLength"].(int); ok && utf8.RuneCountInString(s) > max {
			return fmt.Sprintf("%s must be at most %d characters.", path, max)
		}
		switch p["pattern"] {
		case visiblePattern:
			if !visibleText.MatchString(s) {
				return path + " is blank."
			}
		case resourcePattern:
			if !resourceText.MatchString(s) {
				return path + " needs a resource id."
			}
		case fileIDPattern:
			if !isValidFileID(s) {
				return path + " must be a valid file_id."
			}
		case shaPattern:
			if !isValidSHA256Hex(s) {
				return path + " must be a 64-character lowercase hex string."
			}
		case codePattern:
			if err := validateScriptCode(s); err != nil {
				return err.Error()
			}
		case scriptNamePattern.String():
			if err := validateScriptName(s); err != nil {
				return err.Error()
			}
		}
		switch key {
		case "filename":
			return validateFilename(s)
		case "text_regex", "stop_regex":
			units := 0
			for _, r := range s {
				units++
				if r > 0xffff {
					units++
				}
			}
			if units > 500 {
				return path + " exceeds 500 UTF-16 units."
			}
		}
	case "object":
		obj, ok := v.(map[string]any)
		if !ok || obj == nil {
			return path + " must be an object."
		}
		if msg := checkObject(path, obj, p); msg != "" {
			return msg
		}
		if key == "crop" && !screenshotIDCondition.matches(obj) {
			return path + `.screenshot_id requires coord_space "screenshot".`
		}
	case "array":
		list, ok := v.([]any)
		lo, _ := p["minItems"].(int)
		hi, _ := p["maxItems"].(int)
		if !ok || len(list) < lo || len(list) > hi {
			return fmt.Sprintf("%s must be an array of %d to %d items.", path, lo, hi)
		}
		for i, item := range list {
			if msg := checkProperty(fmt.Sprintf("%s[%d]", path, i), key, item, p["items"].(map[string]any)); msg != "" {
				return msg
			}
		}
	case "":
		if key == "window" {
			return checkWindow(path, v, p)
		}
		types, ok := p["type"].([]string)
		if !ok || !slices.Equal(types, []string{"string", "object"}) {
			return path + " has an unsupported schema type."
		}
		// Selector shorthand is literal text for target/from/to, while a
		// container or section header also accepts #res_id.
		switch x := v.(type) {
		case string:
			if p["pattern"] == resourcePattern && !resourceText.MatchString(x) {
				return path + " needs non-blank text or a resource id."
			}
			if !visibleText.MatchString(x) {
				return path + " is blank."
			}
		case map[string]any:
			if msg := checkObject(path, x, p); msg != "" {
				return msg
			}
			if !selectorCondition.matches(x) {
				return path + " needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable."
			}
		default:
			return path + " must be a selector object or non-blank text."
		}
	default:
		return path + " has an unsupported schema type."
	}
	return ""
}

// checkWindow validates a window reference: an id, a slot or package name, or
// an object with at least one of id, slot and package.
func checkWindow(path string, v any, p map[string]any) string {
	switch x := v.(type) {
	case string:
		if !windowText.MatchString(x) {
			return path + " must be a slot (" + strings.Join(windowSlots, ", ") + ") or a package name."
		}
	case map[string]any:
		if msg := checkObject(path, x, p); msg != "" {
			return msg
		}
		if !windowCondition.matches(x) {
			return path + " needs id, slot or package."
		}
	default:
		if n, ok := wholeNumber(v); !ok || n < 0 || n > math.MaxInt32 {
			return path + " must be a window id, a slot, a package name, or an object with id, slot or package."
		}
	}
	return ""
}

// takesWindow reports whether an action can be scoped to one window.
func takesWindow(action string) bool {
	props, _ := inputContracts[action].schema["properties"].(map[string]any)
	return props["window"] != nil
}

func validateToolArgs(toolName string, args map[string]any) *phoneError {
	err := validateToolArgsErr(toolName, args)
	if e, ok := err.(*extraPhoneError); ok {
		return &e.phoneError
	}
	pe, _ := err.(*phoneError)
	return pe
}

func validateToolArgsErr(name string, args map[string]any) error {
	action := contractKey(name)
	if pe := validateActionArgs(action, name, args); pe != nil {
		return pe
	}
	if action == "files" && args["action"] == "write" {
		return validateFileWrite(args)
	}
	return nil
}

func validateActionArgs(action, ctx string, m map[string]any) *phoneError {
	c, ok := inputContracts[action]
	if !ok {
		return &phoneError{outcomeNotSent, "invalid_args", "Unknown action."}
	}
	if msg := checkObject(ctx, m, c.schema); msg != "" {
		return &phoneError{outcomeNotSent, "invalid_args", msg}
	}
	for _, r := range c.rules {
		if !r.matches(m) {
			return &phoneError{outcomeNotSent, "invalid_args", r.message(m)}
		}
	}
	return nil
}

// Content checks run only after the write branch has validated its keys.
func validateFileWrite(m map[string]any) error {
	normMIME := m["mime_type"].(string)
	dest := m["destination"].(string)
	if !isMIMEAllowedForDestination(normMIME, dest) {
		return &phoneError{outcomeNotSent, "invalid_file_type", fmt.Sprintf("file type %q is not allowed for destination %q.", normMIME, dest)}
	}
	b64 := m["data_base64"].(string)
	cleanB64 := strings.Map(func(r rune) rune {
		if r == '\n' || r == '\r' || r == ' ' || r == '\t' {
			return -1
		}
		return r
	}, b64)
	raw, err := base64.StdEncoding.DecodeString(cleanB64)
	if err != nil {
		return &phoneError{outcomeNotSent, "invalid_args", "data_base64 is not valid Base64."}
	}
	if len(raw) == 0 {
		return &phoneError{outcomeNotSent, "invalid_args", "File content must not be empty."}
	}
	if len(raw) > maxInlineFileBytes {
		return &extraPhoneError{
			phoneError: phoneError{
				outcomeNotSent,
				"file_too_large",
				fmt.Sprintf("Inline file is %d bytes (limit %d). Upload larger files via POST /files then call phone_files copy.", len(raw), maxInlineFileBytes),
			},
			Extra: map[string]any{"size_bytes": len(raw), "max_bytes": maxInlineFileBytes},
		}
	}
	if !matchesMIMEContent(normMIME, raw) {
		return &phoneError{outcomeNotSent, "invalid_file_type",
			fmt.Sprintf("File content does not match declared mime_type %q.", normMIME)}
	}
	if sha, ok := m["sha256"].(string); ok && sha256HexBytes(raw) != sha {
		return &phoneError{outcomeNotSent, "checksum_mismatch", "Decoded file SHA-256 does not match the provided sha256."}
	}
	return nil
}
