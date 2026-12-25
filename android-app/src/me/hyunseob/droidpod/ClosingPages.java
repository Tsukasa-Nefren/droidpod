package me.hyunseob.droidpod;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Pages that are still drawn although no look at the windows finds them. Android takes a window off its list as soon
 * as it begins to close and draws it until that animation is over, and the card of an app on the recents screen can be
 * the app itself. A picture taken then would show a protected app, or DroidPod's page with the pairing code.
 */
final class ClosingPages {
    /** How long a window is drawn at most once it has left the list, at the normal speed of animations: 720 ms were seen. */
    static final long CLOSING_MS = 900;
    /** The slowest that the developer options make animations. */
    private static final int SLOWEST = 10;
    private static final int STEP_MS = 20;

    /** DroidPod's page is between its start and its stop: from before it is drawn until it no longer is. */
    private static volatile boolean ownPage;
    /** When it was the last time. */
    private static volatile long ownPageAt;

    /** When the last one began to close, 0 while none has, and its app: null for DroidPod's page in a browser. */
    private volatile long closesSince;
    private volatile String app;

    static void ownPage(boolean started) {
        ownPageAt = SystemClock.uptimeMillis();
        ownPage = started;
    }

    void closes(String pkg) {
        app = pkg;
        closesSince = SystemClock.uptimeMillis();
    }

    /** Waits until nothing of the kind can be drawn any more, as long as that takes at most. @return whether it had to */
    boolean await(Context ctx) {
        if (!ownPage && left(ctx) == 0) return false;
        long end = SystemClock.uptimeMillis() + Math.min(length(ctx), Ask.left());
        while ((ownPage || left(ctx) > 0) && SystemClock.uptimeMillis() < end && !Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(STEP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return true;
    }

    /** Refuses a picture while such a page can be drawn, or when one was since the given uptime. */
    void requireNone(Context ctx, long since) throws BridgeException {
        if (ownPage || ownPageAt > since) throw ownScreen();
        if (left(ctx) == 0 && closesSince <= since) return;
        String pkg = app;
        throw pkg == null ? ownScreen() : BridgeException.blockedApp(pkg);
    }

    private static BridgeException ownScreen() {
        return BridgeException.guarded("protected_ui",
                "DroidPod's own screen is still shown, for example on the recents screen, so no picture is taken.");
    }

    private long left(Context ctx) {
        long since = SystemClock.uptimeMillis() - closesSince;
        return closesSince == 0 || since >= CLOSING_MS * SLOWEST ? 0 : Math.max(0, length(ctx) - since);
    }

    private static long length(Context ctx) {
        float scale = 1;
        for (String speed : new String[] {Settings.Global.TRANSITION_ANIMATION_SCALE, Settings.Global.WINDOW_ANIMATION_SCALE,
                Settings.Global.ANIMATOR_DURATION_SCALE}) {
            scale = Math.max(scale, Settings.Global.getFloat(ctx.getContentResolver(), speed, 1));
        }
        return (long) (CLOSING_MS * Math.min(scale, SLOWEST));
    }
}
