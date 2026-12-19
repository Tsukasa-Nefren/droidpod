package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService;

/** Split-screen window isolation: trees, selectors, window-relative coordinates, pixels and OCR. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SplitScreenTest {
    private static final String APP_A = "com.example.gamea";
    private static final String APP_B = "com.example.gameb";
    private A11y a;
    private RpcDispatcher rpc;
    private AccessibilityWindowInfo leftWin, rightWin;
    private Node rightButton, leftButton;

    @Before public void setup() throws Exception {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        leftButton = Node.of(APP_A, "Button", 10, 100, 150, 160).text("LeftAction").click();
        rightButton = Node.of(APP_B, "Button", 170, 100, 310, 160).text("RightAction").click();
        Node leftRoot = Node.of(APP_A, "FrameLayout", 0, 0, 160, 470)
                .add(leftButton, Node.of(APP_A, "TextView", 10, 200, 150, 240).text("LeftLabel"));
        Node rightRoot = Node.of(APP_B, "FrameLayout", 160, 0, 320, 470)
                .add(rightButton, Node.of(APP_B, "TextView", 170, 200, 310, 240).text("RightLabel"));
        leftWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, 160, 470), leftRoot);
        shadowOf(leftWin).setActive(true);
        shadowOf(leftWin).setFocused(true);
        rightWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(160, 0, 320, 470), rightRoot);
        shadowOf(a.service).setRootInActiveWindow(leftRoot.info);
    }

    private JSONObject dispatch(String action, JSONObject params) throws Exception {
        return rpc.dispatch(action, params, SystemClock.uptimeMillis() + 5000, "test", 0);
    }

    @Test public void windowScopedTreeAndSelectorsAreIsolated() throws Exception {
        JSONObject tree = dispatch("get_tree", new JSONObject().put("window", "right").put("format", "json"));
        JSONObject screen = tree.getJSONObject("screen");
        assertEquals("right", screen.getJSONObject("window").getString("slot"));
        assertEquals(rightWin.getId(), screen.getJSONObject("window").getInt("id"));
        assertEquals(APP_B, screen.getJSONObject("window").getString("package"));
        String nodes = screen.getJSONArray("nodes").toString();
        assertTrue(nodes, nodes.contains("RightAction"));
        assertFalse(nodes, nodes.contains("LeftAction"));
        assertFalse(nodes, nodes.contains("LeftLabel"));

        // Clicking by selector in the right window reaches only the right window's node.
        AtomicInteger rightClicks = new AtomicInteger();
        AtomicInteger leftClicks = new AtomicInteger();
        shadowOf(rightButton.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) rightClicks.incrementAndGet();
            return true;
        });
        shadowOf(leftButton.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) leftClicks.incrementAndGet();
            return true;
        });
        JSONObject clicked = dispatch("click", new JSONObject().put("window", "right")
                .put("text", "RightAction").put("return_tree", false));
        assertEquals(clicked.toString(), "sent", clicked.getString("outcome"));
        assertEquals(1, rightClicks.get());
        assertEquals(0, leftClicks.get());

        // The same selector with the left window does not find it.
        JSONObject missing = dispatch("click", new JSONObject().put("window", "left")
                .put("text", "RightAction").put("return_tree", false));
        assertEquals("not_sent", missing.getString("outcome"));
        assertEquals("no_match", missing.getString("error_code"));

        // Unknown windows are structured errors.
        JSONObject notFound = dispatch("get_tree", new JSONObject().put("window", "com.absent.app"));
        assertEquals("window_not_found", notFound.getString("error_code"));
        JSONObject bad = dispatch("get_tree", new JSONObject().put("window", "middle"));
        assertEquals("invalid_args", bad.getString("error_code"));
    }

    @Test public void aNodeIdFromOneWindowSurvivesReadingTheOther() throws Exception {
        JSONObject rightTree = dispatch("get_tree", new JSONObject().put("window", "right").put("format", "json"));
        JSONArray nodes = rightTree.getJSONObject("screen").getJSONArray("nodes");
        int rightId = -1;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            if ("RightAction".equals(n.optString("text"))) rightId = n.getInt("node_id");
        }
        assertTrue("right button id", rightId > 0);
        // Reading the left window must not make the right window's node_id stale.
        JSONObject leftTree = dispatch("get_tree", new JSONObject().put("window", "left").put("format", "json"));
        assertTrue(leftTree.toString(), leftTree.toString().contains("LeftAction"));

        JSONObject clicked = dispatch("click", new JSONObject().put("node_id", rightId).put("return_tree", false));
        assertEquals(clicked.toString(), "sent", clicked.getString("outcome"));
        assertEquals("accessibility_action", clicked.getString("method"));
        assertFalse(clicked.has("promoted_to_parent"));

        // Naming the wrong window for that node_id is refused before any input.
        JSONObject wrong = dispatch("click", new JSONObject().put("node_id", rightId)
                .put("window", "left").put("return_tree", false));
        assertEquals("not_sent", wrong.getString("outcome"));
        assertEquals("invalid_args", wrong.getString("error_code"));
    }

    @Test public void windowRelativeCoordinatesAndOutOfBounds() throws Exception {
        JSONObject res = runClickWithGesture(new JSONObject().put("window", "right")
                .put("x", 30).put("y", 40).put("return_tree", false), 1);
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertEquals(190, res.getInt("x"));
        assertEquals(40, res.getInt("y"));
        ShadowAccessibilityService.GestureDispatch d = shadowOf(a.service).getGesturesDispatched().get(0);
        RectF pathBounds = new RectF();
        d.description().getStroke(0).getPath().computeBounds(pathBounds, true);
        assertEquals(190f, pathBounds.centerX(), 0.5f);
        assertEquals(40f, pathBounds.centerY(), 0.5f);

        JSONObject outside = dispatch("click", new JSONObject().put("window", "right")
                .put("x", 200).put("y", 40).put("return_tree", false));
        assertEquals("out_of_bounds", outside.getString("error_code"));

        // coord_space:"screen" is checked against the requested window too.
        JSONObject screenOutside = dispatch("click", new JSONObject().put("window", "right")
                .put("coord_space", "screen").put("x", 20).put("y", 40).put("return_tree", false));
        assertEquals("out_of_bounds", screenOutside.getString("error_code"));
        JSONObject screenInside = runClickWithGesture(new JSONObject().put("window", "right")
                .put("coord_space", "screen").put("x", 200).put("y", 40).put("return_tree", false), 2);
        assertEquals("sent", screenInside.getString("outcome"));

        JSONObject noWindow = dispatch("click", new JSONObject()
                .put("coord_space", "window").put("x", 20).put("y", 40).put("return_tree", false));
        assertEquals("invalid_args", noWindow.getString("error_code"));
    }

    private JSONObject runClickWithGesture(JSONObject params, int expectedTotal) throws Exception {
        FutureTask<JSONObject> task = new FutureTask<>(
                () -> rpc.dispatch("click", params, SystemClock.uptimeMillis() + 5000, "test", 0));
        new Thread(task).start();
        ShadowAccessibilityService shadow = shadowOf(a.service);
        int completed = expectedTotal - 1;
        long end = System.currentTimeMillis() + 4000;
        while (completed < expectedTotal && System.currentTimeMillis() < end) {
            List<ShadowAccessibilityService.GestureDispatch> list = shadow.getGesturesDispatched();
            if (list.size() > completed) {
                ShadowAccessibilityService.GestureDispatch d = list.get(completed);
                completed++;
                d.callback().onCompleted(d.description());
            } else {
                Thread.sleep(5);
            }
        }
        return task.get(5, TimeUnit.SECONDS);
    }

    @Test public void waitGoneAndWindowScope() throws Exception {
        JSONObject present = dispatch("wait", new JSONObject().put("window", "right")
                .put("text", "RightLabel").put("gone", true).put("timeout_ms", 0).put("return_tree", false));
        assertEquals(false, present.getBoolean("matched"));
        JSONObject absent = dispatch("wait", new JSONObject().put("window", "right")
                .put("text", "LeftLabel").put("gone", true).put("timeout_ms", 0).put("return_tree", false));
        assertEquals(true, absent.getBoolean("matched"));
        JSONObject wrong = dispatch("wait", new JSONObject().put("window", "right")
                .put("text", "LeftLabel").put("timeout_ms", 0).put("return_tree", false));
        assertEquals(false, wrong.getBoolean("matched"));
        JSONObject rightFound = dispatch("wait", new JSONObject().put("window", "right")
                .put("text", "RightAction").put("timeout_ms", 0).put("return_tree", false));
        assertEquals(true, rightFound.getBoolean("matched"));
        JSONObject goneBad = dispatch("wait", new JSONObject().put("gone", true).put("timeout_ms", 0));
        assertEquals("invalid_args", goneBad.getString("error_code"));
    }

    @Test public void equalSizedWindowsOfOnePackageAreAmbiguous() throws Exception {
        A11y b = new A11y();
        PhoneAccessibilityService svc = b.service;
        Node root1 = Node.of("com.example.dual", "FrameLayout", 0, 0, 160, 470).add(Node.of("com.example.dual", "Button", 10, 10, 100, 50).text("One"));
        Node root2 = Node.of("com.example.dual", "FrameLayout", 160, 0, 320, 470).add(Node.of("com.example.dual", "Button", 170, 10, 260, 50).text("Two"));
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Dual", new Rect(0, 0, 160, 470), root1);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Dual", new Rect(160, 0, 320, 470), root2);
        PhoneAccessibilityService.instance = svc;
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject res = local.dispatch("get_tree", new JSONObject().put("window", "com.example.dual"),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("ambiguous_window", res.getString("error_code"));
        assertEquals(2, res.getJSONArray("candidates").length());
        // A slot names exactly one of them.
        JSONObject exact = local.dispatch("get_tree", new JSONObject().put("window", "left")
                .put("format", "json"), SystemClock.uptimeMillis() + 5000, "test", 0);
        assertTrue(exact.toString(), exact.toString().contains("One"));
    }

    @Test public void accessoryBarDoesNotTripTheGuardAndRealWalletWindowDoes() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.samsung.android.spay").commit();
        A11y b = new A11y();
        PhoneAccessibilityService svc = b.service;
        Node home = Node.of("com.sec.android.app.launcher", "FrameLayout", 0, 0, 320, 470)
                .add(Node.of("com.sec.android.app.launcher", "TextView", 20, 100, 200, 140).text("Home"));
        b.app("Home", home);
        // The quick-launch bar is a thin non-app window: it must not block the screen.
        AccessibilityWindowInfo bar = b.window(AccessibilityWindowInfo.TYPE_SYSTEM,
                "Samsung Wallet", new Rect(0, 440, 320, 470),
                Node.of("com.samsung.android.spay", "LinearLayout", 0, 440, 320, 470)
                        .add(Node.of("com.samsung.android.spay", "ImageView", 10, 442, 50, 468).desc("Wallet")));
        PhoneAccessibilityService.instance = svc;
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject tree = local.dispatch("get_tree", new JSONObject().put("format", "json"),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(tree.toString(), "com.sec.android.app.launcher", tree.getJSONObject("screen").getString("package"));
        assertFalse(tree.toString(), tree.getJSONObject("screen").has("error"));
        assertNull(svc.sensitiveOnScreen());

        // A full-size Samsung Wallet window still trips the guard.
        Node wallet = Node.of("com.samsung.android.spay", "FrameLayout", 0, 0, 320, 470)
                .add(Node.of("com.samsung.android.spay", "TextView", 20, 100, 300, 140).text("Balance"));
        AccessibilityWindowInfo big = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Wallet", new Rect(0, 0, 320, 470), wallet);
        shadowOf(big).setActive(true);
        JSONObject blocked = local.dispatch("get_tree", new JSONObject().put("format", "json"),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(blocked.toString(), "blocked_app", blocked.optString("error_code",
                blocked.optJSONObject("screen") != null ? blocked.getJSONObject("screen").optString("error") : ""));
        assertEquals("com.samsung.android.spay", svc.sensitiveOnScreen());
    }

    // ------------------------------------------------------------ pixels and OCR

    public static final class FrameService extends PhoneAccessibilityService {
        Bitmap frame;

        @Override Bitmap captureSoftwareFrame() {
            return frame.copy(Bitmap.Config.ARGB_8888, false);
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            android.hardware.HardwareBuffer hb = screenshot.getHardwareBuffer();
            if (hb != null) hb.close();
            return frame.copy(Bitmap.Config.ARGB_8888, true);
        }
    }

    private FrameService frameService(Bitmap frame) {
        FrameService svc = Robolectric.buildService(FrameService.class).create().get();
        svc.frame = frame;
        // 320x470 split screen: left 0..160, right 160..320
        Node left = Node.of(APP_A, "FrameLayout", 0, 0, 160, 470);
        Node right = Node.of(APP_B, "FrameLayout", 160, 0, 320, 470);
        A11y b = new A11y();
        AccessibilityWindowInfo lw = b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, 160, 470), left);
        shadowOf(lw).setActive(true);
        shadowOf(lw).setFocused(true);
        b.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(160, 0, 320, 470), right);
        shadowOf(svc).setWindows(b.service.getWindows());
        shadowOf(svc).setRootInActiveWindow(left.info);
        PhoneAccessibilityService.instance = svc;
        return svc;
    }

    private static Bitmap splitFrame() {
        Bitmap b = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setColor(0xFF112233);
        c.drawRect(0, 0, 160, 470, p);
        p.setColor(0xFF445566);
        c.drawRect(160, 0, 320, 470, p);
        return b;
    }

    @Test public void pixelSamplingIsWindowRelativeAndGuarded() throws Exception {
        FrameService svc = frameService(splitFrame());
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject res = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("points", new JSONArray().put(new JSONObject().put("x", 0).put("y", 0))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(res.toString(), "points", res.getString("mode"));
        JSONObject c0 = res.getJSONArray("colors").getJSONObject(0);
        assertEquals("#445566", c0.getString("hex"));
        assertEquals(160, c0.getInt("x"));
        assertEquals(0, c0.getInt("y"));
        assertEquals(0, c0.getInt("window_x"));
        assertEquals("right", res.getJSONObject("window").getString("slot"));

        JSONObject left = local.dispatch("get_pixels", new JSONObject().put("window", "left")
                .put("points", new JSONArray().put(new JSONObject().put("x", 5).put("y", 5))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("#112233", left.getJSONArray("colors").getJSONObject(0).getString("hex"));

        JSONObject grid = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("region", new JSONObject().put("x", 0).put("y", 0).put("width", 16).put("height", 8))
                .put("step", 8),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("grid", grid.getString("mode"));
        assertEquals(2, grid.getInt("cols"));
        assertEquals(1, grid.getInt("rows"));
        assertEquals("#445566", grid.getJSONArray("samples").getString(0));
        assertEquals(0, grid.getJSONArray("window_rect").getInt(0));

        JSONObject unique = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("region", new JSONObject().put("x", 0).put("y", 0).put("width", 16).put("height", 16))
                .put("step", 4).put("unique", true),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(1, unique.getJSONArray("colors").length());
        assertEquals(16, unique.getJSONArray("colors").getJSONObject(0).getInt("count"));

        JSONObject outside = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("points", new JSONArray().put(new JSONObject().put("x", 200).put("y", 2))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("out_of_bounds", outside.getString("error_code"));

        // Guard: a protected app in the split screen blocks sampling.
        Prefs.setSensitiveGuard(TestApp.app(), true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.gameb").commit();
        JSONObject blocked = local.dispatch("get_pixels", new JSONObject().put("window", "left")
                .put("points", new JSONArray().put(new JSONObject().put("x", 1).put("y", 1))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("blocked_app", blocked.getString("error_code"));
    }

    @Test @Config(sdk = 34) public void ocrReadsTextInAWindowAndReportsBounds() throws Exception {
        Bitmap frame = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(frame);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        p.setTextSize(36);
        c.drawText("Level 42", 175, 100, p);
        FrameService svc = frameService(frame);
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject res = local.dispatch("ocr", new JSONObject().put("window", "right"),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("latin", res.getJSONArray("languages").getString(0));
        String text = res.getString("text");
        assertTrue("OCR text was: " + text + " (" + res + ")", text.contains("42"));
        JSONObject line = res.getJSONArray("lines").getJSONObject(0);
        assertTrue(line.getJSONArray("bounds").getInt(0) >= 160);
        assertTrue(line.getDouble("confidence") > 0.3);
        assertEquals("right", res.getJSONObject("window").getString("slot"));
    }

    @Test @Config(sdk = 33) public void windowScopedScreenshotCropsToTheWindow() throws Exception {
        PhoneAccessibilityService svc = frameService(splitFrame());
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject res = local.dispatch("screenshot", new JSONObject().put("window", "right")
                .put("max_width", 320), SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(res.toString(), "image/jpeg", res.getString("mime_type"));
        assertEquals(160, res.getJSONObject("crop").getInt("width"));
        assertEquals(470, res.getJSONObject("crop").getInt("height"));
        assertEquals(160, res.getJSONObject("crop").getInt("x"));
        assertTrue(res.has("base64"));
        assertEquals("right", res.getJSONObject("window").getString("slot"));
        assertEquals(320, res.getInt("screen_width"));
    }
}
