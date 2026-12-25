package me.hyunseob.droidpod;

import android.os.SystemClock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** A question to an app, asked on a thread of its own: whoever wants the answer decides how long to wait for it. */
final class Answer<T> {
    private static final int WORKERS = 4;
    private static final Semaphore FREE = new Semaphore(WORKERS);
    /** Android keeps something for every thread that ever asked an app, so these stay. */
    private static final ExecutorService THREADS = Executors.newFixedThreadPool(WORKERS, r -> {
        Thread t = new Thread(r, "ask-app");
        t.setDaemon(true);
        return t;
    });

    /** The uptime at which it was asked. */
    final long since = SystemClock.uptimeMillis();
    private final CountDownLatch there = new CountDownLatch(1);
    private volatile T value;
    private volatile long nanos;

    private Answer() {
    }

    /** Null while all threads wait for an answer. */
    static <T> Answer<T> to(Supplier<T> question) {
        return to(question, 0);
    }

    /** @param ms how long to wait for a thread when none is free */
    static <T> Answer<T> to(Supplier<T> question, long ms) {
        try {
            if (!FREE.tryAcquire(ms, TimeUnit.MILLISECONDS)) return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        Answer<T> a = new Answer<>();
        THREADS.execute(() -> {
            long at = SystemClock.elapsedRealtimeNanos();
            try {
                T v = question.get();
                a.nanos = SystemClock.elapsedRealtimeNanos() - at;
                a.value = v;
            } catch (Throwable e) {
                // The window went away: no answer, like any other. Nor may an Error end the process here.
            } finally {
                FREE.release();
                a.there.countDown();
            }
        });
        return a;
    }

    boolean await(long ms) {
        try {
            return there.await(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return isThere();
        }
    }

    boolean isThere() {
        return there.getCount() == 0;
    }

    /** Null until it is there, and when the app had nothing to say. */
    T value() {
        return value;
    }

    long nanos() {
        return nanos;
    }
}
