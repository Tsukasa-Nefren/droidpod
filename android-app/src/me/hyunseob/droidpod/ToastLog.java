package me.hyunseob.droidpod;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The short messages (toasts) apps show. They are gone after a few seconds and
 * are in no tree, so "Upload failed" would never reach the agent that pressed
 * Upload. Each one goes to the clients it can belong to, once, as messages in
 * the result of the call it came during, or of a later one.
 *
 * <p>Two agents can work side by side, each in its own window, so what counts
 * is who used the screen when it appeared, and where: a {@link Watch} runs from
 * the start of an input until its effects can be over. Nothing is kept that
 * came while nobody was watching.
 *
 * <p>Toasts can show codes. They are held in memory only, for a minute at most,
 * are never logged, and go on pause, Revoke All, screen off and a change of the
 * protected apps ({@link PhoneAccessibilityService#clearScreenshotsNow}). Revoke
 * on one client takes what only that one would have heard ({@link #clearClient}).
 */
final class ToastLog {
    private static final int MAX = 8;
    private static final long KEEP_MS = 60_000;
    /** How long after an input a toast still counts as its effect: as long as its client keeps the screen. */
    private static final long AFTER_MS = 30_000;
    private static final int MAX_CHARS = 300;

    /** One client looking at the whole screen, or at the apps of one window. */
    static final class Watch {
        private final String client;
        /** Null for the whole screen. */
        private final Set<String> apps;
        private final boolean input;
        private boolean running = true;
        /** While it runs, only a limit for a call that never comes to its end. */
        private long until = SystemClock.uptimeMillis() + 5 * KEEP_MS;

        private Watch(String client, String app, boolean input) {
            this.client = client;
            this.apps = app == null ? null : new HashSet<>(Arrays.asList(app));
            this.input = input;
        }
    }

    private static final class Toast {
        final String pkg;
        final String text;
        final long at = SystemClock.uptimeMillis();
        /** The clients that have yet to hear of it. */
        final Set<String> open = new HashSet<>();
        /** Running calls for a window whose app was another one; at their end they know which app is there. */
        final Set<Watch> maybe = new HashSet<>();

        Toast(String pkg, String text) {
            this.pkg = pkg;
            this.text = text;
        }
    }

    private static final List<Toast> toasts = new ArrayList<>();
    private static final List<Watch> watches = new ArrayList<>();

    private ToastLog() {}

    static synchronized void clear() {
        toasts.clear();
        watches.clear();
    }

    /** Forgets one client and the messages kept only for it. */
    static synchronized void clearClient(String client) {
        watches.removeIf(w -> w.client.equals(client));
        for (Toast t : toasts) {
            t.open.remove(client);
            t.maybe.removeIf(w -> w.client.equals(client));
        }
        expire();
    }

    private static synchronized void expire() {
        long now = SystemClock.uptimeMillis();
        toasts.removeIf(t -> (t.open.isEmpty() && t.maybe.isEmpty()) || now - t.at >= KEEP_MS);
        watches.removeIf(w -> now >= w.until);
    }

    /**
     * @param app the app in the window the call names, or null for the whole screen
     * @param input whether the call does something on the screen; a read watches only while it runs
     */
    static synchronized Watch begin(String client, String app, boolean input) {
        expire();
        Watch w = new Watch(client, app, input);
        if (input) {
            // It replaces what this client watched before in the same place.
            watches.removeIf(o -> !o.running && o.client.equals(client)
                    && (o.apps == null ? w.apps == null : w.apps != null && w.apps.containsAll(o.apps)));
            if (app == null) takeOver(w);
        }
        watches.add(w);
        return w;
    }

    /** Whoever drives the whole screen has the app in front to itself, also one another client has just left. */
    private static void takeOver(Watch w) {
        String front = PhoneAccessibilityService.lastPackage;
        watches.removeIf(o -> !o.running && !o.client.equals(w.client) && (o.apps == null || o.apps.contains(front)));
    }

    static synchronized boolean waiting(Watch w) {
        for (Toast t : toasts) if (t.open.contains(w.client) || t.maybe.contains(w)) return true;
        return false;
    }

    /**
     * Ends the call and puts the messages its client has not heard of into the result.
     *
     * @param app the app in that window now: the input may have led to another one
     * @param show false when the result must not say anything about the screen
     */
    static void end(Context ctx, Watch w, String app, JSONObject result, boolean show) {
        List<Toast> mine = finish(w, app, show);
        if (mine.isEmpty()) return;
        JSONArray out = new JSONArray();
        try {
            for (Toast t : mine) {
                // Asked again: the owner may have protected the app since.
                if (!hidden(ctx, t.pkg, t.text)) out.put(new JSONObject().put("package", t.pkg).put("text", t.text));
            }
            if (out.length() > 0) result.put("messages", out);
        } catch (Exception ignored) {
            // A result without them is still a result.
        }
    }

    private static synchronized List<Toast> finish(Watch w, String app, boolean show) {
        List<Toast> mine = new ArrayList<>();
        expire();
        // Cleared while the call ran.
        if (!watches.contains(w)) return mine;
        if (w.apps != null && app != null) w.apps.add(app);
        for (Toast t : toasts) {
            boolean here = w.apps == null || w.apps.contains(t.pkg);
            if (t.maybe.remove(w) && here) t.open.add(w.client);
            if (show && here && t.open.remove(w.client)) mine.add(t);
        }
        if (w.input) {
            w.running = false;
            w.until = SystemClock.uptimeMillis() + AFTER_MS;
            if (w.apps == null) takeOver(w);
        } else {
            watches.remove(w);
        }
        expire();
        return mine;
    }

    /** From the accessibility service, on the main thread. */
    static void onEvent(PhoneAccessibilityService ax, AccessibilityEvent e) {
        if (!RecentToasts.isToast(e) || nobodyWatches()) return;
        StringBuilder b = new StringBuilder();
        for (CharSequence s : e.getText()) if (s != null) b.append(b.length() == 0 ? "" : " ").append(s);
        String text = ScreenTree.clip(b.toString().trim(), MAX_CHARS);
        String pkg = e.getPackageName().toString();
        // Beside a protected app, a message of the system can be about that app.
        if (text.isEmpty() || Prefs.isPaused(ax) || hidden(ax, pkg, text)) return;
        ax.glance.ifHarmless(() -> {
            if (add(pkg, text)) new Handler(Looper.getMainLooper()).postDelayed(ToastLog::expire, KEEP_MS);
        });
    }

    private static boolean hidden(Context ctx, String pkg, String text) {
        if (BridgeService.PACKAGE.equals(pkg)) return true;
        return Prefs.sensitiveGuardEnabled(ctx) && (Prefs.sensitiveApps(ctx).covers(pkg)
                || GuardText.matches(text, NotificationBridgeService.protectedTexts()));
    }

    private static synchronized boolean nobodyWatches() {
        expire();
        return watches.isEmpty();
    }

    private static synchronized boolean add(String pkg, String text) {
        Toast t = new Toast(pkg, text);
        for (Watch w : watches) {
            if (w.apps != null && w.apps.contains(pkg)) t.open.add(w.client);
            else if (isOthers(w.client, pkg)) continue;
            else if (w.apps == null) t.open.add(w.client);
            else if (w.running) t.maybe.add(w);
        }
        if (t.open.isEmpty() && t.maybe.isEmpty()) return false;
        // The same message again is the same news.
        for (Iterator<Toast> it = toasts.iterator(); it.hasNext(); ) {
            Toast o = it.next();
            if (!o.pkg.equals(pkg) || !o.text.equals(text)) continue;
            t.open.addAll(o.open);
            t.maybe.addAll(o.maybe);
            it.remove();
        }
        toasts.add(t);
        if (toasts.size() > MAX) toasts.remove(0);
        return true;
    }

    /** Whether another client works in a window of that app. */
    private static boolean isOthers(String client, String pkg) {
        for (Watch w : watches) {
            if (!w.client.equals(client) && w.apps != null && w.apps.contains(pkg)) return true;
        }
        return false;
    }
}
