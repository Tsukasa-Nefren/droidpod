package main

import (
	"fmt"
	"strings"
	"testing"
)

// A message that is a button has its words as its label, and a script reads
// them in parts as it reads a text.
func TestReadFieldReadsALongLabelInParts(t *testing.T) {
	body := strings.Repeat("x", 2940)
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		offset, _ := req.Params["offset"].(float64)
		label := body[min(int(offset), len(body)):min(int(offset)+1000, len(body))]
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{map[string]any{
			"node_id": 1, "text": "", "desc": "", "label": label, "label_length": len(body)}}}
	})
	out := runTestScript(t, app, fullCaller, `
		var all = '', part;
		while ((part = readField({res_id: "message"}, {max_chars: 1000, offset: all.length}))) all += part;
		return all.length;`, nil)
	if out["result"] != float64(len(body)) {
		t.Errorf("%v", out)
	}
}

// phoneWithTexts answers find as PhoneAccessibilityService.putText does.
func phoneWithTexts(text, desc, label string) func(bridgeRequest) any {
	return func(req bridgeRequest) any {
		if req.Action != "find" {
			return nil
		}
		m := map[string]any{"node_id": 1}
		limit := 500
		if n, ok := req.Params["max_chars"].(float64); ok {
			limit = int(n)
		}
		put := func(key, s string) {
			part := s
			if n, ok := req.Params["offset"].(float64); ok {
				from := min(int(n), len(s))
				part = s[from:min(len(s), from+limit)]
			} else if len(s) > limit {
				part = s[:limit] + "…"
			}
			m[key] = part
			if part != s {
				m[key+"_length"] = len(s)
			}
		}
		put("text", text)
		put("desc", desc)
		if text == "" && label != "" {
			put("label", label)
		}
		return map[string]any{"package": "com.example", "count": 1, "matches": []any{m}}
	}
}

// The loop of the guide ends, and gives the text whole and once.
func TestReadingInPartsGivesOneTextOnce(t *testing.T) {
	long := func(name string, n int) string { return strings.Repeat(name+" ", n)[:n] }
	for _, c := range []struct{ text, desc, label, take, want string }{
		{long("text", 2500), "", "", "", "text"}, {long("text", 2500), long("desc", 700), "", "", "text"},
		{"", long("desc", 2500), "", "", "desc"}, {"", "", long("label", 2500), "", "label"}, {"", "", "short", "", "label"},
		{"", "Anna, 2 unread", "Anna | See you at the station, and bring the tickets", "", "desc"},
		{"", long("desc", 1000), long("label", 2500), "", "desc"},
		{"", "Anna, 2 unread", long("label", 2500), "text", "label"}, {"", long("desc", 1500), long("label", 2500), "desc", "desc"},
		{long("text", 1000), long("desc", 1500), "", "text", "text"}, {"", "", "", "", "text"}, {"", "", long("label", 2500), "desc", "desc"},
	} {
		app, _ := newScriptApp(t, phoneWithTexts(c.text, c.desc, c.label))
		take := ""
		if c.take != "" {
			take = `, take: "` + c.take + `"`
		}
		out := runTestScript(t, app, fullCaller, `
			var all = '', part, n = 0;
			while ((part = readField({res_id: "row"}, {max_chars: 1000, offset: all.length`+take+`}))) { all += part; if (++n > 20) return 'no end'; }
			return all;`, nil)
		want := map[string]string{"text": c.text, "desc": c.desc, "label": c.label}[c.want]
		if out["result"] != want {
			t.Errorf("text %d, desc %d, label %d, take %q: want the %s,\n %.80q\ngot\n %.120q", len(c.text), len(c.desc), len(c.label), c.take, c.want, want, fmt.Sprint(out["result"]))
		}
	}
}

// What the phone answers when the time runs out while it reads the label of the second part.
func TestALabelThatWasNotReadDoesNotEndTheText(t *testing.T) {
	whole := phoneWithTexts("", "", strings.Repeat("x", 2940))
	app, _ := newScriptApp(t, func(req bridgeRequest) any {
		if n, _ := req.Params["offset"].(float64); req.Action == "find" && n > 0 {
			m := map[string]any{"node_id": 1, "text": "", "desc": "", "app_slow": true}
			return map[string]any{"package": "com.example", "count": 1, "truncated": true, "matches": []any{m}}
		}
		return whole(req)
	})
	out := runTestScript(t, app, fullCaller, `
		var all = '', part;
		while ((part = readField({res_id: "message"}, {max_chars: 1000, offset: all.length}))) all += part;
		return all.length;`, nil)
	if out["error_code"] != "app_slow" {
		t.Errorf("%v", out)
	}
}
