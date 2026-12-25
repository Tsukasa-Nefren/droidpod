package me.hyunseob.droidpod;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowAccessibilityWindowInfo;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Apps that answer late or not at all, for the made-up screen of a test. Every question to an app takes the
 * time set for it off the test's clock; one that would take five seconds gets nothing, as Android does it.
 * Use with {@code @Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})}.
 */
public final class SlowApps {
    static final long NEVER = 5000;
    private static final Map<String, Long> TAKES = new ConcurrentHashMap<>();
    private static final Map<String, Integer> ASKED = new ConcurrentHashMap<>();
    /** How many questions an app still answers before it hangs. */
    private static final Map<String, Integer> HANGS_AFTER = new ConcurrentHashMap<>();
    /** The apps whose answers are too large to be sent in blocks. */
    private static final Set<String> LONG_TEXTS = ConcurrentHashMap.newKeySet();
    /** The nodes Android has a copy of since a block came. */
    private static final Set<AccessibilityNodeInfo> SENT = Collections.synchronizedSet(new HashSet<>());
    private static final AtomicInteger BLOCKS = new AtomicInteger();
    /** The apps whose answers take real time, whoever asks, and how many questions threads that help have asked them. */
    private static final Set<String> IN_REAL_TIME = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger HELPED = new AtomicInteger();
    /** Nodes whose children were replaced since the app told of them. */
    private static final Set<AccessibilityNodeInfo> OUTDATED = Collections.synchronizedSet(new HashSet<>());
    /** The app that answers nothing more once it got an input, and how many inputs went out at all. */
    private static volatile String hangsAfterInput;
    private static volatile Runnable onGlobalAction;
    private static final AtomicInteger INPUTS = new AtomicInteger();
    private static volatile CountDownLatch gaveUp = new CountDownLatch(1);

    private SlowApps() {
    }

    static void reset() {
        // Whoever still waits for an answer of the last test waits no longer.
        gaveUp.countDown();
        Semaphore free = ReflectionHelpers.getStaticField(Answer.class, "FREE");
        for (int i = 0; i < 1000 && free.availablePermits() < 4; i++) {
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        gaveUp = new CountDownLatch(1);
        TAKES.clear();
        ASKED.clear();
        HANGS_AFTER.clear();
        LONG_TEXTS.clear();
        SENT.clear();
        BLOCKS.set(0);
        IN_REAL_TIME.clear();
        HELPED.set(0);
        OUTDATED.clear();
        INPUTS.set(0);
        hangsAfterInput = null;
        onGlobalAction = null;
        onInput = null;
    }

    /** What home or back does to the screen. */
    static void onGlobalAction(Runnable change) {
        onGlobalAction = change;
    }

    private static volatile Thread clock;

    /**
     * From now on the test's clock goes on by itself, as fast as the real one: the service sleeps in real time. When
     * the machine is so busy that it stands still for a while, the clock does as well.
     */
    static void startClock() {
        Thread t = new Thread(() -> {
            long last = System.nanoTime();
            while (clock == Thread.currentThread()) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
                long ms = (System.nanoTime() - last) / 1_000_000;
                last += ms * 1_000_000;
                if (clock == Thread.currentThread()) ShadowSystemClock.advanceBy(Duration.ofMillis(Math.min(ms, 50)));
            }
        }, "test-clock");
        t.setDaemon(true);
        clock = t;
        t.start();
    }

    static void stopClock() {
        clock = null;
    }

    /** From the next input on pkg answers nothing more. */
    static void hangsAfterInput(String pkg) {
        hangsAfterInput = pkg;
    }

    /** How many gestures and actions went out since the last call of this. */
    static int inputs() {
        return INPUTS.getAndSet(0);
    }

    private static volatile Runnable onInput;

    /** What the next gesture or action does to the screen. */
    static void onInput(Runnable change) {
        onInput = change;
    }

    private static void input() {
        INPUTS.incrementAndGet();
        Runnable change = onInput;
        onInput = null;
        if (change != null) change.run();
        if (hangsAfterInput != null) takes(hangsAfterInput, NEVER);
    }

    /** Where Android was asked to report the end of the last gesture that goes on; null is the main thread. */
    static volatile Handler heldOn;

    /** From now on the answer of pkg to a question for a block never arrives. */
    static void hasLongTexts(String pkg) {
        LONG_TEXTS.add(pkg);
    }

    /** How many questions for a block there were since the last call of this; they count in {@link #asked} as well. */
    static int blocks() {
        return BLOCKS.getAndSet(0);
    }

    /** From now on each question to pkg takes ms. */
    static void takes(String pkg, long ms) {
        TAKES.put(pkg, ms);
    }

    /** The same, in real time: whoever asks waits as long as the others. */
    static void reallyTakes(String pkg, long ms) {
        IN_REAL_TIME.add(pkg);
        takes(pkg, ms);
    }

    /** How many of the questions came from threads that help the caller, since the last call of this. */
    static int helped() {
        return HELPED.getAndSet(0);
    }

    /** The children of node are others from now on, which it tells only when it is asked for again. */
    static void replacesChildren(AccessibilityNodeInfo node) {
        OUTDATED.add(node);
    }

    /** pkg answers this many questions from now on, and then no more. */
    static void hangsAfter(String pkg, int questions) {
        ASKED.remove(pkg);
        HANGS_AFTER.put(pkg, questions);
    }

    /** How many questions pkg got since the last call of this. */
    static int asked(String pkg) {
        Integer n = ASKED.remove(pkg);
        return n == null ? 0 : n;
    }

    /** @return whether pkg answers */
    private static boolean ask(CharSequence pkg) {
        if (pkg == null) return true;
        int asked = ASKED.merge(pkg.toString(), 1, Integer::sum);
        Integer after = HANGS_AFTER.get(pkg.toString());
        Long ms = after != null && asked > after ? Long.valueOf(NEVER) : TAKES.get(pkg.toString());
        if (ms == null || ms <= 0) return true;
        boolean helper = "ask-app".equals(Thread.currentThread().getName());
        if (helper) HELPED.incrementAndGet();
        if (helper || IN_REAL_TIME.contains(pkg.toString())) {
            // The test's clock is the caller's, who need not wait for this.
            try {
                gaveUp.await(Math.min(ms, NEVER), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ms < NEVER;
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(Math.min(ms, NEVER)));
        return ms < NEVER;
    }

    @Implements(AccessibilityWindowInfo.class)
    public static class Window extends ShadowAccessibilityWindowInfo {
        @Implementation
        @Override
        protected AccessibilityNodeInfo getRoot() {
            AccessibilityNodeInfo root = super.getRoot();
            return root == null || ask(root.getPackageName()) ? root : null;
        }

        @Implementation(minSdk = 33)
        protected AccessibilityNodeInfo getRoot(int prefetchingStrategy) {
            AccessibilityNodeInfo root = super.getRoot();
            return root == null || sendBlock(root) ? root : null;
        }
    }

    /** As Android 13 and later have it: the answer brings the 50 nodes that are next below top, or does not come. */
    private static boolean sendBlock(AccessibilityNodeInfo top) {
        BLOCKS.incrementAndGet();
        String pkg = String.valueOf(top.getPackageName());
        Long ms = TAKES.get(pkg);
        if (LONG_TEXTS.contains(pkg) || ms != null && ms >= NEVER) {
            // The test's clock is the caller's, who does not wait for this.
            ASKED.merge(pkg, 1, Integer::sum);
            try {
                gaveUp.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
        ask(pkg);
        Deque<AccessibilityNodeInfo> next = new ArrayDeque<>();
        next.add(top);
        for (int sent = 0; sent < 50 && !next.isEmpty(); ) {
            View from = Shadow.extract(next.poll());
            for (int i = 0; i < from.count() && sent < 50; i++, sent++) {
                AccessibilityNodeInfo k = from.at(i);
                SENT.add(k);
                next.add(k);
            }
        }
        return true;
    }

    @Implements(AccessibilityNodeInfo.class)
    public static class View extends ShadowAccessibilityNodeInfo {
        @org.robolectric.annotation.RealObject private AccessibilityNodeInfo node;

        @Implementation
        @Override
        protected AccessibilityNodeInfo getChild(int index) {
            AccessibilityNodeInfo c = OUTDATED.contains(node) ? null : super.getChild(index);
            return SENT.contains(c) || ask(node.getPackageName()) ? c : null;
        }

        @Implementation(minSdk = 33)
        protected AccessibilityNodeInfo getChild(int index, int prefetchingStrategy) {
            AccessibilityNodeInfo c = OUTDATED.contains(node) ? null : super.getChild(index);
            if (c == null || SENT.contains(c)) return c;
            if (!sendBlock(c)) return null;
            for (int i = 0; i < super.getChildCount(); i++) SENT.add(super.getChild(i));
            return c;
        }

        private int count() {
            return super.getChildCount();
        }

        private AccessibilityNodeInfo at(int i) {
            return super.getChild(i);
        }

        @Implementation
        @Override
        protected AccessibilityNodeInfo getParent() {
            // A window's top knows that there is nothing above it.
            AccessibilityNodeInfo up = super.getParent();
            return up == null || SENT.contains(up) || ask(node.getPackageName()) ? up : null;
        }

        @Implementation
        protected AccessibilityNodeInfo findFocus(int focus) {
            if (!ask(node.getPackageName())) return null;
            Deque<AccessibilityNodeInfo> next = new ArrayDeque<>(Collections.singleton(node));
            while (!next.isEmpty()) {
                AccessibilityNodeInfo n = next.poll();
                if (n.isFocused()) return AccessibilityNodeInfo.obtain(n);
                View from = Shadow.extract(n);
                for (int i = 0; i < from.count(); i++) next.add(from.at(i));
            }
            return null;
        }

        /** As Android has it: without an answer the list is empty. */
        @Implementation
        protected List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String id) {
            List<AccessibilityNodeInfo> found = new ArrayList<>();
            if (!ask(node.getPackageName())) return found;
            Deque<AccessibilityNodeInfo> next = new ArrayDeque<>(Collections.singleton(node));
            while (!next.isEmpty()) {
                AccessibilityNodeInfo n = next.poll();
                if (id.equals(n.getViewIdResourceName())) found.add(n);
                View from = Shadow.extract(n);
                for (int i = 0; i < from.count(); i++) next.add(from.at(i));
            }
            return found;
        }

        @Implementation
        @Override
        protected boolean refresh() {
            OUTDATED.remove(node);
            return ask(node.getPackageName()) && super.refresh();
        }

        @Implementation
        @Override
        protected boolean performAction(int action, Bundle arguments) {
            boolean done = super.performAction(action, arguments) & ask(node.getPackageName());
            if (action != AccessibilityNodeInfo.ACTION_FOCUS) input();
            return done;
        }
    }

    @Implements(AccessibilityService.class)
    public static class Service extends ShadowAccessibilityService {
        /** Every gesture is done at once. */
        @Implementation
        @Override
        protected boolean dispatchGesture(GestureDescription gesture, AccessibilityService.GestureResultCallback callback, Handler handler) {
            boolean goes = super.dispatchGesture(gesture, callback, handler);
            if (Build.VERSION.SDK_INT >= 26 && gesture.getStroke(0).willContinue()) heldOn = handler;
            input();
            // On another thread than the caller's, as Android does it.
            if (callback != null) new Thread(() -> callback.onCompleted(gesture)).start();
            return goes;
        }

        @Implementation
        @Override
        protected boolean performGlobalAction(int action) {
            if (onGlobalAction != null) onGlobalAction.run();
            return super.performGlobalAction(action);
        }

        @Implementation(minSdk = 33)
        protected boolean clearCache() {
            SENT.clear();
            return true;
        }

        @Implementation
        @Override
        protected AccessibilityNodeInfo getRootInActiveWindow() {
            AccessibilityNodeInfo root = super.getRootInActiveWindow();
            return root == null || ask(root.getPackageName()) ? root : null;
        }
    }
}
