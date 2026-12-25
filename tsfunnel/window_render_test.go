package main

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"testing"
	"time"
)

// pageWithPopup is a web page whose drop-down is open: the page stays active
// and the list is a window of its own above it.
func pageWithPopup(popup map[string]any) map[string]any {
	ws := []any{
		map[string]any{"type": "app", "id": 61, "slot": "left", "package": "com.android.browser", "title": "Page", "bounds": []int{0, 0, 1067, 1856}, "active": true},
		map[string]any{"type": "app", "id": 60, "slot": "right", "package": "com.android.settings", "title": "Settings", "bounds": []int{1093, 0, 2160, 1856}},
		map[string]any{"type": "system", "id": 9, "package": "com.android.systemui", "bounds": []int{0, 0, 2160, 90}},
	}
	if popup != nil {
		ws = append([]any{popup}, ws...)
	}
	return map[string]any{"package": "com.android.browser", "screen_on": true, "is_locked": false, "ime_visible": false,
		"truncated": false, "node_count": 1, "windows": ws, "tree": `[7001] Spinner "Choose" click [40,300,600,400]`}
}

func dropDown(change map[string]any) map[string]any {
	w := map[string]any{"type": "app", "id": 77, "slot": "floating", "package": "com.android.browser", "title": "Popup Window", "bounds": []int{40, 400, 600, 900}}
	for k, v := range change {
		w[k] = v
	}
	return w
}

func screenText(t *testing.T, sc map[string]any) string {
	t.Helper()
	app := newBridgeApp(t, func(bridgeRequest) any { return map[string]any{"screen": sc} })
	text, _ := callTool(t, app, context.Background(), "phone_get_tree", nil)
	return text
}

func TestWindowsLineShowsHowToNameAWindow(t *testing.T) {
	want := `windows: app left id=61 com.android.browser "Page" [0,0,1067,1856] active | ` +
		`app right id=60 com.android.settings "Settings" [1093,0,2160,1856] | system id=9 com.android.systemui [0,0,2160,90]`
	if got := strings.Split(screenText(t, pageWithPopup(nil)), "\n")[1]; got != want {
		t.Errorf("windows line:\n got %s\nwant %s", got, want)
	}
}

func TestPopupAboveTheWindowIsNamed(t *testing.T) {
	const note = `note: a popup is open above this window and is not in this tree; read or click it with window:{"id":77}.`
	page := pageWithPopup(dropDown(nil))
	if lines := strings.Split(screenText(t, page), "\n"); lines[2] != note || !strings.HasPrefix(lines[3], "[7001]") {
		t.Errorf("tree of the page:\n%s", strings.Join(lines, "\n"))
	}

	// A failed search says where the rows may be.
	app := newBridgeApp(t, func(bridgeRequest) any {
		return map[string]any{"outcome": outcomeNotSent, "error_code": "no_match", "error": "no node matched", "screen": page}
	})
	if text, isError := callTool(t, app, context.Background(), "phone_click", map[string]any{"text": "Korea"}); !isError || !strings.Contains(text, note) {
		t.Errorf("no_match:\n%s", text)
	}

	// The tree of a window that is not the active one.
	behind := pageWithPopup(dropDown(nil))
	behind["window"] = map[string]any{"id": 61, "slot": "left"}
	for _, w := range behind["windows"].([]any) {
		delete(w.(map[string]any), "active")
	}
	if text := screenText(t, behind); !strings.Contains(text, note) {
		t.Errorf("scoped tree:\n%s", text)
	}

	other := pageWithPopup(dropDown(nil))
	other["window"] = map[string]any{"id": 60, "slot": "right"}
	inPopup := pageWithPopup(dropDown(nil))
	inPopup["window"] = map[string]any{"id": 77, "slot": "floating"}
	blocked := pageWithPopup(dropDown(nil))
	blocked["error"] = "blocked_app"
	for name, sc := range map[string]map[string]any{
		"no popup":                pageWithPopup(nil),
		"window of another app":   pageWithPopup(dropDown(map[string]any{"package": "com.example.chat"})),
		"same app, other half":    pageWithPopup(dropDown(map[string]any{"bounds": []int{1200, 400, 1900, 900}})),
		"keyboard":                pageWithPopup(dropDown(map[string]any{"type": "keyboard"})),
		"tree of the other half":  other,
		"tree of the popup":       inPopup,
		"screen of a blocked app": blocked,
	} {
		if text := screenText(t, sc); strings.Contains(text, "popup is open") {
			t.Errorf("%s:\n%s", name, text)
		}
	}
}

// While such a window is open, Android leaves the app's own one out of the list.
func TestATipThatHidesItsAppSaysSo(t *testing.T) {
	tip := func(change, below map[string]any) map[string]any {
		w := map[string]any{"type": "app", "id": 65, "slot": "floating", "package": "com.android.settings", "title": "Popup Window", "bounds": []int{100, 700, 900, 900}, "active": true}
		for k, v := range change {
			w[k] = v
		}
		ws := []any{w, map[string]any{"type": "system", "id": 9, "package": "com.android.systemui", "bounds": []int{0, 0, 1856, 2160}}}
		if below != nil {
			ws = append(ws, below)
		}
		return map[string]any{"package": "com.android.settings", "windows": ws, "node_count": 1,
			"tree": `[7001] TextView "Font size added to Quick Settings." #message [120,720,880,880]`}
	}
	app := map[string]any{"type": "app", "id": 60, "slot": "full", "package": "com.android.settings", "bounds": []int{0, 0, 1856, 2160}}
	otherHalf := map[string]any{"type": "app", "id": 61, "slot": "bottom", "package": "com.example.chat", "bounds": []int{0, 1100, 1856, 2160}}
	named := tip(map[string]any{"active": false}, otherHalf)
	named["window"] = map[string]any{"id": 65, "slot": "top"}
	// As the tip of the font size settings is on the unfolded screen.
	wide := map[string]any{"slot": "top", "bounds": []int{53, 63, 1803, 609}}
	for name, sc := range map[string]map[string]any{"alone": tip(nil, nil), "wide": tip(wide, nil), "in one half": tip(nil, otherHalf), "named": named} {
		lines := strings.Split(screenText(t, sc), "\n")
		if at := len(lines) - 2; lines[at] != "note: "+tipNote {
			t.Errorf("%s:\n%s", name, strings.Join(lines, "\n"))
		}
	}
	dialog, field := tip(nil, nil), tip(nil, nil)
	dialog["tree"] = dialog["tree"].(string) + "\n" + `[7002] Button "OK" click [700,820,880,880]`
	field["tree"] = `[7001] EditText hint="Name" click edit focus [120,720,880,880]`
	blocked := tip(nil, nil)
	blocked["error"] = "blocked_app"
	for name, sc := range map[string]map[string]any{
		"a dialog with a button": dialog,
		"a field":                field,
		"the app is listed":      tip(nil, app),
		"an app without buttons": tip(map[string]any{"slot": "full", "bounds": []int{0, 0, 1856, 2160}}, nil),
		"an app in its half":     tip(map[string]any{"slot": "top", "bounds": []int{0, 0, 1856, 1067}}, otherHalf),
		"a half, the other bare": tip(wide, map[string]any{"type": "divider", "id": 62, "bounds": []int{823, 1017, 1033, 1118}}),
		"an app with bars":       tip(map[string]any{"bounds": []int{300, 0, 1556, 2160}}, nil),
		"a blocked screen":       blocked,
	} {
		if text := screenText(t, sc); strings.Contains(text, tipNote) {
			t.Errorf("%s:\n%s", name, text)
		}
	}
}

func TestTheDividerHasItsOwnHint(t *testing.T) {
	for kind, want := range map[string]string{"divider": dividerHint, "system": errorHints["obscured"], "": controlHint} {
		app := newBridgeApp(t, func(bridgeRequest) any {
			by := map[string]any{"id": 9, "type": kind, "bounds": []int{823, 1029, 1033, 1130}}
			if kind == "" { // a control of the same app
				by = map[string]any{"node_id": 9001, "class": "Button", "text": "Buy now", "bounds": []int{823, 1029, 1033, 1130}}
			}
			return map[string]any{"outcome": outcomeNotSent, "error_code": "obscured", "error": "covered", "covered_by": by}
		})
		text, _ := callTool(t, app, context.Background(), "phone_click", map[string]any{"x": 928, "y": 1067})
		var m map[string]any
		if err := json.NewDecoder(strings.NewReader(text)).Decode(&m); err != nil || m["hint"] != want {
			t.Errorf("%s: %v\n%s", kind, err, text)
		}
	}
}

func TestTreeOfOneWindowNamesIt(t *testing.T) {
	sc := pageWithPopup(nil)
	sc["window"] = map[string]any{"id": 61, "slot": "left", "package": "com.android.browser", "bounds": []int{0, 0, 1067, 1856}}
	want := "window: id=61 slot=left package=com.android.browser bounds=[0,0,1067,1856]"
	if got := strings.Split(screenText(t, sc), "\n")[1]; got != want {
		t.Errorf("window line = %s", got)
	}
}

func TestScreenshotOfAWindowSaysToPassIt(t *testing.T) {
	shot := map[string]any{"base64": "aGk=", "screenshot_id": "s1"}
	raw, _ := json.Marshal(shot)
	if _, meta := screenshotContent(raw); strings.Contains(meta["note"].(string), "window") {
		t.Errorf("note of the whole screen = %v", meta["note"])
	}
	shot["window"] = map[string]any{"id": 12345678, "slot": "right"}
	raw, _ = json.Marshal(shot)
	if _, meta := screenshotContent(raw); !strings.Contains(meta["note"].(string), `Also pass window:{"id":12345678}`) {
		t.Errorf("note of a window = %v", meta["note"])
	}
}

func TestToolTextsOnWindows(t *testing.T) {
	texts := map[string]string{}
	for _, tool := range mcpTools {
		texts[tool["name"].(string)] = tool["description"].(string)
	}
	for name, want := range map[string]string{
		"phone_script":     "reserves only that window",
		"phone_run_script": "reserves only that window",
		"phone_wait":       "check of the named window, else the active one",
		"phone_release":    "gives up your phone_lock locks",
		"phone_lock":       "one phone_release gives up everything",
	} {
		if !strings.Contains(texts[name], want) {
			t.Errorf("%s does not say %q: %s", name, want, texts[name])
		}
	}
	if !strings.Contains(windowProp["description"].(string), "Coordinates stay screen pixels") {
		t.Errorf("window = %v", windowProp["description"])
	}
}

// The loop script-api.md gives for watching the screen ends on what is new and not on a counter, goes on
// when the screen went dark, and says so at once when only the user can open the phone.
func TestGuideLoopWaitsForAChangeOnTheScreen(t *testing.T) {
	_, code, ok := strings.Cut(scriptAPIResourceText, "## Wait for a change on the screen")
	if !ok {
		t.Fatal("script-api has no such loop")
	}
	_, code, _ = strings.Cut(code, "```js\n")
	code, _, _ = strings.Cut(code, "```")
	quick := strings.NewReplacer("sleep(1000)", "sleep(5)", "60000", "400").Replace(code)
	if strings.Count(quick, "sleep(5)")+strings.Count(quick, " 400;") != 2 {
		t.Fatalf("the loop has other times now:\n%s", code)
	}
	for _, tc := range []struct {
		name, want string
		pin        bool
		darkAt     int // the read that finds the screen off
		newAt      int // the read from which on there is a question
	}{
		{"a question", "[Are you still there?]", false, 0, 4},
		{"a question after the screen went dark", "[Are you still there?]", false, 3, 6},
		{"dark from the start", "[Are you still there?]", false, 1, 5},
		{"dark, and the read of a window throws", "[Are you still there?]", false, 3, 6},
		{"nothing new", "[In the queue: # Price # EUR]", false, 0, 1 << 30},
		{"locked from the start", "", true, 1, 1 << 30},
		{"locked meanwhile", "", true, 3, 1 << 30},
	} {
		reads, dark := 0, false
		app, b := newScriptApp(t, func(req bridgeRequest) any {
			switch req.Action {
			case "global_action":
				dark = false
				return map[string]any{"outcome": outcomeSent, "screen_on": true, "is_locked": tc.pin, "credential_required": tc.pin}
			case "get_tree":
				reads++
				if reads == tc.darkAt {
					dark = true
				}
				screen := map[string]any{"format": "json", "screen_on": !dark, "is_locked": false}
				switch {
				case tc.pin && reads >= tc.darkAt:
					screen["is_locked"], screen["nodes"] = true, []any{map[string]any{"text": "12:33"}, map[string]any{"desc": "Device locked"}}
				case dark && strings.Contains(tc.name, "throws"):
					return map[string]any{"outcome": outcomeNotSent, "error_code": "screen_off", "error": "The screen is off."}
				case dark:
					screen["error"], screen["nodes"] = "screen_off", []any{}
				default:
					nodes := []any{map[string]any{"text": fmt.Sprintf("In the queue: %d", 90-reads)}, map[string]any{"desc": fmt.Sprintf("Price %d EUR", 20+reads)}}
					if reads >= tc.newAt {
						nodes = append(nodes, map[string]any{"text": "Are you still there?"})
					}
					screen["nodes"] = nodes
				}
				return map[string]any{"screen": screen}
			}
			return nil
		})
		out := runTestScript(t, app, fullCaller, quick, nil)
		if tc.pin {
			if out["ok"] != false || !strings.Contains(fmt.Sprint(out["error"]), "only the user can unlock") || b.count("global_action") != 1 || reads > tc.darkAt+2 {
				t.Errorf("%s: %d reads: %v", tc.name, reads, out)
			}
			continue
		}
		if out["ok"] != true || fmt.Sprint(out["result"]) != tc.want || out["hint"] != nil || (tc.darkAt > 0) != (b.count("global_action") == 1) {
			t.Errorf("%s: %d reads: %v", tc.name, reads, out)
		}
	}
}

// The loop the guide gives for waiting for a notification has to work as
// written: it ignores what was posted before and returns the first new item.
func TestGuideLoopWaitsForANotification(t *testing.T) {
	for uri, doc := range map[string]string{"guide": guideResourceText, "script-api": scriptAPIResourceText} {
		_, code, ok := strings.Cut(doc, "```js\nconst from = Date.now()")
		if !ok {
			t.Fatalf("%s has no loop", uri)
		}
		code, _, _ = strings.Cut("const from = Date.now()"+code, "```")
		reads := 0
		app, b := newScriptApp(t, func(req bridgeRequest) any {
			if req.Action != "get_notifications" {
				return nil
			}
			reads++
			items := []any{map[string]any{"text": "old", "posted_at": time.Now().Add(-time.Minute).UnixMilli()}}
			if reads > 1 {
				items = append([]any{map[string]any{"text": "new", "posted_at": time.Now().UnixMilli()}}, items...)
			}
			return map[string]any{"notifications": items}
		})
		out := runTestScript(t, app, fullCaller, code, map[string]any{"package": "com.example.chat"})
		hit, _ := out["result"].(map[string]any)
		if out["ok"] != true || hit["text"] != "new" || reads != 2 || b.params[0]["package_filter"] != "com.example.chat" {
			t.Errorf("%s: %v after %d reads", uri, out, reads)
		}
	}
}
