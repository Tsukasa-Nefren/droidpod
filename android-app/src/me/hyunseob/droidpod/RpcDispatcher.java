package me.hyunseob.droidpod;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs the actions tsfunnel asks for over the local RPC link, one input at a time. */
final class RpcDispatcher {
    private static final String TAG = "DroidPod";
    private final Context ctx;

    RpcDispatcher(Context ctx) {
        this.ctx = ctx;
    }

    /** Where the RPC handler puts the calling client's id among an action's parameters. */
    static final String PARAM_CALLER_ID = "_caller_id";
    /** From tsfunnel: a window that is not there is to be reported at once, for it looks again itself. */
    private static final String PARAM_NO_WAIT = "_no_wait";
    /** From tsfunnel: the client itself asked for the tree, the pixels or the text in the picture, and no script did. */
    static final String PARAM_DIRECT = "_direct";
    /** And the {@link ScreenLayout} its plain coordinates are from, when it has seen one. */
    static final String PARAM_COORDS_LAYOUT = "_coords_layout";
    /** And the {@link AppWindows} there were then. */
    static final String PARAM_COORDS_APPS = "_coords_apps";
    private static final Set<String> MUTATING = new HashSet<>(Arrays.asList(
            "click", "type", "clipboard", "files", "scroll", "drag", "pinch", "key", "global_action", "open_app",
            "open_url", "share", "reply_notification", "notification_action", "read_list", "update"));
    private static final Set<String> OVERLAY_ACTIONS = new HashSet<>(Arrays.asList(
            "get_tree", "screenshot", "wait", "click", "type", "clipboard", "scroll", "drag", "pinch", "key", "global_action",
            "open_app", "open_url", "share", "read_list", "update", "get_pixels", "ocr"));

    /** Actions that capture or touch whatever is on screen right now. */
    private static final Set<String> SCREEN_INPUTS = new HashSet<>(Arrays.asList(
            "screenshot", "get_pixels", "ocr", "click", "type", "clipboard", "scroll", "drag", "pinch", "key", "read_list"));
    /** The global actions that take an agent or the owner out of an app that hangs, so they do not wait for it. */
    private static final Set<String> WAYS_OUT = new HashSet<>(Arrays.asList("back", "home", "dismiss_notifications", "lock"));
    /** Inputs that say what is to be in front, not what to do with what is there. */
    private static final Set<String> OPENING = new HashSet<>(Arrays.asList("open_app", "open_url", "share", "notification_action"));
    // The condition can clear before the input returns; the original refusal still ends the hold.
    private static final Set<String> HOLD_CANCELLATIONS = new HashSet<>(Arrays.asList(
            "paused", "screen_off", "device_locked", "blocked_app", "protected_ui", "blocked_notification"));
    private static final Set<String> BLOCKED_SCHEMES = new HashSet<>(Arrays.asList(
            "intent", "android-app", "file", "content", "javascript", "data", "about", "blob"));
    private static final Set<String> CLIPBOARD_KEYS = new HashSet<>(Arrays.asList("action", "text"));
    private static final Set<String> NO_KEYS = java.util.Collections.emptySet();
    private static final Set<String> LIST_APPS_KEYS = new HashSet<>(Arrays.asList("query"));
    private static final Set<String> OPEN_APP_KEYS = new HashSet<>(Arrays.asList(
            "app", "beside", "start_page", "timeout_ms", "return_tree", "settle"));
    private static final Set<String> OPEN_URL_KEYS = new HashSet<>(Arrays.asList(
            "url", "allow_deep_link", "wait_package", "timeout_ms", "return_tree", "settle"));
    private static final Set<String> RELEASE_KEYS = java.util.Collections.singleton("display_in_use");
    /**
     * How long open_app and open_url wait for an app to come up. A cold start
     * or a link that passes through a browser takes more than 5 s on a slow
     * phone. The wait ends as soon as the app is there.
     */
    private static final long OPEN_WAIT_MS = 8000;
    private static final int OPEN_WAIT_MAX_MS = 10000;
    /** The least that has to be left of the wait for a split before the app is asked for a second time. */
    private static final long SECOND_TRY_MS = 2000;
    private static final int APART_MAX = 16;
    /**
     * The last pairs of apps that neither way put side by side: until they are, one try is enough. It takes only one that
     * cannot share the screen, and nothing tells which, so the other one keeps its second try beside a third.
     */
    private static final Set<Set<String>> apart = Collections.synchronizedSet(Collections.newSetFromMap(new LinkedHashMap<Set<String>, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<Set<String>, Boolean> eldest) {
            return size() > APART_MAX;
        }
    }));
    /** On this phone asking for the app itself brought a split after opening it from the other half had not: that comes first. */
    private static volatile boolean directFirst;
    private static final Set<String> NOTIFICATIONS_KEYS = new HashSet<>(Arrays.asList(
            "package_filter", "limit", "only_replyable"));
    /** What the journal keeps for each client, and in all. */
    private static final int JOURNAL_SIZE = 5, JOURNAL_MAX = 8 * JOURNAL_SIZE;
    /** Most inputs are over by then. */
    static final int BUSY_RETRY_MS = 1000;

    /**
     * One input at a time. A second caller is turned away at once instead of
     * queueing, because two agents driving the same screen would each act on a
     * tree the other has already changed.
     */
    private static final InputLocks inputLocks = new InputLocks();
    /** The client whose call last used the screen; the display hold is that one's. */
    private static volatile String screenCaller = "";

    private static final class JournalEntry {
        String client;
        String tool;
        long ts;
        String outcome = "in_flight";
        String summary;
        String errorCode;
        long tookMs = -1;
        /** An older one of the same client went for it. */
        boolean olderGone;
    }

    /** The last few inputs of each client, so one that got "unknown" can see what really happened to its own. */
    private static final ArrayDeque<JournalEntry> journal = new ArrayDeque<>();
    /** When it began, on the clock of {@link JournalEntry#ts}. */
    private static final long JOURNAL_FROM = System.currentTimeMillis();
    /** Entries went because there were too many in all, of whichever client. Guarded by journal. */
    private static boolean journalCut;

    private static boolean isReadOnlyFilesCall(String action, JSONObject p) {
        if (!"files".equals(action) || p == null) return false;
        String op = p.optString("action", "");
        return "list".equals(op) || "get".equals(op);
    }

    /**
     * Runs one RPC and always answers with a result object: failures are
     * structured (outcome / error_code) rather than thrown, so the MCP client
     * can tell "nothing happened" from "something may have happened".
     */
    JSONObject dispatch(String action, JSONObject p, long deadline, String callerName, long leaseTtlMs) {
        Ask.begin(deadline);
        try {
            if (InputPauseGuard.attached() || !MUTATING.contains(action)) {
                return unlessPaused(action, p, dispatchCaught(action, p, deadline, callerName, leaseTtlMs));
            }
            InputPauseGuard.begin(ctx);
            try {
                return unlessPaused(action, p, dispatchCaught(action, p, deadline, callerName, leaseTtlMs));
            } finally {
                InputPauseGuard.end();
            }
        } finally {
            Diagnostics.called(ctx, action, Ask.times());
            Ask.end();
        }
    }

    /**
     * The last look at every answer. Nothing that was read leaves the phone once DroidPod is paused,
     * whichever call was under way; what became of an input stays. tsfunnel does the same for its tools.
     * An update reads nothing and says itself what a pause did to it.
     */
    private JSONObject unlessPaused(String action, JSONObject p, JSONObject result) {
        if (!InputPauseGuard.blocked(ctx) || "pairing_code".equals(action) || "update".equals(action)) return result;
        String client = p == null ? "" : p.optString(PARAM_CALLER_ID, "");
        try {
            if (Prefs.isPaused(ctx) || client.isEmpty()) {
                PhoneAccessibilityService.clearScreenshotsNow();
                FileTransferStore.shared().clear();
            } else {
                // Resumed since: the others may have pictures and files that are newer than the pause.
                PhoneAccessibilityService.forgetClient(client);
                FileTransferStore.shared().clearClient(client);
            }
        } catch (Throwable t) {
            Log.e(TAG, "clearing after a pause", t); // what became of the input is still to be told
        }
        BridgeException paused = BridgeException.guarded("paused", "DroidPod is paused on the phone.");
        String outcome = result == null ? "" : result.optString("outcome");
        if (BridgeException.SENT.equals(outcome) || BridgeException.UNKNOWN.equals(outcome)) {
            paused.put("outcome", outcome);
            for (String k : new String[] {"scrolls", "sent_count", "submit_sent"}) {
                if (result.has(k)) paused.put(k, result.opt(k));
            }
        }
        return paused.toJson(true);
    }

    /** An app that gives no answer ends the call wherever that shows, and only the call. */
    private JSONObject dispatchCaught(String action, JSONObject p, long deadline, String callerName, long leaseTtlMs) {
        try {
            return dispatchOnce(action, p, deadline, callerName, leaseTtlMs);
        } catch (Ask.AppSlow e) {
            return slow(p, MUTATING.contains(action));
        }
    }

    private JSONObject dispatchOnce(String action, JSONObject p, long deadline, String callerName, long leaseTtlMs) {
        boolean mutating = MUTATING.contains(action);
        String client = p == null ? "" : p.optString(PARAM_CALLER_ID, "");
        InputPauseGuard.forWindow(-1, client);
        // phone_files list/get stay behind phone:control (MUTATING contract), but read
        // files without touching the screen so they never block screen inputs or evict
        // the 5-entry input journal.
        // A notification is dismissed, or its button pressed, away from the screen, beside
        // whatever another agent does there. With a lease it may open an app. A reply or a file
        // never needs the screen, nor does a write to the clipboard once the screen guards let it
        // through (dispatchInner).
        boolean notification = "notification_action".equals(action);
        boolean clipboardWrite = "clipboard".equals(action) && p != null && "write".equals(p.opt("action"));
        // wake touches nothing when the screen is on and open already.
        boolean awake = "global_action".equals(action) && p != null && "wake".equals(p.opt("action"))
                && screenOpen();
        boolean offScreen = notification && leaseTtlMs <= 0 || "reply_notification".equals(action)
                || clipboardWrite || awake || "files".equals(action) && !isReadOnlyFilesCall(action, p);
        boolean serializeInput = mutating && !isReadOnlyFilesCall(action, p) && !offScreen;
        boolean showOverlay = OVERLAY_ACTIONS.contains(action) && !clipboardWrite || (notification && !offScreen);
        PhoneAccessibilityService ax = showOverlay ? PhoneAccessibilityService.instance : null;
        // A read can carry the previous control's full TTL. Never renew from the read path.
        ControlScreenHold hold = ax == null || !serializeInput || leaseTtlMs <= 0
                || ("global_action".equals(action) && "wake".equalsIgnoreCase(p.optString("action")))
                ? null : ax.screenHold;
        // Capture before checking pause so a quick pause/resume also invalidates this request.
        long ticket = hold == null ? 0 : hold.generation();
        // tsfunnel already refuses everything while paused; this holds even if
        // the two ever disagree. Only the consent page's code lookup passes,
        // and tsfunnel does not approve anything while paused either.
        if (InputPauseGuard.blocked(ctx) && !"pairing_code".equals(action)) {
            PhoneAccessibilityService.clearScreenshotsNow();
            FileTransferStore.shared().clear();
            return BridgeException.guarded("paused", "DroidPod is paused on the phone.").toJson(true);
        }
        PhoneAccessibilityService service = PhoneAccessibilityService.instance;
        try {
            if (service != null && "global_action".equals(action) && p != null && WAYS_OUT.contains(p.optString("action"))) service.hurry();
            if (service != null && (showOverlay || "find".equals(action))) service.beforeRead();
        } catch (Ask.AppSlow e) {
            return slow(p, mutating);
        }
        boolean named = service != null && p != null && PhoneAccessibilityService.hasWindowParam(p);
        // phone_wait looks itself.
        boolean lookAgain = p != null && p.remove(PARAM_NO_WAIT) == null && named
                && !"wait".equals(action) && !"same_window".equals(action);
        if (offScreen) {
            if (!awake) InputPauseGuard.awayFromScreen();
            // An install waits for the answer, and nothing starts once it runs.
            if (!inputLocks.beginOffScreen()) return updateRunning();
            try {
                return Updater.installing() ? updateRunning()
                        : runUnlocked(action, p, deadline, callerName, leaseTtlMs, ax, showOverlay, true, false);
            } finally {
                inputLocks.endOffScreen();
            }
        }
        if (!serializeInput) return runUnlocked(action, p, deadline, callerName, leaseTtlMs, ax, showOverlay, false, lookAgain);

        // A window-scoped input takes only that window's lock, so an agent in
        // the other half of a split screen can act at the same time.
        int windowId = -1;
        PhoneAccessibilityService.Snapshot before = null;
        if (named) {
            try {
                before = service.inputWindow(p, lookAgain);
                windowId = before.windowId;
            } catch (BridgeException e) {
                return failure(e, p, true, null);
            } catch (Ask.AppSlow e) {
                return slow(p, true);
            }
        }
        InputPauseGuard.forWindow(windowId, client);
        String lockOwner = client;
        InputLocks.Result lockRes = windowId >= 0
                ? inputLocks.tryWindow(windowId, action, lockOwner)
                : inputLocks.tryGlobal(action, lockOwner);
        if (!lockRes.ok) {
            String msg = lockRes.busyWindowId != null
                    ? "Another input (phone_" + lockRes.busyWith + ") is still running in window "
                            + lockRes.busyWindowId + "."
                    : "Another input (phone_" + lockRes.busyWith + ") is still running on the phone.";
            BridgeException busy = BridgeException.notSent("busy", msg).put("retry_after_ms", BUSY_RETRY_MS);
            if (lockRes.busyWindowId != null) busy.put("window_id", lockRes.busyWindowId);
            return busy.toJson(true);
        }
        if (Updater.installing()) {
            releaseInputLock(windowId);
            return updateRunning();
        }
        JournalEntry entry;
        AppWindows.Input input = service == null ? null : service.inputBegins(lockOwner, before);
        JSONObject result = null;
        ToastLog.Watch toasts;
        int indicator = -1;
        boolean overlayStarted = false;
        boolean provisional = false;
        try {
            entry = journalBegin(action, p);
            toasts = watchToasts(ax, p, before == null ? null : before.rootPkg, true);
            if (showOverlay) screenCaller = p.optString(PARAM_CALLER_ID, "");
            // Node ids from before this input are no longer added to by a find.
            // A window-scoped input only invalidates that window's trees.
            if (service != null) service.noteInput(windowId);
            try {
                if (service != null && !opens(action, p)) ScreenLayout.appsBefore(service.appsNow());
                indicator = startOverlay(ax, callerName, action, p);
                overlayStarted = indicator >= 0;
                if (hold != null && overlayStarted) provisional = hold.begin(ticket, leaseTtlMs);
                for (boolean again = lookAgain; result == null; again = false) {
                    try {
                        result = dispatchInner(action, p, deadline, leaseTtlMs > 0);
                    } catch (BridgeException e) {
                        // The window went, or had nothing in it, after it was found. Before anything was sent the next one will do.
                        PhoneAccessibilityService.Snapshot next = again && "window_not_found".equals(e.code)
                                && !InputPauseGuard.attempted() ? nextWindow(service, p) : null;
                        if (next == null || !moveInputLock(windowId, next.windowId, action, client)) throw e;
                        before = next;
                        windowId = next.windowId;
                        InputPauseGuard.forWindow(windowId, client);
                        service.inputEnds(input, e.toJson(true));
                        input = service.inputBegins(client, next);
                        service.noteInput(windowId);
                    }
                }
            } catch (BridgeException e) {
                result = failure(e, p, true, before);
            } catch (Ask.AppSlow e) {
                result = slow(p, true);
            } catch (Throwable t) {
                result = broken(action, t, p, true, true);
            }
        } finally {
            try {
                if (hold != null && overlayStarted) {
                    if (result != null && BridgeException.SENT.equals(result.optString("outcome"))) {
                        hold.sent(ticket, leaseTtlMs);
                    } else if (provisional || result == null || HOLD_CANCELLATIONS.contains(result.optString("error_code"))) {
                        hold.cancel();
                    } else {
                        // Keep only the previous timeout, and only while the display is still eligible.
                        hold.checkWindow(null, false);
                    }
                }
                if (input != null) service.inputEnds(input, result);
            } catch (Throwable t) {
                Log.e(TAG, "after an input", t);
            } finally {
                releaseInputLock(windowId);
            }
        }
        wrapUp(ax, toasts, p, result, indicator, leaseTtlMs);
        journalEnd(entry, result);
        return result;
    }

    /**
     * Runs a call that takes no input lock.
     *
     * @param input it does something, away from the screen: it goes into the journal, and an unexpected error
     *     leaves open whether it did
     * @param lookAgain a window that is not there may come in a moment
     */
    private JSONObject runUnlocked(String action, JSONObject p, long deadline, String callerName, long leaseTtlMs,
            PhoneAccessibilityService ax, boolean showOverlay, boolean input, boolean lookAgain) {
        JournalEntry entry = input ? journalBegin(action, p) : null;
        if (showOverlay) screenCaller = p.optString(PARAM_CALLER_ID, "");
        int indicator = -1;
        long began = SystemClock.uptimeMillis();
        ToastLog.Watch toasts = null;
        JSONObject result;
        try {
            try {
                indicator = startOverlay(ax, callerName, action, p);
                if ("get_tree".equals(action) || "wait".equals(action)) {
                    toasts = watchToasts(ax, p, ax == null ? null : ax.appInWindow(p), false);
                }
            } catch (Ask.AppSlow e) {
                // A wait outlasts that (see waitPatiently), and this was part of it.
                if (!"wait".equals(action)) throw e;
                p.put("waited_ms", p.optLong("waited_ms") + SystemClock.uptimeMillis() - began);
            }
            try {
                result = dispatchInner(action, p, deadline, false);
            } catch (BridgeException e) {
                PhoneAccessibilityService service = PhoneAccessibilityService.instance;
                if (!lookAgain || service == null || !"window_not_found".equals(e.code) || !service.awaitWindow(p)) throw e;
                result = dispatchInner(action, p, deadline, false);
            }
        } catch (BridgeException e) {
            result = failure(e, p, input || MUTATING.contains(action), null);
        } catch (Ask.AppSlow e) {
            result = slow(p, input || MUTATING.contains(action));
        } catch (Throwable t) {
            result = broken(action, t, p, input, input || MUTATING.contains(action));
        }
        wrapUp(ax, toasts, p, result, indicator, leaseTtlMs);
        if (entry != null) journalEnd(entry, result);
        return result;
    }

    /**
     * Shows the control indicator for an action, unless a protected app is on
     * screen. In that case an indicator still up from an earlier action comes
     * down at once rather than lingering over the protected app until its
     * lease runs out.
     *
     * @return what finishOverlay ends it with (0 while the indicator is off), or -1 when it was not started
     */
    private static int startOverlay(PhoneAccessibilityService ax, String callerName, String action, JSONObject p) {
        if (ax == null) return -1;
        if (LegacyScreenCapture.consentPending() || ax.sensitiveOnScreen() != null) {
            ax.screenHold.cancel();
            ax.hideOverlay();
            return -1;
        }
        if (!Ask.passed().isEmpty()) {
            // An app that does not say who it is: no light over it, but it is no reason to end the owner's black screen.
            ax.screenHold.cancel();
            ax.hideIndicator();
            return -1;
        }
        return ax.overlayActionStart(callerName, action, p.optString(PARAM_CALLER_ID, ""));
    }

    /**
     * What follows the answer of a call. Nothing that goes wrong here changes or loses it: the input may be out.
     *
     * @param indicator what startOverlay gave
     */
    private void wrapUp(PhoneAccessibilityService ax, ToastLog.Watch toasts, JSONObject p, JSONObject result, int indicator,
            long leaseTtlMs) {
        try {
            addToasts(ax, toasts, p, result);
        } catch (Throwable t) {
            Log.e(TAG, "messages after a call", t);
        }
        if (indicator < 0) return;
        try {
            finishOverlay(ax, p, result, indicator, leaseTtlMs);
        } catch (Throwable t) {
            Log.e(TAG, "indicator after a call", t);
            try {
                ax.hideIndicator(); // nobody knows what it would stay over
            } catch (Throwable again) {
                // It ends by itself after a while.
            }
        }
    }

    private void finishOverlay(PhoneAccessibilityService ax, JSONObject p, JSONObject result, int indicator, long leaseTtlMs) {
        String code = result != null ? result.optString("error_code", "") : "";
        if ("paused".equals(code) || InputPauseGuard.blocked(ctx) || offLimits(ax, code)) {
            ax.screenHold.cancel();
            // Agents are kept off DroidPod's own screen too, but opening it must not end the owner's black screen.
            if (LegacyScreenCapture.consentPending() || InputPauseGuard.blocked(ctx) || showsProtected(ax)) ax.hideOverlay();
            else ax.hideIndicator();
            return;
        }
        if (!ax.isScreenOn()) {
            // Its lease would stand still with the sleeping phone (see the receiver in BridgeService).
            ax.hideOverlay();
            return;
        }
        ax.overlayActionEnd(indicator, p.optString(PARAM_CALLER_ID, ""), leaseTtlMs);
    }

    /**
     * Whether agents are kept off the whole screen as it is now. A refusal can be about one view or bar
     * of a protected app: that ends only the call that was refused, not what the others do beside it.
     */
    private static boolean offLimits(PhoneAccessibilityService ax, String code) {
        // Looking for DroidPod's own screen and pages costs a little; nothing else is refused for them.
        boolean refused = "blocked_app".equals(code) || "protected_ui".equals(code);
        if (!refused) return LegacyScreenCapture.consentPending() || mayShowProtected(ax);
        try {
            ax.guardScreen(true);
            return false;
        } catch (BridgeException | Ask.AppSlow e) {
            return true;
        }
    }

    /** Whether a protected app is on the screen, or one that does not say who it is. */
    private static boolean mayShowProtected(PhoneAccessibilityService ax) {
        try {
            return ax.sensitiveOnScreen() != null;
        } catch (Ask.AppSlow e) {
            return true;
        }
    }

    /** Whether a protected app is known to be on the screen: one that does not say who it is ends no black screen. */
    private static boolean showsProtected(PhoneAccessibilityService ax) {
        try {
            return ax.sensitiveOnScreen() != null;
        } catch (Ask.AppSlow e) {
            return ax.isProtectedListed();
        }
    }

    /** @param before the window an input was for, or null when it named none */
    private JSONObject failure(BridgeException e, JSONObject p, boolean mutating, PhoneAccessibilityService.Snapshot before) {
        JSONObject out = e.toJson(mutating);
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        if (!p.optBoolean("return_tree", true)) {
            out.remove("screen");
        } else if (e.attachScreen && ax != null && !out.has("screen") && !InputPauseGuard.blocked(ctx)) {
            try {
                ax.captureAfterFailure(out, p, before);
            } catch (Throwable ignored) {
                // The refusal stands without a screen.
            }
        }
        return out;
    }

    /**
     * The answer of a call that ended with an error of DroidPod's own. What was known by then stays, unless another
     * input had just gone out.
     *
     * @param input it may have done something
     */
    private static JSONObject broken(String action, Throwable t, JSONObject p, boolean input, boolean mutating) {
        Log.e(TAG, "RPC " + action + " failed", t);
        JSONObject out = Ask.wholeResult();
        if (out != null) {
            try {
                // They were set in case an app gives no answer.
                for (String why : new String[] {"stopped_by", "submit_reason"}) {
                    if ("app_slow".equals(out.opt(why))) out.put(why, "internal_error");
                }
            } catch (JSONException impossible) {
                throw new AssertionError(impossible);
            }
            return unread(out, p, "internal_error", "Read the screen again.");
        }
        return (input ? BridgeException.unknown("internal_error", String.valueOf(t))
                : BridgeException.failed("internal_error", String.valueOf(t))).toJson(mutating);
    }

    /** For the caller of {@link #dispatch}, when no answer came out of it. */
    static JSONObject lost(String action, Throwable t) {
        return broken(action, t, new JSONObject(), true, MUTATING.contains(action));
    }

    /** What is left of an answer that is too large for the memory: what became of the input, without the screen. */
    static JSONObject brief(JSONObject result) throws JSONException {
        JSONObject out = new JSONObject();
        for (java.util.Iterator<String> keys = result.keys(); keys.hasNext();) {
            String k = keys.next();
            Object v = result.opt(k);
            if (v instanceof Boolean || v instanceof Number || v instanceof String && ((String) v).length() <= 500) out.put(k, v);
        }
        if (out.has("error_code")) return out;
        if (out.has("outcome") || out.has("matched")) return out.put("screen_unread", "internal_error");
        return out.put("error_code", "internal_error").put("error", "The answer is too large for the memory of the phone.");
    }

    /** The answer of a call that ended because an app does not answer. An input that went out stays one. */
    private static JSONObject slow(JSONObject p, boolean mutating) {
        JSONObject out = Ask.result();
        if (out == null) {
            String msg = "An app on the screen does not answer.";
            return (Ask.inputWent() ? BridgeException.unknown("app_slow", msg + " An input had gone out by then: what it did is not known.")
                    : mutating ? BridgeException.notSent("app_slow", msg + " Nothing was sent.")
                    : BridgeException.failed("app_slow", msg)).toJson(mutating);
        }
        return unread(out, p, "app_slow", "The app does not answer: read the screen in a moment.");
    }

    /** Says in the answer of an input or a wait why it comes without the screen. */
    private static JSONObject unread(JSONObject out, JSONObject p, String why, String hint) {
        try {
            boolean wanted = p.optBoolean("return_tree", true) || Boolean.TRUE.equals(p.opt("return_screenshot"));
            if (wanted && !out.has("screen") && !out.has("error_code")) {
                out.put("screen_unread", why);
                if (BridgeException.SENT.equals(out.opt("outcome")) && !out.has("hint")) {
                    out.put("hint", "The input was sent, do not repeat it. " + hint);
                }
            }
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
        return out;
    }

    /**
     * Runs r while no input does. The updater marks the start of an install
     * this way: the input before it can finish and report what it did, and
     * the ones after it are turned away.
     */
    static void betweenInputs(Runnable r) {
        inputLocks.betweenInputs(r);
    }

    /**
     * Null for a call that uses no screen or names a window that is not there.
     *
     * @param app the app of the window p names
     */
    private static ToastLog.Watch watchToasts(PhoneAccessibilityService ax, JSONObject p, String app, boolean input) {
        if (ax == null) return null;
        if ((app == null || app.isEmpty()) && PhoneAccessibilityService.hasWindowParam(p)) return null;
        return ToastLog.begin(p.optString(PARAM_CALLER_ID, ""), app, input);
    }

    private void addToasts(PhoneAccessibilityService ax, ToastLog.Watch toasts, JSONObject p, JSONObject result) {
        if (toasts == null || result == null) return;
        boolean show = ToastLog.waiting(toasts) && !HOLD_CANCELLATIONS.contains(result.optString("error_code"))
                && !InputPauseGuard.blocked(ctx) && !mayShowProtected(ax);
        String app = null;
        try {
            app = ax.appInWindow(p);
        } catch (Ask.AppSlow e) {
            // Nobody knows, as for a window that is gone.
        }
        ToastLog.end(ctx, toasts, app, result, show);
        // The input did do something, and the toast says what.
        if (!result.has("messages")) return;
        result.remove("tree_unchanged");
        if (result.optString("hint").startsWith(PhoneAccessibilityService.UNCHANGED)) result.remove("hint");
    }

    private static JSONObject updateRunning() {
        return BridgeException.notSent(UpdateRules.RUNNING,
                "DroidPod is installing an update and is about to restart.").toJson(true);
    }

    /** The window that p names by now, or null. */
    private static PhoneAccessibilityService.Snapshot nextWindow(PhoneAccessibilityService service, JSONObject p) {
        try {
            return service.inputWindow(p, true);
        } catch (BridgeException e) {
            return null;
        }
    }

    private static boolean moveInputLock(int from, int to, String action, String owner) {
        if (from == to) return true;
        if (!inputLocks.tryWindow(to, action, owner).ok) return false;
        inputLocks.releaseWindow(from);
        return true;
    }

    private static void releaseInputLock(int windowId) {
        if (windowId >= 0) inputLocks.releaseWindow(windowId);
        else inputLocks.releaseGlobal();
    }

    private static JournalEntry journalBegin(String action, JSONObject p) {
        JournalEntry e = new JournalEntry();
        e.client = p.optString(PARAM_CALLER_ID, "");
        e.tool = "phone_" + action;
        e.ts = System.currentTimeMillis();
        e.summary = summarize(action, p);
        synchronized (journal) {
            journal.addLast(e);
            JournalEntry oldest = null;
            int own = 0;
            for (JournalEntry o : journal) {
                if (!o.client.equals(e.client)) continue;
                if (oldest == null) oldest = o;
                own++;
            }
            if (own > JOURNAL_SIZE) e.olderGone = journal.remove(oldest);
            while (journal.size() > JOURNAL_MAX) {
                journal.removeFirst();
                journalCut = true;
            }
        }
        return e;
    }

    private static void journalEnd(JournalEntry e, JSONObject result) {
        synchronized (journal) {
            e.outcome = result.optString("outcome", BridgeException.UNKNOWN);
            e.errorCode = result.has("error_code") ? result.optString("error_code") : null;
            e.tookMs = System.currentTimeMillis() - e.ts;
            String pkg = result.optString("package", "");
            if (!pkg.isEmpty() && !e.summary.contains(pkg)) e.summary += " -> " + pkg;
        }
    }

    /**
     * Access of this client, or of all with null, ended. Not for a pause: what it did to an input
     * is just what the list is asked about.
     */
    static void forgetInputs(String client) {
        synchronized (journal) {
            journal.removeIf(e -> client == null || e.client.equals(client));
        }
    }

    private static JSONArray journalJson(String client) throws Exception {
        JSONArray arr = new JSONArray();
        synchronized (journal) {
            for (JournalEntry e : journal) {
                if (!e.client.equals(client)) continue;
                JSONObject o = new JSONObject();
                o.put("tool", e.tool);
                o.put("ts", e.ts);
                o.put("outcome", e.outcome);
                o.put("summary", e.summary);
                if (e.errorCode != null) o.put("error_code", e.errorCode);
                if (e.tookMs >= 0) o.put("took_ms", e.tookMs);
                arr.put(o);
            }
        }
        return arr;
    }

    /**
     * Where the client's list begins, or "" once inputs of this process are missing from it as well. An input whose
     * answer got lost because the process ended is not in it, and that must not read as if it was never sent.
     */
    private static String journalNote(String client) {
        synchronized (journal) {
            if (journalCut) return "";
            for (JournalEntry e : journal) if (e.olderGone && e.client.equals(client)) return "";
        }
        return Edition.NAME + " started at " + JOURNAL_FROM + ". Inputs from before that are not listed here, so one that is"
                + " missing may still have gone out.";
    }

    static String shorten(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    /** Which pixels the coordinates of an input count, by the same defaults the input uses. */
    private static String pixels(JSONObject p) {
        String space = p.isNull("coord_space") ? "" : p.optString("coord_space");
        if ("screenshot".equals(space)) return " screenshot px";
        return "window".equals(space) ? " window px" : " screen px";
    }

    /**
     * The first key of a selector with its value, or null when it has none.
     *
     * @param text whether text may be named: for an input field it is what the field held, typed as well
     */
    private static String nameOf(JSONObject sel, boolean text) {
        if (text && sel.has("text")) return "text=\"" + shorten(sel.optString("text")) + "\"";
        if (sel.has("res_id")) return "res_id=" + sel.optString("res_id");
        if (sel.has("desc")) return "desc=\"" + shorten(sel.optString("desc")) + "\"";
        if (sel.has("hint")) return "hint=\"" + shorten(sel.optString("hint")) + "\"";
        if (sel.has("text_regex")) return "text_regex";
        if (sel.has("class")) return "class=" + shorten(sel.optString("class"));
        if (sel.has("editable")) return "editable=" + sel.optBoolean("editable");
        if (sel.has("clickable")) return "clickable=" + sel.optBoolean("clickable");
        return null;
    }

    /** What the input was, without its payload: typed text and reply bodies stay out of the journal. */
    private static String summarize(String action, JSONObject p) {
        switch (action) {
            case "clipboard":
                if ("read".equals(p.opt("action"))) return "clipboard read";
                if ("write".equals(p.opt("action"))) return "clipboard write";
                return "clipboard";
            case "files": {
                // file_id, filename and payload stay out of the journal.
                String op = p.optString("action", "");
                if ("write".equals(op)) return "write -> " + shorten(p.optString("destination", ""));
                if ("list".equals(op)) return "list " + shorten(p.optString("location", FileRules.LOC_INBOX));
                if ("get".equals(op)) return "get";
                return "copy -> " + shorten(p.optString("destination", ""));
            }
            case "click": {
                String how;
                if (p.has("node_id")) {
                    how = "node_id=" + p.optInt("node_id");
                } else if (p.has("x") || p.has("y")) {
                    how = "(" + p.optInt("x") + "," + p.optInt("y") + ")" + pixels(p);
                } else {
                    JSONObject sp = p;
                    Object t = p.opt("target");
                    if (t instanceof JSONObject) {
                        sp = (JSONObject) t;
                        how = "";
                    } else if (t instanceof String) {
                        how = "text=\"" + shorten((String) t) + "\"";
                        sp = null;
                    } else {
                        how = "";
                    }
                    if (sp != null) {
                        String named = nameOf(sp, true);
                        if (named != null) how = named;
                        else if (p.has("target")) how = "target";
                        else how = "(" + p.optInt("x") + "," + p.optInt("y") + ")" + pixels(p);
                        if (sp.has("text") && sp.has("res_id")) how += " res_id=" + sp.optString("res_id");
                        if (sp.has("within")) how += " within";
                        if (sp.has("index")) how += " index=" + sp.optInt("index");
                    }
                }
                return (p.optBoolean("double_click") ? "double-click "
                        : p.optBoolean("long_click") ? "long-click " : "click ") + how;
            }
            case "drag": {
                String from = p.has("from_node_id") ? "node_id=" + p.optInt("from_node_id")
                        : p.has("from") ? "from"
                        : "(" + p.optInt("x1") + "," + p.optInt("y1") + ")";
                String to = p.has("to_node_id") ? "node_id=" + p.optInt("to_node_id")
                        : p.has("to") ? "to"
                        : "(" + p.optInt("x2") + "," + p.optInt("y2") + ")";
                return "drag " + from + "->" + to + (p.has("x1") || p.has("x2") ? pixels(p) : "");
            }
            case "pinch": {
                double sc = p.optDouble("scale", Double.NaN);
                String s = Double.isNaN(sc) ? "pinch" : "pinch scale=" + sc;
                if (p.has("node_id")) s += " node_id=" + p.optInt("node_id");
                else if (p.has("center_x")) s += " (" + p.optInt("center_x") + "," + p.optInt("center_y") + ")" + pixels(p);
                return s;
            }
            case "key": {
                int rep = p.optInt("repeat", 1);
                return "key " + p.optString("key") + (rep > 1 ? " x" + rep : "");
            }
            case "type": {
                String s = p.has("text") && !p.isNull("text")
                        ? (p.optBoolean("append") ? "append " : p.optBoolean("at_cursor") ? "insert " : p.has("replace") ? "replace a part with " : "set ")
                                + p.optString("text").length() + " chars"
                        : "no text";
                if (p.has("node_id")) s += " node_id=" + p.optInt("node_id");
                else if (p.has("target")) {
                    JSONObject field = p.optJSONObject("target"); // null for a string, which is a text
                    String named = field == null ? null : nameOf(field, false);
                    s += named == null ? " target" : " " + named;
                    if (field != null && field.has("within")) s += " within";
                    if (field != null && field.has("index")) s += " index=" + field.optInt("index");
                }
                if (p.optBoolean("submit")) s += " +submit";
                return s;
            }
            case "scroll":
                if (p.has("x1")) {
                    return "swipe (" + p.optInt("x1") + "," + p.optInt("y1") + ")->("
                            + p.optInt("x2") + "," + p.optInt("y2") + ")" + pixels(p);
                }
                return p.optString("direction", "down")
                        + (p.has("until_text") ? " until \"" + shorten(p.optString("until_text")) + "\"" : "");
            case "read_list":
                return p.optString("direction", "down")
                        + " max_scrolls=" + p.optInt("max_scrolls", 10)
                        + (p.has("item_res_id") ? " item_res_id=" + shorten(p.optString("item_res_id")) : "");
            case "global_action":
                return p.optString("action");
            case "open_app":
                return p.optString("app") + (p.has("beside") ? " beside " + shorten(p.optString("beside")) : "")
                        + (p.optBoolean("start_page") ? " start_page" : "");
            case "open_url": {
                Uri u = Uri.parse(p.optString("url"));
                return String.valueOf(u.getScheme()) + "://" + (u.getHost() == null ? "" : u.getHost());
            }
            case "share":
                return (p.has("text") ? p.optString("text").length() + " chars" : "file")
                        + " to " + shorten(p.optString("app"));
            case "reply_notification":
                return p.optString("message").length() + " chars"
                        + (p.has("operation_id") ? " op=" + shorten(p.optString("operation_id")) : "");
            case "notification_action":
                // Not the button: its title is the app's text.
                return p.optString("action")
                        + (p.has("operation_id") ? " op=" + shorten(p.optString("operation_id")) : "");
            default:
                return action;
        }
    }

    /** @param screen whether the caller holds the screen for this input */
    private JSONObject dispatchInner(String action, JSONObject p, long deadline, boolean screen) throws Exception {
        // Only tsfunnel's consent handler asks for this; it is not an MCP tool.
        if ("pairing_code".equals(action)) {
            return new JSONObject().put("code", Prefs.getPairingCode(ctx));
        }

        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;

        if ("status".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, NO_KEYS, false, "phone_status", null);
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            BridgeService.refreshPowerAndDataState(ctx);
            boolean accessibilityEnabled = ax != null;
            Boolean accessibilityConfigured = accessibilityEnabled ? Boolean.TRUE : AccessibilityMonitor.configured(ctx);
            boolean notifListenerEnabled = NotificationBridgeService.instance != null;
            boolean notifListenerGranted = NotificationBridgeService.isGranted(ctx);
            boolean batteryOptIgnored = pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
            boolean postNotifsGranted = postNotificationsGranted();

            BridgeState st = BridgeState.get();
            JSONObject out = new JSONObject();
            out.put("standalone_on_phone", true);
            out.put("funnel_ready", st.funnelReady);
            out.put("tailscale_online", st.tsOnline);
            out.put("tailscale_key_expired", st.tsKeyExpired);
            if (st.tsKeyExpiryAt > 0L) out.put("tailscale_key_expiry_at", st.tsKeyExpiryAt);
            if (st.tsKeyExpiringSoon) out.put("tailscale_key_expiring_soon", true);
            out.put("network_mode", Prefs.networkMode(ctx));
            if (TsSupervisor.onlyThroughVpn(ctx)) {
                out.put("vpn", "All of this phone's internet goes through a VPN app, such as a Tailscale exit node."
                        + " When connections drop or time out, look there first.");
            }
            out.put("mcp_url", st.mcpUrl);
            out.put("accessibility_enabled", accessibilityEnabled);
            if (!accessibilityEnabled && accessibilityConfigured != null) {
                out.put("accessibility_configured", accessibilityConfigured);
            }
            out.put("notification_listener_enabled", notifListenerEnabled);
            // Only in the granted-but-not-connected state, so the normal
            // response is unchanged; enabled keeps meaning "tools work".
            if (notifListenerGranted && !notifListenerEnabled) {
                out.put("notification_listener_granted", true);
            }
            out.put("battery_optimization_ignored", batteryOptIgnored);
            out.put("power_save_mode", st.powerSaveMode);
            out.put("background_data_restricted", st.backgroundDataRestricted);
            out.put("post_notifications_granted", postNotifsGranted);
            out.put("screen_on", pm != null && pm.isInteractive());
            LockScreen.describe(ctx, out);
            if (ax != null) {
                ax.hurry(); // asked just when an app hangs
                ax.fillStatus(out);
            } else {
                out.put("foreground_package", PhoneAccessibilityService.lastPackage);
            }
            boolean guard = Prefs.guardSwitchOn(ctx);
            out.put("sensitive_guard", guard);
            // Says only that a protected app is up, never what it shows.
            out.put("sensitive_app_active", ax != null
                    ? ax.sensitiveAppActive()
                    : guard && Prefs.sensitiveApps(ctx).covers(PhoneAccessibilityService.lastPackage));
            if (inputLocks.isBusy()) out.put("busy_with", "phone_" + inputLocks.busyWith());
            java.util.List<InputLocks.Active> activeInputs = inputLocks.active();
            if (!activeInputs.isEmpty()) {
                JSONArray act = new JSONArray();
                for (InputLocks.Active a : activeInputs) {
                    JSONObject o = new JSONObject().put("tool", "phone_" + a.tool);
                    if (a.windowId != null) o.put("window_id", a.windowId);
                    act.put(o);
                }
                out.put("active_inputs", act);
            }

            JSONArray issues = collectStatusIssues(accessibilityEnabled, accessibilityConfigured, notifListenerEnabled,
                    notifListenerGranted, batteryOptIgnored, postNotifsGranted);
            if (issues.length() > 0) out.put("issues", issues);

            out.put("update", Updater.statusJson(ctx));
            String client = p.optString(PARAM_CALLER_ID, "");
            out.put("last_actions", journalJson(client));
            String note = journalNote(client); // after the list: an input that comes in between only takes the note away
            if (!note.isEmpty()) out.put("last_actions_note", note);
            out.put("model", Build.MODEL);
            out.put("android", Build.VERSION.RELEASE);
            out.put("sdk", Build.VERSION.SDK_INT);
            if (LegacyScreenCapture.isLegacy()) {
                out.put("screenshot_consent", LegacyScreenCapture.ready() ? "granted" : "not_granted");
            }
            return out;
        }

        // While the legacy consent dialog is up, the screen is DroidPod's own
        // permission flow: nothing remote may read or drive it, including
        // open_app/open_url which would dismiss or cover the dialog.
        if (LegacyScreenCapture.consentPending()
                && !"status".equals(action) && !"pairing_code".equals(action)) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod is asking for screenshot permission on the phone.");
        }

        // Android 10 and older has no accessibility screenshot; the
        // MediaProjection fallback lives in its own method so the modern
        // path stays untouched. Same guards as the screenshot case below.
        if ("screenshot".equals(action) && LegacyScreenCapture.isLegacy()) {
            if (ax == null) {
                throw AccessibilityMonitor.disconnected(ctx);
            }
            ax.guardScreen(true);
            ax.guardPixels();
            return ax.takeLegacyScreenshotBase64(p);
        }

        if ("list_apps".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, LIST_APPS_KEYS, false, "phone_list_apps", null);
            return listApps(p.optString("query", ""));
        }

        if ("open_app".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, OPEN_APP_KEYS, true, "phone_open_app", null);
            return openApp(p, deadline);
        }

        if ("open_url".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, OPEN_URL_KEYS, true, "phone_open_url", null);
            return openUrl(p, deadline);
        }

        if ("share".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, AppShare.KEYS, true, "phone_share", null);
            return share(p, deadline);
        }

        if ("release".equals(action)) {
            // The client gave the screen up (phone_release); tsfunnel holds the lease itself.
            PhoneAccessibilityService.validateOptions(p, RELEASE_KEYS, false, "phone_release", null);
            // An input goes on when the client that sent it hangs up, and the
            // screen is not free before it has ended.
            final String callerId = p.optString(PARAM_CALLER_ID, "");
            final boolean displayInUse = p.optBoolean("display_in_use");
            String running = inputLocks.release(callerId, () -> {
                // This can arrive late, when another client is using the screen already.
                if (ax != null && !displayInUse && screenCaller.equals(callerId)) ax.screenHold.cancel();
            });
            if (running != null) {
                throw BridgeException.failed("busy",
                        "An input (phone_" + running + ") is still running on the phone.");
            }
            if (ax != null) ax.overlayRelease(callerId);
            return new JSONObject().put("released", true);
        }

        if ("update".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, NO_KEYS, true, "phone_update", null);
            // Leaves a second to answer in after a check that took all it could.
            return Updater.fromAgent(ctx, p.optString(PARAM_CALLER_ID, ""),
                    Math.max(1000L, deadline - SystemClock.uptimeMillis() - 1000L));
        }

        if ("get_notifications".equals(action) || "reply_notification".equals(action)
                || "notification_action".equals(action)) {
            boolean reply = !"get_notifications".equals(action);
            NotificationBridgeService ns = NotificationBridgeService.instance;
            if (ns == null) {
                if (NotificationBridgeService.isGranted(ctx)) {
                    String msg = "Notification access is granted for " + Edition.NAME + ", but Android has not "
                            + "connected the listener. Right after an update this can take a moment. "
                            + "If it stays, turn Notification access for " + Edition.NAME + " off and on again "
                            + "on the phone.";
                    throw reply ? BridgeException.notSent("notification_listener_unbound", msg)
                            : BridgeException.failed("notification_listener_unbound", msg);
                }
                String msg = "Notification access is not enabled for " + Edition.NAME + " on the phone.";
                throw reply ? BridgeException.notSent("notification_listener_disabled", msg)
                        : BridgeException.failed("notification_listener_disabled", msg);
            }
            if ("notification_action".equals(action)) {
                return ns.actions.run(p, p.optString(PARAM_CALLER_ID, ""), screen);
            }
            if (reply) return ns.reply(p, p.optString(PARAM_CALLER_ID, ""));
            PhoneAccessibilityService.validateOptions(p, NOTIFICATIONS_KEYS, false, "phone_notifications", null);
            return ns.getNotifications(
                    p.optString("package_filter", ""),
                    PhoneAccessibilityService.boundedInt(p, "limit", 30, 1, 100, false),
                    p.optBoolean("only_replyable", false));
        }

        if ("files".equals(action)) {
            return PhoneFiles.dispatch(ctx, ax, p);
        }

        if (ax == null) {
            throw AccessibilityMonitor.disconnected(ctx);
        }

        // tsfunnel asks this for its leases; it is not an MCP tool and reads no content.
        if ("same_window".equals(action)) {
            return ax.sameWindow(p);
        }

        // Reading the tree of DroidPod's own screen is allowed (the pairing code
        // is redacted); capturing its pixels or operating it is not.
        boolean readsTree = "get_tree".equals(action) || "wait".equals(action) || "find".equals(action);
        // phone_wait looks at the guard itself, each time.
        if (!"wait".equals(action) && (readsTree || SCREEN_INPUTS.contains(action))) {
            ax.guardScreen(!readsTree);
        }

        if ("get_tree".equals(action)) {
            return ax.getTree(p);
        }
        if ("find".equals(action)) {
            return ax.find(p);
        }
        if ("get_pixels".equals(action)) {
            return ax.getPixels(p);
        }
        if ("ocr".equals(action)) {
            return ax.runOcr(p);
        }
        if ("screenshot".equals(action)) {
            ax.guardPixels();
            return ax.takeScreenshotBase64(p);
        }
        if ("wait".equals(action)) {
            return ax.waitPatiently(p, deadline);
        }
        if ("click".equals(action)) {
            return ax.click(p);
        }
        if ("clipboard".equals(action)) {
            PhoneAccessibilityService.validateOptions(p, CLIPBOARD_KEYS, true, "phone_clipboard", null);
            ax.guardInput(false);
            if ("read".equals(p.opt("action")) && !p.has("text")) {
                return ClipboardActivity.read(ax, deadline);
            }
            if ("write".equals(p.opt("action")) && p.opt("text") instanceof String) {
                return ClipboardActivity.write(ax, p.getString("text"));
            }
            throw BridgeException.notSent("invalid_args", "Use read without text or write with text.");
        }
        if ("type".equals(action)) {
            return ax.typeText(p, deadline);
        }
        if ("scroll".equals(action)) {
            return ax.scroll(p, deadline);
        }
        if ("drag".equals(action)) {
            return ax.drag(p);
        }
        if ("pinch".equals(action)) {
            return ax.pinch(p);
        }
        if ("key".equals(action)) {
            return ax.pressKey(p, deadline);
        }
        if ("global_action".equals(action)) {
            return ax.performGlobal(p);
        }
        if ("read_list".equals(action)) {
            return ax.readList(p, deadline);
        }

        throw BridgeException.notSent("unknown_action", "Unknown action: " + action);
    }

    private JSONObject listApps(String query) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);
        String q = query == null ? "" : query.trim().toLowerCase();
        JSONArray arr = new JSONArray();
        for (ResolveInfo ri : apps) {
            String label = ri.loadLabel(pm).toString();
            String pkg = ri.activityInfo.packageName;
            if (!q.isEmpty() && !label.toLowerCase().contains(q) && !pkg.toLowerCase().contains(q)) {
                continue;
            }
            JSONObject item = new JSONObject();
            item.put("name", label);
            item.put("package", pkg);
            arr.put(item);
        }
        JSONObject out = new JSONObject();
        out.put("count", arr.length());
        out.put("apps", arr);
        return out;
    }

    /** Launching into a dark or locked screen does nothing an agent could use. Opens what opens without a PIN. */
    private void requireUsableScreen() throws BridgeException {
        if (!PhoneAccessibilityService.wakeScreen(ctx)) {
            throw BridgeException.notSent("wake_failed",
                    "The screen is off and this device does not let a background service wake it.");
        }
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        boolean open = ax != null ? ax.openLockScreen() : LockScreen.dismiss(ctx);
        // That can take seconds, and the owner may have paused DroidPod meanwhile.
        if (Prefs.isPaused(ctx)) throw BridgeException.guarded("paused", "DroidPod is paused on the phone.");
        if (!open) throw LockScreen.refusal(ctx);
    }

    /** The same without opening anything, for what is not wake, open_app or open_url. Works without the accessibility service. */
    private void requireOpenScreen() throws BridgeException {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) throw BridgeException.notSent("screen_off", "The screen is off.");
        if (LockScreen.isShowing(ctx)) throw LockScreen.refusal(ctx);
    }

    /** Of the global actions only home and recents say what is to be in front. */
    private static boolean opens(String action, JSONObject p) {
        if (!"global_action".equals(action)) return OPENING.contains(action);
        String a = p.optString("action");
        return "home".equals(a) || "recents".equals(a);
    }

    private boolean screenOpen() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isInteractive() && !LockScreen.isShowing(ctx);
    }

    /** Resolves a package name or display name to one launchable package, never guessing between several. */
    private String resolveApp(String appQuery) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        String query = appQuery.trim();
        if (pm.getLaunchIntentForPackage(query) != null) return query;

        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        String q = query.toLowerCase();
        Map<String, String> exact = new LinkedHashMap<>();
        Map<String, String> partial = new LinkedHashMap<>();
        Map<String, String> alike = new LinkedHashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(mainIntent, 0)) {
            String label = ri.loadLabel(pm).toString();
            String pkg = ri.activityInfo.packageName;
            String l = label.toLowerCase();
            String k = pkg.toLowerCase();
            if (l.equals(q) || k.equals(q)) exact.put(pkg, label);
            else if (l.contains(q) || k.contains(q)) partial.put(pkg, label);
            else if (q.length() >= ALIKE && l.startsWith(q.substring(0, ALIKE))) alike.put(pkg, label);
        }
        Map<String, String> pool = !exact.isEmpty() ? exact : partial;
        if (pool.isEmpty()) {
            // phone_list_apps with the same words finds no more than this did.
            throw BridgeException.notSent("app_not_found", "No launchable app matches \"" + appQuery + "\".")
                    .put("candidates", alike.isEmpty() ? null : firstApps(alike))
                    .put("hint", "No app with an icon has this in its name or package. It is not installed or has another name here: "
                            + (alike.isEmpty() ? "" : "candidates have names that begin like it, and ") + "phone_list_apps without query lists all.");
        }
        if (pool.size() > 1) {
            throw BridgeException.notSent("ambiguous_app", pool.size() + " apps match \"" + appQuery + "\".")
                    .put("candidates", firstApps(pool));
        }
        return pool.keySet().iterator().next();
    }

    /** How many letters a name has to begin with like the one that no app has, to be worth a mention: Messaging for Messages. */
    private static final int ALIKE = 4;

    private static JSONArray firstApps(Map<String, String> names) throws JSONException {
        JSONArray out = new JSONArray();
        for (Map.Entry<String, String> e : names.entrySet()) {
            if (out.length() >= 8) break;
            out.put(new JSONObject().put("name", e.getValue()).put("package", e.getKey()));
        }
        return out;
    }

    /**
     * When to stop waiting for an app to come up, as an uptime. Leaves time to
     * settle on the new screen and read it before the RPC deadline. Near the
     * end of a script there is less than that: the wait then gets half of it,
     * since both normally take a fraction of their limit.
     */
    private static long openWaitEnd(JSONObject p, Integer timeoutMs, long deadline) throws BridgeException {
        long timeout = timeoutMs == null ? OPEN_WAIT_MS : timeoutMs;
        long now = SystemClock.uptimeMillis();
        long left = Math.max(0, deadline - now);
        return now + Math.min(timeout, Math.max(left - PhoneAccessibilityService.finishReserveMs(p), left / 2));
    }

    private static long until(long end) {
        return Math.max(0, end - SystemClock.uptimeMillis());
    }

    /**
     * How an app is opened: one that is open comes back as it was left. Without SINGLE_TOP a start activity that
     * shows a link gets a second, empty one on top of it, and without RESET_TASK_IF_NEEDED so does any other
     * activity that a link, a share or a notification opened first.
     */
    private static final int AS_LEFT = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            | Intent.FLAG_ACTIVITY_SINGLE_TOP;

    private JSONObject openApp(JSONObject p, long deadline) throws Exception {
        PhoneAccessibilityService.parseSettle(p, true);
        Integer timeoutMs = p.has("timeout_ms")
                ? PhoneAccessibilityService.boundedInt(p, "timeout_ms", 0, 0, OPEN_WAIT_MAX_MS, true) : null;
        if (Selector.blank(p.optString("app", ""))) throw BridgeException.notSent("invalid_args", "app is required.");
        String targetPkg = allowedApp(p.optString("app"));
        Intent launch = launchIntent(targetPkg);
        boolean startPage = p.optBoolean("start_page");
        if (startPage && p.has("beside")) {
            throw BridgeException.notSent("invalid_args", "start_page and beside cannot be combined.");
        }
        if (p.has("beside")) return openBeside(p, targetPkg, launch, timeoutMs, deadline);
        if (startPage && BridgeService.PACKAGE.equals(targetPkg)) {
            throw BridgeException.guarded("protected_ui", "DroidPod does not close its own pages for an agent.");
        }
        requireUsableScreen();

        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        // Before anything is looked up: Android does not list the apps under the shade.
        if (ax != null) ax.closeShade();
        PhoneAccessibilityService.Snapshot before = ax != null ? ax.snapshot() : null;
        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("package", targetPkg);
        // In a part of a split screen it is there already, and a start could cover its page with its start page.
        if (ax != null && ax.partOf(targetPkg) != null) {
            if (startPage) {
                throw BridgeException.notSent("invalid_args", "start_page does not work while the app shares the screen"
                        + " with another one: it keeps its page there.")
                        .put("hint", "Nothing was opened. Go back in the app itself, or end the split screen first.");
            }
            InputPauseGuard.beforeInput(ctx);
            Ask.result(out.put("launched", JSONObject.NULL));
            finishFocused(out, ax, targetPkg, before, p);
            putLaunched(out, ax, targetPkg, ax.isListed(targetPkg));
            return out;
        }
        launch.addFlags(AS_LEFT | (startPage ? Intent.FLAG_ACTIVITY_CLEAR_TASK : 0));
        try {
            InputPauseGuard.beforeInput(ctx);
            ctx.startActivity(launch);
        } catch (RuntimeException e) {
            throw BridgeException.notSent("launch_failed", String.valueOf(e.getMessage()));
        }

        if (ax != null) {
            Ask.result(out.put("launched", JSONObject.NULL));
            // startActivity only queues the launch; say whether the app really came up.
            long end = openWaitEnd(p, timeoutMs, deadline);
            boolean up = startPage ? ax.waitForStartPage(targetPkg, before, until(end))
                    : ax.waitForForeground(targetPkg, before, until(end));
            ax.finishAction(out, before, SystemClock.uptimeMillis(), p);
            putLaunched(out, ax, targetPkg, up);
            // In front with the page it had is not what was asked for. The Files app brings its old page back at times.
            if (startPage && !up && ax.newWindowOf(targetPkg, before) < 0) {
                out.put("launched", false);
                if (targetPkg.equals(ax.frontApp())) {
                    out.put("hint", "The app is in front, but with a page it had before. Go back to its start page in the app.");
                }
            }
        }
        return out;
    }

    /** Gives the focus to the app that shows page, if there is one, and adds the screen: its tree in any case. */
    private static void finishFocused(JSONObject out, PhoneAccessibilityService ax, String page,
            PhoneAccessibilityService.Snapshot before, JSONObject p) throws Exception {
        long at = SystemClock.uptimeMillis();
        Integer unfocused = page == null ? null : ax.focusApp(page);
        ax.finishAction(out, before, at, unfocused == null ? p : new JSONObject(p.toString()).put("window", unfocused));
    }

    /** Whether pkg came up, and what is in front instead of it or on top of it, such as a permission prompt. */
    private static void putLaunched(JSONObject out, PhoneAccessibilityService ax, String pkg, boolean up)
            throws JSONException {
        String front = ax.frontApp();
        out.put("launched", up || pkg.equals(front));
        if (front != null && !pkg.equals(front) && !front.equals(out.opt("beside"))) out.put("in_front", front);
    }

    /** The one launchable app a caller names by package or display name, unless Sensitive App Guard protects it. */
    private String allowedApp(String query) throws Exception {
        boolean guard = Prefs.sensitiveGuardEnabled(ctx);
        // Checked on the request as well, so a protected package is refused
        // the same way whether or not it is installed.
        if (guard && Prefs.sensitiveApps(ctx).covers(query.trim())) throw BridgeException.blockedApp(query.trim());
        String pkg = resolveApp(query);
        if (guard && Prefs.sensitiveApps(ctx).covers(pkg)) throw BridgeException.blockedApp(pkg);
        return pkg;
    }

    private Intent launchIntent(String pkg) throws BridgeException {
        Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) {
            throw BridgeException.notSent("app_not_found", "No launchable app matches \"" + pkg + "\".");
        }
        // As its icon does: beside another app Android knows an app that is open by the very same intent only.
        return launch.setPackage(null);
    }

    /**
     * Opens an app next to another one: first the app that is to stay, which has to be in front,
     * then the new one in the other half (see {@link SplitActivity}). An app that is on the screen
     * already is the one that stays, and is not started again. Android alone decides which
     * half that is, what gives way and whether the screen can be shared at all, so the result says
     * split only for two windows that are really there. An app can show a page of another package,
     * such as the search of the settings; its window is then the one with that page.
     */
    private JSONObject openBeside(JSONObject p, String pkg, Intent launch, Integer timeoutMs, long deadline)
            throws Exception {
        if (Selector.blank(p.optString("beside", ""))) throw BridgeException.notSent("invalid_args", "beside is blank.");
        String beside = allowedApp(p.optString("beside"));
        if (beside.equals(pkg)) {
            throw BridgeException.notSent("invalid_args", "app and beside are the same app (" + pkg + ").");
        }
        if (BridgeService.PACKAGE.equals(pkg) || BridgeService.PACKAGE.equals(beside)) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod's own screen next to an app would block every input to that app.");
        }
        Intent first = launchIntent(beside);
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        if (ax == null) {
            throw AccessibilityMonitor.disconnected(ctx);
        }
        requireUsableScreen();

        ax.guardNeighbour(pkg, beside);
        // Android does not list the apps under the shade, so only now it is sure which are there.
        if (ax.closeShade()) ax.guardNeighbour(pkg, beside);
        PhoneAccessibilityService.Snapshot before = ax.snapshot();
        // What the two apps show: their own package, or that of a page in them.
        String page = pkg, besidePage = beside;
        if (ax.sideBySide(pkg, beside) != null) {
            InputPauseGuard.beforeInput(ctx);
        } else {
            Rect kept = ax.partOf(beside);
            boolean there = kept != null || ax.inFrontAlone(beside);
            // The new app is there and the other one is not: then the new one stays, and gets the focus at the end.
            boolean turned = false;
            if (!there) {
                kept = ax.partOf(pkg);
                there = turned = kept != null || ax.inFrontAlone(pkg);
            }
            String stays = turned ? pkg : beside, comes = turned ? beside : pkg;
            String stayed = stays, came = null;
            // otherWay: the second try, with the end of the wait for the split that the first one had
            boolean direct = directFirst, otherWay = false;
            Set<String> pair = new HashSet<>(Arrays.asList(pkg, beside));
            boolean alone = false; // the app came up, and without the other one
            boolean[] question = {false};
            long splitEnd = 0;
            for (boolean again = false; ; again = true) {
                Intent one = (turned ? launch : first).setFlags(AS_LEFT);
                Intent second = (turned ? first : launch).setFlags(AS_LEFT | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
                SplitActivity.Request request = new SplitActivity.Request(one, second,
                        InputPauseGuard.request(ctx), there, kept);
                if (direct) request.direct();
                boolean asked = false;
                try {
                    InputPauseGuard.beforeInput(ctx);
                    try {
                        SplitActivity.open(ctx, request);
                    } catch (RuntimeException e) {
                        throw launchFailed(again, String.valueOf(e.getMessage()));
                    }
                    long end = openWaitEnd(p, null, deadline);
                    PhoneAccessibilityService.Snapshot half = before;
                    if (!request.awaitFirst(until(end))) {
                        if (!again) stayed = null;
                    } else if (request.stayedInFront()) {
                        asked = request.awaitSecond(until(end));
                    } else {
                        stayed = ax.waitForPageOf(stays, before, until(end));
                        if (stayed != null) {
                            InputPauseGuard.beforeInput(ctx);
                            half = ax.snapshot();
                            half.apps.addAll(before.apps); // what the first app hid can come back
                            asked = request.openSecond(ax.besideOthers(stayed), until(end));
                        }
                    }
                    if (asked) {
                        long fresh = openWaitEnd(p, timeoutMs, deadline);
                        splitEnd = otherWay ? Math.min(splitEnd, fresh) : fresh;
                        came = ax.waitForSplit(comes, stayed, half, until(splitEnd), question);
                    }
                } finally {
                    request.end();
                }
                if (request.refusal() != null) {
                    throw launchFailed(again || request.openedFirst(), String.valueOf(request.refusal().getMessage()));
                }
                // The activity opens nothing once DroidPod was paused; then the answer has to say so.
                if (!asked && InputPauseGuard.blocked(ctx)) InputPauseGuard.beforeInput(ctx);
                if (!again && !request.openedFirst()) {
                    throw launchFailed(false, "Android did not let DroidPod open the two apps.");
                }
                // Until the activity is gone, the app in front would read as DroidPod.
                if (BridgeService.PACKAGE.equals(ax.frontApp())) request.awaitClosed(600);
                alone |= came == null && ax.inFrontAlone(comes);
                if (came != null) {
                    apart.remove(pair);
                    if (otherWay && (request.openedDirectly() || request.openedFromItsHalf())) directFirst = request.openedDirectly();
                } else if (otherWay && asked && alone && !question[0]) {
                    apart.add(pair);
                }
                // Opening the app from the other half was never seen on One UI. If no split came of it, Android is
                // asked once more for the app itself, in what is left of the wait; or the other way round, once that
                // has proved right. A question of Android's would be there again.
                if (!again && came == null && stayed != null && !question[0]
                        && (request.openedFromItsHalf() || request.openedDirectly())
                        && !apart.contains(pair) && until(splitEnd) >= SECOND_TRY_MS) {
                    ax.guardNeighbour(pkg, beside);
                    kept = ax.partOf(stayed);
                    there = kept != null || ax.inFrontAlone(stayed);
                    direct = !direct;
                    otherWay = true;
                    continue;
                }
                // An app from the first half of an earlier split comes back as its old partner in its place. That
                // pair is broken up now, and the same start brings the app; a page in it just stays.
                if (again || came == null || came.equals(comes)
                        || ctx.getPackageManager().getLaunchIntentForPackage(came) == null) break;
                kept = ax.partOf(stayed);
                there = true;
                if (kept == null) break;
            }
            page = turned ? stayed : came;
            besidePage = turned ? came : stayed;
        }

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("package", pkg);
        out.put("beside", beside);
        Ask.result(out.put("split", JSONObject.NULL).put("launched", JSONObject.NULL));
        // The next input without a window goes to the app as well.
        finishFocused(out, ax, page, before, p);
        JSONArray windows = besidePage == null ? null : ax.sideBySide(page == null ? pkg : page, besidePage);
        out.put("split", windows != null);
        if (windows != null) out.put("windows", windows);
        putLaunched(out, ax, pkg, windows != null || page != null && ax.isListed(page));
        return out;
    }

    /** @param opened whether an app was opened before that */
    private static BridgeException launchFailed(boolean opened, String why) {
        return opened ? BridgeException.unknown("launch_failed", why).withScreen()
                : BridgeException.notSent("launch_failed", why);
    }

    private JSONObject openUrl(JSONObject p, long deadline) throws Exception {
        PhoneAccessibilityService.SettleMode settleMode = PhoneAccessibilityService.parseSettle(p, true);
        Integer timeoutMs = p.has("timeout_ms")
                ? PhoneAccessibilityService.boundedInt(p, "timeout_ms", 0, 0, OPEN_WAIT_MAX_MS, true) : null;
        String url = p.optString("url", "").trim();
        if (url.isEmpty()) throw BridgeException.notSent("invalid_args", "url is required.");
        String waitPkg = p.isNull("wait_package") ? null : p.optString("wait_package").trim();
        if (waitPkg != null && waitPkg.isEmpty()) {
            throw BridgeException.notSent("invalid_args", "wait_package is blank.");
        }
        if (timeoutMs != null && waitPkg == null) {
            throw BridgeException.notSent("invalid_args", "timeout_ms needs wait_package.");
        }
        // Uri.parse, never Intent.parseUri: an intent: URL could name any
        // component and carry arbitrary extras.
        Uri uri = Uri.parse(url).normalizeScheme();
        String scheme = uri.getScheme();
        if (scheme == null || scheme.isEmpty()) {
            throw BridgeException.notSent("invalid_url", "The URL needs a scheme, such as https://.");
        }
        if (BLOCKED_SCHEMES.contains(scheme)) {
            throw BridgeException.notSent("blocked_scheme", "The " + scheme + ": scheme is never opened.");
        }
        boolean web = "http".equals(scheme) || "https".equals(scheme);
        if (web && (uri.getHost() == null || uri.getHost().isEmpty())) {
            throw BridgeException.notSent("invalid_url", "The URL has no host.");
        }
        if (!web && !p.optBoolean("allow_deep_link", false)) {
            throw BridgeException.notSent("deep_link_not_allowed",
                    "Only http and https open by default; " + scheme + ": needs allow_deep_link.");
        }
        // DroidPod's own pages act for the phone's owner; an agent never opens
        // them on the phone itself (see SafeUrls.isOwnHost). tsfunnel refuses
        // these too; this is the second layer.
        String ownUrl = BridgeState.get().mcpUrl;
        if (SafeUrls.isOwnHost(url, ownUrl)
                || (uri.getHost() != null && SafeUrls.isOwnHost("https://" + uri.getHost(), ownUrl))) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod's own pages cannot be opened on the phone by an agent.");
        }
        Intent view = new Intent(Intent.ACTION_VIEW, uri);
        view.addCategory(Intent.CATEGORY_BROWSABLE);
        view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ResolveInfo handler = ctx.getPackageManager().resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY);
        String handlerPkg = handler != null && handler.activityInfo != null ? handler.activityInfo.packageName : null;
        // A link can be a side door into a protected app.
        if (handlerPkg != null && Prefs.sensitiveGuardEnabled(ctx) && Prefs.sensitiveApps(ctx).covers(handlerPkg)) {
            throw BridgeException.blockedApp(handlerPkg);
        }
        if (waitPkg != null) {
            // Refused like open_app refuses it, so the wait never tells when a protected app is up.
            if (Prefs.sensitiveGuardEnabled(ctx) && Prefs.sensitiveApps(ctx).covers(waitPkg)) {
                throw BridgeException.blockedApp(waitPkg);
            }
            // Launchable apps only, as phone_list_apps lists them: whether any
            // other package is installed is nothing a client can ask.
            if (ctx.getPackageManager().getLaunchIntentForPackage(waitPkg) == null) {
                throw BridgeException.notSent("app_not_found",
                        "wait_package " + waitPkg + " is not a launchable app on this phone.");
            }
        }
        requireUsableScreen();

        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        // Without a handler nothing will open.
        if (ax != null && handler != null) ax.closeShade();
        PhoneAccessibilityService.Snapshot before = ax != null ? ax.snapshot() : null;
        try {
            InputPauseGuard.beforeInput(ctx);
            ctx.startActivity(view);
        } catch (ActivityNotFoundException e) {
            throw BridgeException.notSent("no_handler", "No app on the phone opens " + scheme + ": links.");
        } catch (RuntimeException e) {
            throw BridgeException.notSent("launch_failed", String.valueOf(e.getMessage()));
        }

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        Ask.result(out);
        if (ax != null) {
            boolean wantTree = p.optBoolean("return_tree", true);
            boolean waitChange = (wantTree || PhoneAccessibilityService.hasExplicitSettle(p))
                    && settleMode != PhoneAccessibilityService.SettleMode.NONE;
            if (waitPkg != null) {
                out.put("launched", JSONObject.NULL);
                ax.finishLink(out, before, p, waitPkg, waitPkg.equals(handlerPkg),
                        openWaitEnd(p, timeoutMs, deadline));
            } else {
                if (waitChange) ax.waitForChange(before, PhoneAccessibilityService.changeWaitMs(settleMode));
                ax.finishAction(out, before, SystemClock.uptimeMillis(), p);
            }
        }
        return out;
    }

    /** Hands a file or a text to one app and reports the screen where that app takes it. */
    private JSONObject share(JSONObject p, long deadline) throws Exception {
        PhoneAccessibilityService.parseSettle(p, true);
        Integer timeoutMs = p.has("timeout_ms")
                ? PhoneAccessibilityService.boundedInt(p, "timeout_ms", 0, 0, OPEN_WAIT_MAX_MS, true) : null;
        if (Selector.blank(p.optString("app", ""))) throw BridgeException.notSent("invalid_args", "app is required.");
        String app = p.optString("app").trim();
        if (Prefs.sensitiveGuardEnabled(ctx) && Prefs.sensitiveApps(ctx).covers(app)) throw BridgeException.blockedApp(app);
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        AppShare share = AppShare.of(ctx, ax, p);
        Intent send = share.intent();
        ShareTargets targets = new ShareTargets(ctx, send);
        String pkg = targets.aim(send, app);
        if (pkg == null) {
            try {
                pkg = allowedApp(app);
            } catch (BridgeException e) {
                if ("blocked_app".equals(e.code)) throw e;
                // Several apps with this name are no choice either: none of them takes it.
                throw targets.offer(BridgeException.notSent("ambiguous_app".equals(e.code) ? "no_handler" : e.code,
                        "No app that takes " + share.mimeType + " matches \"" + app + "\"."));
            }
            send.setPackage(pkg);
        }
        // Its share target fills the owner's inbox, where agents trust what they find.
        if (BridgeService.PACKAGE.equals(pkg)) {
            throw BridgeException.guarded("protected_ui", "Nothing can be shared with DroidPod itself.")
                    .put("hint", "Nothing was opened. A file gets into DroidPod Inbox from the Share menu of the app"
                            + " that has it, and only the user can confirm it there.");
        }
        if (!targets.has(pkg)) {
            throw targets.offer(BridgeException.notSent("no_handler",
                    pkg + " does not take " + share.mimeType + " from other apps."));
        }
        requireOpenScreen();

        JSONObject file = share.attachFile(ctx, send);
        // Not before it is sure that something is opened.
        if (ax != null) ax.closeShade();
        PhoneAccessibilityService.Snapshot before = ax != null ? ax.snapshot() : null;
        try {
            InputPauseGuard.beforeInput(ctx);
            ctx.startActivity(send);
        } catch (RuntimeException e) {
            throw BridgeException.notSent("launch_failed", String.valueOf(e.getMessage()));
        }

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("package", pkg);
        out.put("mime_type", share.mimeType);
        if (file != null) {
            for (String fact : new String[] {"file_name", "path", "size_bytes"}) out.put(fact, file.opt(fact));
        }
        if (ax != null) {
            Ask.result(out.put("launched", JSONObject.NULL));
            boolean up = ax.waitForHandover(pkg, before, until(openWaitEnd(p, timeoutMs, deadline)));
            ax.finishAction(out, before, SystemClock.uptimeMillis(), p);
            putLaunched(out, ax, pkg, up);
        }
        return out;
    }

    private boolean postNotificationsGranted() {
        if (Build.VERSION.SDK_INT >= 33
                && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm == null || nm.areNotificationsEnabled();
    }

    private static JSONArray collectStatusIssues(
            boolean accessibilityEnabled,
            Boolean accessibilityConfigured,
            boolean notifListenerEnabled,
            boolean notifListenerGranted,
            boolean batteryOptIgnored,
            boolean postNotifsGranted) throws Exception {
        JSONArray issues = new JSONArray();
        for (StatusIssues.Issue issue : StatusIssues.collect(BridgeState.get(), accessibilityEnabled,
                accessibilityConfigured, notifListenerEnabled, notifListenerGranted, batteryOptIgnored, postNotifsGranted,
                System.currentTimeMillis() / 1000L)) {
            issues.put(new JSONObject().put("code", issue.code).put("user_action", issue.userAction));
        }
        return issues;
    }
}
