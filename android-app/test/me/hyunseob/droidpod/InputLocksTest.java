package me.hyunseob.droidpod;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class InputLocksTest {
    static void run() throws Exception {
        globalExcludesEverything();
        windowsAreIndependent();
        betweenInputs();
        offScreen();
        releasing();
    }

    /** A reply or a file goes beside every input, but an install waits for it. */
    private static void offScreen() throws Exception {
        InputLocks l = new InputLocks();
        Check.that(l.beginOffScreen() && l.beginOffScreen(), "two at once");
        Check.that(!l.isBusy() && l.tryGlobal("click", "b").ok, "they are in no input's way");
        Check.that(l.beginOffScreen(), "nor is an input in theirs");
        l.releaseGlobal();
        int[] freed = {0};
        Check.eq(null, l.release("a", () -> freed[0]++), "nor in that of a release");
        Check.eq(1, freed[0], "the screen is free");
        CountDownLatch ran = new CountDownLatch(1);
        AtomicBoolean refused = new AtomicBoolean();
        Thread t = new Thread(() -> l.betweenInputs(() -> {
            refused.set(!l.beginOffScreen());
            ran.countDown();
        }));
        t.start();
        l.endOffScreen();
        l.endOffScreen();
        Check.that(!ran.await(100, TimeUnit.MILLISECONDS), "an install waits for the last one");
        l.endOffScreen();
        Check.that(ran.await(2, TimeUnit.SECONDS) && refused.get(), "and lets none start");
        t.join(2000);
        Check.that(l.beginOffScreen(), "until it is over");
    }

    private static void releasing() {
        InputLocks l = new InputLocks();
        int[] freed = {0};
        Runnable whenFree = () -> freed[0]++;
        Check.that(l.tryWindow(3, "drag", "b").ok, "another client's input runs");
        Check.eq(null, l.release("a", whenFree), "it does not refuse a release");
        Check.eq(0, freed[0], "but the control indicator stays for it");
        Check.eq("drag", l.release("b", whenFree), "its own input does");
        l.releaseWindow(3);
        Check.that(l.tryGlobal("type", "a").ok, "a whole-screen input");
        Check.eq("type", l.release("a", whenFree), "refuses a release of its own client");
        Check.eq(null, l.release("b", whenFree), "and of no other");
        l.releaseGlobal();
        Check.eq(null, l.release("a", whenFree), "nothing runs");
        Check.eq(1, freed[0], "the screen is free");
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
