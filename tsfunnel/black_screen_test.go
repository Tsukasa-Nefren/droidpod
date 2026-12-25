package main

import (
	"encoding/json"
	"strings"
	"testing"
)

// The owner's black screen looks like a phone that is off. What agents read says that it is not, and only while it is there.
func TestBlackScreenIsToldInStatusAndTrees(t *testing.T) {
	text, _ := renderToolResult(json.RawMessage(`{"screen_on":true,"black_screen":true,"foreground_package":"com.a"}`))
	if !strings.Contains(text, curtainNote) || !strings.Contains(text, `"screen_on":true`) {
		t.Errorf("status: %s", text)
	}
	tree := `"package":"com.a","screen_on":true,"tree":"[1] Button \"Go\" click","node_count":1`
	text, _ = renderToolResult(json.RawMessage(`{"outcome":"sent","screen":{"black_screen":true,` + tree + `}}`))
	if strings.Count(text, curtainNote) != 1 || strings.Contains(text, "The screen is off") {
		t.Errorf("tree: %s", text)
	}
	text, _ = renderToolResult(json.RawMessage(`{"screen":{"format":"json","black_screen":true,"screen_on":true,"nodes":[]}}`))
	if strings.Count(text, curtainNote) != 1 {
		t.Errorf("nodes: %s", text)
	}
	text, _ = renderToolResult(json.RawMessage(`{"outcome":"sent","screen":{` + tree + `}}`))
	if strings.Contains(text, "black") {
		t.Errorf("uncovered: %s", text)
	}
}

func TestPictureFromBehindTheBlackScreenSaysWhatIsMissing(t *testing.T) {
	shot := func(extra string) map[string]any {
		_, meta := screenshotContent(json.RawMessage(`{"base64":"AAAA","screenshot_id":"s"` + extra + `}`))
		return meta
	}
	if m := shot(""); strings.Contains(m["note"].(string), "black") {
		t.Errorf("uncovered: %v", m)
	}
	if m := shot(`,"black_screen":true`); !strings.Contains(m["note"].(string), "without the wallpaper") || strings.Contains(m["note"].(string), "left_black") {
		t.Errorf("whole: %v", m)
	}
	if m := shot(`,"black_screen":true,"left_black":[0,60,900,400]`); !strings.Contains(m["note"].(string), leftBlackNote) || m["left_black"] == nil {
		t.Errorf("behind a dialog: %v", m)
	}
	text, _ := renderToolResult(json.RawMessage(`{"black_screen":true,"left_black":[0,60,900,400],"mode":"points","colors":[]}`))
	if !strings.Contains(text, leftBlackNote) || strings.Contains(text, curtainNote) || !strings.Contains(text, behindNote) {
		t.Errorf("pixels: %s", text)
	}
	// Over the wallpaper a pixel is black and text stands on black: the answer says why.
	text, _ = renderToolResult(json.RawMessage(`{"black_screen":true,"engine":"lightweight_latin_v2","lines":[]}`))
	if !strings.Contains(text, behindNote) {
		t.Errorf("text: %s", text)
	}
}
