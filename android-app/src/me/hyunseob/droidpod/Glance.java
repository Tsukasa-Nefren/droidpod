package me.hyunseob.droidpod;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Looks for a protected app on the main thread, which must not wait for one that hangs: a question can take five
 * seconds, in which DroidPod takes no tap and no Volume Down, and a black screen that stands still for so long ends the
 * process. So the apps are asked on other threads. One that has not said its name yet can be a protected one, and is
 * looked at again a moment later, also when no event comes.
 */
final class Glance {
    /** How long one question may hold up the main thread, however many looks wait for it. */
    static final long WAIT_MS = 100;
    private static final long AGAIN_MS = 200, LATER_MS = 1000;
    /** As long as Android waits for an answer. */
    private static final long UNKNOWN_MS = 5000;

    private final PhoneAccessibilityService ax;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable again = this::lookAgain;
    /** Since when an app has not said its name, or 0. */
    private long unknownSince;

    Glance(PhoneAccessibilityService ax) {
        this.ax = ax;
    }

    /** @return whether a protected app is known to be there. While one can be there, this goes on looking by itself. */
    boolean look() {
        main.removeCallbacks(again);
        Set<Integer> silent = new HashSet<>();
        boolean found = ax.protectedByNow(silent) != null;
        if (found || silent.isEmpty()) {
            unknownSince = 0;
            return found;
        }
        long now = SystemClock.uptimeMillis();
        if (unknownSince == 0) unknownSince = now;
        boolean stays = now - unknownSince >= UNKNOWN_MS;
        if (stays) ax.endedByUnknown();
        main.postDelayed(again, stays ? LATER_MS : AGAIN_MS);
        return false;
    }

    private void lookAgain() {
        if (!ax.isGlanceNeeded()) unknownSince = 0;
        else if (look()) ax.endedByProtected();
    }

    /** Runs then as soon as it is known that none of the windows there now is a protected app's, and else never. */
    void ifHarmless(Runnable then) {
        ifHarmless(then, SystemClock.uptimeMillis() + UNKNOWN_MS, Collections.emptySet());
    }

    /** @param before the windows without a name at the last look: one that has gone since could have been any app's */
    private void ifHarmless(Runnable then, long until, Set<Integer> before) {
        Set<Integer> silent = new HashSet<>();
        if (ax.protectedByNow(silent) != null) return;
        for (int window : before) if (!silent.contains(window) && !ax.isNamed(window)) return;
        if (silent.isEmpty()) then.run();
        else if (SystemClock.uptimeMillis() < until) main.postDelayed(() -> ifHarmless(then, until, silent), AGAIN_MS);
    }
}
