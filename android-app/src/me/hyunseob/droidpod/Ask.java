package me.hyunseob.droidpod;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.json.JSONObject;

/**
 * Every question to the app of a window goes through here. It waits for the main thread of that app: five seconds
 * at most, and nothing can interrupt it. So a call that has met a slow app asks nothing more once the answer could
 * come too late for tsfunnel, and a call whose question got no answer at all ends there. An app that answers at once
 * never meets either limit.
 *
 * <p>Threads without a call, such as the main thread, just ask.
 */
final class Ask {
    private Ask() {
    }

    /** The longest that Android waits for an answer, and a little less: what took longer and brought nothing is none. */
    private static final long ANSWER_MS = 5000, NO_ANSWER_MS = 4900;
    /** tsfunnel gives up five seconds after the deadline. The answer to the client needs some of that. */
    private static final long LATE_MS = 2500;
    /** A call that has waited less than this for all its answers together was not held up by the apps. */
    private static final long SLOW_MS = 1000;
    /** How long a call waits for one window when it must not wait for a hanging app. */
    static final long HURRY_MS = 300;

    /**
     * The app does not answer in time. An Error, so that nothing that puts up with a window that has just gone
     * takes it for one: a guard would find such a window harmless.
     */
    static final class AppSlow extends Error {
        /** The window that gave no answer, or -1. */
        final int window;

        AppSlow(int window) {
            super("app slow", null, false, false);
            this.window = window;
        }
    }

    /** What the call on a thread has seen of the apps so far. */
    static final class Call {
        private final long end;
        private final long began = SystemClock.uptimeMillis();
        private long slowest, waited, rested;
        private AppSlow silent;
        private boolean input;
        private JSONObject sent;
        /** An input went out since sent was set, so that does not say what became of it. */
        private boolean sentMore;
        /** In a hurry: the windows that did not answer in time. Null while the call takes the time it needs. */
        private Set<Integer> passed;

        private Call(long deadline) {
            end = deadline + LATE_MS;
        }
    }

    private static final ThreadLocal<Call> current = new ThreadLocal<>();

    /** @param deadline the uptime at which the call should be done */
    static void begin(long deadline) {
        current.set(new Call(deadline));
    }

    static void end() {
        current.remove();
    }

    static Call call() {
        return current.get();
    }

    /** How many ms the call on this thread has until its deadline; without a call as long as it takes. */
    static long left() {
        Call c = current.get();
        return c == null ? Long.MAX_VALUE : c.end - LATE_MS - SystemClock.uptimeMillis();
    }

    /** Lets another thread go on for call while the call's own waits for it. */
    static void on(Call call, Runnable work) {
        Call own = current.get();
        current.set(call);
        try {
            work.run();
        } finally {
            current.set(own);
        }
    }

    /** How long the call has waited for answers of apps. */
    static long waited() {
        Call c = current.get();
        return c == null ? 0 : c.waited;
    }

    /** The call waited for the screen to come to rest, for so long without the answers of apps meanwhile. */
    static void rested(long ms) {
        Call c = current.get();
        if (c != null) c.rested += ms;
    }

    /** For {@link Diagnostics}, in ms: the whole call, the answers of apps, the longest of them, and the screen coming to rest. */
    static long[] times() {
        Call c = current.get();
        return c == null ? new long[4] : new long[] {SystemClock.uptimeMillis() - c.began, c.waited, c.slowest, c.rested};
    }

    // ---------------------------------------------------------------- questions

    static AccessibilityNodeInfo root(AccessibilityWindowInfo w) {
        return ask(w.getId(), w::getRoot);
    }

    /** The content of the window in front. */
    static AccessibilityNodeInfo active(AccessibilityService service) {
        Call c = current.get();
        if (c == null) return service.getRootInActiveWindow();
        ready();
        if (c.passed != null) return ask(activeWindow(service), service::getRootInActiveWindow);
        long at = SystemClock.uptimeMillis();
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (isNone(c, at, root)) throw c.silent = new AppSlow(activeWindow(service));
        return root;
    }

    private static int activeWindow(AccessibilityService service) {
        List<AccessibilityWindowInfo> ws = service.getWindows();
        for (AccessibilityWindowInfo w : ws == null ? Collections.<AccessibilityWindowInfo>emptyList() : ws) {
            if (w.isActive()) return w.getId();
        }
        return -1;
    }

    static AccessibilityNodeInfo child(AccessibilityNodeInfo n, int index) {
        return ask(n.getWindowId(), () -> n.getChild(index));
    }

    /** They ask along with the thread of the call, which waits for none of them when they are held up elsewhere. */
    private static final int HELPERS = 3;
    private static final ExecutorService HELP = Executors.newFixedThreadPool(HELPERS, r -> {
        Thread t = new Thread(r, "ask-app");
        t.setDaemon(true);
        return t;
    });

    /**
     * The children of n from one index up to another, several of them asked for at any time. For a question by itself
     * three processes wake up one after the other, which takes far longer than the answer; with the next question
     * waiting already none of them goes to sleep.
     */
    static AccessibilityNodeInfo[] children(AccessibilityNodeInfo n, int from, int to) {
        AccessibilityNodeInfo[] found = new AccessibilityNodeInfo[to - from];
        AtomicInteger next = new AtomicInteger();
        Semaphore helped = new Semaphore(0);
        for (int i = 0; i < HELPERS; i++) {
            HELP.execute(() -> {
                for (int k; (k = next.getAndIncrement()) < found.length; helped.release()) {
                    try {
                        found[k] = n.getChild(from + k);
                    } catch (RuntimeException e) {
                        // The window went away: no answer, like any other.
                    }
                }
            });
        }
        int left = found.length;
        try {
            for (int k; (k = next.getAndIncrement()) < found.length; left--) {
                int index = from + k;
                found[k] = ask(n.getWindowId(), () -> n.getChild(index));
            }
        } finally {
            next.set(found.length);
        }
        Call c = current.get();
        long at = SystemClock.uptimeMillis();
        try {
            while (left > 0 && helped.tryAcquire(c != null && c.passed != null ? HURRY_MS : NO_ANSWER_MS, TimeUnit.MILLISECONDS)) left--;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (c == null) return found;
        took(c, at);
        if (left > 0 && c.passed == null) throw c.silent = new AppSlow(n.getWindowId());
        if (left > 0) c.passed.add(n.getWindowId());
        return found;
    }

    static AccessibilityNodeInfo parent(AccessibilityNodeInfo n) {
        return ask(n.getWindowId(), n::getParent);
    }

    static boolean refresh(AccessibilityNodeInfo n) {
        return ask(n.getWindowId(), () -> n.refresh() ? n : null) != null;
    }

    /** The same, with something in its extras that an app tells only when asked for it. */
    static boolean refresh(AccessibilityNodeInfo n, String extra, Bundle args) {
        return ask(n.getWindowId(), () -> n.refreshWithExtraData(extra, args) ? n : null) != null;
    }

    /** What has the input focus under n. */
    static AccessibilityNodeInfo focus(AccessibilityNodeInfo n) {
        return ask(n.getWindowId(), () -> n.findFocus(AccessibilityNodeInfo.FOCUS_INPUT));
    }

    /** What has the input focus in any window. */
    static AccessibilityNodeInfo focus(AccessibilityService service) {
        return ask(-1, () -> service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT));
    }

    static List<AccessibilityNodeInfo> byViewId(AccessibilityNodeInfo n, String id) {
        // Without an answer Android gives an empty list here, not null: only the time tells.
        List<AccessibilityNodeInfo> found = ask(n.getWindowId(), () -> {
            List<AccessibilityNodeInfo> all = n.findAccessibilityNodeInfosByViewId(id);
            return all == null || all.isEmpty() ? null : all;
        });
        return found == null ? Collections.emptyList() : found;
    }

    private static <T> T ask(int window, Supplier<T> question) {
        Call c = current.get();
        if (c == null) return question.get();
        ready();
        if (c.passed != null) return askBriefly(c, window, question);
        long at = SystemClock.uptimeMillis();
        T answer = question.get();
        if (isNone(c, at, answer)) throw c.silent = new AppSlow(window);
        return answer;
    }

    /** Counts what was asked at that time, and says whether it got no answer. */
    private static boolean isNone(Call c, long at, Object answer) {
        return took(c, at) >= NO_ANSWER_MS && answer == null;
    }

    private static long took(Call c, long at) {
        long took = SystemClock.uptimeMillis() - at;
        c.slowest = Math.max(c.slowest, took);
        c.waited += took;
        return took;
    }

    /** Ends the call when it has no time for one more answer. */
    static void ready() {
        Call c = current.get();
        if (c == null) return;
        if (c.silent != null) throw c.silent;
        if (c.waited >= SLOW_MS && SystemClock.uptimeMillis() + Math.min(c.slowest, ANSWER_MS) > c.end) throw new AppSlow(-1);
    }

    /** Whether the apps have kept this call waiting so far, so what can be left out should be. */
    static boolean isSlow() {
        Call c = current.get();
        return c != null && c.waited >= SLOW_MS;
    }

    /** What the keyboard's connection asks waits for the same thread, but never for long. */
    static <T> T editor(Supplier<T> question) {
        Call c = current.get();
        if (c == null) return question.get();
        ready();
        long at = SystemClock.uptimeMillis();
        try {
            return question.get();
        } finally {
            took(c, at);
        }
    }

    /** Waits for what was asked on another thread, for so long at most. */
    static boolean await(Answer<?> answer, long ms) {
        Call c = current.get();
        long at = SystemClock.uptimeMillis();
        boolean there = answer.await(ms);
        if (c != null) took(c, at);
        return there;
    }

    /** What gave no answer is not in the way any more, so the call goes on. */
    static void goOn() {
        Call c = current.get();
        if (c != null) c.silent = null;
    }

    // ---------------------------------------------------------------- inputs

    /** An action waits like a question. False without an answer: whether the app has done it, or will, is not known. */
    static boolean perform(AccessibilityNodeInfo n, int action, Bundle args) {
        Call c = current.get();
        if (c == null) return n.performAction(action, args);
        long at = SystemClock.uptimeMillis();
        boolean done = n.performAction(action, args);
        if (isNone(c, at, done ? n : null)) c.silent = new AppSlow(n.getWindowId());
        return done;
    }

    /**
     * Android moves the focus to the window of n for every action, and before it tells the app, which may never answer.
     * This one does nothing in a view that is not selected; ACTION_FOCUS would put the cursor into the first field.
     */
    static void focusWindow(AccessibilityNodeInfo n) {
        Answer<Boolean> told = Answer.to(() -> n.performAction(AccessibilityNodeInfo.ACTION_CLEAR_SELECTION));
        if (told != null) await(told, HURRY_MS);
    }

    /** Whether an input went out of which nobody knows what it did: such a call is not one that sent nothing. */
    static void inputWent(boolean went) {
        Call c = current.get();
        if (c != null) c.input = c.sentMore = went;
    }

    static boolean inputWent() {
        Call c = current.get();
        return c != null && c.input;
    }

    /** The input was accepted, or something was read: out is the answer of the call now, also when an app ends it. */
    static void result(JSONObject out) {
        Call c = current.get();
        if (c == null) return;
        c.sent = out;
        c.sentMore = false;
    }

    static JSONObject result() {
        Call c = current.get();
        return c == null ? null : c.sent;
    }

    /** The same, or null when another input went out since. */
    static JSONObject wholeResult() {
        Call c = current.get();
        return c == null || c.sentMore ? null : c.sent;
    }

    // ---------------------------------------------------------------- calls that do not wait for a hanging app

    /**
     * From here on the call asks on other threads and waits for each window only once and briefly.
     *
     * @param silent the windows it need not wait for
     */
    static void hurry(Set<Integer> silent) {
        Call c = current.get();
        if (c == null) return;
        c.passed = ConcurrentHashMap.newKeySet();
        c.passed.addAll(silent);
    }

    /** A look beside the calls: it waits for none of these windows, and only briefly for another one. */
    static Call brief(Set<Integer> silent) {
        Call c = new Call(SystemClock.uptimeMillis());
        c.passed = ConcurrentHashMap.newKeySet();
        c.passed.addAll(silent);
        return c;
    }

    /** Takes the time it needs again. */
    static void takeTime() {
        Call c = current.get();
        if (c != null) c.passed = null;
    }

    /** The windows that did not answer a call in a hurry. */
    static Set<Integer> passed() {
        Call c = current.get();
        return c == null || c.passed == null ? Collections.emptySet() : c.passed;
    }

    private static <T> T askBriefly(Call c, int window, Supplier<T> question) {
        if (c.passed.contains(window)) return null;
        Answer<T> answer = Answer.to(question);
        if (answer != null && answer.await(HURRY_MS)) return answer.value();
        c.passed.add(window);
        return null;
    }
}
