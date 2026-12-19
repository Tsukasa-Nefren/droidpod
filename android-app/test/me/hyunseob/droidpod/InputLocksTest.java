package me.hyunseob.droidpod;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class InputLocksTest {
    static void run() throws Exception {
        globalExcludesEverything();
        windowsAreIndependent();
        betweenInputs();
    }

    private static void globalExcludesEverything() {
        InputLocks l = new InputLocks();
        Check.that(!l.isBusy(), "free at start");
        Check.that(l.tryGlobal("click", "a").ok, "first global lock");
        Check.eq("click", l.busyWith(), "busy with the running tool");
        InputLocks.Result again = l.tryGlobal("drag", "b");
        Check.that(!again.ok && "click".equals(again.busyWith) && again.busyWindowId == null,
                "second global lock is refused");
        Check.that(!l.tryWindow(7, "click", "b").ok, "a window lock is refused while a global input runs");
        l.releaseGlobal();
        Check.that(!l.isBusy(), "free after release");
        Check.that(l.tryWindow(7, "click", "b").ok, "window lock after release");
        InputLocks.Result blocked = l.tryGlobal("drag", "a");
        Check.that(!blocked.ok && "click".equals(blocked.busyWith) && Integer.valueOf(7).equals(blocked.busyWindowId),
                "a global input is refused while a window input runs");
        l.releaseWindow(7);
        Check.eq(0, l.active().size(), "no active inputs after release");
    }

    private static void windowsAreIndependent() {
        InputLocks l = new InputLocks();
        Check.that(l.tryWindow(1, "click", "a").ok, "window 1 lock");
        Check.that(l.tryWindow(2, "click", "b").ok, "window 2 runs beside window 1");
        InputLocks.Result same = l.tryWindow(1, "drag", "b");
        Check.that(!same.ok && "click".equals(same.busyWith) && Integer.valueOf(1).equals(same.busyWindowId),
                "same window refuses a second input");
        Check.eq(2, l.active().size(), "two inputs active in two windows");
        l.releaseWindow(1);
        Check.that(l.tryWindow(1, "click", "b").ok, "window 1 free after release; window 2 still held");
        l.releaseWindow(2);
        l.releaseWindow(1);
        Check.that(!l.isBusy(), "all released");
    }

    private static void betweenInputs() throws Exception {
        InputLocks l = new InputLocks();
        Check.that(l.tryWindow(3, "click", "a").ok, "window held before betweenInputs");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch acquiredInside = new CountDownLatch(1);
        AtomicBoolean refusedInside = new AtomicBoolean(false);
        Thread t = new Thread(() -> {
            l.betweenInputs(() -> {
                entered.countDown();
                refusedInside.set(!l.tryGlobal("click", "b").ok);
                acquiredInside.countDown();
            });
        });
        t.start();
        Check.that(!entered.await(200, TimeUnit.MILLISECONDS), "betweenInputs waits for a running input");
        l.releaseWindow(3);
        Check.that(entered.await(2, TimeUnit.SECONDS), "betweenInputs runs after release");
        Check.that(acquiredInside.await(2, TimeUnit.SECONDS), "betweenInputs completes");
        t.join(2000);
        Check.that(refusedInside.get(), "no input starts while betweenInputs runs");
        Check.that(l.tryGlobal("click", "b").ok, "inputs allowed again after betweenInputs");
        l.releaseGlobal();
    }
}
