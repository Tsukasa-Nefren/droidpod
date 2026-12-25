package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** Input meant for one window of a split screen: it never lands in another app, and what it shows is from after it. */
@RunWith(RobolectricTestRunner.class)
public class AimedInputTest {
    private Node field, button, right;

    private RpcDispatcher split() {
        TestApp.reset();
        A11y.reset();
        A11y b = new A11y();
        Node left = Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470);
        field = Node.of("com.example.r", "android.widget.EditText", 170, 10, 310, 50).edit().focus().text("old");
        button = Node.of("com.example.r", "Button", 170, 100, 310, 160).text("Go").click();
        right = Node.of("com.example.r", "FrameLayout", 160, 0, 320, 470).add(field, button);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L", new Rect(0, 0, 160, 470), left);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "R", new Rect(160, 0, 320, 470), right);
        shadowOf(b.service).setRootInActiveWindow(right.info);
        PhoneAccessibilityService.instance = b.service;
        return new RpcDispatcher(b.service);
    }

    /** The tree phone_type returns, for a field whose text sets off a transition of 1.2 s; see GestureQueueTest. */
    private String treeAfter(boolean waits) throws Exception {
        RpcDispatcher rpc = split();
        long[] doneAt = {0};
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                field.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                doneAt[0] = SystemClock.uptimeMillis();
            }
            return true;
        });
        Thread clock = new Thread(() -> {
            long at = System.nanoTime();
            try {
                while (true) {
                    Thread.sleep(5);
                    long t = System.nanoTime();
                    ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                    at = t;
                    long since = SystemClock.uptimeMillis() - doneAt[0];
                    int off = doneAt[0] == 0 || since > 1200 ? 0 : (int) (1200 - since) / 10 + 1;
                    button.info.setBoundsInScreen(new Rect(170, 100 + off, 310, 160 + off));
                }
            } catch (InterruptedException ignored) {
            }
        });
        ReentrantLock queue = ReflectionHelpers.getField(PhoneAccessibilityService.instance, "gestureLock");
        FutureTask<JSONObject> type = new FutureTask<>(() -> rpc.dispatch("type",
                new JSONObject().put("window", "right").put("target", new JSONObject().put("editable", true)).put("text", "new"),
                SystemClock.uptimeMillis() + 20000, "test", 0));
        if (waits) queue.lock();
        try {
            clock.start();
            new Thread(type, "type").start();
            if (waits) {
                long end = System.currentTimeMillis() + 3000;
                while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
                Thread.sleep(1350);
            }
        } finally {
            if (waits) queue.unlock();
        }
        try {
            JSONObject res = type.get(15, TimeUnit.SECONDS);
            assertEquals(res.toString(), "sent", res.getString("outcome"));
            return res.getJSONObject("screen").getString("tree");
        } finally {
            clock.interrupt();
            clock.join();
        }
    }

    @Test public void whatTypingShowsHasSettledSinceTheTextWentOut() throws Exception {
        for (boolean waits : new boolean[] {false, true}) {
            String tree = treeAfter(waits);
            assertTrue("waits " + waits + "\n" + tree, tree.contains("[170,100,310,160]"));
        }
    }

    /** While a click in the right half waits for its turn, its app goes away and the left one fills the screen. */
    private JSONObject clickWhoseWindowClosed(boolean closes) throws Exception {
        TestApp.reset();
        A11y.reset();
        A11y b = new A11y();
        AccessibilityWindowInfo l = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L", new Rect(0, 0, 160, 470),
                Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470));
        shadowOf(l).setActive(true);
        Node go = Node.of("com.example.r", "Button", 170, 100, 310, 160).text("Go").click();
        boolean[] gone = {false};
        shadowOf(go.info).setOnPerformActionListener((action, args) -> !gone[0]);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "R", new Rect(160, 0, 320, 470),
                Node.of("com.example.r", "FrameLayout", 160, 0, 320, 470).add(go));
        PhoneAccessibilityService.instance = b.service;
        RpcDispatcher rpc = new RpcDispatcher(b.service);
        ReentrantLock queue = ReflectionHelpers.getField(b.service, "gestureLock");
        FutureTask<JSONObject> click = new FutureTask<>(() -> rpc.dispatch("click",
                new JSONObject().put("window", "right").put("text", "Go").put("return_tree", false),
                SystemClock.uptimeMillis() + 20000, "test", 0));
        queue.lock();
        try {
            new Thread(click, "click").start();
            long end = System.currentTimeMillis() + 3000;
            while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
            if (closes) {
                gone[0] = true;
                shadowOf(l).setBoundsInScreen(new Rect(0, 0, 320, 470));
                shadowOf(b.service).setWindows(Collections.singletonList(l));
            }
        } finally {
            queue.unlock();
        }
        long end = System.currentTimeMillis() + 3000;
        while (!click.isDone() && System.currentTimeMillis() < end) {
            List<GestureDispatch> g = shadowOf(b.service).getGesturesDispatched();
            if (!g.isEmpty()) {
                g.get(0).callback().onCompleted(g.get(0).description());
                break;
            }
            Thread.sleep(2);
        }
        JSONObject r = click.get(5, TimeUnit.SECONDS);
        return r.put("gestures", shadowOf(b.service).getGesturesDispatched().size());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aClickWhoseWindowClosedDoesNotTouchTheOtherApp() throws Exception {
        assertEquals("sent", clickWhoseWindowClosed(false).getString("outcome"));
        JSONObject r = clickWhoseWindowClosed(true);
        assertEquals("a touch went to the other app: " + r, 0, r.getInt("gestures"));
    }

    /** The active window of another app lies over the control: the touch would go to that app. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aControlUnderAnotherAppsActiveWindowIsObscured() throws Exception {
        for (boolean active : new boolean[] {false, true}) {
            TestApp.reset();
            A11y.reset();
            A11y b = new A11y();
            AccessibilityWindowInfo popup = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Popup", new Rect(0, 50, 200, 300),
                    Node.of("com.example.popup", "FrameLayout", 0, 50, 200, 300));
            shadowOf(popup).setActive(active);
            Node go = Node.of("com.example.l", "Button", 10, 100, 150, 160).text("Go").click();
            b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L", new Rect(0, 0, 160, 470),
                    Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470).add(go));
            PhoneAccessibilityService.instance = b.service;
            RpcDispatcher rpc = new RpcDispatcher(b.service);
            FutureTask<JSONObject> click = new FutureTask<>(() -> rpc.dispatch("click",
                    new JSONObject().put("window", "left").put("text", "Go").put("double_click", true).put("return_tree", false),
                    SystemClock.uptimeMillis() + 20000, "test", 0));
            new Thread(click, "click").start();
            long end = System.currentTimeMillis() + 3000;
            while (!click.isDone() && System.currentTimeMillis() < end) {
                List<GestureDispatch> g = shadowOf(b.service).getGesturesDispatched();
                if (!g.isEmpty()) {
                    g.get(0).callback().onCompleted(g.get(0).description());
                    break;
                }
                Thread.sleep(2);
            }
            JSONObject r = click.get(5, TimeUnit.SECONDS);
            assertEquals("popup active=" + active + ": " + r, "obscured", r.optString("error_code"));
        }
    }
}
