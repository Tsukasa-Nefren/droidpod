[DroidPod](../README.md) / [Documentation](../README.md#documentation)

# MCP tools

29 tools and 2 on-demand MCP resources (`droidpod://guide` and `droidpod://script-api`, available via `resources/list` and `resources/read` over `/mcp` for both `phone:read` and `phone:control` tokens). Results are compact text: a one-line JSON verdict, then (for anything that shows the screen) one
line per node.

| Tool | What it does |
| --- | --- |
| `phone_status` | Screen / lock / keyboard state (`credential_required` while only the user can unlock), `screen_size`, `panel` (`inner` unfolded, `cover` folded), `rotation` (0, 90, 180 or 270), `foreground_package`, top windows (`windows_not_answering`: ids of those whose app hangs; what depends on such a window, as `foreground_package` and `sensitive_app_active`, is then `null`: not known), service health ([accessibility connection](#accessibility-connection), `battery_optimization_ignored`, `post_notifications_granted`, `notification_listener_enabled` for a connected listener, `notification_listener_granted: true` only when access is granted but Android has not connected it, `issues[]` when setup needs attention), `network_mode`, `sensitive_app_active`, `screenshot_consent` (`granted`/`not_granted`, Android 10 and older only), `last_actions` (your 5 most recent inputs with their outcome; `last_actions_note` tells when DroidPod started, as long as the list goes back to there: an input from before is missing, not unsent), `update` (see [updating DroidPod](#updating-droidpod)) and `scripts` (`policy`, `effective_policy`, `temp_policy_until`, `saved_count`) |
| `phone_get_tree` | The current screen as a compact tree (`format: "json"` for one object per node). `only_interactive`, `max_nodes` |
| `phone_screenshot` | Visual fallback for canvases, maps and images (web pages and WebView apps are in the tree): a JPEG with optional `grid`, `grid_step`, `zoom` and `crop`, plus a short-lived `file_id` for `phone_files`. See [image coordinates](#image-coordinates). An app that forbids screenshots comes out black although the call succeeds: use `phone_get_tree` instead. On Android 10 and older the user has to enable it first, as described below |
| `phone_wait` | Wait up to 10 s for `text`, `text_gone` (optional `exact: true`), `package` and/or a node matching [selector](#selectors) keys (`desc`, `hint`, `text_regex`, `res_id`, `class`, `editable`, `clickable`, `within`), then return the screen. Use instead of polling |
| `phone_click` | Click by `node_id`, a top-level [selector](#selectors), a `target` selector alias (compatible with `phone_type.target`; do not mix with top-level selector keys), or `x`/`y` (`coord_space: "screenshot"` for image pixels); `long_click`, `double_click` and `return_screenshot`. Never delivered twice |
| `phone_clipboard` | `{"action":"read"}` returns the first clipboard item's text. `{"action":"write","text":"hello"}` replaces the clipboard without pasting. Both require control access and an unlocked screen. Both are refused while DroidPod or a protected app is visible. A read takes the focus and with it the whole screen, and waits up to 5 seconds for it: `clipboard_unavailable` means that nothing was read and the call can be repeated, `clipboard_empty` that there is no text. A write runs beside another client's work. |
| `phone_files` | Bidirectional file transfer (`phone:control`, no screen lease): `copy` (a `file_id` as `source` → `gallery` or `downloads`), `write` (inline Base64 ≤ 700 KiB with `operation_id`), `list` (`inbox` or `handles`), and `get` (inline Base64 or `metadata`); paired with OAuth binary endpoints `POST /files` and `GET /files/{id}` (up to 8 MiB). See [file transfers](#file-transfers-phone_files-post-files-get-filesid) |
| `phone_type` | Set the text of the focused field, of `node_id`, or of the field a `target` [selector](#selectors) names (any Unicode); `replace` (only one part of the text), `append` (at the very end), `at_cursor` (where the cursor is), `submit` (the field's IME action) |
| `phone_scroll` | Scroll by `direction`, keep going `until_text` is visible (optional `exact: true`), or swipe between screen or [image coordinates](#image-coordinates) |
| `phone_drag` | Press, optionally hold (`hold_ms`, by default 300 ms longer than the phone's own long press; `0` for immediate slider/canvas drags; a hold at or below the long press acts as a swipe), and drag between nodes, selectors, or screen/[image coordinates](#image-coordinates), with `via` (points between `x1`/`y1` and `x2`/`y2`) for a curve or shape in one stroke; `return_screenshot` |
| `phone_pinch` | Two-finger pinch zoom (`scale > 1` zooms in, `scale < 1` zooms out) centered on `node_id`, `center_x`/`center_y` or the usable center of the active app. Both fingers stay clear of the system bars and on the node, or on the web page, map or window under the center (`no_pinch_area` with that `area` when the center is too close to its edge); `fingers` tells where they started, so that a search bar over the map can be avoided, and `reached_scale` is there when the room made it clearly other than `scale`; `return_screenshot` |
| `phone_key` | Send a special key (Android 13+): editor keys (`enter`, `backspace`, `delete`, `tab`, `escape`, `move_home`, `move_end`, `page_up`, `page_down`, `select_all`, `select_text` with `text`, `undo`, `redo`) or D-pad navigation (`dpad_up`, `dpad_down`, `dpad_left`, `dpad_right`, `dpad_center`); `repeat`; `window`. On Android 9–12 only `enter` and `backspace` are available, as described below |
| `phone_global_action` | `back`, `home`, `recents`, `notifications`, `quick_settings`, `dismiss_notifications` (Android 12+), `wake`, `lock`. Over a protected app only `home` and the last three work. `back` closes one panel at a time: from quick settings it leads to the notifications; in a script with a `window` it closes the open shade whole. It goes to the app touched last; `{"action":"back","window":"left"}` [to the one you name](#split-screen-and-windows). The other actions take no `window` (`invalid_args`). See [the lock screen](#the-lock-screen) |
| `phone_list_apps` | Installed launchable apps, optionally filtered by `query` |
| `phone_open_app` | Launch by package or display name and wait for it, up to `timeout_ms` (default 8 s, max 10 s); `launched` reports whether it reached the foreground, `in_front` what is there instead or on top. `beside` opens it next to another app, `start_page` on its start page. See [Opening apps and links](#opening-apps-and-links) |
| `phone_open_url` | Open an `http(s)` URL (app schemes need `allow_deep_link: true`; `intent:`, `file:`, `content:` are refused). `wait_package` names the app the link should end in. See [Opening apps and links](#opening-apps-and-links) |
| `phone_share` | Hand a file or `text` to one `app` through Android's share. See [Sharing with an app](#sharing-with-an-app) |
| `phone_release` | Give up the screen when the task is done. See [One client at a time](#one-client-at-a-time) |
| `phone_notifications` | Notifications captured in real time, screen on or off, the newest first; `more` says how many `limit` cut off. A conversation posted again without a new message, or a notification posted again with the same words and time, keeps its `posted_at`; a running one, such as a download, is listed once, as it is now, where it began. Replyable ones carry a `reply_key`, the ones still in the shade a `notification_key` and the titles of their buttons (`actions`). `withheld: true` means that Android 15 or newer kept the text (login codes and some other messages) from DroidPod: read it in the app or the notification shade |
| `phone_reply_notification` | Answer through a notification's inline reply without opening the app; `operation_id`, `allow_duplicate` |
| `phone_notification_action` | `open` or `dismiss` a notification or press one of its buttons (`button`), without the notification shade; `operation_id`. See [Acting on a notification](#acting-on-a-notification) |
| `phone_read_list` | Collect the rows of a scrolling list in one call: read, scroll, merge, repeat. See [Reading a list](#reading-a-list) |
| `phone_get_pixels` | Sample RGB colors without a screenshot: `points` (up to 64) or a `region` grid with `step` / `max_samples` / `unique`. See [Split screen and windows](#split-screen-and-windows) |
| `phone_ocr` | On-device lightweight Latin/digit OCR (no network, no Hangul) of a `window` or `region`: returns `text`, `lines[]` with screen bounds and confidence (below 0.9: partly guessed) |
| `phone_lock` | Session lock on the screen or one `window`: `{"action":"acquire","window":...,"label":...,"ttl_ms":...}`, `"release"`, `"status"`. Blocks other clients' tools for that scope while held |
| `phone_update` | Update the DroidPod app itself to its latest release. Takes no arguments. See [updating DroidPod](#updating-droidpod) |
| `phone_script` | Run synchronous JavaScript on the phone in one call. See [Scripts](#scripts) |
| `phone_run_script` | Run a saved script by `name`, with `args` |
| `phone_scripts` | `list`, `get`, `save` or `delete` saved scripts |

On Android 10 and older, `phone_screenshot` uses the MediaProjection fallback the user enables in the
DroidPod app (see `screenshot_consent` in `phone_status`); Android 11+ uses the accessibility screenshot.

When the screen reports no input-focused node, `phone_type` and `phone_key` use the one focused editable
field on screen; with two, they ask for a `node_id` or a tap first.

`phone_key` with `{"key": "select_text", "text": "bold"}` selects one part of the text in the field that has the focus, as a
long press and two handles would, and answers `selected` (`method: "ime_select"`). The next input is for that part: a
button of the editor's toolbar, or `backspace`. `text` has to be in the field letter for letter (`no_match`), once, or
`index` says which one, from 0 (`ambiguous_text`). The tree does not show a selection. An editor that does not let itself
be told what to select answers `unsupported`. `undo` and `redo` press Ctrl+Z and Ctrl+Shift+Z: what one step takes back,
and whether there is one, is up to the app, so read the field afterwards.

`phone_key` needs the Android 13 IME connection for most keys. On Android 9–12 only two are available,
and each works on the field itself rather than through a keyboard: `enter` dispatches the field's
`ACTION_IME_ENTER` (Android 11+), so one call submits once and `repeat` is refused; `backspace` rewrites
the field's text without the selection, or without one code point before the cursor per press
(`repeat`), refusing password fields and ignoring hint text. `backspace` answers `sent_count` as the
number of code points it removed: when there is nothing before the cursor (the start of the text, an
empty field or one showing only its hint) it answers `sent` with `sent_count: 0` and writes nothing
back. A field with text whose cursor or selection it does not report, or reports outside its text,
answers `unknown_selection` and is not written to. After writing, `backspace` checks where the field
put the cursor; if it is not where the deletion ended, it moves it with `ACTION_SET_SELECTION` and
checks again. `caret_restored` is `false` when the text changed but the cursor could not be moved
back: the call is still `sent` (the text was deleted), so inspect the field before sending another
key rather than repeating the backspace. Just before either key is sent, the field is refreshed and
checked again; if it is gone, no longer focused or no longer the active window's field, now a
password or protected field, or the request ran out of time, the call is `not_sent` (`field_changed`,
`ime_password`, `blocked_app`, `protected_ui` or `deadline_exceeded`); for `backspace`, a text or
selection that changed in the meantime is also `not_sent` / `field_changed`, so a newer edit is never
overwritten. A field without an IME action answers `no_ime_action`: tap the app's own send, search or
done button instead. Every other key answers `unsupported` with the Android version it needs.

## Accessibility connection

`phone_status.accessibility_enabled` indicates a connected service. When false, `foreground_package`
can be stale. Screen tools still return `accessibility_disabled`, with `accessibility_configured: true`
if only the connection is missing. Check `phone_status.issues` or the script equivalent
`status().issues` before asking the owner to change settings.

| Issue | `accessibility_configured` | Owner action |
| --- | --- | --- |
| `accessibility_unbound` | `true` | Allow time for Android to reconnect. If it persists, switch DroidPod off and on in Accessibility settings, or restart the phone. |
| `accessibility_disabled` | `false` | Enable DroidPod under Accessibility if screen access is wanted. |
| `accessibility_unavailable` | omitted | DroidPod could not read the setting. Check it locally. |

The extra field is omitted while connected. The [local report](setup.md#connection-diagnostics)
keeps connection events and process exit history on the phone.

## Arguments and migration

If a previously valid call fails with `invalid_args`, check the named option
and refresh `tools/list`. Reconnect if your client caches tool definitions.
Request migration examples through `resources/read` with
`droidpod://guide` and `droidpod://script-api`. Clients without resource
support can use this section and the [script guide](../tsfunnel/guides/script-api.md#options-and-migration).

Use the `inputSchema` returned by `tools/list`. Omit optional properties for
defaults. For an argument-free call, replace `"arguments":null` with
`"arguments":{}` or omit `arguments`. Explicit
`null`, unknown options, incorrect types and out-of-range values fail with
`invalid_args` before dispatch. This includes nested selectors and crops.
Send only the fields for the chosen mode or action. A script's `args` must be
an object, and its contents may include any JSON values.

| Earlier call | Send now | Effect |
| --- | --- | --- |
| `phone_run_script {"name":"sync","timeout_ms":null}` | `{"name":"sync"}` | No script deadline |
| `phone_script {"code":"return args.x","args":null}` | `{"code":"return args.x","args":{"x":null}}` | Pass a null data value. Omit `args` for an empty object |
| `phone_screenshot {"max_width":2160,"crop":null}` | `{"max_width":1856}` | Full screen at the largest supported width |
| `phone_click {"target":{"text":"Next","index":null}}` | `{"target":{"text":"Next"}}` | Require an unambiguous match. Use `index:0` only to select the first match |
| `phone_scripts {"action":"list","name":null}` | `{"action":"list"}` | List saved scripts |
| `phone_read_list {"exact":false}` | `{}` | Use `exact` only with `stop_on_text` |
| `phone_click {"text":"Next","within":"##list"}` | `{"text":"Next","within":"#list"}` | Select inside the ID `list`. A second `#` is part of the ID |

Use visible text for selector labels. U+0085 and other whitespace alone fail
validation. In scripts, replace Maps and typed arrays with plain option
objects. When an intended selector or stop condition is `undefined`, fix the
missing value before retrying. Removing it can change what the step does.

Zero, false and empty strings retain their meanings. For example, `phone_type`
with `{"text":"","return_tree":false}` clears the field and skips the tree.
An empty clipboard write is valid. An empty query matches all entries.
Blank selector labels, empty reply messages and empty operation IDs fail.

| Options | Inclusive limits and defaults |
| --- | --- |
| `phone_get_tree` | `max_nodes` 10–300 (120; 200 for an app on the whole inner screen), `only_interactive` true, `format` compact |
| `phone_screenshot` | `max_width` 240–1856 (720; 1080 for the whole inner screen), `quality` 30–95 (75), `grid_step` 10–200 implies grid, `zoom` 1–16 |
| Coordinates and IDs | Nonnegative integer pixels within the chosen image or screen. Width, height and node IDs are positive. Android integers are at most 2147483647 |
| `phone_scroll` | `max_scrolls` 1–30 (8 with `until_text`, else 1). `exact` requires `until_text`. For coordinate swipes, `duration_ms` 50–3000 (300) |
| `phone_drag` | `hold_ms` 0–3000 (the phone's long-press time + 300, at least 500), `via` 1–100 points, `duration_ms` 50–5000 (500; with `via` about 1 ms for each pixel of the way, 500–3000; from the divider of a split screen 2000) |
| `phone_pinch` | `scale` 0.1–10 excluding 1, `duration_ms` 100–2000 (400) |
| `phone_key` | `repeat` 1–20 (1), only 1 for `select_all` and `select_text`. `text` and `index` only with `select_text`. No `window` with `dpad_center` |
| `phone_wait`, `phone_open_app`, `phone_open_url`, `phone_share` | `timeout_ms` 0–10000 (5000 for conditions, 8000 for foreground waits). Zero checks immediately. A URL timeout requires `wait_package` |
| `phone_share` | `text` 1–100000 characters. One of `file_id`, `saved_operation_id` and `text` |
| `phone_notifications`, `phone_files` list | `limit` 1–100 (30) and 1–50 (20), respectively. `package_filter` is part of the package name, case-sensitive |
| `phone_read_list` | `max_scrolls` 0–30 (10), `max_items` 1–500 (100). Zero scrolls reads the visible page. `exact` requires `stop_on_text` |

## The outcome contract

Every tool that changes something on the phone returns one of three outcomes:

| `outcome` | Meaning | What the agent should do |
| --- | --- | --- |
| `sent` | Delivered exactly once | Continue; the settled screen is attached |
| `not_sent` | Rejected before anything reached the phone; comes with `error_code`, `error` and often a `hint`. Without an `error_code` no input was needed (`phone_read_list` on one screen, `phone_scroll` with its `until_text` in view: `found: true`) | Fix the cause, then retry safely |
| `unknown` | May have been delivered (cancelled gesture, slow app, lost connection) | Inspect the screen or `phone_status.last_actions` first. Never resend blindly |

In one window, or on the whole screen, only one input runs at a time; a concurrent one gets `not_sent` / `busy` at once.
Inputs in different windows run beside each other, see [Split screen and windows](#split-screen-and-windows).

## Opening apps and links

`phone_open_app` and `phone_open_url` return the screen they led to, so neither `phone_wait` nor
`phone_get_tree` is needed after them. An open notification shade or quick settings, which could stay over the app,
is closed first (Android 12+). A browser that shows only its bars while a heavy page loads is waited for up to 5 seconds
(2.4 with `settle: "fast"`); if the page is still missing then, a `hint` says so.

`phone_open_app` returns before `timeout_ms` when the app cannot come up soon: Android asks for a permission
first, or another app has stayed in front for 2.5 seconds. `launched` is `false` then, and `in_front` names the
package in front, such as `com.google.android.permissioncontroller`. Answer the question on the attached screen
and go on; the app is behind it. A name that no app has answers `app_not_found`, with up to 8 `candidates` whose names begin
with the same four letters, as `Messaging` for `Messages`; none of them is opened.

**The page an app opens on:** an app that is open already comes back as it was left. If a link or a notification
opened it, Android may put the start page on top, as its icon does; `back` leads to the page then.
`start_page: true` closes its pages first and opens the start page; unsaved input there is lost.
`launched` is `false` when no new page came up in time, even if the app is in front (a `hint` says so): an app can
bring its old page back, as Android's Files does at times. `start_page` is refused with `beside` and while the app
shares the screen with another one (`invalid_args`), and for DroidPod itself (`protected_ui`), before anything is closed.

**Two apps side by side:** `{"app": "Maps", "beside": "Chrome"}` brings Chrome to the front and opens Maps in the
other half of the screen. `split: true` comes with `windows`: Maps, then Chrome, each with `id`, `slot`, `package`
and `bounds`. Pass the `package` as `window` to the other tools; a slot can hold another app later.

- `split: false` means that the two apps do not share the screen now: the phone refused, a permission prompt is in
  front (`in_front`), or an app opened no window. The attached screen and `launched` say what is there instead. After
  an answer to a prompt the two may well be side by side: look at the windows again.
- An app can show a page of another package, such as the search of the settings or a browser tab. It counts as that
  app, and `windows` names the package that is really there.
- If the two already share the screen, nothing is started and `app` gets the focus.
- An app that is on the screen already, alone or in one half, is not started again: it keeps its page, and the other
  app takes the other half. If both are missing, `beside` is opened first. An app that is open comes with the page it
  was left on, as without `beside`. Only in a screen that is shared already, one that a link, a share or a
  notification opened can come with its start page; the old page stays behind it, in a window of its own.
- Without `beside`, an app that is in one half already only gets the focus; the split stays.
- Android chooses the halves. A stock phone puts them one above the other when it is upright and next to each other
  when it is turned. A Galaxy Z Fold puts them next to each other on its unfolded screen, also when it is upright.
- To change the sizes, drag the divider with `phone_drag`, without `window`: `{"x1": 928, "y1": 1080, "x2": 1300, "y2": 1080,
  "duration_ms": 2000}` for apps next to each other; with one above the other change `y` instead. A quicker drag is a
  throw to Android, and the divider may stop elsewhere or stay. The windows list has its `bounds`. Dragged to the edge
  of the screen it ends the split: the app on that side goes, the other one fills the screen and keeps its page. Other
  touches on the divider answer `obscured`.
- An app in a pop-up window is moved by the handle on its upper edge, a small window of the system with its own `id` in
  the windows list: `phone_drag` with `window: {"id": …}` starts in it and may end anywhere on the screen. A click on the
  handle shows the buttons to close, minimize or enlarge the pop-up.
- Naming the same app twice is refused with `invalid_args`, a protected app on either side with `blocked_app`, and
  DroidPod itself with `protected_ui`, all before anything is started. A new pair is refused the same way while a
  protected app or DroidPod's own screen shares the screen with another app: it would take that one's place.
- The caller holds the whole screen until its next call names one of the windows. Then another client can work in the
  other one.

On a Samsung phone, an app or link opened while two apps share the screen can take one half (usually the right or
bottom one) instead of the whole screen. Its slot in `windows` tells. If it needs the whole screen, try
`phone_global_action` `home` first.

A link to an app often opens the browser first, which then hands over to the app. `phone_open_url` cannot
know that, and returns on the first screen that settles. Name the app the link should end in and the call
waits for it instead: `{"url": "https://open.kakao.com/o/…", "wait_package": "com.kakao.talk"}`. `launched`
then says whether that app came to the front within `timeout_ms` (default 8 s, max 10 s) and stayed there
while the screen settled. The wait ends as soon as it has. If `launched` is `false`, the attached screen shows
what came up instead.

- The app has to be one that `phone_list_apps` lists; any other package is refused with `app_not_found`.
- If the app is in front already and the link opens in another app first, the call waits for that app to take
  over. `launched` is `false` when it never does.
- Near the end of a script less time is left than that, and the wait is shorter.

## One client at a time

A client that uses the screen keeps it for 30 seconds after its last call (10 seconds if it only read the
screen), so that it can think between steps. Until then another client's screen tools answer `busy` with
`retry_after_ms`, which starts again with each call of the first. Notifications, `phone_status` and `phone_list_apps`
stay available to everyone.
A client that names a `window` keeps only that window, and gives up the whole screen if it held it from an earlier
call; `busy_scope` then says which one, and a call that names another window works at once. A call that needs the
whole screen answers `busy` until the other client pauses or releases its window; only `wake` does not wait, because
nobody can work on a dark screen. See [Split screen and windows](#split-screen-and-windows).

`phone_release` gives the screen up at once: call it after the last step of a task, not between steps. It
also takes down the control indicator (unless another client uses the phone), gives up the client's own
`phone_lock` locks and lets the display sleep again. Calls of other clients do not matter for it. It answers
`released: true`, or `released: false` with a `reason`: `not_held` (nothing to give up) or `in_flight` (another
call of the same client is still running, or an input on the phone, which goes on when its client hangs up). If
the phone does not answer, the call fails and the screen is free when the 30 seconds are over.

An agent that comes back after the 30 seconds may find another app in front. When another one has used the screen
since it looked last, its next click, text, key, scroll, drag, pinch or `back` is not sent: the answer is
`screen_used` with the screen as it is now; `phone_read_list`, which scrolls, answers the same. Nothing is held up
when each named another half by its slot (`left`, `right`). A `window` named by package is held up only if the other
one was in that app, one named by slot also when the other one named its window by package or id: that app can be in
the slot by now. For a `window` named by id DroidPod notices only another agent that used the same id: if one may
have worked in that app, look first.

One client means one pairing, or one MCP session of it: DroidPod gives each connection an `Mcp-Session-Id`, so
threads of a desktop app that was paired once are kept apart like clients that were paired separately, and `busy`
says "another agent on the same login". A client that opens a session for every call counts as one, and a session
that begins after the last call of another one goes on in its place, as after a lost connection, unless the other
one still has its event stream (`GET /mcp`) open. A `phone_lock` of the former session stays until `phone_lock`
`release` (same `window`) or its end. What the phone
keeps for a client is still shared by all on one login: a new `phone_screenshot` of one replaces the
`screenshot_id` of the other. Agents, chats or subagents that share a connection are one client: they are never
`busy` for each other, and one `phone_release` gives up everything both hold.

## Acting on a notification

`phone_notification_action` takes the `notification_key` of an item in `phone_notifications`. The key stands for
that notification saying what it said then: if it shows something else by now, nothing is sent and the answer is
`notification_changed`. The text of one that is `ongoing` or shows a progress bar may change.

Some apps draw a notification themselves, such as a running stopwatch, and give it neither title nor text. It is
listed with an empty `text` and `custom_view: true`, and its key and buttons work as usual. What it says is only in
the notification shade. Webhooks leave it out.

| `action` | Does | Needs the screen |
| --- | --- | --- |
| `open` | What a tap does: opens the app at that place. The notification goes if a tap would remove it | yes |
| `button` | Presses the button whose title is exactly `button`. Buttons that ask for text belong to `phone_reply_notification` | only if the button opens an app (always on Android 11 and older) |
| `dismiss` | Swipes it away. `ongoing` ones answer `not_dismissable`; one with `group_summary` takes its group along | no |

- What needs no screen works with the screen off or locked, and while another client uses the phone. What needs
  it takes the whole screen like `phone_open_app` (`busy` while another client has any part of it) and returns
  the settled tree.
- On a locked phone `open`, buttons that open an app and buttons that Android asks the PIN for answer
  `device_locked`. With the screen off or a lock screen without a PIN, call `wake` first.
- `dismissed` says whether it is gone. For a background button, `app_acknowledged` says whether the app
  updated or removed the notification within 2 s; many do neither.
- Buttons can pay, delete or call. Pass an `operation_id`, so that a retry gets the first result (with
  `duplicate_operation: true`) instead of a second press.
- Protected apps answer `blocked_app`, DroidPod's own notifications `protected_ui`.

## Split screen and windows

Use `window` to work on one window when several apps share the screen (for example two apps on a
Galaxy Z Fold6 in split view). It accepts a window id, a slot (`left`, `right`, `top`, `bottom`,
`top_left`, `top_right`, `bottom_left`, `bottom_right`, `full`, `floating`), a package name, or
`{id, slot, package}`. A three-app split is one half and two quarters, such as `left`, `top_right` and
`bottom_right`. It is accepted by `phone_get_tree`,
`phone_screenshot`, `phone_wait`, `phone_click`, `phone_type`, `phone_key`, `phone_scroll`, `phone_drag`, `phone_pinch`,
`phone_read_list`, `phone_get_pixels`, `phone_ocr`, `phone_script`, `phone_run_script`, `phone_lock` and `phone_global_action` `back`.
The other screen tools and actions, such as `home` and `phone_clipboard` `read`, act on the whole screen: they
answer `busy` while another client uses one of the windows.

- The tree, screenshot crop, pixel sampling and OCR cover only that window. A point or region outside the
  window answers `out_of_bounds`, and the hint says where the window is. `package`, `window_changed` and `app_changed` are about that window too,
  and `phone_wait` compares its `package` with that window's app. Without `window`, `package` is the app in front: an app
  that only shows a window beside or over it, such as a ringing timer, does not count, and a `hint` says how to wait for
  something in its `window`: `{"window":"com.example.clock","clickable":true}`.
- While an app shows a dialog or a menu, Android lists that window instead of the app's own. In a split
  screen the slot of that half or quarter then means the dialog, and the answer's `window` keeps the slot
  you asked for. Its id, its package and `floating` name it too. An app in a pop-up window over that half is only
  `floating`.
- An app that is open in two parts of a split screen needs its slot or window id; its package name alone
  answers `ambiguous_window`. The same goes for an app that shows two panes of its own side by side, such as a list
  and a chat: two app windows of one package without a divider. Without `window` the tree has the pane used last.
- While an app changes from one screen to the next, its half can be without a window for a moment. A call with a slot or
  a package looks up to 0.8 s for the next one before it answers `window_not_found`; `phone_wait` until `timeout_ms`, or
  for a second when it only waits for something to go. A window `id` that is gone is reported at once: no other window
  ever gets it. When no app's window is listed at all, the `hint` says what to do: close the notification shade
  (`shade_open: true`) or another panel of Android's, open the lock screen, or `phone_wait` on a phone that was just woken, folded or turned.
- Android sends `back` to the app touched last, whoever touched it: you, another client or the user. With `window`,
  DroidPod gives the focus to that app first. If the app does not get it, or shows something else than in your last answer
  (`error_code: "other_app"`), nothing is sent. If someone touches another app in the same moment, the outcome is `unknown`: look at
  both before you try again. With the keyboard open, also in the other app, `back` may only close the keyboard; when it
  closed the one of the app that got the back, `hint` says so. On an app's first page it leaves the app and ends the
  split; `windows` shows what is there then.
- An input that closes the window it named is still `sent`, with `window_gone: true`. `screen` is then the
  window the same app shows in that place; if there is none, the answer has `windows` instead. When the halves change
  places during the input, `screen` stays with the window the input went to. It never shows a window that stood beside
  it, nor one that another client works in.
- Bounds, points and regions, in replies and in calls, are screen pixels, also with `window`. In a call,
  `coord_space: "window"` counts from the corner of the named window instead. A `phone_screenshot` of a window says which `window` to pass with
  its image coordinates.
- Coordinates count for the screen they were read from. DroidPod remembers for each client the size and rotation
  of the last screen it was given (a tree, a picture or a list of windows). When the phone was folded, unfolded
  or turned since, a call with plain coordinates does nothing and answers `stale_screenshot` with the screen as
  it is now: a click, swipe, drag or pinch, and also a region for OCR or pixels or a crop. The next try is taken
  as meant for that screen; `return_tree: false` leaves the screen out, so then look first. Turning there and
  back and the keyboard do not count. Right after a turn an answer takes up to a second longer, until
  Android has laid out the new screen.
- The same answer comes where another app lies at the point now than in the last answer, or the same window has
  moved: the halves of a split changed places, a call came in, another client opened something. What your own
  input opens within 3 seconds after an answer without a screen is no such change, and with `coord_space: "window"` and a `window` named by its
  id or package only its size counts.
- A tap with coordinates presses a key of the on-screen keyboard only when the last answer said `ime_visible=true`, or
  the picture they count from was taken with the keyboard open. Otherwise it answers `obscured` with the screen as it is now.
  Such a tap must not name an app's `window`: there the point means what the window shows and answers `obscured`, or
  `out_of_bounds` when the key lies below the other half. Without `window` it needs the whole screen, so it is `busy` while
  another client works; `phone_key` with `window` presses enter, backspace and the arrows then.
  In a script started with `window` every step names it: tap the key outside the script, or start the script without `window`.
- An app window that lies over another one of the same app, such as the open list of a web page's
  drop-down, is not part of the tree below it. A `note:` under the `windows:` line then gives its id for
  `window:{"id":N}`. The other way round, a popup that takes all touches hides its app's window from Android's list; if it
  has nothing to press, a note says so.
- Every window keeps its own tree generation, so node IDs from one window stay valid while another
  window is read or used. Two clients in different windows hold separate input leases and act at the
  same time; Android itself cannot run two gestures at once, so the phone queues gestures in order and
  answers `busy` if a gesture cannot start within about 2.5 s. With several app windows open, button
  presses, scrolls and text sent as accessibility actions join the same queue (for up to about 1.5 s),
  because Android moves the focus for them. Inputs in the same scope still answer `busy` at once.
  If the phone is folded or turned, or the window moves, before a queued gesture had its turn, nothing is
  sent: `stale_screenshot` for coordinates, `stale_node` for a node, `window_not_found` if the window closed.
- `phone_type` with a `window` types into the field that has the focus in that window (or the `target` or
  `node_id` in it), also while the keyboard belongs to another window. The text goes to the field itself. A
  field that only takes text from the keyboard gets the keyboard moved to its window first; the other client's
  actions wait meanwhile. When that fails, or the same app is open in two windows side by side, the answer is
  `not_sent` (`set_text_failed`, `ime_changed`, `ime_text_unavailable` or `busy`). Two agents typing at once make
  the keyboard jump between the windows; their texts do not mix.
- `phone_key` with a `window` sends its keys to the field that has the focus in that window, and brings the
  keyboard there in the same way. It never falls back to another window: without such a field the answer is
  `no_focused_field`. `dpad_center` takes no `window`. The other d-pad keys move the
  focus of an app outside a text field only without `window`, on the whole screen.
- `phone_status.locks` (and `phone_lock` `status`) lists active leases and session locks with their
  `scope` (`screen` or `window ...`), `owner`, `mine`, `in_flight`, `expires_in_ms` and `label`. Your own lease has no
  `expires_in_ms`, there and in `screen_lease`: each of your calls renews it.
- `phone_get_pixels` returns `{"mode":"points","colors":[{"x","y","hex","r","g","b","a",...}]}`
  or a grid `{"mode":"grid","region":[l,t,r,b],"step","cols","rows","samples":["#RRGGBB",...]}`
  whose `step` is raised until the grid fits `max_samples`; samples lie at cell centers (`x + col*step + step/2`)
  (with `unique:true`, `colors:[{hex,count}]`). `phone_ocr` returns
  `{"engine":"lightweight_latin_v2","languages":["latin"],"text","lines":[{"text","bounds","confidence"}],"confidence","region"}`.
  Words more than a letter's width apart, such as two buttons, are separate `lines` with their own `bounds`;
  `text` has them on one line. A line's `confidence` is about the share of its words that are right: from 0.95 on
  nearly all are, below 0.9 letters were guessed, near 0 it is an icon or a script it does not read (Hangul), and
  `?` stands for a sign it could not name. It decides `l`, `I` and `1`, or `O` and `0`, by the characters beside
  them; where these decide nothing, as in a code (`0Il1`) or in `AI`, the confidence is low. Text with capitals lower than about 9 pixels is often guessed: zoom in first. A word
  such as `sos`, whose letters look the same as capitals, can come back as `SOS` when it stands alone.
  OCR regions are limited to 4,008,960 pixels, the whole unfolded screen of a Fold6.
  `truncated: true` means that a very busy region held more than it reads at once (300 lines); read a smaller one.
  Both answer `screenshot_failed` when the phone was folded or the window moved while the picture was taken.
- With the screen off, or when it goes off during the capture, `phone_screenshot`, `phone_get_pixels` and `phone_ocr`
  answer `screen_off` instead of a black picture. `wake` first. The always-on display counts as off. In the first
  second after the screen came on they wait until that second is over, because the display still fades in.
- Android refuses screen captures that follow each other too closely. DroidPod waits as long as the phone
  needs, so `phone_screenshot`, `phone_get_pixels` and `phone_ocr` in quick succession take longer instead of
  failing. The Sensitive App Guard is checked again after such a wait.
  Protected apps and the Sensitive App Guard block both just as they block screenshots. A thin bar of a
  protected app over another app (such as Samsung Wallet's quick launch bar) does not: it is black in the
  picture, and only a touch on it or a call that names its window answers `blocked_app`.
- `phone_lock` `acquire` reserves the whole screen (no `window`) or one window for the calling client
  until `release`, `ttl_ms` (1000–600000, default 120000) expiry, or the client is revoked. The same
  client renews its own lock; with another `label` the answer has `renewed: true` and the `previous_label`, a sign that
  another agent on the same connection holds it. Other clients' screen tools in a conflicting scope answer `busy`; a
  whole-screen lease conflicts with any window and vice versa. A window lock gives up the client's own idle
  lease on the whole screen. A window that is not there cannot be locked, and a call that names one holds
  nothing afterwards (`window_not_found`, `ambiguous_window`). With the screen off Android does not tell what is in
  the windows: the answer is `screen_off` then, not that the window is gone, and nothing is locked or held either. A
  `phone_script` still starts there beside other clients when all of them name their windows by package.
- A window is held under all its names: when one client locked `right`, its id and its package are `busy`
  for others too. A menu, dialog or popup belongs to the part of the screen its app is in; an app in a
  pop-up window of its own is a part by itself. When clients use
  different names, the phone compares them; a window held by another client that the phone cannot find
  counts as the same one, unless its half or quarter of the screen is gone because one app took it over or
  the split was turned or divided differently, or another app fills the place after the screen changed its size.
  While another app fills the screen, a lock on a half or quarter that is gone does not stop calls for the whole screen.
- When several clients work, name the window by its package. A slot is only a place: after another client opened
  something there, it holds another app.
- A `phone_lock` that conflicts with a lock of the same client says so and names the lock to release first.
  `release` of a scope that is not held answers `released: false`. `your_locks` names the locks you still hold.
- Answering a notification, saving a file and writing the clipboard run beside the inputs of other clients.

## The screen tree

```
screen: package=com.android.settings screen_on=true is_locked=false ime_visible=false truncated=false nodes=12
windows: system com.android.systemui [0,0,1080,91] | app full id=53 com.android.settings "Settings" [0,0,1080,2400] active
[7001] LinearLayout "Search settings" #search_action_bar click [41,112,1039,297]
[7002] ScrollView #main_content_scrollable_container scroll (more below) [0,318,1080,2318]
[7004] LinearLayout "Network & internet | Mobile, Wi-Fi, hotspot" click [0,568,1080,766]
```

- One line per node: `[node_id] Class "text" desc="…" hint="…" state="…" value=50/0..200 error="…" #res_id flags [left,top,right,bottom]`.
  Labels inside a clickable row are folded into the row (`a | b`). The name of a group, list or tab bar and the tooltip
  of a button without words count as its text. A filled input field and a drop-down of a web page keep their `hint`, which
  tells those of a form apart, unless their text or `desc` says the same.
- `scroll (more below)` (JSON: `more_below: true`) says that the area can be scrolled down to more; of several areas the
  three largest say so. It is left out when that is not sure, as for one or two last things of a web page.
- `value` is where a slider or progress bar stands, with its least and greatest value (a browser can go on telling the old
  one of a web page's slider after a click or drag: the number beside it or a screenshot shows the new one); `state` is what a control
  says about itself ("25%", "Turbo is charging"), left out when the label or a flag already says it, and whether it is
  "partially checked", "collapsed", "expanded" or "required" (mostly web pages, with a recent web engine); `error`
  is the message of a field the app rejected. In JSON and `find()` they are `state`, `value` (a number) with
  `value_min` and `value_max`, and `error`, only when there is one. A password shows neither its value nor its range. A change of
  these alone keeps the `node_id` valid.
- Long texts are cut and end in `…`: 200 characters per line, 300 in JSON (with the whole length as
  `text_length` / `desc_length`). To read one in full, use `readField` or `find` in a script with
  `max_chars`, see [Scripts](#scripts). Android itself hands over only the first 100,000 characters of a text,
  and 10,000 of a field in a web page. `text_may_be_cut:true` (`desc_…`, `value_…`) marks one that is
  this long: its end may be missing, and `readField` logs that.
- `phone_click`, `phone_type`, `phone_scroll`, `phone_drag`, `phone_pinch`, `phone_key`, `phone_open_app`, `phone_open_url`, `phone_share` and `phone_global_action` (except `wake` and `lock`)
  wait for the screen to settle and return the new tree with `window_changed` / `app_changed`
  (`return_tree:false` skips both unless a click requests a screenshot or an explicit `settle` is given), so there is no need to call `phone_get_tree` after them.
  When a `submit` in a web page was sent with `return_tree:false`, the next `phone_get_tree` waits for the page that it leads to (2.5 s after the
  submit at the most, and not when the browser loads nothing), and a `hint` says if that is still on its way.
  When the on-screen keyboard is opening they also wait for it, and for an app or a web page that shows nothing yet, up to
  2.5 s (1.2 s with `settle:"fast"`). In a browser whose page went away while the next one loads, they wait up to 5 s more (2.4 s with
  `settle:"fast"`), and a `hint` says so when that page is still missing. A page can still be loading more after that: `phone_wait` for what it should show.
- Screen tools (`phone_get_tree`, `phone_wait`, `phone_click`, `phone_type`, `phone_scroll`, `phone_drag`, `phone_pinch`,
  `phone_key`, `phone_global_action`, `phone_notification_action`,
  `phone_open_app`, `phone_open_url`, `phone_share`, `phone_read_list`) accept `settle`: `"normal"` (default — settles on quiet
  or once structural layout stabilizes during continuous content-only updates such as timers or spinners),
  `"fast"` (shorter settle, skips blocking cursor glide, ignores content-only churn), or `"none"` (no settle wait).
  With `"normal"`, a tap after which no window has reported a change gets up to 0.5 s, since maps and canvases wait for a second tap first.
  Combining `return_tree:false` with an explicit `settle:"fast"` settles intermediate transitions without
  building or returning a tree. With apps side by side, a call that names a `window`, `node_id` or selector waits for
  that window and what opens over it; what moves in the apps beside it is ignored.
- A `node_id` embeds the generation of the tree it came from and is valid for the latest tree, and for the three
  before it, whoever read them, while the window stays the same, until your next input or one to that window or the whole screen. An older
  id, a node that left the active window, or a recycled list row fails with `not_sent` / `stale_node` plus a
  fresh tree. `phone_click` and `phone_type` scroll a web page back to a node that has only moved out of view (`scrolled_into_view: true`). A script's read-only `find()` on such an unchanged screen adds to the latest tree instead of replacing it.
- A screen with more lines than `max_nodes` gives a cut tree: `omitted: N` and a `note` on how to get the rest. What
  a scrolling area hides (`offscreen`) goes first, then plain text, from the bottom up; input fields and controls stay longest.
- The largest canvas, map, game or video without a description that takes up more than a sixth of the window gets a line that
  ends in `(a picture: phone_screenshot shows it)`. So does a photo, or a view that an app draws itself, that fills more
  than half of it and has no words on it. An empty area of an app gets none; up to three large ones of a web page in Chrome or
  Samsung Internet end in `(nothing to read in it: phone_screenshot shows what is there; if that is text, reload the page)`, since the browser may have left a text out. JSON has the nodes without these remarks.
- With the screen off the tree is empty (`error: "screen_off"`) or that of a system bar, and a `note` says to `wake` first
  and why it is dark: reads and waits do not put off the owner's screen timeout, only inputs do.
- `owner_only: true` marks DroidPod's own window, such as its question whether a shared file may go to the inbox. Only the
  user can tap there, and a `note` says so.
- `format: "json"` gives one object per node: `{node_id, class, text, desc, hint, res_id, flags…, enabled, bounds}`. `node_id` and `class` match what `find()`, `candidates[]`, and `match` report (merged `phone_read_list` items report `class` without `node_id`, and `bounds` only when nothing was scrolled, since rows come from multiple scrolled screens). Key differences between `phone_get_tree({format: "json"})` / `read()` and `find()`:

  | Field | `read()` / `format: "json"` | `find()` |
  | --- | --- | --- |
  | `enabled` | Always boolean | Always boolean |
  | `checked` | Boolean on checkable nodes only (omitted otherwise and while partially checked) | Also on a node in a clickable row: that of the row, or of the only control in it that can be checked, such as the radio button beside a label |
  | `editable` | Included only when `true` | Always boolean |
  | `clickable` | Node's own flag, included only when `true` | Effective (node or clickable ancestor), always boolean |
  | `text` | Folds non-interactive labels inside a clickable row (`"a \| b"`); omitted when empty; at most 300 characters | Each node's own unfolded text (always present, `""` when empty); at most 500 characters, or `max_chars`. For a button or row without a text of its own, `label` is the folded one |

  Because `read()` folds row labels while `find()` reports each node's own unfolded `text`/`desc`, compare a `find()` match against a single node's own label rather than the merged row string. When returning a large `read()` result from a script, project only the fields you need so it does not exceed the script export cap (`result_truncated: true`, `result: null`).
- Hint text is reported as `hint`, never as content.
- Short messages (toasts, such as "Upload failed") are in no tree. They come as
  `messages: [{package, text}]` in the result of the input they followed, or of the client's next input,
  `phone_get_tree` or `phone_wait`, each once and within 30 s of an input. With `window`, only those of the app
  in that window. A snackbar is an ordinary node. If a message is expected and none is reported, an app may
  have drawn its own: use `return_screenshot: true`. Those of protected apps are not reported, and no
  screenshot is taken while one may still be visible (`blocked_notification`, about 5 seconds).
- The notification of a protected app is not in the tree at all, buttons included, and no input reaches it:
  a tap or swipe there, by coordinates too, answers `not_sent` / `blocked_notification`. So does "Clear all"
  while it would dismiss one. The other notifications work as usual. Until Android has connected the
  notification listener (`notification_listener_unbound` in `phone_status.issues`, usually a second or two
  after a start), that goes for every notification DroidPod cannot tell from a protected app's.
- If an allowed input lands in a protected app (a tap on its launcher icon, a link), the input is still
  `sent`, but the screen comes back empty with `error=blocked_app`.

## Image coordinates

For a target missing from the tree, call `phone_screenshot` with `{"grid":true}`. The lines are drawn
only on the returned JPEG. Read X along the top and Y along the left, starting at zero. The response
includes `grid_step` in image pixels. For example, a target at (150, 400) in the JPEG takes
`phone_click` with `{"x":150,"y":400,"coord_space":"screenshot"}`. Use the labels even if your viewer
resizes the image. A plain screenshot (the default) also accepts image coordinates.

Each image has a new `screenshot_id`. Pass it alongside `coord_space:"screenshot"` in `phone_click`,
in `phone_scroll` for both swipe endpoints, in `phone_drag` and `phone_pinch`, at the top level for a centered zoom, or inside the next `crop`. This rejects an older image
with `stale_screenshot` even if the new image has the same dimensions. Omitting the ID uses this
client's latest mapping. Omitting both fields uses physical screen pixels.

### AMOLED black screen

On Android 13 and later the owner can cover the phone in black while agents work: **Settings → Display → AMOLED black
screen → Start**. A dim label names the agent in control or says that the phone is on standby. It takes a new place every
30 seconds, and nothing else is drawn. A double tap uncovers the phone. Volume Down twice within 0.4 seconds uncovers it
and pauses remote access, even if that shortcut is off in the settings. A phone call, an alarm and a timer uncover it like
a double tap, so that whoever holds it can answer; so does one that an agent starts. Screen-off, locking, **Pause**, revoking all
clients, a protected app on the screen and a stop of DroidPod end it too, and only the owner can start it again: no tool
starts or ends it. The phone goes back to the screen DroidPod was opened from, so to have a split screen under it, open
DroidPod full screen from there and not from the home screen. If its page stays in front all the same, where every agent is
refused, the black screen ends after about three seconds with a message. The phone stays unlocked, and a touch at the exact start point of an agent's gesture can reach the app
during that gesture.

Agents work as on an uncovered phone. `screen_on` stays true, and `phone_status` and every tree say with `black_screen`
that the phone is covered. The black screen is in no tree and no list of windows. Android needs a moment to let a gesture
through. If the screen changes meanwhile, the answer is `gesture_rejected` with `not_sent`.

DroidPod never lifts the black for a picture. On Android 14 and later `phone_screenshot`, `return_screenshot`, `phone_ocr`
and `phone_get_pixels` put the screen together from its windows, in the usual size and coordinates, split screens, the
keyboard and the system bars included. The wallpaper is missing, and each of these answers says so with `black_screen`, a picture in its `note`. `left_black` gives the area for which Android hands out
no window, such as the app behind a dialog; it is black in the picture and not on the phone. If no app hands out its window
in time, the answer is `screenshot_timeout`: name one with `window`, or use `phone_get_tree`. On Android 13 captures are
`unsupported` while the phone is covered.

The official app and its Fold6 edition can be on the phone together. A client of the one is told nothing in `phone_status`
of the other's black screen, but no touch gets through it: gestures answer `obscured` with `not_sent`, and pictures come
from behind it as above.

From Android 15 on the black also holds while the phone turns or folds. On Android 13 and 14 the apps can show for one frame then.

### Zoom around a point

For a small target near (150, 400) in the latest image, call `phone_screenshot` with
`{"center_x":150,"center_y":400,"zoom":3,"coord_space":"screenshot","screenshot_id":"source-id","grid":true}`.
Replace `source-id` with the ID of the image you inspected. The three fields `center_x`, `center_y`
and `zoom` go together. The factor (1–16, including fractions) divides the source region's width
and height. The default source is the full screen in physical pixels or, with `window`, that window. With
`coord_space:"screenshot"` the source is the last JPEG, even if it was already zoomed. Near edges the region shifts to fit.
Check the actual target position in the new JPEG before clicking. Its `crop` reports screen pixels.

### Capture after a click, drag or pinch

On Android 11+, add `return_screenshot:true` to `phone_click`, `phone_drag` or `phone_pinch` to get a fresh, unmarked
JPEG of the full screen, or of the `window` the call names, at the default width after a delivered input. If the input
closed that window (`window_gone`), the picture shows what its app has there now, which `window` then names, or else the
full screen; what another client works in is not shown (`screenshot_error`), also when it has opened that in the slot
the call names. By default the tree also returns. For visual-only navigation use, for example,
`{"x":150,"y":400,"coord_space":"screenshot","screenshot_id":"source-id","return_screenshot":true,"return_tree":false}`.
The action waits for settling, after a drag or pinch at least 0.7 s from when the fingers lift (not with
`settle:"none"`), after a click as well with the normal `settle`, but a game or map may still be animating: take a new `phone_screenshot` before aiming at something small. The response includes the image
and a `screenshot` object with dimensions and a fresh `screenshot_id`. Use that new ID for the next
image action. Send actions sequentially. Scripts cannot request images.

The optional capture uses the same screen lease and protections as `phone_screenshot`. With
`not_sent` or `unknown` no follow-up capture runs. If a delivered input is followed by a blocked
or failed capture, the input retains `outcome:"sent"` and returns `screenshot_error` without an
image. An unsupported Android version also follows this rule. Never repeat the input to recover
a missing image.

### Zoom into a rectangle

Use `crop` without the center or zoom fields. In this example, replace `full-id` with the ID of a
540 × 1200 screenshot and `zoom-id` with the ID returned by step 1.

1. Call `phone_screenshot` with
   `{"crop":{"x":300,"y":520,"width":80,"height":80,"coord_space":"screenshot","screenshot_id":"full-id"},"max_width":600,"grid_step":10}`.
   On a 1080 × 2400 phone this captures a fresh 160 × 160 region starting at screen (600, 1040).
2. Inspect the new 600 × 600 image. If the target is at its center, call
   `phone_click` with `{"x":300,"y":300,"coord_space":"screenshot","screenshot_id":"zoom-id"}`. The phone taps (680, 1120).
   Do not add the crop offset yourself.

`grid_step` accepts integers from 10 to 200 in returned image pixels and enables the grid.
Combining it with `grid:false` is invalid. With `grid:true` alone the spacing is automatic.
Dense grids label only major lines.

`crop` takes a top-left corner and positive dimensions inside the screen or the named `window`. Its
`coord_space` defaults to `screen`; `window` counts from the corner of the named window. Use `screenshot` to select part of the previous JPEG, including a previous crop.
The response always describes the actual crop in screen pixels. Each crop scales proportionally to
`max_width` (default 720, allowed range 240–1856), with a height limit of 2400 pixels. Omit `crop`
to return to the full screen.

Each client keeps its own latest screenshot geometry (never pixels); a capture by another client does
not overwrite it. A change in screen size, orientation (including 180° flips), foreground app, or
active window or its place (a split divider that was moved) causes `stale_screenshot`, and protected screens clear cached captures. Retake the
screenshot after visual changes within the same window.

### Keeping a capture on the phone

`phone_screenshot` stays a read (`phone:read`). Every successful capture also returns a `file_id` in the
JSON text block next to `screenshot_id`, and the same is true for the `screenshot` object attached by
`return_screenshot: true` on `phone_click`, `phone_drag` or `phone_pinch`. The `file_id` refers to the
exact JPEG bytes that call delivers (grid, zoom and crop included); it stays usable after the screen has
changed, while `screenshot_id` remains the coordinate mapping and is replaced by the next capture.

- `file_id` is a random capability token bound to the calling client, with `file_id_ttl_seconds` (300).
  Expiry counts from capture on the phone's monotonic clock.
- The JPEG bytes are kept in the app's memory only, never on disk. The store is bounded: at most 8 files
  and 8 MB per client, and 32 MB across all clients; the least recently used entry is evicted first.
- Issuing is best effort: if the handle cannot be kept, the screenshot still succeeds and simply has no
  `file_id`. Captures that fail the geometry, pixel or context checks never get one.
- Handles are dropped with the cached screenshot geometry: pause, screen off, the client is revoked,
  detection of a protected app while the guard is on, a change to the protected-app list, and service
  teardown or an app restart.

### File transfers (`phone_files`, `POST /files`, `GET /files/{id}`)

`phone_files` (`phone:control`, no screen lease) transfers validated files in both directions without exposing arbitrary filesystem paths:

- **`copy`** saves a short-lived, client-bound `file_id` (from `phone_screenshot`, `return_screenshot`, or `POST /files`) to `gallery` (`Pictures/DroidPod`, JPEG/PNG/WebP only) or `downloads` (`Download/DroidPod`, images plus PDF, TXT, CSV). Optional `filename` overrides the default name; optional `operation_id` adds client-scoped retry idempotency in addition to per-handle deduplication. A saved copy that was deleted or put in the trash on the phone is written again.
  ```json
  {"action": "copy", "source": "<file_id>", "destination": "gallery", "filename": "cover.png"}
  ```
- File names and file `operation_id` values allow up to 128 Unicode code points. Use the exact MIME type listed in the schema, for example `image/jpeg`.
- **`write`** saves a small file (<= 700 KiB raw) inline as Base64 in one MCP call, with required `operation_id` for idempotent retries and optional lowercase hex `sha256` verification. Never overwrites existing files.
  ```json
  {"action": "write", "filename": "openchat-cover.png", "mime_type": "image/png", "destination": "gallery", "operation_id": "cover-001", "data_base64": "<base64>"}
  ```
- **`POST /files`** (OAuth Bearer with `phone:control`) accepts raw binary or `multipart/form-data` (`file` field) uploads up to **8 MiB** (`X-Filename` / `X-Sha256` headers or query params) and returns a 5-minute client-bound `file_id` to pass to `phone_files` `copy` (avoiding Base64 in LLM tool calls).
- **`list`** lists files in `location: "inbox"` (default — files the phone owner explicitly confirmed through Android's Share → **DroidPod Inbox** menu, retained 24 hours) or `location: "handles"` (this client's active 5-minute handles), with optional `query` and `limit` (1–50, default 20).
- **`get`** fetches an `inbox_...` file or this client's `file_...` handle. Default `encoding: "base64"` returns inline Base64 for files <= 700 KiB (larger files return `file_too_large` with `download_path: "/files/<id>"`); `encoding: "metadata"` returns metadata and `download_path` without bytes.
- **`GET /files/{id}`** (OAuth Bearer with `phone:control`) streams raw binary bytes up to **8 MiB** for an owner-confirmed `inbox_...` file or a `file_...` handle belonging to the calling client, with `X-Sha256`, `Content-Disposition: attachment`, `X-Content-Type-Options: nosniff`, and `Cache-Control: no-store`. A screenshot handle answers HTTP `503` with `app_slow` while an app on the screen does not say who it is: ask again in a moment.

Success on `copy` / `write` is `outcome: "sent"` with storage facts:

```json
{"outcome":"sent","destination":"gallery","file_name":"droidpod-20261218-223638.jpg","path":"Pictures/DroidPod/droidpod-20261218-223638.jpg","uri":"content://media/external/images/media/51","mime_type":"image/jpeg","size_bytes":33799,"verified":true,"published":true}
```

When MediaStore renames a file because the name is already taken, `file_name` and `path` report the name it actually stored (`DISPLAY_NAME`). Repeating a `write` or `copy` (both uploaded and screenshot handles) with the same client and `operation_id` and identical request returns the cached result with `replayed: true` without writing a second file—even after an uploaded/screenshot handle's 5-minute TTL has elapsed; reusing an `operation_id` for a different request returns `operation_id_conflict`. The operation log holds the 256 most recent `operation_id` entries in memory for the lifetime of the app process. A failed write leaves nothing in shared storage (on Android 9 the partial file and any inserted row are deleted) and can be retried.

| Situation | `error_code` | What the caller does |
| --- | --- | --- |
| No usable handle for this client: never existed, expired, evicted, cleared, or issued to another client | `file_id_not_found` | List inbox files again or take a fresh screenshot / `POST /files` upload |
| Inline `write` / `get` exceeds 700 KiB, or HTTP `/files` exceeds 8 MiB | `file_too_large` (or HTTP `413` if a Base64 `/mcp` request exceeds the 1 MiB body limit) | Use `POST /files` + `phone_files copy` (up to 8 MiB) or `GET /files/{id}` for downloads |
| Disallowed MIME type or content magic bytes do not match declared `mime_type` | `invalid_file_type` | Supply an allowed type whose bytes match (`gallery`: JPEG/PNG/WebP; `downloads`: also PDF/TXT/CSV) |
| Provided `sha256` does not match decoded bytes | `checksum_mismatch` | Recompute lowercase hex SHA-256 of the raw file bytes and retry |
| Reused `operation_id` with different file/destination/name | `operation_id_conflict` | Choose a fresh `operation_id` for each distinct write |
| Unknown `destination`/`action`, bad filename, cross-action keys | `invalid_args` | Fix the call; tsfunnel rejects it before it reaches the phone |
| Token has only `phone:read` | `insufficient_scope` | Existing scope gate; never sent to the phone |
| Android 9 and older without the storage permission | `storage_permission_required` | Owner grants the permission once, then retry |
| MediaStore or the phone refused the write | `gallery_failed` / `save_failed` | Retry; check free storage if it keeps failing |

Writing to shared storage and reading inbox files require `phone:control`. On Android 10 and newer the app owns the MediaStore entry it writes and needs no extra storage permission. On Android 9 and older writing to `gallery` or `downloads` requires the storage permission granted in Settings → Apps → DroidPod → Permissions. Reading files from the phone never uses broad storage permissions: only files the phone owner explicitly confirms on DroidPod's Share Inbox screen (or handles already issued to the calling client) are accessible.

### Sharing with an app

`phone_share` does what the share button of another app does: it hands one file or text to `app` (a package, a
display name, or a name from Android's Share menu, such as Bluetooth) and returns the screen on which that app takes
it, with `launched` and `in_front` as in `phone_open_app`. Nobody has received anything yet. Pick the chat or the
note and send it there with the usual tools.

```json
{"app": "KakaoTalk", "file_id": "<file_id>"}
{"app": "Samsung Notes", "saved_operation_id": "report-001"}
{"app": "Messages", "text": "Running ten minutes late"}
```

- `file_id` is this client's own upload (`POST /files`) or screenshot. It is saved to `Pictures/DroidPod`
  (images) or `Download/DroidPod` first, as `phone_files` `copy` does, and stays there. The answer has its
  `file_name` and `path`. If the same handle was shared or copied before, under whatever name, that file is used and
  nothing is saved again.
- `saved_operation_id` is the `operation_id` of an earlier `phone_files` `write` or `copy` of this client,
  remembered until DroidPod restarts.
- An app that does not take this type answers `no_handler`, an unknown one `app_not_found`. Both name up to 8 apps
  that do take it in `candidates` (`name`, `package`), never a protected one, and `candidates_total` when there are
  more. A file that was deleted on the phone, or belongs to another client, answers `file_id_not_found`. Inbox files
  cannot be shared.
- If the app offers several places for it, Android asks which one to use. The call then returns with that question on
  screen (`in_front`). The name of one place in the Share menu as `app` leads straight there.
- An open notification shade is closed first, as by `phone_open_app`.
- The phone has to be on and unlocked: `phone_share` does not turn the screen on (`screen_off`) or open a lock
  screen, even one without a PIN (`device_locked`). Call `phone_global_action` `wake` first.
- Protected apps (`blocked_app`) and DroidPod itself (`protected_ui`) are refused before anything is saved.
  There is no way to pass an address, a component or an extra.

## Editors missing from the tree

On Android 13+, tap the intended field and check the visible keyboard and app. If the tree exposes
no editable field, try `phone_type` with `{"text":"你好","ime_fallback":true}`. This also works as
`type("你好", {ime_fallback:true})` in scripts. Explicit targets never fall through. A visible editable
candidate (unless the keyboard is in an editor of a web page), an ambiguous window or a missing session keeps the
usual `no_focused_field` result.

Code editors and formula fields of web pages often draw their text themselves. Such an editor can be missing while
the tree shows other fields, for example the browser's address bar. Click the place in it and use `at_cursor:true`:
the text goes to the cursor, whatever the editor holds. `value_matches: false` with `outcome: "sent"` then means that
the editor put in something of its own, such as a closing bracket: take a screenshot, and do not type it again.
Some of these pages have a field without a place on the screen that only catches keys. Name it with `node_id` or
`target`, and the text is typed by the keyboard (`method: "ime_insert"`) instead of being set, which the page would
not notice. `value_matches` is `null` when the page has taken the text out of that field again.

- `method: "ime_direct"` requires one active, input-focused app window matching the keyboard's editor.
  Another app window, such as the other half of a split screen, is allowed only when its app can be
  read, differs from the editor's and is not protected, and the window is neither active nor focused.
  It accepts ordinary text editors only. It rejects passwords and requires a text argument.
  To submit an existing draft without editing, inspect the draft and tap the app's action button.
- An editor that already holds text is not overwritten, because nobody has seen all of that text: it can be page 2
  of a note. Without `append:true` the answer is then `replace_unsupported` and nothing is typed. If all of it may
  go, clear the editor with `phone_key` `select_all` and `backspace` first.
- The editor must report its text and confirm the selection. An editor that does not say where its
  text starts, such as a Jetpack Compose field, must confirm that Select all covers the whole text.
  If it reports no text, this check runs after the text is written. If the field was hiding text, the
  new text can then be in the middle of it, and the result is `unknown`. An empty `text` is refused
  with `ime_text_incomplete`.
- In such an editor DroidPod waits about 150 ms after every step before it checks, because the editor
  can answer before the app has accepted the step. A change the app makes later is not noticed.
- The original and resulting text must each be shorter than 4096 UTF-16 code units. `append:true`
  moves to the verified end. The result reports `value_matches` and omits `value` and `value_before`;
  `field` has only the editor's own `hint`, if it gives one.
  Successful edits return the tree unless `return_tree:false`. An unverified edit can return without
  a tree.
- `submit:true` requires an exact match and an enabled single-line Search, Go, Send or Done action.
  If only the submit is refused, the answer is `sent` with `submit_sent:false` and a `hint`: tap the app's button.
  `submit_sent` reports dispatch only. Even with `submit_effect:"none_observed"`, a dispatched
  action may have succeeded. On `unknown`, inspect the field with `phone_screenshot` before any
  retry. Repeating an append can duplicate text.
- Scripts support `ime_fallback` on `type` and image coordinates on `click` and `scroll`.
  Take screenshots outside the script. An unverified direct edit stops the script and preserves
  `value_matches` and `submit_sent` when supplied by the editor bridge.

## Selectors

`phone_click`, the `target` of `phone_type`, `phone_wait`, `within` and `group_selector` of `phone_read_list`,
and `find()` / `click()` / `wait()` in scripts name a node by what it shows.
`target`, `from` and `to` accept a text string or a selector object. `within` and
`group_selector` accept text, `"#id"` or a selector without `within` or `index`.
`phone_wait` also excludes `index`. Every key given must match.

| Key | Matches |
| --- | --- |
| `text` | Text or description, case-insensitive; an exact match ranks above a substring match. When no node says it, also the label of a whole row as a tree shows it, `"Wi-Fi \| Connected"`, or a part of it such as `"Wi-Fi \|"`; `until_text` and `text_gone` do the same. Beside the `res_id`, `class` or `desc` that the row has in the same line of the tree, any one label of the row is enough: `{"text": "Wi-Fi", "class": "LinearLayout"}`. The title of a web page, which its `WebView` carries, counts only for `find()` and `phone_wait`, or with that `class`: `until_text` and a click mean the words on the page |
| `desc` | Description only, exact or substring |
| `hint` | An input field's hint, exact or substring |
| `text_regex` | A nonempty Java regular expression (up to 500 UTF-16 units) searched in the text, then the description, and when no node matches, in the label of a whole row if it holds a `\\|`, and in each label of a row that has the `res_id`, `class` or `desc` given with it; case-sensitive unless it begins with `(?i)`. A bad pattern is `not_sent` / `invalid_regex`; one that could run too long is refused the same way |
| `res_id` | The resource id, short (`send`) or full (`com.app:id/send`) |
| `class` | The class name, full, short as the tree shows it (`EditText`, `Outer$Inner`), or the inner class alone (`Inner`) |
| `editable` | Boolean filter on the node's editable state (`true` matches only input fields, `false` excludes input fields; omitting it leaves editability unfiltered) |
| `clickable` | Boolean filter on effective clickability — the same definition `find()` reports: `true` when the node itself is clickable or belongs to a clickable ancestor control (stopping at a scrolling container or a container covering most of its window), `false` when neither holds; omitting it leaves clickability unfiltered |
| `within` | Only inside a container: a string matched against the container's text or description (`"#id"` for a resource id), or an object with the keys above. When the node it names holds no match (a list row's label is usually a sibling of the row's buttons), the row or card around that node is searched instead, never a neighbouring row of the same section, and last the named node itself; when no single row is clear, the result is `no_match` |
| `index` | 0-based position in reading order (top to bottom, then left to right): for a click among the distinct controls, as in `ambiguous_selector.candidates`; for `find()` and `readField()` among all matching nodes |

`text`, `desc` and `hint` compare Unicode spaces (no-break, thin, hair, narrow, ideographic) as one plain
space, so `"7:45 AM"` matches a clock that writes a narrow no-break space, and the no-break hyphen of "Wi‑Fi" as `-`.
Marks that show nothing (soft hyphens, marks for the direction of writing) are ignored, and letters written in parts count as whole ones;
`text_regex` sees the text as it is. A long text can be given as a tree cut it, with the `…` at its end.
A blank label (only spaces or zero-width characters) fails with `invalid_args` even beside another valid key. The same goes for `phone_wait`'s `text` / `text_gone`, `phone_scroll`'s `until_text`,
`phone_read_list`'s `stop_on_text`, and a string `within`.
`editable` and `clickable` distinguish explicit `false` from omission (`null` or non-boolean values fail with `invalid_args`).
Several distinct targets and no `index` give `not_sent` / `ambiguous_selector` with `candidates[]`; nothing
is clicked. A web link and its text are one target, and one of which less than 6 pixels show, which a tree leaves
out, counts only when there is no other. When two targets fill the same place, such as a selection toolbar over the normal one, the one
drawn on top is meant. If Android does not tell which one that is, the likely hidden one carries `maybe_covered: true`
(`covered: true` once it is certain). A click by selector reports the control it hit as `match` (`class`, `text`, `desc`, `res_id`), with
`exact: false` when the label only contains the text that was asked for: check that it is the one you meant. With `index`, `match` has `bounds` too.
When it is plain text and a control that fits the same words is out of sight, as a button under the keyboard, `hint` says so.
The `match` of `phone_wait` and of `until_text`, and `candidates`, also say what a click would turn around: `state` (`expanded`, `on`, ...) and `checked`,
also of the only switch or radio button in the row.
A label inside a clickable row resolves to the row; `phone_click` accepts selector keys either at the
top level or nested under `target: {...}` (same selector object shape as `phone_type.target`),
but mixing `target` with any top-level selector key (`text`, `within`, `index`, `editable`, `clickable`, etc.) or
with `node_id` / `x` / `y` is rejected with `not_sent` / `invalid_args`. For `phone_type` only input fields count (`text` is what a field holds; an empty one is named by its `hint`), `target.editable: false` is rejected as `invalid_args`, and selector
keys must be nested under `target: {...}` (top-level selector keys on `phone_type`, unknown arguments on any tool, or
conflicting target modes such as `node_id` + selector or `node_id` + `x`/`y` are rejected immediately with
`not_sent` / `invalid_args`). A target that is a control but no input field, such as the date field of a web page,
answers `not_editable`: click it instead.
What a web page has above or below its view, as when the keyboard takes half of it, `phone_type` and a click reach by themselves
when `res_id`, `desc` or `hint` names one node of the page exactly (without `within` and `index`): the page scrolls to it first.
In `phone_wait`, when `editable` is omitted, plain `text` never matches inside an input field unless `hint`, `res_id` or `class` is given; explicit `editable: true` matches input fields and explicit `editable: false` excludes them even alongside `hint`, `res_id` or `class`. `text_gone` is always an independent non-input text check of the named `window`, else of the active one, and is not scoped by `editable`, `clickable`, or `within`. Text of a protected app's notification never matches.
With the screen off, what a search or `phone_wait` does not find is neither missing nor gone: they answer `screen_off` at once,
in scripts too (`find()`, `exists()`, `readField()`, `wait()`, `waitGone()`). What can still be read there counts, such as
the `package` in front.
When nothing on the screen matches, the `hint` of a click, `phone_wait` and `find()` says if the text is further up or down the
page (`phone_scroll` with `until_text` goes there) or in a closed part of it that lies there, such as a sheet, or if the lock
screen hides the app. With `within` it says so of a list that is named itself, and `phone_scroll` with `until_text` when it has come
to the end of its list and the text lies the other way (in the `error` of `reached_end`). A click without `window` also says if a question of Android's (a permission, which app to use) or the
notification shade is in front of the app, and so does `stale_node`. It says nothing when that is not known: many apps list only the rows on the screen.
When a single key makes a click match nothing, the `hint` of `no_match` names it: a wrong `class`, words given as
`desc` that are the text, a text that is on another node than the `res_id`, or the case of `text_regex`. It never clicks such a near match by itself.
When an app does not answer in time, only a part of its screen can be read. The search is then repeated once; after that
an input answers `not_sent` / `app_slow` rather than `no_match` or a guess at the only match, `phone_wait` adds
`app_slow: true` to `matched: false`, and `find()` fails with `app_slow` or, with matches, adds `truncated` and `app_slow`.
`phone_scroll` with `until_text` (with `found: false`) and `phone_read_list` add `app_slow: true` when they may have missed
something, and the note of a tree says that parts are missing.

An app that gives no answer at all for five seconds ends the call with `app_slow`, also one beside the app that is meant: it could
be a protected one, so nothing is sent and no picture is taken. What went out before stays `sent` and a wait
that has matched stays `matched`, with `screen_unread: "app_slow"` in place of the screen (`"internal_error"` when DroidPod itself failed after the input), and what could not be checked (`launched`, `split`, `value_matches`) is `null`; `phone_scroll` and `phone_read_list` then stop with `stopped_by: "app_slow"`.
`phone_global_action` `back`, `home`, `lock` and `dismiss_notifications` do not wait for such an app. `back` is refused (`blocked_app`)
when it is known to be a protected one.

## Reading a list

`phone_read_list` reads the visible rows of the list (the largest scrollable container, the one `within`
names, or every node with `item_res_id`), scrolls, and merges the new screen with the previous one. The
rows come from the list itself: when the container holds a vertical scrolling list that covers most of it
(an app bar and a frame around a `RecyclerView`), its rows are read, and wrappers on the way down are
opened (an only child holding the rest, such as a WebView document or a `ScrollView`'s `LinearLayout`, or a
child much taller than the visible list, or a table or list that says it holds rows, as on web pages). A
section, such as a day of a chat, is opened when it takes up most of the list or holds four or more rows as wide as
what they say, and then so are its sisters. A wrapper opened later than the first screen is still read row by row, once. The
rows still visible after a scroll are lined up by position, so a row is returned once while a short text
that repeats further down (`OK`, a date, an amount) is kept. A header or bar that stays at the edge while the list
moves is one row. A row cut off at the edge of the list, or by a taskbar over it, counts as
the row it is part of, and is returned with everything it showed. A row's `text` is its labels joined with
` | `; of more than 200 different ones the rest is left out (`truncated: true`).

A list that fits on the screen does not scroll: its rows are read as they are, with `scrolls: 0` and
`reached_end: true`. Without `within` it has to take up a third of the window. `no_list` means that there is none, or
that a dialog holds the page still, or that the keyboard leaves the app no room for one (the `hint` says so).

- Parameters: `direction` (`down` / `up`), `max_scrolls` (default 10, 0–30), `max_items` (default 100,
  1–500), `within`, `item_res_id`, `stop_on_text` + `exact`, `stop_regex`, `group_selector`, `return_tree`
  (default `false`), `window`.
- It stops when the list ends (`reached_end: true`), at `max_scrolls` or `max_items` (`truncated: true`),
  after the screen where a row matches `stop_on_text` / `stop_regex`, when its 45 s budget runs low
  (`stopped_by: "budget"`), or when the foreground app changes (`stopped_by: "app_changed"`): it never
  reads or scrolls another app. Nor another list: it stays in the one it began with, or a list inside that once it has
  run out, and stops with `list_gone` when the app takes it away or puts another in its place. With `window` only that window counts: `app_changed` when it shows another app,
  `window_gone` when it closed. `screen_off`: the display went dark, and the rows read until then are there.
- Reading starts where the list stands. `starts_midway: true` says that it can also scroll the other way: the
  rows there are not in the answer. For the whole list go to its start first, with `phone_scroll`. On a web page
  it is `null`: Android does not tell there.
- The end of the list (`stopped_by: "end"`, `reached_end: true`) is either a list that refuses to scroll
  further, or one that shows nothing new after a scroll, after a short wait and a second look (a chat still
  loading older messages), and after one more scroll when `max_scrolls` and the budget leave room for it.
  A list that refuses gets up to 1.5 s to load more, unless the app says that its last row is on screen or nothing has
  happened on screen for 3 s; so does
  `phone_scroll` with `until_text`. Rows that arrive meanwhile are kept and the list goes on. A list that shows no readable rows after the
  second look, or that stays where it is and still offers to scroll on before its last row (as the list numbers
  them) was read, stops with `stopped_by: "no_progress"`; neither that nor `budget` sets `reached_end`.
- A list laid out in full inside a view that scrolls, such as Android's Settings, is read by scrolling that view;
  for `phone_scroll` it has ended where that view has.
- Before every scroll it checks again that DroidPod is not paused, the same app is in front, and no
  protected app or DroidPod's own screen is showing; whatever it finds stops the list there.
- Rows matching `group_selector` are section headers such as dates: they are not returned, and the rows
  after one carry its text as `group`. This works with `item_res_id` too: headers between the items are
  collected along with them.
- Result: `{outcome, items: [{text, desc, res_id, class, bounds?, group?, text_length?, desc_length?}], count, scrolls, reached_end,
  starts_midway?, stopped_by, truncated, rows_skipped?, skipped_between?, unread_parts?, unread_after?, inner_lists?, hint?, package, screen?, screen_skipped?}`. `outcome` is `sent` once it scrolled,
  `not_sent` if one screen was enough; only then do items have `bounds` (one that lies wholly behind the taskbar or the keyboard says `offscreen`). Pausing DroidPod mid-list returns no items and `error_code: "paused"`.
  A stop by a protection (`blocked_app`, `blocked_notification`, `protected_ui`, `device_locked`) is also the call's `error_code`,
  with the rows read before it. With `return_tree`, no tree is captured after `app_changed`, `window_gone` or such a stop
  (`screen_skipped` says why).
- A web page such as an article is read like a list: each paragraph and heading is an item. An item has up to 5,000 characters
  of text, and 1,000 after the first 60,000 of all of them, and 500 of `desc`. A longer one ends in `…`, has `text_length` or `desc_length`,
  and `truncated` is `true`. `unread_parts` counts the large parts of the page that had nothing to read in them: empty, a picture
  without a name, or text that the browser left out of what it tells. `unread_after` names what the page says before each, for the first five
  (empty where no text was read before it): `phone_scroll` back to that (`until_text`, `exact:true`), and a `phone_screenshot` shows which it is.
  Such a text is back once the page is reloaded. A part that got its text only after the list was past it counts, too; the `hint` then says to go back and read on from there.
  `inner_lists` names up to three large lists in the page that scroll by themselves, such as a table, and hold more than they showed:
  `{class, res_id?, text, within?, starts_midway?}`, with the first text in it. Only the rows on the screen are in `items`. To read all of
  one, bring it into view (`phone_scroll` with `until_text`) and call `phone_read_list` with its `within`, and with `direction:"up"` as well when
  `starts_midway` says that there are rows above; where its `within` is a text, give one that the list shows then for the second read.
  Without `within` in it, give the text of a label or cell that stands only in this list.
- The whole text of one label or cell as `within`, in a list which scrolls by itself, stands for that list, not for a whole web page.
  The text of a row with several cells stands for that row.
- A browser can show a page before it tells of it: Samsung Internet does so until the page is loaded to its end, up to 20 seconds with many
  ads. When there is nothing else to read, the call waits up to 15 seconds for that. After that it is `no_list`, and the `hint` says how to go on.
- When a scroll goes further than the list shows, as on a page that gets more rows at that moment, the list goes back
  and the rows between are read. This is told by the numbers of the rows or their places on the page, and where neither
  is known by two screens that share no row. `rows_skipped: true` (with `truncated: true`): it did not go back, so rows
  may be missing between the two that each pair in `skipped_between` names.
- One `phone_scroll` moves the content by most of what the list shows and leaves a part of it in view, so nothing is passed unread.
  What the fixed bars of a web page cover does not count as shown.
- Without `node_id`, `phone_scroll` takes the largest list. A text field in a web page counts only from a third of the window on:
  give its `node_id` to scroll a smaller one. A `node_id` that does not say that it scrolls is `not_scrollable`; `hint` has
  the swipe to try inside it.
- `phone_scroll` says `reached_end: true` when the list no longer offers that direction. It waits up to 1.5 s for more
  rows first, as `phone_read_list` does; a single scroll with `settle` `fast` or `none` does not. If nothing moves
  although it does, it scrolls once more, another way where there is one, and then answers `moved: false`: not the
  end, unless the last row of the list, by its own numbering, is on the screen (the first one on the way up): some lists
  of One UI offer to go on there too. So does a page that a dialog holds still, also with `return_tree: false`. A web page may offer a direction at its end too: it has ended when nothing of it is left beyond that edge, or when it does not move and the browser last said that it stands at that end. A
  view that offers no direction at all has ended when it stays where it is. `stopped_by: "list_gone"`: the app took
  the list away under the scroll. `found: true` with an `offscreen` match: the text is in the page, but no scroll this way
  brought it into view. `scrolled_instead` (`class`, `res_id`, `bounds`) names the list that moved because
  a larger one beside it is at its end. `rows_skipped`: a scroll went too far and the list did not go back.
- `max_scrolls` without `until_text` scrolls so many times, and less when the list ends before (`reached_end`) or the time is up
  (`budget_exhausted`): `{direction: "up", max_scrolls: 25}` goes back up a long list. At that end already, it answers
  `not_sent` with `scrolls: 0` and `reached_end: true`, without the error `reached_end` that other scrolls give there.
- On a web page `until_text` goes in one step to a text that is more than a screen away, when the browser tells of it already.
- What `until_text` finds under a fixed bar of a web page is brought out from there with a small scroll or two. `covered: true`
  in `match`: it did not come out. A row that the edge of an app's own list cuts off is brought into full view as well; that counts
  in `scrolls`. For a control fixed on a web page that the edge cuts off, the page moves a little and goes back. After
  `max_scrolls_reached` the same call goes on from where the list is.
- `phone_scroll` with `until_text` works the same way: it stays in one list (`reached_end` is that list's), a later scroll stopped by a protection reports it
  as `stopped_by` and `error_code`, and a scroll whose delivery is unknown makes the whole call `unknown`
  (with the number of scrolls before it), never `sent`.

## Scripts

`phone_script` runs synchronous JavaScript (ES5.1 and most of ES6, no `async`) in a sandbox inside
DroidPod: no network, files, timers or modules, only the phone functions below. A script turns a dozen
round trips into one call, and `return` gives its result.

**Run duration.** Both `phone_script` and `phone_run_script` accept a positive integer `timeout_ms`
from 1 to 9223372036854 for the whole run. Zero and null are invalid. For example, `120000` allows two minutes. Omit it for no script deadline.
Neither input attempts nor delivered inputs have a quota. `mutating_calls` excludes `not_sent` inputs.
Each Android call still has its own timeout. The caller must keep the request open. Client timeouts can
cancel it, and other clients wait for screen access while it runs.
With the screen off, a phone that nobody uses sleeps, and a script with it. Each phone call of a script keeps the
phone awake for about 25 seconds, so one that polls (say `notifications()` with `sleep()`) goes on; without
`timeout_ms` it does so until its caller hangs up.

**Stopping and resuming.** In **Settings → Scripts**, tap **Stop all running scripts** to interrupt
current scripts without disabling future runs. The error is `script_interrupted`. A stop cannot undo
an input already sent. Write loops that check progress after each step and exit when the goal is met
or progress stalls. On a retry, read the screen and skip items already in the desired state.
See [the owner control policy](security.md).

```js
openApp("Shop");
wait({text: "Cart"});
click({text: "Cart"});
var total = readField({res_id: "total"}, {regex: "([0-9,]+) won"});
var items = readList({item_res_id: "row", max_scrolls: 5}).items;
return {total: total, count: items.length};
```

| Function | Does |
| --- | --- |
| `status()`, `read(opts)` | `phone_status` (including `screen_lease`, `scripts`, `resources`); unwrapped JSON screen (`phone_get_tree` defaulting to `format: "json"`, with `nodes[].node_id`, always-boolean `enabled`, `checked` on checkable nodes, and folded clickable-row text `"a \| b"`). In the dark `read` throws `screen_off` with a `window`; without one `screen_on` is `false`, and `nodes` has at most the lock screen or a system bar. When it was the last look of a script, the result says so in `hint` |
| `find(selector, opts)` | Read-only: `{package, count, matches: [{node_id, text, desc, hint, res_id, class, bounds, clickable, editable, enabled, checked?, password?, state?, value?, error?}]}` (`text`/`desc` are each node's own unfolded strings, `label` is there when a button has no `text` of its own and is what `read()` shows as its text, `checked` is boolean on checkable nodes and labels in a row with one, and omitted otherwise, and `clickable` reflects effective clickability including a clickable ancestor); optional `opts` adds `editable`, `clickable`, `within`, `index`, `max` (1–200, default 50), `settle`, and for long texts `max_chars` (1–20000 per text, default 500) and `offset`. A cut text comes with `text_length`, its whole length (`desc_length`, `label_length`), and ends in `…`; with `offset` the parts are exact and join to the whole text. On an unchanged screen earlier ids stay valid |
| `readField(selector, {take, regex, flags, index, max_chars, offset, window, within, settle})` | One match's `text`, else its `desc`, else its `label` (or the `take` field: `text`, `desc`, `hint`, `res_id`, `class`, `state`, `checked` (true or false), `value` (a slider's number, an input's content) or `error`, `""` when there is none); with `regex`, its first group. `readField({res_id: "body"}, {max_chars: 20000})` reads a long mail in one go. Throws `no_match` if unmatched and `invalid_args` on unknown options or bad `take` |
| `click(target, opts)`, `type(text or opts, opts)`, `scroll(direction or opts, opts)` | The input tools; for `click`, a string target is `text`, an integer is `node_id`, and an options object accepts top-level selector keys, a `target` selector alias (compatible with `type()`, not mixed with top-level selector keys), or `x`/`y` (`long_click` and `double_click`, not both). `type` accepts either `type("hi", opts)` or `type({text: "hi", target: {...}})` (put selector keys inside `target`, never top-level). Each waits for and returns the settled tree; pass `{return_tree: false}` for a tap that changes no screen, `{return_tree: false, settle: "fast"}` to settle without a tree, or `{settle: "fast" \| "none"}` for faster steps |
| `drag(opts)`, `pinch(scale or opts, opts)`, `key(name, opts)` | Compound gestures and special keys, as the tools of the same name (`pinch(2.0)` zooms in; `key("backspace", {repeat: 3})` repeats; no `return_screenshot` in scripts) |
| `wait(text or selector, opts)` | `phone_wait`; `wait("Done")` is `wait({text: "Done"})`, an object may hold selector keys, and `opts` adds `timeout_ms` / `settle`. Defaults to `return_tree: false` (unlike `phone_wait`'s `true`) and throws `wait_timeout` when the condition did not hold |
| `globalAction(name, opts)`, `openApp(app, opts)`, `openUrl(url, opts)`, `apps(query)` | As the tools of the same name (`opts` accepts e.g. `{return_tree: false, settle: "fast"}`) |
| `notifications(opts)`, `replyNotification(opts)`, `notificationAction(opts)`, `readList(opts)` | As the tools of the same name. In a script for one `window`, `notificationAction` opens no app (`needs_screen`) |
| `exists(sel, opts)`, `waitGone(sel, opts)` | Boolean `find` (`max:1`; it throws `screen_off` in the dark) and wait for a match to disappear (`gone:true`); `waitGone` throws `wait_timeout` |
| `pixel(x, y, opts)`, `pixels(opts)`, `matchPixel(x, y, color, opts)`, `waitPixel(x, y, color, opts)` | `phone_get_pixels` helpers for canvases/games: one color object, points/region grid, tolerance compare (default 16), and polling wait (`present:false` waits until it stops matching) |
| `ocr(opts)`, `dismissAd(opts)` | `phone_ocr`; and an ad-close helper that clicks a close/skip candidate (`x`, `×`, `Close`, `Close ad`, `Skip`, `No thanks`, `Not now`, `Later`, `닫기`, `나중에`, `건너뛰기`, close ids) or taps the window's top-right corner, whatever is there (`{dismissed, method, attempts, match?}`; `dismissed: true` when what it clicked is gone, `null` when a corner tap changed the screen: check it) |
| `sleep(ms)` | Integer from 0 to 5000 ms per call |
| `log(...)`, `console.log(...)`, `output(key, value)` | Collected into `logs` (200 lines) and `outputs` (100 keys) |
| `args` | The call's `args`, frozen, with the keys in the order they were written |

- **Errors.** A step that fails without touching anything (`no_match`, `ambiguous_selector`, `wait_timeout`,
  `not_editable`…) throws an `Error` with `code`, `outcome`, `hint` and `result`; `try` / `catch` handles
  optional dialogs. The script stops for good, whatever it catches, on an explicit timeout, owner stop,
  request cancellation, pause, revoke, on an `unknown` outcome, and on `blocked_app`, `protected_ui`,
  `paused`, `server_paused`, `device_locked` or `insufficient_scope`. It can catch `blocked_notification`,
  which is about one notification or a passing message: the rest of the screen can be used.
- **Result.** `{ok, outcome, result, outputs, logs, calls, mutating_calls, duration_ms, error_code?, error?,
  failed_call?, line?, screen_summary?, candidates?, messages?}`. `messages` are the last short messages its steps reported
  (see [the screen tree](#the-screen-tree)). `outcome` keeps the three values of the [outcome contract](#the-outcome-contract)
  and speaks of inputs only: `sent` if any input went out, `unknown` if one may have, `not_sent` otherwise,
  which is also what a successful read-only script answers (read `ok` for success). After `unknown`, inspect
  the screen before running anything again. `outputs` written before a failure are kept, except after a pause. A script that ends
  on a failing step or its own error carries `screen_summary`, the screen it ended on as compact text (the
  failing step's own screen, or one read taken right after); a stop by pause, revoke, a protection or the
  time limit has none. One that ends on `ambiguous_selector` also has its `candidates` with their `node_id`.
- **Scope and the screen.** With `phone:read` only, input functions fail with `insufficient_scope` and
  nothing reaches the phone. A running script holds the screen lease, so no other client's input lands in
  the middle of it. Pass `window` to `phone_script` / `phone_run_script` to hold only that window's lease;
  it also becomes the default `window` of every step that accepts one (a step's own `window` overrides it).
  A step that leaves that window (a `dpad_*` key, `home`, opening an app, another `window`) needs that part of the screen
  while it runs, and throws a catchable `busy` when another client holds it.
- **Saved scripts.** `phone_scripts` saves a script under a name (`^[a-z0-9][a-z0-9_-]{0,63}$`, up to
  32 KiB of code, 100 scripts) and `phone_run_script` runs it with `args`. A saved script runs only while it
  is enabled, and only once the owner approved it (unless the policy is `full`).
- **The owner's policy.** The phone's owner decides what runs without asking in the DroidPod app
  (Settings → Scripts), or from an approval page when a request is reviewed:

  | Policy | One-off `phone_script` | Saved scripts | Save / delete |
  | --- | --- | --- | --- |
  | `off` | Refused, no approval possible | Refused, no approval possible | Refused, no approval possible |
  | `saved_only` | Needs approval each time | Approved and enabled ones run | Needs approval |
  | `run_approve_save` (default) | Runs | Approved and enabled ones run | Needs approval |
  | `full` | Runs | Enabled ones run | Allowed |

  When approval is needed the answer is `not_sent` / `script_policy_blocked` (for a saved script `script_not_approved` or `script_disabled`)
  with `approval_url` and `approval_id`. Give the link to the user; once they approve on that page, call
  again with the same code or name, the same `args` and `approval_id`. The page offers *allow once*,
  *approve and save*, *full access for 15 or 60 minutes*, a policy change, or *deny*. A request expires
  after 5 minutes, and an *allow once* approval covers that exact code with those exact `args` from that
  client, once; a `busy` answer does not use it up. Every owner decision applies to the version of the
  script the owner read: if it was saved again meanwhile, the decision fails with `script_changed`.

  `off` is strict: every run, save and delete answers `script_policy_blocked` with no `approval_url`,
  an earlier *allow once* approval does not apply, and no temporary full access lifts it
  (switching to `off` ends one that is running). Only `phone_scripts` `list` and `get` still work, so an
  agent can see what is saved. Only the user can change the policy in the DroidPod app.
- **Revoke.** Revoke All, or Revoke on one client in the app, stops that client's running scripts and the
  rest of its JSON-RPC batch at once: the script ends with `revoked` and the remaining batch items answer
  JSON-RPC error `-32001`.

## The lock screen

DroidPod never enters a PIN, pattern or password, and stores none. It opens a lock screen only when Android
asks for no credential: the screen lock is set to Swipe, Extend Unlock is holding the phone open, or the
owner's face or fingerprint has just unlocked it and the lock screen is still showing.

- `phone_global_action` `wake`, `phone_open_app` and `phone_open_url` turn the screen on and open such a lock
  screen. Other inputs and `phone_share` do not: they answer `not_sent` / `device_locked`. Exceptions: a `phone_scroll`
  between coordinates is sent, and can swipe such a lock screen away; so are `home`, `dismiss_notifications` and `lock` of
  `phone_global_action`. What works on notifications is under [Acting on a notification](#acting-on-a-notification).
- `wake` and `lock` return no tree, whatever `return_tree` says: read the screen with `phone_get_tree` after `wake`.
- `phone_status`, `wake`, `lock` and the `device_locked` error say which case it is. `is_locked` means that a
  lock screen is showing, and `credential_required` that only the user can open it.
- `phone_global_action` `lock` turns the screen off and locks the phone. It returns `screen_on`, `is_locked`
  and `credential_required` as they are afterwards. With the screen lock set to None, the screen only turns
  off. An agent cannot undo a lock that needs a credential, so it should lock only on request.

## Updating DroidPod

DroidPod looks for a new release on GitHub once a day, unless the owner switched that off. While there is one
that a client may install, the first successful result each client gets ends with a short note about it, at
most once a day per client and version. `phone_status` and `phone_update` do not carry the note.

`phone_status.update` holds:

| Field | Meaning |
| --- | --- |
| `current` | The installed version |
| `available`, `latest` | Whether a newer release is known, and which |
| `state` | `idle`, `downloading` (with `progress_percent`), `installing` or `waiting_for_confirmation` |
| `blocked_by` | Why `phone_update` would be refused now, as one of the codes below |
| `error_code` | How the last update ended, if it did not install |
| `checked_at` | When GitHub was last asked, in Unix milliseconds; `auto_check: false` while the daily check is off |

`phone_update` asks GitHub again, then starts the download and answers at once: `sent` with `from` and `to`,
or `not_sent` with `up_to_date: true`. It needs `phone:control`, and answers `busy` while another client is
using the phone. Nothing in the call says which version or file to install: it is always the latest official
release, and DroidPod checks it before Android installs it
(see [updates](security.md#updates)). Other inputs are refused with `update_running` during the installation.
On Android 10 and older, `screenshot_consent` is `not_granted` afterwards until the owner enables screenshots
again.

DroidPod then restarts, so the connection drops for about a minute. Read `phone_status.update` afterwards:
`current` is the new version, or `error_code` says what went wrong.
If `phone_status` still cannot reconnect, ask the user to open **Settings → Network → [Connection diagnostics](setup.md#connection-diagnostics)**
on the phone before restarting. The user can review the report and choose **Copy diagnostics** to share it.
MCP exposes only the instructions for finding the report.

- **Android 12 and newer** normally install the update without asking.
- **Android 9 to 11** always ask on the phone's screen first: `state` is `waiting_for_confirmation`. The agent
  can confirm there with `phone_click`, or leave it to the owner. The call that confirms often gets no answer,
  because the app is replaced while it runs: check `phone_status` instead of repeating it. Calling
  `phone_update` again brings the question back if it was left.

| Code | Meaning |
| --- | --- |
| `update_agents_off` | The owner keeps updates to themselves (**Settings → Updates**) |
| `update_permission_missing` | Android does not let DroidPod install its updates yet. The owner allows it once under **Settings → Updates** |
| `update_not_official` | This copy is not signed with the release key, so no release can be installed over it |
| `update_running` | An update is already in progress |
| `update_check_failed` | GitHub did not answer |
| `update_download_failed`, `update_no_apk`, `update_storage_full` | The file could not be fetched, the release has none for this phone, or there is no room for it |
| `update_verify_failed` | The file is damaged, or not a newer DroidPod from the same signer. It was not installed |
| `update_declined`, `update_cancelled`, `update_install_failed` | Someone declined Android's question, the client's access ended (pause, revoke, switch), or Android refused the file |

On a Samsung phone, **Auto Blocker** (Settings → Security and privacy) stops updates. The owner has to turn it off for
the update.

The codes from `update_download_failed` on appear in `phone_status.update.error_code`. `update_cancelled` is also
the answer of a `phone_update` whose access ended while it asked GitHub.

## Safety behaviors

- **Click:** several distinct targets for one `text` → `ambiguous_selector` with `candidates[]` instead of
  a guess. A coordinate tap under a heads-up notification, the status bar or another overlay → `obscured`. So does a
  touch on a control that lies under the taskbar, which would open another app, and one on a label or view that
  another control of the same app is drawn over, such as a floating button (`covered_by`).
  Locked phone → `device_locked` (see [the lock screen](#the-lock-screen)).
  Within two seconds of your own input, a target that is missing or disabled is looked for up to 0.8 s longer before the
  answer is `no_match` or `node_disabled`: Android hears of a change in a web page a moment after it. What takes longer
  needs `phone_wait`.
- **Lists that hear only a finger:** Android marks the touches of an accessibility service as made by no known tool, and
  some lists, such as the one in the Files app, ignore those. Their rows offer a click and a long click as accessibility
  actions, so `phone_click` uses these, also at `x`/`y` (`method: "accessibility_action"`); a key of the keyboard is
  always touched. `double_click` and
  `phone_drag` have no such action and do nothing there: open, select and move files with clicks and the app's menus.
- **Click on a web page:** Android does not say which of two overlapping elements is on top. When another control lies
  at the point of a click, such as the button of a fixed bar over a link or a button in the middle of a card, the
  element that was named gets the click as an accessibility action (`method: "accessibility_action"`) and not as a
  touch. The page sees pointer, mouse and click events, but no touch events: if it only listens for those, click by `x`/`y`.
  The same goes for a button under the little window with Cut and Copy that a selected text opens, so that it can be made
  bold without closing that window. A calendar or a menu that comes later in the page than the large part it lies over is
  on top, and gets a touch.
  Plain text, a long click, a double click and the start of a drag need a touch. It goes to a part of the target that is
  free; when there is none, `maybe_covered_by` names the control that may have received it (`unknown` when the page was
  too slow to look). Android does not tell whether a layer that is no control takes touches, so none is named.
- **Nothing changed:** `tree_unchanged: true` after a click, drag, pinch or `back`, or after an `enter` that submits in a web page, means that the settled tree shows exactly
  what the one before this input did: every text, state and place, and the windows. Only the focus may have left a field.
  What the input opened may still be coming, or be on the screen without being in the tree: take a screenshot. A single click
  on an element of a web page, by `node_id` or selector, a submit or an `enter` that submits there, and a `back` in a browser wait up to 2.5 s longer for the first change in the
  page, as that may have to ask its server, and up to 5 s while the browser shows that it loads; another one at the same place that had
  none does not. When the page is the old one still and the browser may be loading, the `hint` says so. After a click by `x` and `y` use
  `phone_wait`. The answer
  lacks it with another `settle` than `normal`, when a short message came up, when the on-screen keyboard closed, and when
  another input went out since the last tree of that window.
- **What a web page hides:** a row that a scrolling area, a dialog or a closed section of a page hides, or of which a
  scrolling area leaves only a few pixels, is listed with `offscreen` in place of its bounds (`"bounds": [], "offscreen": true` in JSON). `phone_click` presses it as an
  accessibility action all the same. What needs a touch fails with `not_visible`: scroll it into view first.
- **A web page that shows nothing:** a browser can hide a whole page, as when one dialog opens over another. The tree then
  has only the browser's own bars, and `phone_get_tree`, an input, `no_match` and `phone_scroll` with `until_text` say so in
  their `hint`; that scroll does not claim `reached_end` there.
- **Type:** by default, use a focused field, `node_id` or `target`. Otherwise expect `no_focused_field`
  with candidates. See [editors missing from the tree](#editors-missing-from-the-tree) for the optional
  fallback. Without `node_id` and `target` the answer names the `field` that had the focus.
  A web page can open another field in the place of the one you name. The text follows it, a search is submitted there,
  and `field` names it.
  Node edits replace text and report previous nonblank text as `value_before` (up to 20000 characters; a longer
  one is cut and comes with `value_before_length`) except for passwords. After `replace` and `append` the old text
  is still in the field, so it comes only when `value_matches` is not `true` (2000 characters with `append`).
  `value` is what the field shows, up to 500 characters: from the start, or after `replace`, `append` and
  `at_cursor` the part around the change, with `…` where something was left out.
  To change one part of a long draft, name it: `{"node_id":7012,"replace":"on Monday","text":"on Friday"}`. The
  phone reads the field and puts `text` in place of that part. The part must be there exactly once, letter for
  letter; otherwise nothing is typed (`no_match`, or `ambiguous_text`: give more of the text around it). `replace`
  does not go with `append` or `ime_fallback` and is refused on passwords (`replace_unsupported`). An app with
  rich text may lose its formatting, as with any other edit, and a one-line field shows line breaks as spaces
  and gets spaces back. Half of a character, such as an emoji without its skin tone, is no match. In a text
  that Android may have cut (`…_may_be_cut`: 100,000 characters, or 10,000 in a web page) `replace` and `append`
  are refused (`replace_unsupported`, `append_unsupported`): the rest would be lost. After typing such a text
  `value_matches` is `null` when all that can be read back is right, and `submit` does not run (`value_unverified`).
  A web page's field with several lines (the message in Gmail, a note in Obsidian) shows Android its text without
  blank lines, or only the lines on screen. If it holds text or a picture, `append` and `replace` therefore send
  only the new text, through the keyboard's connection (`method: "ime_insert"`, Android 13+): at the end of the
  field, which in a reply is below the signature and the quoted mail, or in place of the selected part, of which
  only what differs is selected: the lines, links and formatting that `text` keeps stay as they are. The
  10,000 characters are no limit then. `value_matches` compares the end of the new text and what is around it,
  without counting spaces (`null` when only blank text was typed), and there is no `value_before`. If that does
  not work, nothing is typed (`append_unsupported`, `replace_unsupported`, with a `hint`); the same goes for a
  line break alone, which would press Enter. `replace` searches the lines the page has loaded; where blank lines
  may be missing in the tree, name a part of one line. Typing without either still overwrites the whole field.
  `at_cursor:true` types where the cursor is in the field that has the focus (or in [an editor missing from the
  tree](#editors-missing-from-the-tree)): click the place first, such as the
  empty line above a signature; a new reply has its cursor there already. Only the new text goes out, through
  the keyboard's connection (`method: "ime_insert"`, Android 13+), into the fields of apps and web pages alike, and the cursor is behind it
  afterwards, so another call goes on there. It takes no `node_id`, `target`, `replace`, `append` or
  `ime_fallback`; beside another app name the `window`. `value_matches` and `submit` work as described here for
  the others. Selected text is never overwritten (`unknown_selection`): click once to place the cursor, or name
  that text in `replace`. Passwords, a line break alone, older Android and an editor that does not tell what is
  around its cursor are refused (`at_cursor_unsupported`), and nothing is typed.
  The body of a note in Samsung Notes takes text only from the keyboard, a word at a time. `append:true`, `replace`
  and `at_cursor:true` work there and leave the rest of the note alone, its formatting and pictures too. Text without one
  of them goes only into an empty note; over a note that holds text it is refused (`replace_unsupported`). Only in a new
  note that nobody has tapped into yet does it replace everything, as in any other field, and `value_before` is what
  was there. The tree shows page 1 of the note only: when the new text went on to page 2, a `hint` says so.
  A web page that draws a formula or code itself (Desmos) catches the keys with a field that has no place on the screen
  (`offscreen` in the tree). `phone_type` then first touches what is clickable around that field, as a person would, and types at the
  end of what is there; the answer has the point in `touched`. When the field has a keyboard's connection already, it touches nothing and types
  at the cursor, or at the end with `append:true`. `phone_click` on the field touches
  the same place (`promoted_to_parent`). Where something else lies over it, the call is refused (`obscured`) and nothing else is tried, since such a
  page may take no touch any more after a focus by an action. The page keeps the text to itself, so `value_matches` is `null`, `submit` does not run
  (`value_unverified`), and a `hint` asks for a look. An empty `text` removes nothing there: click, then `phone_key` `select_all` and `backspace`.
  Some pages make their editor themselves (the box of a translator, the message field of a chat). Such a page hears nothing of a
  text that is set: it shows the text and does nothing with it, or puts back what was there. On Android 13+ its editor therefore gets the
  text from the keyboard (`method: "ime_insert"`) as from a person: what is there is selected, deleted (`value_before` has it) and typed
  over. Where only a finger opens the keyboard, it is touched first (`touched`), beside the links and buttons in it. When the keyboard does
  not reach it, or from 20,000 characters on, the text is set as in any other field, and a `hint` says that the page may not know of it. If something stops the call between the two steps, `outcome` is `unknown`
  and the `error` says that the old text is deleted. An editor for code shows only the lines on the screen, so `value_before` can lack the
  others (`value_before_may_be_cut`): read them first if they matter. Where such an editor keeps only the first line of a text, the others follow one by one with
  Shift+Enter; when the page does something else with that key, such as sending the message, the call stops at once (`unknown`).
  A field for a number, a date or a time refuses any other text; the `hint` says so.
  A page with one box per digit moves the rest of a login code on to the next boxes. When all fields from the
  named one to the end of its row hold exactly the text together, `value_matches` is `true`, `value` is all of it
  and `value_in_fields` the number of fields. `submit` does not run then (`submit_reason: "value_in_fields"`):
  click the page's button. Password fields are never compared like that.
  Password nodes omit both values. Their `value_matches` checks only the displayed character count.
  A matching count permits an explicitly requested `submit` but cannot verify the password.
  When the field shows something else than the text (it puts a phone number in groups, say), `submit` does not run
  and `submit_reason` is `value_mismatch`: if `value` is right, call again with `submit:true` and no text. The same
  call helps when the text went in and only the submit was refused (`submit_sent:false` with `busy` or
  `ime_changed`); typing the text again could double it.
  `submit` runs only a real IME action. A
  multiline chat box answers `submit_sent: false`, `submit_reason: "no_ime_action"` rather than inserting a
  newline, so the agent clicks the app's send button instead.
- **Notification reply:** the `reply_key` is bound to the conversation and re-checked against the live
  notification before sending (`notification_changed` / `notification_gone`). The same message to the same
  conversation within 60 s is refused (`duplicate_suspected`) unless `allow_duplicate`; `operation_id`
  makes retries idempotent (a repeat answers the first result with `duplicate_operation: true` and sends
  nothing), belongs to the client that chose it and stands for one message (another message under the same id
  is refused with `operation_id_conflict`). For a day an id is remembered across a restart of DroidPod too: the
  repeat of a call that the restart cut off answers `unknown` / `bridge_interrupted` and sends nothing. `app_acknowledged` says whether the app updated its notification within 2 s, and `reply_shown: true` that the reply stands in it now.
- **Protections:** `blocked_app` and `blocked_notification` (Sensitive App Guard), `protected_ui` (DroidPod's own screen) and, over
  HTTP, `503 server_paused` are refusals by design. A call that is under way at a pause answers `paused` with
  its `outcome` and nothing it read. DroidPod's own address is `protected_ui` too: `phone_open_url` (and a
  script's `openUrl`) does not open it, and input and screenshots are refused while a browser shows it in its
  address bar. Each `hint` says how to move on; none of them can be switched off through MCP.
