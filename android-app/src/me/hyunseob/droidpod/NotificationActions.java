package me.hyunseob.droidpod;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * phone_notification_action: opens a notification, dismisses it, or presses one
 * of its buttons.
 *
 * <p>A button can pay, delete or call, and an app can put something else under
 * the same Android key at any moment. So the notification_key also names what
 * the client read, and the live notification is compared with it right before
 * anything is sent.
 *
 * <p>Opening, and a button that opens an app, change what is on the screen for
 * every client, so they need the screen. tsfunnel takes it for them; without it
 * the answer is needs_screen and nothing was sent.
 */
final class NotificationActions {
    private static final Set<String> KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "notification_key", "action", "button", "operation_id", "return_tree", "settle")));
    private static final long ACK_WAIT_MS = 2000;
    /** Two hashes of 8 digits: whose notification it is, and what it said. */
    private static final int PRINT_LENGTH = 16;

    /** One call waiting for the app to update or remove a notification. */
    static final class Ack {
        final String key;
        final boolean removalOnly;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile String signal;

        Ack(String key, boolean removalOnly) {
            this.key = key;
            this.removalOnly = removalOnly;
        }
    }

    private final NotificationBridgeService ns;
    final List<Ack> acks = new CopyOnWriteArrayList<>();

    NotificationActions(NotificationBridgeService ns) {
        this.ns = ns;
    }

    /** From the listener: the notification with this key was "updated" or "removed". */
    void signal(String key, String signal) {
        for (Ack a : acks) {
            if (a.latch.getCount() == 0 || !a.key.equals(key) || (a.removalOnly && !"removed".equals(signal))) continue;
            a.signal = signal;
            a.latch.countDown();
        }
    }

    // ---- What phone_notifications says about an active notification

    /** Adds the key (see {@link #key}, which takes a while), the button titles and what a dismissal would do. */
    static void describe(StatusBarNotification sbn, String key, JSONObject out) throws Exception {
        out.put("notification_key", key);
        JSONArray titles = new JSONArray();
        for (Notification.Action a : buttons(sbn.getNotification())) titles.put(title(a));
        if (titles.length() > 0) out.put("actions", titles);
        if (!sbn.isClearable()) out.put("ongoing", true);
        if ((sbn.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) out.put("group_summary", true);
    }

    static String key(StatusBarNotification sbn) {
        // One that says nothing looks the same whatever it is about, so each post of it is another one.
        boolean mute = sbn.isClearable() && NotificationBridgeService.isBlank(sbn.getNotification().extras);
        return sbn.getKey() + NotificationBridgeService.KEY_SEP + NotificationBridgeService.identityOf(sbn)
                + (mute ? NotificationBridgeService.sha8("" + sbn.getPostTime()) : contentOf(sbn));
    }

    /** Whether it is about something under way, such as a download, a call or a timer: what it says changes all the time. */
    static boolean runs(StatusBarNotification sbn) {
        return !sbn.isClearable() || NotificationBridgeService.hasProgress(sbn.getNotification().extras);
    }

    /**
     * What the notification says, so that a button is not pressed on a message
     * the client never read. The text of one that runs is left out.
     */
    private static String contentOf(StatusBarNotification sbn) {
        Bundle x = sbn.getNotification().extras;
        boolean running = runs(sbn);
        String title = NotificationBridgeService.charSeq(x.getCharSequence(Notification.EXTRA_TITLE));
        if (!running && NotificationBridgeService.endsInStandIn(x)) {
            return NotificationBridgeService.sha8(title + "\n" + sbn.getPostTime());
        }
        return NotificationBridgeService.contentPrint(title, running ? "" : NotificationBridgeService.textOf(x), x);
    }

    /** The buttons a press is enough for; one that asks for text belongs to phone_reply_notification. */
    private static List<Notification.Action> buttons(Notification n) {
        List<Notification.Action> out = new ArrayList<>();
        if (n.actions == null) return out;
        for (Notification.Action a : n.actions) {
            if (a == null || a.actionIntent == null || title(a).isEmpty()) continue;
            if (a.getRemoteInputs() == null || a.getRemoteInputs().length == 0) out.add(a);
        }
        return out;
    }

    private static String title(Notification.Action a) {
        return NotificationBridgeService.charSeq(a.title);
    }

    // ---- The action

    /**
     * @param client the paired client that is calling, as tsfunnel names it
     * @param screen whether that client holds the whole screen for this call
     */
    JSONObject run(JSONObject p, String client, boolean screen) throws Exception {
        PhoneAccessibilityService.validateOptions(p, KEYS, true, "phone_notification_action", null);
        PhoneAccessibilityService.parseSettle(p, true);
        String print = "action:" + NotificationBridgeService.sha8(p.optString("notification_key", ""))
                + NotificationBridgeService.sha8(p.optString("action", "") + "\n" + p.optString("button", ""));
        return NotificationBridgeService.once(ns, p, client, print, () -> act(p, screen));
    }

    private JSONObject act(JSONObject p, boolean screen) throws Exception {
        String key = p.optString("notification_key", "");
        String action = p.optString("action", "");
        String button = p.optString("button", "").trim();
        boolean press = "button".equals(action);
        boolean open = "open".equals(action);
        if (key.isEmpty()) throw BridgeException.notSent("invalid_args", "notification_key is required.");
        if (!press && !open && !"dismiss".equals(action)) {
            throw BridgeException.notSent("invalid_args", "action must be open, dismiss or button.");
        }
        if (press == button.isEmpty()) {
            throw BridgeException.notSent("invalid_args",
                    press ? "button is required with action button." : "button is only used with action button.");
        }

        StatusBarNotification sbn = live(key);
        Notification n = sbn.getNotification();
        String sbnKey = sbn.getKey();
        String pkg = sbn.getPackageName();
        if (!press && !open) {
            // Android ignores the request for one that runs, such as a call or music.
            if (!sbn.isClearable()) {
                throw BridgeException.notSent("not_dismissable", "This notification stays until its app removes it.");
            }
            return dismiss(sbnKey, pkg);
        }

        Notification.Action pressed = press ? find(n, button) : null;
        PendingIntent intent = press ? pressed.actionIntent : n.contentIntent;
        if (intent == null) {
            throw BridgeException.notSent("not_openable", "Tapping this notification does nothing; it opens no app.");
        }
        // Another app's intent can sit in an ordinary app's notification.
        String creator = intent.getCreatorPackage();
        if (creator != null && ns.isProtected(creator)) throw BridgeException.blockedApp(creator);
        // Before Android 12 there is no telling what a button starts.
        boolean opensApp = open || Build.VERSION.SDK_INT < 31 || intent.isActivity();
        boolean needsOwner = press && Build.VERSION.SDK_INT >= 31 && pressed.isAuthenticationRequired();
        // Android would ask for the PIN here when a finger did this.
        if ((opensApp || needsOwner) && LockScreen.needsCredential(ns)) throw LockScreen.refusal(ns);
        if (!opensApp) return pressInBackground(sbnKey, pkg, intent);
        if (!screen) {
            throw BridgeException.notSent("needs_screen",
                    (open ? "Opening a notification" : "This button opens an app and") + " needs the whole screen.");
        }
        return openApp(p, sbn, action, intent);
    }

    /** The notification this key was given out for, if it is still there and still says the same. */
    private StatusBarNotification live(String key) throws BridgeException {
        int sep = key.lastIndexOf(NotificationBridgeService.KEY_SEP);
        if (sep <= 0 || key.length() - sep - 1 != PRINT_LENGTH) {
            throw BridgeException.notSent("notification_gone", "This notification_key is not valid.");
        }
        String sbnKey = key.substring(0, sep);
        StatusBarNotification sbn = find(sbnKey);
        if (sbn == null || sbn.getNotification() == null || sbn.getNotification().extras == null) {
            throw BridgeException.notSent("notification_gone", "That notification is no longer active.");
        }
        // Its buttons act for the phone's owner: the Tailscale sign-in, an update, the pause.
        if (BridgeService.PACKAGE.equals(sbn.getPackageName())) {
            throw BridgeException.guarded("protected_ui", "DroidPod's own notifications are the owner's.");
        }
        if (ns.isProtected(sbn.getPackageName())) throw BridgeException.blockedApp(sbn.getPackageName());
        if (!key.equals(key(sbn))) {
            throw BridgeException.notSent("notification_changed", "That notification has changed since it was read.")
                    .put("current_title", NotificationBridgeService.charSeq(
                            sbn.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE)));
        }
        return sbn;
    }

    private StatusBarNotification find(String sbnKey) {
        StatusBarNotification[] active = ns.getActiveNotifications(new String[] {sbnKey});
        return active != null && active.length > 0 ? active[0] : null;
    }

    private static Notification.Action find(Notification n, String button) throws BridgeException {
        Notification.Action found = null;
        boolean twice = false;
        JSONArray titles = new JSONArray();
        for (Notification.Action a : buttons(n)) {
            titles.put(title(a));
            if (!title(a).equals(button)) continue;
            twice = found != null;
            found = a;
        }
        if (found != null && !twice) return found;
        throw BridgeException.notSent("button_not_found", twice ? "Two buttons of this notification have that title."
                : "This notification has no such button.").put("actions", titles);
    }

    private JSONObject dismiss(String sbnKey, String pkg) throws Exception {
        Ack ack = new Ack(sbnKey, true);
        acks.add(ack);
        try {
            InputPauseGuard.beforeInput(ns);
            ns.cancelNotification(sbnKey);
            // The app can post it again at once, which is not this one staying.
            boolean gone = ack.latch.await(ACK_WAIT_MS, TimeUnit.MILLISECONDS) || find(sbnKey) == null;
            return sent("dismiss", pkg).put("dismissed", gone);
        } finally {
            acks.remove(ack);
        }
    }

    private JSONObject pressInBackground(String sbnKey, String pkg, PendingIntent intent) throws Exception {
        Ack ack = new Ack(sbnKey, false);
        acks.add(ack);
        try {
            InputPauseGuard.beforeInput(ns);
            send(intent, null);
            // As for a reply: an updated or removed notification is the app saying it did something.
            boolean acked = ack.latch.await(ACK_WAIT_MS, TimeUnit.MILLISECONDS);
            JSONObject out = sent("button", pkg).put("app_acknowledged", acked);
            if (acked) out.put("ack_signal", ack.signal);
            return out;
        } finally {
            acks.remove(ack);
        }
    }

    private JSONObject openApp(JSONObject p, StatusBarNotification sbn, String action, PendingIntent intent)
            throws Exception {
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        if (ax == null) {
            throw AccessibilityMonitor.disconnected(ns);
        }
        ax.guardInput(false);
        PhoneAccessibilityService.Snapshot before = ax.snapshot();
        InputPauseGuard.beforeInput(ns);
        send(intent, launchOptions());
        JSONObject out = sent(action, sbn.getPackageName());
        Ask.result(out);
        try {
            // An app opens underneath the notification shade. A tap there closes it.
            if (Build.VERSION.SDK_INT >= 31 && PhoneAccessibilityService.SYSTEM_UI.equals(before.rootPkg)) {
                ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
            }
            int flags = sbn.getNotification().flags;
            // The shade does the same after a tap.
            if ("open".equals(action) && (flags & Notification.FLAG_AUTO_CANCEL) != 0
                    && (flags & Notification.FLAG_FOREGROUND_SERVICE) == 0) {
                ns.cancelNotification(sbn.getKey());
            }
            PhoneAccessibilityService.SettleMode mode = PhoneAccessibilityService.parseSettle(p, true);
            if (mode != PhoneAccessibilityService.SettleMode.NONE
                    && (p.optBoolean("return_tree", true) || PhoneAccessibilityService.hasExplicitSettle(p))) {
                ax.waitForChange(before, PhoneAccessibilityService.changeWaitMs(mode));
            }
            ax.finishAction(out, before, SystemClock.uptimeMillis(), p);
        } catch (Exception ignored) {
            // It was sent. A screen that cannot be read afterwards does not change that.
        }
        return out;
    }

    private static JSONObject sent(String action, String pkg) throws Exception {
        return new JSONObject().put("outcome", BridgeException.SENT).put("action", action).put("package", pkg);
    }

    private void send(PendingIntent intent, Bundle options) throws BridgeException {
        try {
            intent.send(ns, 0, null, null, null, null, options);
        } catch (PendingIntent.CanceledException e) {
            throw BridgeException.notSent("notification_gone", "The app has withdrawn that action.");
        }
    }

    /** Without this Android 14 and later drops the start and says nothing: DroidPod has no window of its own open. */
    private static Bundle launchOptions() {
        if (Build.VERSION.SDK_INT < 34) return null;
        return ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
    }
}
