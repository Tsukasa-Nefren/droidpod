package main

import "strings"

// useAppName puts the name Android shows for this app into the texts for the
// owner and for clients. Two DroidPods can be on one phone, each with its own
// pairing code, pause switch and inbox, and the owner has to look into the
// right one. main calls it before anything is served. Only DroidPod's own fixed
// texts go through here, never what the phone, a client or a script says.
func useAppName(name string) {
	if name == "" || name == serverTitle {
		return
	}
	for _, c := range catalogs {
		for k, v := range c.strings {
			if k != "device_approved_star" { // the project on GitHub
				c.strings[k] = strings.ReplaceAll(v, "DroidPod", name)
			}
		}
	}
	// Only where the app itself is meant: both apps save to the folders
	// Pictures/DroidPod and Download/DroidPod.
	var pairs []string
	for _, s := range []string{"DroidPod app", "DroidPod Inbox", "DroidPod settings", "DroidPod is paused", "open DroidPod",
		"diagnostics in DroidPod", "diagnostics** in DroidPod"} {
		pairs = append(pairs, s, strings.Replace(s, "DroidPod", name, 1))
	}
	r := strings.NewReplacer(pairs...)
	for k, v := range errorHints {
		errorHints[k] = r.Replace(v)
	}
	for _, s := range []*string{&scriptsOffHint, &scriptsOffNeeds, &scriptsOffAsk, &mcpInstructions, &updateNoticeReadOnly} {
		*s = r.Replace(*s)
	}
	for i := range mcpResources {
		mcpResources[i].Text = r.Replace(mcpResources[i].Text)
	}
	for _, tool := range publishedTools {
		if s, ok := tool["description"].(string); ok {
			tool["description"] = r.Replace(s)
		}
	}
}
