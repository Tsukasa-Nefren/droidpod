package main

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// A question to an app that hangs holds a call for five seconds. Ask.java knows how many of them a call still has time
// for, so none may be asked past it.
func TestEveryQuestionToAnAppGoesThroughAsk(t *testing.T) {
	files, _ := filepath.Glob("../android-app/src/me/hyunseob/droidpod/*.java")
	if len(files) < 50 {
		t.Fatalf("only %d sources", len(files))
	}
	question := regexp.MustCompile(`(\w*)(?:\.|::)(?:refresh\(\)|(?:getRoot|getChild|getParent|findFocus|performAction|findAccessibilityNodeInfosBy\w+)\b)|getRootInActiveWindow|[^.\w]findFocus\(`)
	for _, file := range files {
		name := filepath.Base(file)
		if name == "Ask.java" || name == "NodeBlocks.java" {
			continue
		}
		b, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		for i, line := range strings.Split(string(b), "\n") {
			for _, m := range question.FindAllStringSubmatch(line, -1) {
				if m[1] != "Ask" && !strings.HasPrefix(strings.TrimSpace(line), "*") && !strings.HasPrefix(strings.TrimSpace(line), "//") {
					t.Errorf("%s:%d asks an app directly: %s", name, i+1, strings.TrimSpace(line))
				}
			}
		}
	}
}
