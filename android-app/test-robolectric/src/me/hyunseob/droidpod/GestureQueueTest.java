package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService;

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

    private void setupSplit() {
        TestApp.reset();
        A11y.reset();
        A11y b = new A11y();
        Node left = Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470);
        Node right = Node.of("com.example.r", "FrameLayout", 160, 0, 320, 470);
        AccessibilityWindowInfo lw = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L",
                new Rect(0, 0, 160, 470), left);
        shadowOf(lw).setActive(true);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "R", new Rect(160, 0, 320, 470), right);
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

        FutureTask<JSONObject> second = clickAsync("right", 10, 10);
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
        FutureTask<JSONObject> second = clickAsync("right", 10, 10);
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
