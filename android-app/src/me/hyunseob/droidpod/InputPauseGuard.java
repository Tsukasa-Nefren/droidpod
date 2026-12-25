package me.hyunseob.droidpod;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The bridge runs a whole input on one RPC thread. Check again right before each
 * handoff to Android: finding a target, moving the cursor or waiting for focus
 * may outlive a pause, even if the owner has resumed in the meantime.
 */
final class InputPauseGuard {
    private static final String EPOCH = "input_pause_epoch";
    private static final ThreadLocal<InputPauseGuard> current = new ThreadLocal<>();

    /** How many inputs were sent, and when the last one was, or ended ({@link #inputDone}). */
    private static final class Sent extends AtomicLong {
        volatile long at;
    }

    /** The inputs by what they can have changed: a window (its id), what a client works with (its id), or all of it (""). */
    private static final ConcurrentHashMap<Object, Sent> inputs = new ConcurrentHashMap<>();
    /** More windows than that are not told apart: their counts are added up then. */
    private static final int COUNTED = 200;
    final long epoch;
    final boolean pausedAtArrival;
    private boolean attempted;
    /** The window this request may change and the client it is from; -1 and "" for everything. */
    private int window = -1;
    private String client = "";
    /** What this request sends goes to no window: a reply, or what a notification does without the screen. */
    private boolean away;
    /** Before the client's id: its inputs of that kind. They count for that client alone. */
    private static final String AWAY = "away ";

    private InputPauseGuard(Context ctx) {
        epoch = prefs(ctx).getLong(EPOCH, 0);
        pausedAtArrival = Prefs.isPaused(ctx);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(Prefs.PREFS, Context.MODE_PRIVATE);
    }

    // The activity and the accessibility key callback both run on the main thread.
    static synchronized void setPaused(Context ctx, boolean paused) {
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor edit = p.edit().putBoolean(Prefs.KEY_PAUSED, paused);
        if (paused) edit.putLong(EPOCH, p.getLong(EPOCH, 0) + 1);
        edit.commit();
    }

    // Read the epoch and pause bit as one state, even across an immediate resume.
    static synchronized InputPauseGuard capture(Context ctx) {
        return new InputPauseGuard(ctx);
    }

    /** Bind the pause state before a queued request can block reading its body. */
    static Runnable atArrival(Context ctx, Runnable work) {
        InputPauseGuard request = capture(ctx);
        return () -> {
            current.set(request);
            try {
                work.run();
            } finally {
                end();
            }
        };
    }

    static boolean attached() {
        return current.get() != null;
    }

    static void begin(Context ctx) {
        current.set(capture(ctx));
    }

    static void end() {
        current.remove();
    }

    static InputPauseGuard request(Context ctx) {
        InputPauseGuard guard = current.get();
        return guard != null ? guard : capture(ctx);
    }

    boolean stale(Context ctx) {
        synchronized (InputPauseGuard.class) {
            return pausedAtArrival || epoch != prefs(ctx).getLong(EPOCH, 0) || Prefs.isPaused(ctx);
        }
    }

    static boolean blocked(Context ctx) {
        InputPauseGuard request = current.get();
        return request == null ? Prefs.isPaused(ctx) : request.stale(ctx);
    }

    static void beforeInput(Context ctx) throws BridgeException {
        InputPauseGuard request = current.get();
        if (blocked(ctx)) {
            if (request != null && request.attempted) {
                throw BridgeException.unknown("paused", "Paused on the phone. Earlier input may have reached the app.");
            }
            throw BridgeException.guarded("paused", "DroidPod was paused on the phone.");
        }
        if (request != null) request.attempted = true;
        Ask.inputWent(true);
        boolean one = request != null && request.window >= 0 && !request.client.isEmpty();
        synchronized (inputs) {
            if (inputs.size() > COUNTED) {
                long all = inputs(-1, "");
                inputs.clear();
                sent("").set(all);
            }
            if (one) count(request.window);
            count(key(request, one));
        }
    }

    private static String key(InputPauseGuard request, boolean one) {
        return one ? request.client : request != null && request.away && !request.client.isEmpty() ? AWAY + request.client : "";
    }

    /** What this request sends touches nothing on the screen. */
    static void awayFromScreen() {
        InputPauseGuard request = current.get();
        if (request != null) request.away = true;
    }

    /** Whether this request has sent anything, or is not known. */
    static boolean attempted() {
        InputPauseGuard request = current.get();
        return request == null || request.attempted;
    }

    private static Sent sent(Object of) {
        return inputs.computeIfAbsent(of, k -> new Sent());
    }

    private static void count(Object of) {
        Sent s = sent(of);
        s.at = SystemClock.uptimeMillis();
        s.incrementAndGet();
    }

    /**
     * The input that beforeInput has counted is over: what it brings can come only now, however long the finger was down
     * or the app took. Not another input. Only on the thread of the call.
     */
    static void inputDone() {
        InputPauseGuard request = current.get();
        boolean one = request != null && request.window >= 0 && !request.client.isEmpty();
        for (Object of : one ? new Object[] {request.window, request.client} : new Object[] {key(request, false)}) {
            Sent s = inputs.get(of);
            if (s != null) s.at = SystemClock.uptimeMillis();
        }
    }

    private static Sent[] sentTo(int window, String client) {
        if (window >= 0) {
            return client.isEmpty() ? new Sent[] {sent(""), sent(window)}
                    : new Sent[] {sent(""), sent(window), sent(client), sent(AWAY + client)};
        }
        java.util.List<Sent> all = new java.util.ArrayList<>();
        inputs.forEach((of, s) -> {
            if (client.isEmpty() || !of.toString().startsWith(AWAY) || of.equals(AWAY + client)) all.add(s);
        });
        return all.toArray(new Sent[0]);
    }

    /** This request belongs to client; what it sends goes to one window, or anywhere (-1). */
    static void forWindow(int window, String client) {
        InputPauseGuard request = current.get();
        if (request == null) return;
        request.window = window;
        request.client = client;
        request.away = false;
    }

    static String client() {
        InputPauseGuard request = current.get();
        return request == null ? "" : request.client;
    }

    /**
     * Changes with every input that can have changed what client saw of window: its own, those to that window
     * and those to the whole screen. Another client's input to another window is none, nor is its reply to a
     * notification. Without a window (-1) every input to the screen counts, and without a client every one.
     */
    static long inputs(int window, String client) {
        long all = 0;
        for (Sent s : sentTo(window, client)) all += s.get();
        return all;
    }

    /** Whether one of these inputs went out, or ended, in the last ms. */
    static boolean inputWithin(long ms, int window, String client) {
        for (Sent s : sentTo(window, client)) if (s.get() > 0 && SystemClock.uptimeMillis() - s.at <= ms) return true;
        return false;
    }
}
