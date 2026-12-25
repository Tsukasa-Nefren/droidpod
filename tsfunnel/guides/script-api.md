# DroidPod `phone_script` API Reference

`phone_script` (and saved `phone_run_script`) runs synchronous JavaScript (ES5.1 and most of ES6, no `async`/`await`, no network/file/timer access) in one call. Top-level `return` sets `result`.

Limits: code <= 32 KiB, 200 log lines (16 KiB), 100 outputs (256 KiB total; each, like the result, up to 64 KiB per string, 4096 entries and 16 levels), `sleep` <= 5000 ms per call.

## Run duration and progress

Both run tools accept an optional positive integer `timeout_ms` for the whole run. Omit it to run without a script deadline. There is no limit on input attempts or delivered inputs. Individual phone calls still time out. The script holds the screen lease during execution and stops if its request is cancelled. The owner can stop current scripts in Settings → Scripts without changing policy.

Give every loop a way to finish. For example, select only unchecked items, verify each change, and stop if the remaining count fails to decrease on a fixed list. On a retry, inspect the current state and skip completed work. Never repeat an input with an unknown outcome without checking its effect.

## Options and migration

Use the corresponding tool's `inputSchema` for phone options, including nested
selectors. Omit optional keys to use defaults. Replace `wait("Ready", null)`
with `wait("Ready")` and `read({max_nodes:500})` with `read({max_nodes:300})`.
Extra arguments, null options and out-of-range values throw `invalid_args`
before that step. Earlier inputs may already have been sent. Use `type("")`
to clear a field and `hold_ms:0` to drag immediately.

- Pass plain objects with enumerable data properties, including for nested
  selectors and `readField`. Replace `scroll(new Map([["direction","up"]]))`
  with `scroll({direction:"up"})`. Read a getter into a local value first.
- Omit optional settings such as `settle` when unused. An undefined value
  for `settle` still uses the default. Explicit `undefined` for a target, window,
  `package_filter`, coordinate space, direction, match or stop condition fails the step.
  If a required ID is missing, stop before clicking. Dropping `res_id` from
  a selector could click a different button.
- `return_tree:false` also skips the settling after an input: `wait()` for what it brings, or add `settle:"normal"`.
- `within:"#list"` means the ID `list`, `within:"##list"` the literal ID `#list`.

```js
const id = args.buttonId;
if (typeof id !== "string" || !id.trim()) throw Error("Missing buttonId");
click({text: "Next", res_id: id});
```

For both run tools, remove `timeout_ms:null` or set an integer from 1 to
9223372036854. The optional `args` object defaults to `{}`. Data such as
`{"args":{"row":null}}` stays intact. `wait`, `waitGone`, `waitPixel`, `openApp` and `openUrl`
accept 0–10000 ms, with zero requesting an immediate check. `openUrl` needs
`wait_package` for a timeout. Use `scroll`'s `exact` with
`until_text`, and `readList`'s `exact` with `stop_on_text`.

## Globals

| Function / Global | Signature | Defaults & Notes |
| --- | --- | --- |
| `status()` | `status()` | Same as `phone_status` (includes `screen_lease`, `locks`, `scripts`, `resources`). |
| `read(opts)` | `read({window?, format?, only_interactive?, max_nodes?, settle?})` | Calls `get_tree` defaulting to `format:"json"` and returns the **unwrapped** `screen` object with `nodes[]` (`node_id`, `class`, `enabled` always boolean, `checked` boolean when checkable, optional flags/text/desc/hint/res_id/state/value/error, `bounds`). Folds labels inside a clickable row into that row's `text` (`"a \| b"`). At most 120 nodes, 200 for an app on the whole unfolded screen, or `max_nodes` (10–300); `omitted` counts the rest. Pass `{format:"compact"}` for line-per-node `tree`. In the dark it throws `screen_off` with a `window`; without one `screen_on` is `false`, and `nodes` has at most the lock screen or a system bar. |
| `find(sel, opts)` | `find("text" \| selector, {editable?, clickable?, within?, index?, max?, max_chars?, offset?, settle?, window?})` | Read-only `{package, count, matches:[{node_id, text, desc, hint, res_id, class, bounds, clickable, editable, enabled, checked?, password?, state?, value?, value_min?, value_max?, error?}]}`. Reports each node's **own** unfolded `text`/`desc` (unlike `read()`'s folded row text), `label` (that row text) for a button whose own `text` is empty, always-boolean `enabled`, `checked` of the node, its row or the only control in that row that has it (else omitted), and effective `clickable` (node or clickable ancestor). `max`: 1–200 (default 50). `max_chars`: 1–20000 per `text`/`desc` (default 500); a cut one ends in `…` and comes with `text_length`/`desc_length`, a cut `label` with `label_length`. With `offset` the parts are exact and join to the whole text. On an unchanged screen, earlier `node_id`s stay valid. When the app is too slow to be read whole: throws `app_slow` if nothing was found, else adds `truncated` and `app_slow:true`; when only a `label` is missing, `app_slow:true` is in its match. Does not accept a numeric `node_id`. |
| `readField(sel, opts)` | `readField(sel, {take?, regex?, flags?, index?, max_chars?, offset?, window?, within?, settle?})` | Reads `take` (`text`, `desc`, `hint`, `res_id`, `class`, `state`, `checked` (true or false), `value` (a slider's number, an input's content), `error`; default `text \|\| desc \|\| label`; `text` falls back to `label`, too; `""` when there is none) from match `index` (default 0). `max_chars` and `offset` as in `find`: `readField({res_id:"body"}, {max_chars:20000})` reads a long text whole. `flags` requires a valid JS `regex`. With `regex`, returns capture group 1 or group 0 (or `null` if regex fails). Throws `no_match` when no node matches, `app_slow` when that is not sure; `invalid_args` on unknown options or invalid `take`. |
| `click(target, opts)` | `click("text" \| nodeId \| selector \| {target} \| coords, opts)` | One targeting mode only (`node_id` OR top-level selector OR `target` selector alias compatible with `type()` OR `{x, y}`). Accepts `long_click` or `double_click` (not both), `coord_space`, `screenshot_id`, `window`, `return_tree` (default `true`), `settle` (`"normal"\|"fast"\|"none"`). `return_screenshot:true` is rejected inside scripts. A click by selector returns the `match` it hit, and beside it `exact:false` when the label only contains the text; `maybe_covered_by` names another control of a web page that may have got the touch. |
| `type(text\|opts, opts)` | `type("text", opts)` or `type({text?, replace?, node_id?, target?, append?, at_cursor?, ime_fallback?, submit?, window?, return_tree?, settle?})` | Selector keys go inside `target: {...}`, never at top level, and not with `node_id`. Overwrites the field unless `append:true` (very end), `at_cursor:true` (no target) or `replace:"old part"` (exactly once, else `no_match` or `ambiguous_text`). Returns `value` and `value_matches`: when that is `true`, there is no need to read the field back. |
| `scroll(dir\|opts, opts)` | `scroll("down" \| opts, opts)` | Directional (`direction`, `node_id`, `until_text`, `exact`, `max_scrolls`) OR coordinate swipe (`x1, y1, x2, y2`, `duration_ms`, `coord_space`, `screenshot_id`). Supports `return_tree`, `settle`. Do not mix modes. With `until_text` check `found`: it is false when the end was reached without it. `reached_end` is thrown only when nothing could scroll at all, except with `max_scrolls` alone. |
| `drag(opts)` | `drag({from_node_id\|from\|x1/y1, to_node_id\|to\|x2/y2, via?, hold_ms?, duration_ms?, coord_space?, screenshot_id?, return_tree?, settle?})` | Without `hold_ms` it holds longer than the phone's own long press; `0` for immediate drags. `via: [{x,y}, ...]` (up to 100, with `x1`/`y1` and `x2`/`y2`) draws a curve or shape in one stroke. |
| `pinch(scale\|opts, opts)` | `pinch(2.0, {node_id\|center_x/center_y?, duration_ms?, coord_space?, screenshot_id?, return_tree?, settle?})` | `scale` 0.1–10.0 (`!= 1.0`). |
| `key(name, opts)` | `key("backspace", {repeat?, window?, return_tree?, settle?})`, `key("select_text", {text, index?, ...})` | Special keys (`repeat` 1–20; `select_all` and `select_text` cannot repeat). With `window`, to the field focused there; `dpad_*` keys do not inherit the script's window. Android 9–12 send `enter` and `backspace` only. |
| `wait(text\|sel, opts)` | `wait("text" \| selector, {timeout_ms?, exact?, editable?, clickable?, text_gone?, gone?, package?, window?, return_tree?, settle?})` | Defaults to `return_tree: false` (unlike MCP `phone_wait`'s `true`). **Throws `wait_timeout`** if the condition does not hold within `timeout_ms` (default 5000, max 10000), or `app_slow` if the app was too slow to tell. When `editable` is omitted, plain text ignores input fields unless `hint`/`res_id`/`class` is given; `editable:true` matches fields and `editable:false` excludes them. `{gone:true}` waits for the match to disappear. `text_gone` is always an independent non-input check of the named `window`, else of the active one. |
| `exists(sel, opts)` | `exists("text" \| selector, {window?, ...})` | Boolean: `find(..., {max:1})` count > 0. Throws `app_slow` and `screen_off` like `find`. |
| `waitGone(sel, opts)` | `waitGone("text" \| selector, {timeout_ms?, window?, ...})` | Waits until the selector no longer matches; throws `wait_timeout` or `app_slow`. |
| `pixel(x, y, opts)` / `pixel(obj)` | `pixel(50, 80, {window?})` or `pixel({x:50, y:80, window?})` | One color `{x, y, hex, r, g, b, a}` via `get_pixels` points mode. |
| `pixels(opts)` | `pixels({points?: [{x, y}] \| region?, step?, max_samples?, unique?, window?, coord_space?})` | Raw `get_pixels` result: `mode:"points"` with `colors[]` or `mode:"grid"` with `cols`, `rows`, `step`, `samples[]` (or `colors:[{hex,count}]` with `unique:true`). |
| `matchPixel(x, y, color, opts)` | `matchPixel(50, 80, "#FF0000", {tolerance?:16, window?})` | Compares RGB within `tolerance` (0–255). `color`: `"#RRGGBB"`, `[r,g,b]` or `{r,g,b}`. Returns boolean. |
| `waitPixel(x, y, color, opts)` | `waitPixel(50, 80, "#FF0000", {timeout_ms?:5000, interval_ms?:200, tolerance?:16, present?:true, window?})` | Polls until the pixel matches (or, with `present:false`, until it stops matching), at most 10000 ms. Throws `wait_timeout` (catchable: loop to wait longer). |
| `ocr(opts)` | `ocr({window?, region?, coord_space?})` | On-device lightweight Latin/digit OCR: `{engine, text, lines:[{text, bounds:[l,t,r,b], confidence}], confidence, region, window?, truncated?}`. Below 0.9: partly guessed. No Hangul/CJK. |
| `dismissAd(opts)` | `dismissAd({window?, max_rounds?:3, allow_corner?:true})` | Tries close/skip selectors (`x`/`×`/`Close`/`Skip`/`No thanks`/`Not now`/`Later`/`닫기`/`나중에`/`건너뛰기`, close ids) not those under a larger control, then taps the window's top-right corner once, whatever is there, and looks again (up to `max_rounds`) only if that tap was refused; returns `{dismissed, method:"node"\|"corner"\|null, attempts, match?}`. `match` is what was clicked, `dismissed:true` that it is gone. After a corner tap `dismissed` is `null` when the screen changed (check it), else `false`. Each click uses `settle:"fast", return_tree:false`. |
| `globalAction(name, opts)` | `globalAction("back"\|"home"\|"recents"\|"notifications"\|"quick_settings"\|"dismiss_notifications"\|"wake"\|"lock", {window?, return_tree?, settle?})` | Same as `phone_global_action`; `window` only with `back`. |
| `openApp(app, opts)` | `openApp("Chrome", {beside?, start_page?, timeout_ms?, return_tree?, settle?})` | Same as `phone_open_app`: waits for it (default 8000, max 10000) and reports `launched`, or `in_front` when something else is there. With `beside:"Maps"`, reports `split` and both `windows`. |
| `openUrl(url, opts)` | `openUrl("https://...", {allow_deep_link?, wait_package?, timeout_ms?, return_tree?, settle?})` | Same as `phone_open_url`. With `wait_package`, waits for the app the link ends in and reports `launched`. Refuses DroidPod's own host (`protected_ui`). |
| `apps(query)` | `apps("maps")` or `apps({query:"maps"})` | Same as `phone_list_apps`. |
| `notifications(opts)` | `notifications({package_filter?, limit?, only_replyable?})` | Same as `phone_notifications`; `package_filter` is part of the package name, not the app's name. `opts` must be an object when passed. |
| `replyNotification(opts)` | `replyNotification({reply_key, message, operation_id?, allow_duplicate?})` | Same as `phone_reply_notification`. |
| `notificationAction(opts)` | `notificationAction({notification_key, action: "open"\|"dismiss"\|"button", button?, operation_id?, return_tree?, settle?})` | Same as `phone_notification_action`. In a script with a `window`, `open` and buttons that open an app throw `needs_screen`. |
| `readList(opts)` | `readList({direction?, max_scrolls?, max_items?, within?, item_res_id?, stop_on_text?, exact?, stop_regex?, group_selector?, return_tree?, settle?, window?})` | Same as `phone_read_list` (`return_tree` defaults to `false`). |
| `sleep(ms)` | `sleep(500)` | Takes an integer from 0 to 5000 ms. Timeout, pause and revocation interrupt sleep. |
| `log(...)` / `console.log(...)` | `log("msg", obj)` | Appends formatted lines to `logs`. |
| `output(key, value)` | `output("total", 12000)` | Stores JSON value in `outputs[key]`; kept if a later step fails, except after a pause. |
| `args` | `args.query` | The call's `args`, deeply frozen, keys in the order written. |

## Selectors & Validation

- `window` (on `read`, `find`, `readField`, `click`, `type`, `scroll`, `drag`, `pinch`, `key`, `globalAction("back")`, `wait`, `waitGone`, `exists`, `readList`, `pixel`, `pixels`, `matchPixel`, `waitPixel`, `ocr`, `dismissAd`): id, slot (`left`/`right`/`top`/`bottom`/`top_left`/`top_right`/`bottom_left`/`bottom_right`/`full`/`floating`), package name or `{id, slot, package}`. Window-scoped steps keep their own tree so node IDs stay valid beside another window's tree. A click that closes its window returns `outcome:"sent"` with `window_gone:true`; the next step needs another window (a slot or package name keeps working).
- `phone_script` and `phone_run_script` also accept a top-level `window`; the script's screen lease covers only that window, every step that accepts `window` inherits it unless the step sets its own, and another client can use the other window meanwhile.
- `bounds` and coordinates, in results and in steps, are screen pixels, also with `window`, unless `coord_space` says otherwise.
- A step that leaves the script's own window (`openApp`, `globalAction` other than `back`, a `dpad_*` key, a step with another `window`) needs that part of the screen while it runs. If another client holds it, the step throws a catchable `busy` with `e.result.retry_after_ms`, and nothing was sent.
- Selector object: `{text, desc, hint, text_regex, res_id, class, editable, clickable, within, index}`.
- `editable` and `clickable` are optional boolean filters where explicit `false` is distinct from omission (`null`, `undefined`, or non-boolean throws `invalid_args`; `type()` rejects `target.editable: false`). `clickable` uses the same effective clickability as `find()`: `true` if the node itself is clickable or belongs to a clickable ancestor control (not crossing a scrolling container or a container covering most of its window), `false` otherwise.
- `within` is a string (`"Row label"` or `"#res_id"`) or `{text, desc, hint, text_regex, res_id, class, editable, clickable}`.
- `read()` vs `find()` node shape:
  - `editable` / `clickable`: in `read()`, included only when `true` (and `clickable` is the node's own flag — do not pass `node.editable`/`node.clickable` directly into selectors without `Boolean(...)`, since explicit `undefined` is rejected); in `find()`, both are always boolean (`clickable` includes clickable ancestors).
  - `text`: `read()` folds non-interactive labels under a clickable row into `"a | b"` (omitted when empty); `find()` gives the node's own (`""` when empty, and then `label` has the folded one). As a `text` or `text_regex` to look for, the folded one works too, or one label of it beside the row's `res_id` or `class`.
  - Every `read()` numbers its nodes anew. To see whether a screen changed, compare text and `bounds`, not whole answers.
  - A dense 300-node `read()` returned whole can exceed the result's entry cap (`result: null`, `result_truncated: true`): return only the fields you need.
- Screenshots cannot be taken inside a script; take them with `phone_screenshot` or `return_screenshot:true` on `phone_click`/`phone_drag`/`phone_pinch` outside, then pass `coord_space:"screenshot"` and `screenshot_id` to `click()`/`scroll()`/`drag()`/`pinch()`. The pixel helpers and `ocr()` take screen pixels, such as the `x` and `y` that `click()` returns, or with `coord_space:"window"` those of the named window, but never image pixels.

## Errors: Catchable vs Fatal

- **Catchable (`try`/`catch`):** `busy`, `app_slow`, `screen_off`, `no_match`, `ambiguous_selector`, `ambiguous_text`, `append_unsupported`, `replace_unsupported`, `wait_timeout`, `invalid_args`, `invalid_regex`, `stale_node`, `screen_used`, `not_editable`, `not_scrollable`, `node_disabled`, `no_focused_field`, `reached_end`, `obscured`, `blocked_notification`, `out_of_bounds`, `stale_screenshot`, `window_not_found`, `ambiguous_window`, `region_too_large`, `notification_changed`, `notification_gone`, `button_not_found`, `not_dismissable`, `not_openable`, `needs_screen`, `duplicate_suspected`, `app_not_found`, `ambiguous_app`.
  - Thrown `Error` properties: `e.code`, `e.call`, `e.outcome` (for inputs), `e.hint`, `e.result`.
- **Fatal (aborts immediately; cannot be caught):** `script_timeout`, `script_interrupted`, `script_memory_limit`, `request_cancelled`, `paused`, `server_paused`, `revoked`, `insufficient_scope`, `blocked_app`, `protected_ui`, `device_locked`, `script_policy_blocked`, and any step with `outcome: "unknown"`.

## Result Shape & Approval Flow

```json
{
  "ok": true,
  "outcome": "sent | not_sent | unknown",
  "result": "...",
  "outputs": {},
  "logs": [],
  "calls": 4,
  "mutating_calls": 2,
  "duration_ms": 1420,
  "error_code": "optional",
  "error": "optional",
  "failed_call": "optional",
  "line": "line of your code that threw (optional)",
  "screen_summary": "optional compact tree on uncaught step/script error",
  "candidates": "optional, what an uncaught error such as ambiguous_selector or app_not_found offers",
  "hint": "optional",
  "result_truncated": "optional: true when result was too large and left out; return less",
  "messages": "optional [{package, text}]: short messages (toasts) that apps showed"
}
```

- `outcome` reflects **inputs only**: a successful read-only script returns `ok: true, outcome: "not_sent"`.
- On `outcome: "unknown"`, inspect the screen or `phone_status.last_actions` before re-running.
- Under `saved_only` (or for unapproved/disabled saved scripts, or `phone_scripts` `save`/`delete`), DroidPod returns `script_policy_blocked` / `script_not_approved` / `script_disabled` with `approval_url` and `approval_id`. Share `approval_url` with the user and retry the exact same call with `approval_id`. If policy is `off`, no `approval_url` is returned; only the user can change the policy in the DroidPod app.

## Wait for a notification

```js
const from = Date.now(), end = from + 20000;
while (Date.now() < end) {
  const hit = notifications({package_filter: args.package}).notifications.filter(n => n.posted_at >= from)[0];
  if (hit) return hit;
  sleep(500);
}
return null;
```

This also works with the screen off, while the script calls the phone at least every 20 s. The script reserves
the screen while it runs, so pass `window` when other clients work in other windows.

## Wait for a change on the screen

End the loop on anything new, not only on what you expect: a question or an error would pass unseen.
What is there at the start counts as known, so look at the screen before.

```js
const look = () => {
  let s = {};
  try { s = read(); } catch (e) { if (e.code !== "screen_off") throw e; } // dark, with `window`
  if (!s.screen_on || s.is_locked) {
    globalAction("wake");
    s = read();
    if (s.is_locked) throw Error("Locked: only the user can unlock the phone");
  }
  return s.nodes.map(n => (n.text || n.desc || "").replace(/\d+/g, "#")); // counters do not count
};
const known = new Set(look()), end = Date.now() + 60000;
while (Date.now() < end) {
  sleep(1000);
  const fresh = look().filter(t => !known.has(t));
  if (fresh.length) return fresh;
}
return look();
```

## Example

```js
openApp("Shop");
wait({text: "Cart"});
try { click("Dismiss", {return_tree: false}); } catch (e) {}
type({text: args.coupon, target: {hint: "Coupon code"}, submit: true});
var total = readField({res_id: "total"}, {regex: "([0-9,]+) won"});
output("total", total);
var items = readList({item_res_id: "row", max_scrolls: 5}).items;
return {total: total, count: items.length, screen: read({max_nodes: 40})};
```
