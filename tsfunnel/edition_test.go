package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"regexp"
	"strings"
	"testing"
)

// The texts belong to the whole process, so a process of its own renames them.
func TestAppNameInTexts(t *testing.T) {
	const name = "DroidPod Fold6"
	if os.Getenv("DROIDPOD_TEST_CHILD") != "1" {
		cmd := exec.Command(os.Args[0], "-test.run=^TestAppNameInTexts$")
		cmd.Env = append(os.Environ(), "DROIDPOD_TEST_CHILD=1")
		if out, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("%v\n%s", err, out)
		}
		return
	}

	loose := func() map[string]string {
		return map[string]string{"off": scriptsOffHint, "needs": scriptsOffNeeds, "ask": scriptsOffAsk, "initialize": mcpInstructions, "update notice": updateNoticeReadOnly}
	}
	all := func() string {
		texts := map[string]any{"hints": errorHints, "resources": mcpResources, "tools": publishedTools, "loose": loose()}
		for l, c := range catalogs {
			texts[l] = c.strings
		}
		b, err := json.Marshal(texts)
		if err != nil {
			t.Fatal(err)
		}
		return string(b)
	}
	before := all()
	useAppName("")
	useAppName("DroidPod")
	if all() != before {
		t.Fatal("the official app's texts changed")
	}
	useAppName(name)
	// Nothing but the name is another.
	if strings.ReplaceAll(all(), name, "DroidPod") != before {
		t.Error("more than the name changed")
	}

	// The official app is called DroidPod: no text sends the owner there.
	stale := regexp.MustCompile(`DroidPod (app|Inbox|settings|is paused)|open DroidPod|diagnostics\W+in DroidPod`)
	fine := func(where, s string) {
		t.Helper()
		if m := stale.FindString(strings.ReplaceAll(s, name, "#")); m != "" {
			t.Errorf("%s still says %q", where, m)
		}
		if strings.Contains(s, "/"+name) || strings.Contains(s, "//"+strings.ToLower(name)) {
			t.Errorf("%s: a folder or an address was renamed", where)
		}
	}
	for l, c := range catalogs {
		for k, v := range c.strings {
			if left := strings.Contains(strings.ReplaceAll(v, name, "#"), "DroidPod"); left != (k == "device_approved_star") {
				t.Errorf("%s/%s: %s", l, k, v)
			}
			fine(l+"/"+k, v)
		}
	}
	for k, v := range errorHints {
		fine("hint "+k, v)
	}
	for k, v := range loose() {
		fine(k, v)
		if !strings.Contains(v, name) {
			t.Errorf("%s: %s", k, v)
		}
	}
	for _, tool := range publishedTools {
		b, _ := json.Marshal(tool)
		fine(tool["name"].(string), string(b))
	}
	for _, r := range mcpResources {
		fine(r.URI, r.Text)
	}
	if want := name + " is paused on the phone. Ask the user to tap Resume in the " + name + " app."; errorHints["paused"] != want {
		t.Errorf("paused: %s", errorHints["paused"])
	}
	for _, want := range []string{"**" + name + " Inbox**", "`Pictures/DroidPod`", "`Download/DroidPod`"} {
		if !strings.Contains(mcpResources[0].Text, want) {
			t.Errorf("the guide does not say %s", want)
		}
	}

	// What the owner sees when an AI is connected.
	app, _, srv := newTestApp(t)
	q := url.Values{"client_id": {registerClient(t, srv, "https://client.example/cb")}, "redirect_uri": {"https://client.example/cb"}, "response_type": {"code"},
		"code_challenge": {"E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"}, "code_challenge_method": {"S256"}, "scope": {"phone:read"}}
	for lang, want := range map[string]string{
		"ko":    "스마트폰의 DroidPod Fold6 앱에 표시된 6자리 코드를 입력하세요.",
		"en":    "Enter the 6-digit code shown in the DroidPod Fold6 app on the phone.",
		"es":    "Ingresa el código de 6 dígitos que aparece en la app DroidPod Fold6 del teléfono.",
		"zh-CN": "输入手机上 DroidPod Fold6 应用中显示的 6 位配对码。",
	} {
		req := httptest.NewRequest(http.MethodGet, "/oauth/authorize?"+q.Encode(), nil)
		req.Header.Set("Accept-Language", lang)
		rec := httptest.NewRecorder()
		app.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), want) {
			t.Errorf("%s: the approval page does not say %s (%d)", lang, want, rec.Code)
		}
	}
}
