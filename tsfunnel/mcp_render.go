package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
)

// leaveOrWait is the way on from a screen that is not operated. The guard looks
// at every window, so it can also be the user's, beside the one the agent uses.
const leaveOrWait = "If you opened it, leave it with phone_global_action home or phone_open_app. " +
	"If it is open beside your window, the user is using it: do neither, wait and retry, or tell the user."

// errorHints tell the agent what to do next for each error_code.
var errorHints = map[string]string{
	"ime_password":                   "Direct input is disabled for passwords. Ask the user to enter it locally.",
	"unknown_selection":              "Tap inside the text to place the cursor, then try again.",
	"clipboard_empty":                "There is nothing to read until text is copied on the phone.",
	"clipboard_unavailable":          "Nothing was read. Repeat the call; if the user is touching the phone, wait a moment first.",
	"field_changed":                  "Nothing was sent. The field changed before the key was sent; read the screen again and tap the intended field before retrying.",
	"deadline_exceeded":              "Nothing was sent. Retry the call.",
	"ime_changed":                    "Nothing was sent. The keyboard was not in this field: repeat the call, and if that fails again, tap the field first.",
	"ime_action_failed":              "Click the app's send or search button instead of submit, or press phone_key enter if Enter does it there.",
	"ime_unsupported":                "Use a matching editable node or ask the user to edit locally.",
	"stale_screenshot":               "Take a fresh phone_screenshot and use its image coordinates.",
	"file_id_not_found":              "Nothing was transferred. Use a valid inbox file_id from phone_files list, or a fresh file_id from phone_screenshot / return_screenshot / POST /files (handles work only for the client that received them, for 5 minutes; those of pictures end earlier when the screen goes dark).",
	"file_too_large":                 "Nothing was transferred. Inline Base64 is limited to 700 KiB; use POST /files (up to 8 MiB) then phone_files copy, or GET /files/{id} for downloads.",
	"invalid_file_type":              "Nothing was saved. Use an allowed MIME type whose content matches its magic bytes (gallery: image/jpeg, image/png, image/webp; downloads: also application/pdf, text/plain, text/csv).",
	"checksum_mismatch":              "Nothing was saved. Recompute the lowercase hex SHA-256 of the raw file bytes and retry.",
	"gallery_failed":                 "Nothing was written to the gallery. Retry the same call; check free storage if it keeps failing.",
	"save_failed":                    "Nothing was written to Downloads. Retry the same call; check free storage if it keeps failing.",
	"save_unconfirmed":               "The write could not be confirmed. Check the phone or retry with the same operation_id.",
	"insufficient_storage":           "Nothing was written because the phone is out of storage. Free space on the phone and retry.",
	"storage_permission_required":    "Nothing was written. On Android 9 and older the app needs the storage permission: ask the user to grant it where the error says, then retry.",
	"no_screenshot":                  "Take a phone_screenshot with this client before using coord_space \"screenshot\".",
	"no_pinch_area":                  "Center the pinch further from the edges of the view it zooms (area: without bars and keyboard), or target a larger container.",
	"unsupported":                    "This action is not supported on this device's Android version.",
	"ime_text_incomplete":            "The full text range cannot be checked. A field that already looks empty needs no clearing. Otherwise use a visible editable node or ask the user to edit locally.",
	"ime_text_unavailable":           "The editor cannot provide text for verification. Use a visible editable node or ask the user to edit locally.",
	"busy":                           "Another client or input is using the phone. Wait briefly (see retry_after_ms or phone_status), then retry.",
	"stale_node":                     "Use a node_id from the screen attached to this result.",
	"ambiguous_selector":             "Pick one of candidates[].node_id and call again with node_id.",
	"ambiguous_text":                 "Nothing was typed. Repeat replace with more of the text around the part you mean, and the same surroundings in text.",
	"not_editable":                   "If it is a picker, a drop-down or a search bar that opens its field, click it and go on in what opens. Otherwise target the input field itself.",
	"app_slow":                       appSlowHint,
	"no_match":                       "Check the attached screen for the exact text, or scroll with until_text, which passes over input fields.",
	"reached_end":                    "Already at the end in this direction; scroll the other way or look elsewhere.",
	"other_app":                      "Nothing was sent. Click the app's own back button, or close what is in front first (dismiss_notifications for the shade).",
	"obscured":                       "Another window covers that point. Dismiss it or wait, then retry.",
	"device_locked":                  "DroidPod never enters a PIN, pattern or password. Ask the user to unlock the phone.",
	"screen_off":                     "Call phone_global_action with action \"wake\" first. When no input goes out, the screen goes dark by the owner's timeout, and a phone with a PIN then locks.",
	"wake_failed":                    "Ask the user to turn the screen on.",
	"no_focused_field":               "Tap the intended field. Use a candidate node_id only if it identifies that field.",
	"no_ime_action":                  "Click the app's send or search button instead of submit, or press phone_key enter if Enter does it there.",
	"not_visible":                    "Scroll it into view first, with phone_scroll and until_text.",
	"node_disabled":                  "The control is disabled; something else on screen must be completed first.",
	"notification_changed":           "Call phone_notifications again, check that it is still the one you mean, and use its new reply_key or notification_key.",
	"notification_gone":              "Call phone_notifications again; open the app if it has no notification any more.",
	"button_not_found":               "Use one of the titles in actions exactly as given. A button that asks for text is phone_reply_notification.",
	"not_dismissable":                "It belongs to something that runs, such as a call, a download or music. Stop that in the app or with one of the notification's buttons.",
	"not_openable":                   "Use one of its buttons, or phone_open_app.",
	"needs_screen":                   "Nothing was sent. Call phone_notification_action outside this script, or run the script without window.",
	"not_replyable":                  "Open the app to reply instead.",
	"duplicate_suspected":            "Pass allow_duplicate:true only if repeating the message is intended.",
	"in_flight":                      "Repeat the same call shortly to get the first call's result.",
	"ambiguous_app":                  "Call again with one of candidates[].package.",
	"app_not_found":                  "Use phone_list_apps to find the package.",
	"no_handler":                     "Nothing was opened: no app, or not the named one, takes this. A file saved with phone_files can still be picked inside the app.",
	"deep_link_not_allowed":          "Pass allow_deep_link:true if opening an app link is intended.",
	"accessibility_disabled":         "Ask the user to enable the app that the error names under Settings > Accessibility (Samsung: > Installed apps).",
	"notification_listener_disabled": "Ask the user to enable notification access for the app that the error names.",
	"notification_listener_unbound":  "Notification access is granted but Android has not connected the listener. Try again in a few seconds; if it stays, ask the user to turn it off and on again for the app that the error names.",
	"bridge_unreachable":             "Nothing was sent. The phone app is restarting; retry in a few seconds.",
	"insufficient_scope":             "Nothing was sent. This connection can only read. To control the phone, the user has to remove the DroidPod server from this client, add it again and approve it with the phone:control scope.",
	"bridge_unverified":              "Nothing was sent. The phone app is restarting; retry in a few seconds. If it keeps failing, ask the user to open the DroidPod app.",
	"blocked_app":                    "This app is protected by Sensitive App Guard in the DroidPod settings on the phone, so its screen is neither read nor touched. " + leaveOrWait + " Only the user can change the setting.",
	"operation_id_conflict":          "Nothing was sent. This operation_id was already used for a different request. Use a new operation_id for each new operation, and repeat an id only to retry the very same call.",
	"blocked_notification":           "A notification or short message of an app protected by Sensitive App Guard is on this screen. No screenshot is taken while it shows, and no input reaches that notification or a button that clears it with the others. phone_get_tree still reads this screen with it left out, and other notifications can be used. For a screenshot, close the shade or wait a few seconds for the banner or message to go, then retry. Leave the notification itself to the user.",
	"protected_ui":                   "DroidPod's own screens and pages are for the user alone. " + leaveOrWait + " Its tree can still be read with phone_get_tree; the pairing code is never included.",
	"update_running":                 "DroidPod is being updated. Wait about a minute, then read phone_status.update. If its state is waiting_for_confirmation, Android is asking on the phone screen: confirm there, or ask the user to.",
	"update_check_failed":            "Nothing was installed. The phone could not reach GitHub; try again later.",
	"update_permission_missing":      "Android does not let DroidPod install its updates yet. Ask the user to open the DroidPod app > Settings > Updates and tap Allow, then call phone_update.",
	"update_cancelled":               "Nothing was installed. The owner paused DroidPod or took this access away while the call ran. Do not start the update again unless the user asks for it.",
	"update_agents_off":              "Nothing was installed. The owner keeps updates to themselves: let the user know that they can update in the DroidPod app.",
	"update_not_official":            "Nothing was installed. This copy does not come from the official releases, so the user has to update it the way they installed it.",
	"paused":                         "DroidPod is paused on the phone. Ask the user to tap Resume in the DroidPod app.",
	"screenshot_consent":             "On Android 10 and older, screenshots need the user's consent in the DroidPod app. Ask the user to open DroidPod on the phone and tap Enable screenshots, then retry. While that consent dialog is showing, remote reads and inputs are refused (protected_ui) until the user answers it.",
	"invalid_args":                   "Nothing was sent. Check tools/list for allowed options and ranges.",
	"wait_timeout":                   "The condition did not hold within timeout_ms. Check the screen or screen_summary for dialogs or an unexpected screen.",
	"window_not_found":               "No window matched. Call phone_status to see the current windows (id, slot, package), then retry with one of them.",
	"ambiguous_window":               "Several windows match. Pick one of candidates[].id and pass window:{id:N}.",
	"region_too_large":               "Ask for a smaller region or scope to one window; OCR handles regions up to 4008960 pixels (the whole unfolded screen of a Galaxy Z Fold6).",
}

// hiddenProtectedNote explains rows that are missing from a tree: content of a
// protected app shown outside its own windows, such as its notifications.
const hiddenProtectedNote = "content of an app protected by Sensitive App Guard (such as its notifications) is on this screen and was left out of the tree."

// blockedScreenNote replaces the tree of a screen an input led into but that
// Sensitive App Guard does not let the client see.
const blockedScreenNote = "an app protected by Sensitive App Guard is on this screen, so nothing of the screen is shown. " + leaveOrWait

// curtainNote goes with the status and the trees of a phone whose owner covered it with the black screen. Agents work
// behind it as ever, but one that sees such a phone in the room, or is asked about it, must not call it off.
const curtainNote = "DroidPod's black screen covers the phone for the user. The screen is on, and everything works as usual behind it."

// behindNote goes with a picture, and with pixels and text read from one, that was taken while it stood.
const behindNote = "The user's black screen is on, so this is put together from the windows behind it, without the wallpaper."

// leftBlackNote explains the empty part of a picture from behind it.
const leftBlackNote = "Android hands out no window for left_black, as behind a dialog. It is empty here, not black on the phone."

// ownerOnlyNote goes with a tree of DroidPod's own window, such as the question
// whether a shared file may go to the inbox: its buttons look like any others.
const ownerOnlyNote = "this is DroidPod's own window, where only the user can tap: ask them to."

// popupNote names a window that lies over the one the tree shows.
const popupNote = "a popup is open above this window and is not in this tree; read or click it with window:{\"id\":%s}."

// darkNote goes with every tree of a dark phone: Android lists the windows then without what is in them.
const darkNote = "the screen is off, so no app on it can be read. "

// tipNote follows the tree of a window that covers its app and offers nothing to press.
const tipNote = "Android does not list the app's own screen while this window is open; wait for it to close, or close it with phone_global_action back."

// dividerHint replaces the obscured hint for a point on the bar between two apps.
const dividerHint = "That is the divider of the split screen. phone_drag from there, without window, moves it: to resize the apps, or to the screen edge to end the split with the app on the other side."

// appSlowHint also goes with what a read or a wait saw of such an app.
const appSlowHint = "An app on the screen is busy. Wait, then try again. phone_global_action back and home do not wait for it."

const unknownHint = "The input may have been delivered. Check the screen and phone_status.last_actions before retrying."

// noScreenHints replace the errorHints that point at an attached screen,
// for a result that carries none (return_tree:false, a script step).
var noScreenHints = map[string]string{
	"no_match":   "Read the screen (phone_get_tree, or read() in a script) for the exact text, or scroll with until_text, which passes over input fields.",
	"stale_node": "Read the screen again (phone_get_tree, or read() / find() in a script) and use a node_id from it.",
}

// openLockScreenHint replaces the device_locked hint when the phone says that
// its lock screen asks for no credential.
const openLockScreenHint = "This lock screen needs no PIN, pattern or password: call phone_global_action with action \"wake\" to open it, then retry. If it stays, ask the user to open it."

// reconnectHint replaces the accessibility_disabled hint when the phone says that the switch is on.
const reconnectHint = "The service is switched on but Android has not connected it. Try again in a few seconds; if it stays, ask the user to turn it off and on again under Settings > Accessibility (Samsung: > Installed apps), or to restart the phone."

// shareTargetsHint replaces the hints of a phone_share that found no taker for
// the named app, when the phone lists others.
const shareTargetsHint = "Nothing was opened. candidates names up to 8 apps that do take it: call again with one of their packages, or with the name an app has in Android's Share menu."

// barHint replaces the obscured hint when the point is on a status bar,
// navigation bar or taskbar, which nobody can dismiss.
const barHint = "A system bar is there and stays. Use a point further from the edge of the screen, or for phone_pinch a smaller scale or a center further from the edge."

// keyboardHint replaces the obscured hint when the point is under the keyboard,
// which may be open for another client's window.
const keyboardHint = "The keyboard covers that point. Scroll your window until the target is above covered_by.bounds, or close the keyboard with phone_global_action back if no other client is typing. To press one of its keys, tap it without window once an answer has shown you the keyboard (a script has to run without window, too, and call read() first); that needs the whole screen."

// pickWindowHint replaces the window_not_found hint when the answer lists the windows.
const pickWindowHint = "No window matched. Pick yours from windows in this answer (id, slot or package) and retry."

// noWindowYetHint is the same after a wait, which may also have been for something to go from it.
const noWindowYetHint = "That window is not there after this wait: it has closed, or not come up yet. Call again if it still should come up, or pick another from windows in this answer."

// outOfViewHint replaces the stale_node hint for a node that is still there but not to be seen (OUT_OF_VIEW in the app):
// it is in no new tree either.
const outOfViewHint = "It has moved out of view: bring it back with phone_scroll until_text."

// controlHint replaces the obscured hint when it is no window but a control of the same app.
const controlHint = "Scroll until the target is clear of covered_by, or click covered_by if that is the one you mean."

// hintFor is the hint for code in a result m (which may be nil).
func hintFor(code string, m map[string]any) string {
	if (code == "no_handler" || code == "app_not_found") && m["candidates"] != nil {
		return shareTargetsHint
	}
	if code == "device_locked" && m["credential_required"] == false {
		return openLockScreenHint
	}
	if code == "accessibility_disabled" && m["accessibility_configured"] == true {
		return reconnectHint
	}
	if code == "obscured" {
		by, _ := m["covered_by"].(map[string]any)
		switch {
		case by["class"] != nil:
			return controlHint
		case by["bar"] == true:
			return barHint
		case by["type"] == "ime":
			return keyboardHint
		case by["type"] == "divider":
			return dividerHint
		}
	}
	if code == "window_not_found" && m["windows"] != nil {
		if waited, _ := wholeNumber(m["waited_ms"]); waited >= 300 {
			return noWindowYetHint
		}
		return pickWindowHint
	}
	if code == codeScreenUsed {
		return screenUsedHint(m)
	}
	if why, _ := m["error"].(string); code == "stale_node" && strings.Contains(why, "no longer visible") {
		return outOfViewHint
	}
	if h, ok := noScreenHints[code]; ok && !hasScreen(m) {
		return h
	}
	if sc, _ := m["screen"].(map[string]any); code == "no_match" && sc["error"] == nil {
		if id := popupAbove(sc); id != "" {
			return "A popup is open above this window; look there with window:{\"id\":" + id + "}."
		}
		if keyboardOver(sc) {
			return "The keyboard covers part of the page. " + errorHints[code]
		}
	}
	return errorHints[code]
}

// windowGoneHint follows an input that closed the window it named.
func windowGoneHint(m map[string]any) string {
	switch {
	case hasScreen(m):
		return "The input was sent and its window closed. The tree is of the window its app shows there now; name that one from here on."
	case m["window"] != nil:
		return "The input was sent and its window closed. The picture shows the window its app has there now; name that one from here on."
	case m["windows"] != nil:
		return "The input was sent and its window closed. Do not repeat it; pick the next window from windows."
	}
	return "The input was sent and its window closed. Do not repeat it; phone_status lists the windows there are now."
}

func hasScreen(m map[string]any) bool {
	if _, ok := m["screen"]; ok {
		return true
	}
	_, ok := m["screen_summary"]
	return ok
}

// submitHint says how to go on when the text went in and was not submitted.
func submitHint(m map[string]any) string {
	reason, _ := m["submit_reason"].(string)
	switch {
	case m["submit_sent"] != false || m["field_gone"] == true:
		return ""
	case reason == "no_ime_action" || reason == "ime_action_failed" || m["method"] == "ime_direct":
		return "The text is in the field. Click the app's send or search button, or press phone_key enter if Enter does it there."
	case reason == "value_in_fields":
		return "The page spread the text over several fields, so it was not submitted. Click its button, or call phone_type with submit:true and no text."
	case reason == "value_mismatch":
		return "The text went in, but the field shows something else, so it was not submitted. If value is acceptable, call phone_type with submit:true and no text."
	case reason == "value_unverified":
		return "The text could not be read back in full, so it was not submitted. Check the field, then call phone_type with submit:true and no text."
	}
	return ""
}

func addHint(m map[string]any, code string) {
	if _, has := m["hint"]; has {
		return
	}
	if code == "ime_unverified" && m["outcome"] == outcomeUnknown {
		m["hint"] = "Text or selection may have changed. Inspect the field with phone_screenshot before any retry. Repeating append can duplicate text."
	} else if m["outcome"] == outcomeUnknown && code != "in_flight" {
		m["hint"] = unknownHint
	} else if h := hintFor(code, m); h != "" {
		if m["outcome"] == outcomeSent {
			h = afterSent(h)
		}
		m["hint"] = h
	}
}

// afterSent is hint h in an answer whose earlier inputs went out.
func afterSent(h string) string {
	switch {
	case strings.HasPrefix(h, "Nothing was sent. "):
		h = "Earlier inputs were sent; check the screen before retrying. " + strings.TrimPrefix(h, "Nothing was sent. ")
	case strings.HasPrefix(h, "Nothing ran. "):
		h = "Earlier inputs were sent; check the screen before retrying. " + strings.TrimPrefix(h, "Nothing ran. ")
	default:
		h = strings.Replace(h, "then retry", "then check the screen before retrying", 1)
	}
	return h
}

// compactJSON marshals without indentation or HTML escaping: tool results are
// read by a model, where every byte of padding is paid for in tokens.
func compactJSON(v any) []byte {
	var b bytes.Buffer
	enc := json.NewEncoder(&b)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return []byte("null")
	}
	return bytes.TrimRight(b.Bytes(), "\n")
}

var (
	leadKeys = []string{"outcome", "error_code", "error", "hint"}
	tailKeys = []string{"candidates", "screen", "screen_summary"}
)

// marshalResult writes the verdict first and the bulky parts last.
func marshalResult(m map[string]any) string {
	placed := map[string]bool{}
	for _, k := range leadKeys {
		placed[k] = true
	}
	for _, k := range tailKeys {
		placed[k] = true
	}
	var middle []string
	for k := range m {
		if !placed[k] {
			middle = append(middle, k)
		}
	}
	sort.Strings(middle)

	var b bytes.Buffer
	b.WriteByte('{')
	first := true
	for _, group := range [][]string{leadKeys, middle, tailKeys} {
		for _, k := range group {
			v, ok := m[k]
			if !ok {
				continue
			}
			if !first {
				b.WriteByte(',')
			}
			first = false
			b.Write(compactJSON(k))
			b.WriteByte(':')
			b.Write(compactJSON(v))
		}
	}
	b.WriteByte('}')
	return b.String()
}

func field(v any) string {
	if v == nil {
		return "?"
	}
	return fmt.Sprint(v)
}

// renderScreen prints a compact screen: one metadata line, one windows line,
// then the tree the phone already formatted, one node per line.
func renderScreen(sc map[string]any) string {
	var b strings.Builder
	fmt.Fprintf(&b, "screen: package=%s", field(sc["package"]))
	if tp, _ := sc["tree_package"].(string); tp != "" {
		fmt.Fprintf(&b, " tree_package=%s", tp)
	}
	fmt.Fprintf(&b, " screen_on=%s is_locked=%s ime_visible=%s truncated=%s nodes=%s",
		field(sc["screen_on"]), field(sc["is_locked"]), field(sc["ime_visible"]),
		field(sc["truncated"]), field(sc["node_count"]))
	if om, ok := sc["omitted"]; ok {
		fmt.Fprintf(&b, " omitted=%s", field(om))
	}
	hidden, hasHidden := sc["hidden_protected"]
	if hasHidden {
		fmt.Fprintf(&b, " hidden_protected=%s", field(hidden))
	}
	screenErr, _ := sc["error"].(string)
	if screenErr != "" {
		fmt.Fprintf(&b, " error=%s", screenErr)
	}
	if win, ok := sc["window"].(map[string]any); ok {
		fmt.Fprintf(&b, "\nwindow: id=%s", field(win["id"]))
		if slot, _ := win["slot"].(string); slot != "" {
			fmt.Fprintf(&b, " slot=%s", slot)
		}
		if pkg, _ := win["package"].(string); pkg != "" {
			fmt.Fprintf(&b, " package=%s", pkg)
		}
		if bounds, ok := win["bounds"]; ok {
			fmt.Fprintf(&b, " bounds=%s", compactJSON(bounds))
		}
	}
	if ws, _ := sc["windows"].([]any); len(ws) > 0 {
		b.WriteString("\nwindows:")
		for i, raw := range ws {
			w, _ := raw.(map[string]any)
			if w == nil {
				continue
			}
			if i > 0 {
				b.WriteString(" |")
			}
			fmt.Fprintf(&b, " %s", field(w["type"]))
			if slot, _ := w["slot"].(string); slot != "" { // an app window
				fmt.Fprintf(&b, " %s id=%s", slot, field(w["id"]))
			} else if w["type"] == "system" && w["id"] != nil { // the small window of a handle, or its menu
				fmt.Fprintf(&b, " id=%s", field(w["id"]))
			}
			if pkg, _ := w["package"].(string); pkg != "" {
				fmt.Fprintf(&b, " %s", pkg)
			}
			if title, _ := w["title"].(string); title != "" {
				fmt.Fprintf(&b, " %q", title)
			}
			if bounds, ok := w["bounds"]; ok {
				b.WriteByte(' ')
				b.Write(compactJSON(bounds))
			}
			if w["active"] == true {
				b.WriteString(" active")
			}
		}
	}
	if id := popupAbove(sc); id != "" && screenErr != "blocked_app" {
		fmt.Fprintf(&b, "\nnote: "+popupNote, id)
	} else if screenErr == "" && isTip(sc) {
		b.WriteString("\nnote: " + tipNote)
	}
	if note := treeNote(sc); note != "" {
		b.WriteString("\nnote: " + note)
	}
	if sc["black_screen"] == true {
		b.WriteString("\nnote: " + curtainNote)
	}
	if tree, _ := sc["tree"].(string); tree != "" {
		b.WriteByte('\n')
		b.WriteString(tree)
	}
	if screenErr == "blocked_app" {
		b.WriteString("\nnote: " + blockedScreenNote)
	}
	if sc["owner_only"] == true {
		b.WriteString("\nnote: " + ownerOnlyNote)
	}
	if hasHidden {
		b.WriteString("\nnote: " + hiddenProtectedNote)
	}
	return b.String()
}

// treeNote says that the phone is dark or that lines were left out; "" for a whole tree.
func treeNote(sc map[string]any) string {
	if sc["screen_on"] == false && sc["error"] != "blocked_app" {
		return darkNote + errorHints["screen_off"]
	}
	return cutNote(sc)
}

// cutNote says what a tree with more lines than its limit leaves out
// (ScreenTree.trim) and how to get it, or that the app was too slow to give
// all of it; "" for a whole one.
func cutNote(sc map[string]any) string {
	if sc["app_slow"] == true {
		return "parts are missing, because the app was slow to answer: read again in a moment."
	}
	omitted, _ := wholeNumber(sc["omitted"])
	if omitted < 1 {
		return ""
	}
	how := "phone_get_tree with max_nodes up to 300 shows more."
	if shown, _ := wholeNumber(sc["node_count"]); shown >= 300 {
		how = "scroll to bring them up."
	} else if sc["window"] != nil {
		how = "phone_get_tree with the same window and max_nodes up to 300 shows more."
	}
	return fmt.Sprintf("%v lines left out, offscreen and plain text first, from the bottom up; %s", omitted, how)
}

// keyboardOver reports whether the on-screen keyboard takes a part of the
// window this tree shows, which then lists less of a page or list.
func keyboardOver(sc map[string]any) bool {
	ws, _ := sc["windows"].([]any)
	scoped, _ := sc["window"].(map[string]any)
	var keys, own [4]float64
	for _, raw := range ws {
		w, _ := raw.(map[string]any)
		switch b, _ := boundsOf(w["bounds"]); {
		case w["type"] == "ime":
			keys = b
		case scoped == nil && w["active"] == true || scoped != nil && field(w["id"]) == field(scoped["id"]):
			own = b
		}
	}
	return keys[1] < own[3] && keys[3] > own[1] && keys[0] < own[2] && keys[2] > own[0]
}

// popupAbove is the id of an app window of the same package that lies over the
// window this tree shows, such as the open list of a web page's drop-down.
// Android keeps the window below active, so the tree does not have its rows.
func popupAbove(sc map[string]any) string {
	ws, _ := sc["windows"].([]any)
	scoped, _ := sc["window"].(map[string]any)
	popup := "" // the topmost candidate; windows come topmost first
	for i, raw := range ws {
		w, _ := raw.(map[string]any)
		if w["type"] != "app" || scoped == nil && w["active"] != true || scoped != nil && field(w["id"]) != field(scoped["id"]) {
			continue
		}
		base, ok := boundsOf(w["bounds"])
		if !ok || w["package"] == nil {
			return ""
		}
		for _, raw := range ws[:i] {
			p, _ := raw.(map[string]any)
			b, ok := boundsOf(p["bounds"])
			x, y := (b[0]+b[2])/2, (b[1]+b[3])/2
			if popup == "" && ok && p["type"] == "app" && p["id"] != nil && p["package"] == w["package"] &&
				x >= base[0] && x < base[2] && y >= base[1] && y < base[3] {
				popup = field(p["id"])
			}
		}
		return popup
	}
	return ""
}

// pressable finds a node of a compact tree that an agent can do something with.
var pressable = regexp.MustCompile(`(?m) (click|long|edit|scroll|checked|unchecked)( .*)?$`)

// isTip reports whether the tree is of a popup without a control, where no
// window of an app is under it: while a dialog or a popup that takes all
// touches is open, Android leaves the window behind it out of the list. A sheet
// has the slot of a half, which is an app's place only on a shared screen,
// and an app with bars beside it still reaches from edge to edge one way.
func isTip(sc map[string]any) bool {
	tree, _ := sc["tree"].(string)
	if tree == "" || pressable.MatchString(tree) {
		return false
	}
	ws, _ := sc["windows"].([]any)
	scoped, _ := sc["window"].(map[string]any)
	var tip map[string]any
	for _, raw := range ws {
		w, _ := raw.(map[string]any)
		if w["type"] == "app" && (scoped == nil && w["active"] == true || scoped != nil && field(w["id"]) == field(scoped["id"])) {
			tip = w
		}
	}
	at, ok := boundsOf(tip["bounds"])
	if !ok || tip["slot"] == "full" {
		return false
	}
	x, y, right, bottom := (at[0]+at[2])/2, (at[1]+at[3])/2, at[2], at[3]
	for _, raw := range ws {
		w, _ := raw.(map[string]any)
		b, ok := boundsOf(w["bounds"])
		if !ok {
			continue
		}
		right, bottom = max(right, b[2]), max(bottom, b[3])
		if other := w["type"] == "app" && field(w["id"]) != field(tip["id"]); other || w["type"] == "divider" {
			if tip["slot"] != "floating" || other && x >= b[0] && x < b[2] && y >= b[1] && y < b[3] {
				return false
			}
		}
	}
	return (at[0] > 0 || at[2] < right) && (at[1] > 0 || at[3] < bottom)
}

// boundsOf reads [left, top, right, bottom].
func boundsOf(v any) (r [4]float64, ok bool) {
	a, _ := v.([]any)
	if len(a) != 4 {
		return r, false
	}
	for i := range r {
		if r[i], ok = wholeNumber(a[i]); !ok {
			return r, false
		}
	}
	return r, true
}

// renderToolResult turns a bridge result into the tool's text. A result that
// carries an error_code is a tool error.
func renderToolResult(raw json.RawMessage) (string, bool) {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var m map[string]any
	if err := dec.Decode(&m); err != nil || m == nil {
		var buf bytes.Buffer
		if json.Compact(&buf, raw) == nil {
			return buf.String(), false
		}
		return string(raw), false
	}
	return renderResultMap(m)
}

func renderResultMap(m map[string]any) (string, bool) {
	isError := false
	if code, _ := m["error_code"].(string); code != "" {
		isError = true
		addHint(m, code)
	} else if _, has := m["hint"]; !has && m["window_gone"] == true {
		m["hint"] = windowGoneHint(m)
	} else if !has && m["app_slow"] == true {
		m["hint"] = appSlowHint
	} else if h := submitHint(m); !has && h != "" {
		m["hint"] = h
	} else if !has && m["duplicate_operation"] == true {
		m["hint"] = "This is the first call's result. Nothing was sent again."
	}
	if m["black_screen"] == true && m["screen_on"] != nil {
		m["black_screen"] = curtainNote
	} else if m["black_screen"] == true {
		m["black_screen"] = behindNote
	}
	if m["left_black"] != nil && m["note"] == nil {
		m["note"] = leftBlackNote
	}
	screenText := ""
	if sc, ok := m["screen"].(map[string]any); ok {
		if f, _ := sc["format"].(string); f == "json" {
			delete(sc, "format")
			if note := treeNote(sc); note != "" {
				sc["note"] = note
			}
			if sc["black_screen"] == true {
				sc["black_screen"] = curtainNote
			}
		} else {
			screenText = renderScreen(sc)
			delete(m, "screen")
		}
	}
	var parts []string
	if len(m) > 0 {
		parts = append(parts, marshalResult(m))
	}
	if screenText != "" {
		parts = append(parts, screenText)
	}
	return strings.Join(parts, "\n"), isError
}
