package me.hyunseob.droidpod;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * Keeps the processor awake while a script runs. With the screen off an idle
 * phone suspends, and a loop over notifications() with a sleep() in it would
 * stand still. Every phone call of a script renews the hold, which ends by
 * itself: nobody tells the app when a script is over.
 */
final class ScriptAwake {
    /** After the time a call may take: a few sleep() of up to 5 s each. */
    static final long PAUSE_MS = 10_000;
    private final Context ctx;
    private PowerManager.WakeLock lock;
    private long until;

    ScriptAwake(Context ctx) {
        this.ctx = ctx;
    }

    /** Never shortens the hold a call of another script asked for. */
    synchronized void hold(long budgetMs) {
        long now = SystemClock.uptimeMillis();
        long end = Math.max(until, now + budgetMs + PAUSE_MS);
        try {
            if (lock == null) {
                PowerManager.WakeLock cpu = ctx.getSystemService(PowerManager.class)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidPod:Script");
                cpu.setReferenceCounted(false);
                lock = cpu;
            }
            lock.acquire(end - now);
            until = end;
        } catch (RuntimeException refused) {
            // The call itself does not need it.
        }
    }
}
