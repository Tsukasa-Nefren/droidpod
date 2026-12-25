package me.hyunseob.droidpod;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which apps showed a short message (toast) in the last seconds. Such a message
 * is in no window DroidPod can list, so this is the only sign that a picture of
 * the screen could hold one of a protected app. It keeps names of apps, never
 * what a message said, and unlike {@link ToastLog} it is not emptied by a pause
 * or a revoke: the message stays on screen after either.
 */
final class RecentToasts {
    /** How long Android shows a long message. */
    private static final int LONG_MS = 3500;
    /** For the way in and out, and for a report that comes late. */
    private static final int MARGIN_MS = 1000;

    /** App -> uptime until which its message can be on screen. */
    private static final Map<String, Long> until = new ConcurrentHashMap<>();
    /** The same for a message of any app that said what a protected app's notification says. */
    private static volatile long quotedUntil;

    private RecentToasts() {}

    static boolean isToast(AccessibilityEvent e) {
        return e.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && e.getPackageName() != null
                && e.getClassName() != null && e.getClassName().toString().startsWith("android.widget.Toast");
    }

    /** From the accessibility service, on the main thread. */
    static void onEvent(Context ctx, AccessibilityEvent e) {
        if (!isToast(e)) return;
        String pkg = e.getPackageName().toString();
        // DroidPod's own ("paused") are not a secret.
        if (BridgeService.PACKAGE.equals(pkg)) return;
        long now = SystemClock.uptimeMillis();
        long end = now + shownMs(ctx) + MARGIN_MS;
        until.values().removeIf(t -> t <= now);
        until.put(pkg, end);
        StringBuilder b = new StringBuilder();
        for (CharSequence s : e.getText()) if (s != null) b.append(b.length() == 0 ? "" : " ").append(s);
        if (GuardText.matches(b, NotificationBridgeService.protectedTexts())) quotedUntil = end;
    }

    /** The owner can have messages stay longer: Accessibility > Time to take action. */
    private static long shownMs(Context ctx) {
        AccessibilityManager am = (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (Build.VERSION.SDK_INT < 29 || am == null) return LONG_MS;
        return Math.max(LONG_MS, am.getRecommendedTimeoutMillis(LONG_MS, AccessibilityManager.FLAG_CONTENT_TEXT));
    }

    /** Whether a message of one of these apps can still be on screen. */
    static boolean mayShow(SensitiveApps apps) {
        long now = SystemClock.uptimeMillis();
        if (now < quotedUntil) return true;
        for (Map.Entry<String, Long> t : until.entrySet()) {
            if (now < t.getValue() && apps.covers(t.getKey())) return true;
        }
        return false;
    }
}
