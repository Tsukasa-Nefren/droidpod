package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * dispatchGesture cancels an active gesture when called again, so gestures
 * from different windows are serialized in the app's queue; the second waits
 * for the first (up to 2.5 s). Inputs in the same scope are refused as busy
 * by the input lock before reaching the queue.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GestureQueueTest {
    private RpcDispatcher rpc;
    private ShadowAccessibilityService shadow;
    private AccessibilityWindowInfo leftWin, rightWin;
    private Node goButton, rightRoot;
    private final AtomicInteger pressed = new AtomicInteger();

    private void setupSplit() {
        TestApp.reset();
        A11y.reset();
        A11y b = new A11y();
        Node left = Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470);
        Node button = Node.of("com.example.r", "Button", 170, 100, 310, 160).text("Go").click();
        shadowOf(button.info).setOnPerformActionListener((action, args) -> {
            pressed.incrementAndGet();
            return true;
        });
        Node right = Node.of("com.example.r", "FrameLayout", 160, 0, 320, 470).add(button);
        AccessibilityWindowInfo lw = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L",
                new Rect(0, 0, 160, 470), left);
        shadowOf(lw).setActive(true);
        leftWin = lw;
        goButton = button;
        rightRoot = right;
        rightWin = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "R", new Rect(160, 0, 320, 470), right);
        PhoneAccessibilityService.instance = b.service;
        rpc = new RpcDispatcher(b.service);
        shadow = shadowOf(b.service);
    }

    private FutureTask<JSONObject> clickAsync(String window, int x, int y) {
        FutureTask<JSONObject> task = new FutureTask<>(() -> rpc.dispatch("click",
                new JSONObject().put("window", window).put("x", x).put("y", y).put("return_tree", false),
                SystemClock.uptimeMillis() + 10000, "test", 0));
        new Thread(task, "click-" + window).start();
        return task;
    }

    private static void waitForGestures(ShadowAccessibilityService s, int count, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (s.getGesturesDispatched().size() >= count) return;
            Thread.sleep(5);
        }
        fail("expected " + count + " dispatched gestures, got " + s.getGesturesDispatched().size());
    }

    @Test public void gesturesFromTwoWindowsAreQueuedNotCancelled() throws Exception {
        setupSplit();
        FutureTask<JSONObject> first = clickAsync("left", 10, 10);
        waitForGestures(shadow, 1, 3000);

        FutureTask<JSONObject> second = clickAsync("right", 170, 10);
        Thread.sleep(250);
        List<ShadowAccessibilityService.GestureDispatch> list = shadow.getGesturesDispatched();
        assertEquals("second gesture must wait for the first to finish", 1, list.size());
        assertFalse("first is still waiting for its callback", first.isDone());
        assertFalse("second must not be dispatched while the first runs", second.isDone());

        list.get(0).callback().onCompleted(list.get(0).description());
        JSONObject r1 = first.get(3, TimeUnit.SECONDS);
        assertEquals("sent", r1.getString("outcome"));
        waitForGestures(shadow, 2, 3000);
        list = shadow.getGesturesDispatched();
        assertEquals(2, list.size());
        list.get(1).callback().onCompleted(list.get(1).description());
        JSONObject r2 = second.get(3, TimeUnit.SECONDS);
        assertEquals("sent", r2.getString("outcome"));
        assertEquals(170, r2.getInt("x"));
    }

    /** Android moves the focus to the app an action is for, which would cut off the touch in the other one. */
    @Test public void anAccessibilityActionWaitsForTheGestureInTheOtherWindow() throws Exception {
        setupSplit();
        FutureTask<JSONObject> first = clickAsync("left", 10, 10);
        waitForGestures(shadow, 1, 3000);
        FutureTask<JSONObject> second = new FutureTask<>(() -> rpc.dispatch("click",
                new JSONObject().put("window", "right").put("text", "Go").put("return_tree", false),
                SystemClock.uptimeMillis() + 10000, "test", 0));
        new Thread(second, "press").start();
        Thread.sleep(250);
        assertEquals("the button waits for the running gesture", 0, pressed.get());
        assertFalse(second.isDone());

        List<ShadowAccessibilityService.GestureDispatch> list = shadow.getGesturesDispatched();
        list.get(0).callback().onCompleted(list.get(0).description());
        assertEquals("sent", first.get(3, TimeUnit.SECONDS).getString("outcome"));
        JSONObject r2 = second.get(3, TimeUnit.SECONDS);
        assertEquals(r2.toString(), "accessibility_action", r2.getString("method"));
        assertEquals(1, pressed.get());
        assertEquals("no second gesture", 1, shadow.getGesturesDispatched().size());
    }

    /** A tap in the right half waits for one in the left; meanwhile runs, then the first one ends. */
    private JSONObject tapThatWaited(JSONObject target, Runnable meanwhile) throws Exception {
        setupSplit();
        if ("screenshot".equals(target.optString("coord_space"))) {
            JSONObject caller = new JSONObject().put("max_width", 240);
            ReflectionHelpers.callInstanceMethod(PhoneAccessibilityService.instance, "recordScreenshot",
                    ReflectionHelpers.ClassParameter.from(JSONObject.class, caller),
                    ReflectionHelpers.ClassParameter.from(Screenshot.class, Screenshot.create(320, 470, caller, null)));
        }
        FutureTask<JSONObject> first = clickAsync("left", 10, 10);
        waitForGestures(shadow, 1, 3000);
        FutureTask<JSONObject> second = new FutureTask<>(() -> rpc.dispatch("click",
                target.put("window", "right").put("return_tree", false), SystemClock.uptimeMillis() + 10000, "test", 0));
        new Thread(second, "second").start();
        ReentrantLock queue = ReflectionHelpers.getField(PhoneAccessibilityService.instance, "gestureLock");
        long end = System.currentTimeMillis() + 3000;
        while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
        assertTrue("the second tap waits", queue.hasQueuedThreads());
        meanwhile.run();
        ShadowAccessibilityService.GestureDispatch d = shadow.getGesturesDispatched().get(0);
        d.callback().onCompleted(d.description());
        assertEquals("sent", first.get(3, TimeUnit.SECONDS).getString("outcome"));
        end = System.currentTimeMillis() + 3000;
        while (!second.isDone() && System.currentTimeMillis() < end) {
            if (shadow.getGesturesDispatched().size() > 1) {
                d = shadow.getGesturesDispatched().get(1);
                d.callback().onCompleted(d.description());
                break;
            }
            Thread.sleep(2);
        }
        return second.get(3, TimeUnit.SECONDS);
    }

    private static JSONObject point() throws Exception {
        return new JSONObject().put("x", 170).put("y", 10);
    }

    private void assertRefused(String code, JSONObject res) throws Exception {
        assertEquals(res.toString(), code, res.optString("error_code"));
        assertEquals("not_sent", res.getString("outcome"));
        assertEquals("only the first gesture went out", 1, shadow.getGesturesDispatched().size());
    }

    @Test public void aTapThatWaitedIsRefusedWhenItsWindowMovedOrClosed() throws Exception {
        assertRefused("stale_screenshot", tapThatWaited(point(),
                () -> shadowOf(rightWin).setBoundsInScreen(new Rect(0, 0, 320, 470))));
        assertRefused("window_not_found", tapThatWaited(point(),
                () -> shadow.setWindows(Collections.singletonList(leftWin))));
        // A web control is tapped as well, at the place its node had.
        assertRefused("stale_node", tapThatWaited(new JSONObject().put("text", "Go").put("double_click", true),
                () -> shadowOf(rightWin).setBoundsInScreen(new Rect(160, 0, 320, 235))));
    }

    @Test public void aTapThatWaitedIsRefusedWhenThePhoneWasFolded() throws Exception {
        assertRefused("stale_screenshot", tapThatWaited(point(), GestureQueueTest::fold));
    }

    /** A new picture helps only one who aimed by a picture. */
    @Test public void aTapThatWaitedIsToldWhereNewCoordinatesComeFrom() throws Exception {
        Runnable moved = () -> shadowOf(rightWin).setBoundsInScreen(new Rect(0, 0, 320, 470));
        for (JSONObject at : new JSONObject[] {point(), new JSONObject().put("x", 10).put("y", 10).put("coord_space", "window")}) {
            JSONObject res = tapThatWaited(at, moved);
            assertRefused("stale_screenshot", res);
            assertTrue(res.toString(), res.optString("hint").startsWith("Work them out again from the screen as it is now."));
        }
        JSONObject picture = tapThatWaited(new JSONObject().put("x", 180).put("y", 10).put("coord_space", "screenshot"), moved);
        assertRefused("stale_screenshot", picture);
        assertFalse(picture.toString(), picture.has("hint")); // tsfunnel's: take a new picture
        JSONObject byNode = tapThatWaited(new JSONObject().put("text", "Go").put("double_click", true), moved);
        assertRefused("stale_node", byNode);
        assertFalse(byNode.toString(), byNode.has("hint"));
        assertTrue(tapThatWaited(point(), GestureQueueTest::fold).optString("hint").startsWith("Work them out again"));
    }

    private static void fold() {
        ShadowDisplay.getDefaultDisplay();
        DisplayMetrics m = TestApp.app().getResources().getDisplayMetrics();
        Shadows.shadowOf(ShadowDisplay.getDefaultDisplay()).setRealWidth(m.widthPixels - 40);
    }

    @Test public void aTapThatWaitedIsRefusedWhenItIsCoveredNow() throws Exception {
        JSONObject res = tapThatWaited(point(), () -> {
            AccessibilityWindowInfo banner = AccessibilityWindowInfo.obtain();
            shadowOf(banner).setId(77);
            shadowOf(banner).setType(AccessibilityWindowInfo.TYPE_SYSTEM);
            shadowOf(banner).setBoundsInScreen(new Rect(0, 0, 320, 90));
            shadow.setWindows(Arrays.asList(banner, leftWin, rightWin));
        });
        assertRefused("obscured", res);
    }

    /** What the other client does in its own half is no reason to refuse. */
    @Test public void aTapThatWaitedStillLandsWhenOnlyTheOtherHalfChanged() throws Exception {
        JSONObject res = tapThatWaited(point(), () -> {
            AccessibilityWindowInfo next = AccessibilityWindowInfo.obtain();
            shadowOf(next).setId(78);
            shadowOf(next).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
            shadowOf(next).setBoundsInScreen(new Rect(0, 0, 160, 470));
            shadow.setWindows(Arrays.asList(next, rightWin));
        });
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertEquals(2, shadow.getGesturesDispatched().size());
    }

    @Test public void aDragStopsAfterItsHoldWhenThePhoneWasFolded() throws Exception {
        setupSplit();
        FutureTask<JSONObject> drag = new FutureTask<>(() -> rpc.dispatch("drag",
                new JSONObject().put("window", "left").put("x1", 10).put("y1", 10).put("x2", 60).put("y2", 60)
                        .put("return_tree", false), SystemClock.uptimeMillis() + 10000, "test", 0));
        new Thread(drag, "drag").start();
        waitForGestures(shadow, 1, 3000);
        fold();
        ShadowAccessibilityService.GestureDispatch d = shadow.getGesturesDispatched().get(0);
        d.callback().onCompleted(d.description());
        JSONObject res = drag.get(3, TimeUnit.SECONDS);
        assertEquals("the press has landed", "unknown", res.getString("outcome"));
        assertEquals(res.toString(), "stale_screenshot", res.getString("error_code"));
        GesturesAndKeysTest.assertHoldCancelled(shadow, 10, 10);
    }

    @Test public void aGestureThatBreaksGivesItsTurnBack() throws Exception {
        setupSplit();
        PhoneAccessibilityService service = PhoneAccessibilityService.instance;
        java.lang.reflect.Method drag = PhoneAccessibilityService.class.getDeclaredMethod("dragGesture", int.class, int.class,
                List.class, int.class, int.class, int.class, long.class, long.class, Class.forName(PhoneAccessibilityService.class.getName() + "$Aim"));
        drag.setAccessible(true);
        for (long hold : new long[] {0, 500}) {
            try {
                drag.invoke(service, -5, 10, Collections.emptyList(), 60, 60, -1, hold, 300L, null);
                fail("Android takes no path outside the screen");
            } catch (java.lang.reflect.InvocationTargetException e) {
                assertTrue("" + e.getCause(), e.getCause() instanceof IllegalArgumentException);
            }
            assertFalse(ReflectionHelpers.<ReentrantLock>getField(service, "gestureLock").isLocked());
        }
    }

    /** The time an action waits for its turn is not taken off the time the screen gets to settle. */
    @Test public void settlingStartsWhenTheActionGoesOut() throws Exception {
        setupSplit();
        shadow.setRootInActiveWindow(rightRoot.info);
        long[] pressedAt = {0};
        shadowOf(goButton.info).setOnPerformActionListener((action, args) -> {
            pressedAt[0] = SystemClock.uptimeMillis();
            return true;
        });
        // For 1.2 s after the press the new screen slides in.
        Thread clock = new Thread(() -> {
            long at = System.nanoTime();
            try {
                while (true) {
                    Thread.sleep(5);
                    long t = System.nanoTime();
                    ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                    at = t;
                    long since = SystemClock.uptimeMillis() - pressedAt[0];
                    int off = pressedAt[0] == 0 || since > 1200 ? 0 : (int) (1200 - since) / 10 + 1;
                    goButton.info.setBoundsInScreen(new Rect(170, 100 + off, 310, 160 + off));
                }
            } catch (InterruptedException ignored) {
            }
        });
        ReentrantLock queue = ReflectionHelpers.getField(PhoneAccessibilityService.instance, "gestureLock");
        FutureTask<JSONObject> click = new FutureTask<>(() -> rpc.dispatch("click",
                new JSONObject().put("window", "right").put("text", "Go"),
                SystemClock.uptimeMillis() + 20000, "test", 0));
        queue.lock();
        try {
            clock.start();
            new Thread(click, "press").start();
            long end = System.currentTimeMillis() + 3000;
            while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
            Thread.sleep(1200);
        } finally {
            queue.unlock();
        }
        try {
            JSONObject res = click.get(15, TimeUnit.SECONDS);
            assertEquals(res.toString(), "sent", res.getString("outcome"));
            String tree = res.getJSONObject("screen").getString("tree");
            assertTrue("the tree shows where the button came to rest: " + tree, tree.contains("[170,100,310,160]"));
        } finally {
            clock.interrupt();
            clock.join();
        }
    }

    private FutureTask<JSONObject> dragAsync(String window) {
        FutureTask<JSONObject> task = new FutureTask<>(() -> rpc.dispatch("drag",
                new JSONObject().put("window", window).put("x1", 10).put("y1", 10).put("x2", 60).put("y2", 60)
                        .put("hold_ms", 0).put("duration_ms", 5000).put("return_tree", false),
                SystemClock.uptimeMillis() + 15000, "test", 0));
        new Thread(task, "drag-" + window).start();
        return task;
    }

    @Test @Config(sdk = 33) public void aStuckGestureTimesOutTheQueueAsBusy() throws Exception {
        setupSplit();
        // A 5 s drag holds the gesture lock well past the 2.5 s queue wait.
        FutureTask<JSONObject> first = dragAsync("left");
        waitForGestures(shadow, 1, 3000);
        long start = System.currentTimeMillis();
        FutureTask<JSONObject> second = clickAsync("right", 170, 10);
        // The gesture queue waits up to 2.5 s for a running gesture, then refuses as busy.
        JSONObject r2 = second.get(8, TimeUnit.SECONDS);
        long waited = System.currentTimeMillis() - start;
        assertTrue("waited at least the queue timeout (" + waited + "ms)", waited >= 2200);
        assertEquals("not_sent", r2.getString("outcome"));
        assertEquals("busy", r2.getString("error_code"));
        assertEquals(1, shadow.getGesturesDispatched().size());

        List<ShadowAccessibilityService.GestureDispatch> list = shadow.getGesturesDispatched();
        list.get(0).callback().onCompleted(list.get(0).description());
        assertEquals("sent", first.get(3, TimeUnit.SECONDS).getString("outcome"));
    }

    @Test public void sameWindowInputIsRefusedImmediatelyAsBusy() throws Exception {
        setupSplit();
        FutureTask<JSONObject> first = clickAsync("left", 10, 10);
        waitForGestures(shadow, 1, 3000);
        long start = System.currentTimeMillis();
        JSONObject r2 = clickAsync("left", 20, 20).get(3, TimeUnit.SECONDS);
        long took = System.currentTimeMillis() - start;
        assertEquals("not_sent", r2.getString("outcome"));
        assertEquals("busy", r2.getString("error_code"));
        assertTrue("same-window refusal does not wait in the gesture queue (" + took + "ms)", took < 1000);
        List<ShadowAccessibilityService.GestureDispatch> list = shadow.getGesturesDispatched();
        list.get(0).callback().onCompleted(list.get(0).description());
        assertEquals("sent", first.get(3, TimeUnit.SECONDS).getString("outcome"));
    }
}
